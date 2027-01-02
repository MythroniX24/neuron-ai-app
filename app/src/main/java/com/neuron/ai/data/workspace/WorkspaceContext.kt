package com.neuron.ai.data.workspace

import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * All filesystem operations for one workspace, boundary-validated.
 * Every path is resolved against the workspace root and canonicalized;
 * anything escaping the root is rejected — "../" traversal included.
 */
class WorkspaceContext(
    val workspace: com.neuron.ai.core.workspace.Workspace,
    dispatchers: DispatcherProvider
) {
    private val io = dispatchers.io
    val root: File = File(workspace.rootPath).canonicalFile

    /**
     * Milestone-3 task concurrency (sec 22): READS stay fully concurrent;
     * every WRITE/mutation serializes per workspace, so two agent tasks can
     * never interleave mutating steps on the same project. Files are still
     * read fresh by the writer before each edit — ApplyPatch's anchor
     * validation additionally fails loudly on a changed target.
     */
    private val writeMutex = Mutex()

    private fun isInsideRoot(canonicalOrResolved: File): Boolean {
        val prefix = if (root.path.endsWith(File.separator)) root.path else root.path + File.separator
        return canonicalOrResolved.path == root.path || canonicalOrResolved.path.startsWith(prefix)
    }

    /** Resolves [relativePath] inside the root, or null when it escapes root. */
    fun resolve(relativePath: String): File? {
        val raw = relativePath.trim()
        if (raw.isEmpty() || raw == "." || raw == "/" || raw == "/workspace" || raw == "/workspace/") return root
        // Map virtual "/workspace/<subpath>" cleanly onto the active workspace root
        if (raw.startsWith("/workspace/")) {
            val stripped = raw.removePrefix("/workspace/").trimStart('/')
            val mapped = File(root, stripped).canonicalFile
            if (isInsideRoot(mapped)) return mapped
            return null
        }
        // Absolute paths (/sdcard/..., /storage/..., /data/...) MUST NOT be joined onto `root`!
        // Only accept explicit absolute paths when their canonical target already lives inside `root`.
        if (raw.startsWith(File.separator) || raw.startsWith("~/") || raw.matches(Regex("^[A-Za-z]:[\\\\/].*"))) {
            val absolute = runCatching { File(raw).canonicalFile }.getOrNull()
            return if (absolute != null && isInsideRoot(absolute)) absolute else null
        }
        val candidate = File(root, raw).canonicalFile
        return if (isInsideRoot(candidate)) candidate else null
    }

    /** Relative path of [file] within the workspace, or null if outside. */
    fun relativePathOf(file: File): String? {
        val canonical = file.canonicalFile
        return if (canonical.path.startsWith(root.path + File.separator)) {
            canonical.path.removePrefix(root.path + File.separator)
        } else {
            null
        }
    }

    suspend fun list(path: String = "."): List<Entry>? = withIo {
        val dir = resolve(path) ?: return@withIo null
        if (!dir.exists() || !dir.isDirectory) return@withIo null
        dir.listFiles()
            ?.map {
                Entry(
                    name = it.name,
                    relativePath = it.relativeToOrNull(dir)?.path ?: it.name,
                    isDirectory = it.isDirectory,
                    sizeBytes = if (it.isFile) it.length() else null,
                    lastModifiedEpochMs = it.lastModified()
                )
            }
            ?.sortedWith(compareByDescending<Entry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    suspend fun readText(path: String, maxBytes: Long = 1_000_000): String? = withIo {
        val file = resolve(path) ?: return@withIo null
        if (!file.isFile) return@withIo null
        // Bounded read: never materialize a whole huge file in memory —
        // read at most maxBytes, then stop pulling from the stream.
        val buffer = java.io.ByteArrayOutputStream()
        file.inputStream().use { input ->
            val chunk = ByteArray(8_192)
            var total = 0L
            while (total < maxBytes) {
                val toRead = minOf(chunk.size.toLong(), maxBytes - total).toInt()
                val read = input.read(chunk, 0, toRead)
                if (read < 0) break
                buffer.write(chunk, 0, read)
                total += read
            }
        }
        val truncated = file.length() > maxBytes
        val text = buffer.toString("UTF-8")
        if (truncated) text + "\n\n… [truncated]" else text
    }

    /** True when the file exceeds the safe edit size (tools refuse to edit it). */
    suspend fun isOversized(path: String, limitBytes: Long = 2_000_000): Boolean = withIo {
        val file = resolve(path) ?: return@withIo false
        file.isFile && file.length() > limitBytes
    }

    suspend fun writeText(path: String, content: String): Boolean = withWriteLock {
        val file = resolve(path) ?: return@withWriteLock false
        file.parentFile?.mkdirs()
        runCatching {
            // ATOMIC write: truncate-then-write would let a concurrent reader
            // observe an empty/partial file. Write to a sibling temp file and
            // rename — readers always see the old or the new COMPLETE content.
            val tmp = File(file.parentFile, file.name + ".tmp-" + System.nanoTime())
            tmp.writeText(content)
            if (tmp.renameTo(file)) {
                true
            } else {
                // Fallback (some filesystems refuse overwriting rename).
                val replaced = (!file.exists() || file.delete()) && tmp.renameTo(file)
                if (!replaced) tmp.delete()
                replaced
            }
        }.getOrDefault(false)
    }

    suspend fun mkdirs(path: String): Boolean = withWriteLock {
        val dir = resolve(path) ?: return@withWriteLock false
        dir.isDirectory || runCatching { dir.mkdirs() }.getOrDefault(false)
    }

    suspend fun rename(from: String, toName: String): Boolean = withWriteLock {
        val source = resolve(from) ?: return@withWriteLock false
        if (!source.exists()) return@withWriteLock false
        // Never rename/replace the workspace root itself.
        if (source.path == root.path) return@withWriteLock false
        val cleanName = toName.trim()
        if (cleanName.isBlank() || cleanName == "." || cleanName == ".." ||
            '/' in cleanName || '\\' in cleanName
        ) return@withWriteLock false
        val parent = source.parentFile ?: return@withWriteLock false
        val target = File(parent, cleanName)
        val inside = target.canonicalFile.path.let { p ->
            p == root.path || p.startsWith(root.path + File.separator)
        }
        if (!inside || target.exists()) return@withWriteLock false
        runCatching { source.renameTo(target) }.getOrDefault(false)
    }

    suspend fun move(from: String, toDir: String): Boolean = withWriteLock {
        val source = resolve(from) ?: return@withWriteLock false
        if (source.path == root.path) return@withWriteLock false
        val destDir = resolve(toDir) ?: return@withWriteLock false
        if (!source.exists() || !destDir.isDirectory) return@withWriteLock false
        val target = File(destDir, source.name)
        if (target.exists()) return@withWriteLock false
        runCatching { source.renameTo(target) }.getOrDefault(false)
    }

    suspend fun copy(from: String, toDir: String): Boolean = withWriteLock {
        val source = resolve(from) ?: return@withWriteLock false
        val destDir = resolve(toDir) ?: return@withWriteLock false
        if (!source.isFile || !destDir.isDirectory) return@withWriteLock false
        val target = File(destDir, source.name)
        if (target.exists()) return@withWriteLock false
        runCatching { source.copyTo(target) }.isSuccess
    }

    suspend fun delete(path: String): Boolean = withWriteLock {
        val file = resolve(path) ?: return@withWriteLock false
        if (!file.exists()) return@withWriteLock false
        // The workspace root itself is never deletable through this context.
        if (file.path == root.path) return@withWriteLock false
        runCatching { file.deleteRecursively() }.getOrDefault(false)
    }

    /**
     * Combined name/path/content search with extension filters and caps.
     * Content scanning skips binary-looking and oversized files; capped at
     * [maxResults] so huge trees never flood memory or the model.
     */
    suspend fun search(
        query: String,
        extensions: List<String> = emptyList(),
        maxResults: Int = 30
    ): List<SearchHit> = withIo {
        if (query.isBlank() || !root.isDirectory) return@withIo emptyList()
        val hits = mutableListOf<SearchHit>()
        val q = query.lowercase()
        val exts = extensions.map { it.removePrefix(".").lowercase() }.toSet()

        root.walkTopDown()
            .onEnter { dir ->
                dir == root || (
                    dir.name !in DEFAULT_IGNORED_DIRS &&
                        !dir.name.startsWith(".") &&
                        isInsideRoot(dir.canonicalFile) &&
                        dir.listFiles() != null
                    )
            }
            .filter { it.isFile && isInsideRoot(it.canonicalFile) }
            .take(8_000)
            .forEach { file ->
                if (hits.size >= maxResults) return@forEach
                val rel = file.relativeToOrNull(root)?.path?.replace('\\', '/') ?: return@forEach
                val extOk = exts.isEmpty() || exts.any { rel.endsWith(".$it", ignoreCase = true) }
                if (!extOk) return@forEach

                if (q in file.name.lowercase()) {
                    hits += SearchHit(rel, SearchHit.Kind.NAME)
                    return@forEach
                }
                if (file.length() in 1..512_000 && !looksBinary(file)) {
                    runCatching {
                        val matched = file.bufferedReader(Charsets.UTF_8).use { reader ->
                            var line = reader.readLine()
                            var found = false
                            while (line != null) {
                                if (q in line.lowercase()) {
                                    found = true
                                    break
                                }
                                line = reader.readLine()
                            }
                            found
                        }
                        if (matched) hits += SearchHit(rel, SearchHit.Kind.CONTENT)
                    }
                }
            }
        hits
    }

    /**
     * Fast workspace glob finder (sorted newest-modified first) skipping VCS/build caches.
     */
    suspend fun glob(
        pattern: String,
        basePath: String? = null,
        includeHidden: Boolean = false,
        maxResults: Int = 150
    ): GlobOutcome = withIo {
        val searchRoot = if (basePath.isNullOrBlank()) root else (resolve(basePath) ?: return@withIo GlobOutcome(emptyList(), false, 0, "Invalid path: $basePath"))
        if (!searchRoot.isDirectory) {
            return@withIo GlobOutcome(emptyList(), false, 0, "Directory not found: ${basePath ?: "."}")
        }
        val normalizedPattern = pattern.trim().replace('\\', '/').ifEmpty { "**/*" }
        val matcher = compileGlobRegex(normalizedPattern)
        val matchFilenameOnly = !normalizedPattern.contains('/')
        val matches = mutableListOf<GlobMatch>()
        var filesVisited = 0
        var truncated = false

        val cappedLimit = maxResults.coerceIn(1, 500)
        // Collect candidate matches (up to 4x cap before mtime sorting so recently edited files win).
        val collectBudget = (cappedLimit * 4).coerceAtLeast(300)
        val canonSearchRoot = runCatching { searchRoot.canonicalFile }.getOrDefault(searchRoot)
        val isExternalFuseStorage = canonSearchRoot.path.startsWith("/storage/") ||
            canonSearchRoot.path.startsWith("/sdcard/")

        // Fast native `find` path for Android FUSE external storage (10x-30x faster than JVM File recursion).
        if (isExternalFuseStorage && !normalizedPattern.contains('/')) {
            val fastHits = tryNativeFindGlob(
                searchRoot = canonSearchRoot,
                filenamePattern = normalizedPattern,
                includeHidden = includeHidden,
                maxResults = collectBudget
            )
            if (fastHits != null) {
                val sortedFast = fastHits
                    .sortedByDescending { it.lastModifiedEpochMs }
                    .take(cappedLimit)
                return@withIo GlobOutcome(
                    matches = sortedFast,
                    truncated = fastHits.size >= collectBudget || fastHits.size > sortedFast.size,
                    filesScanned = fastHits.size
                )
            }
        }

        // Depth-bounded BFS avoids FUSE hangs on deep external folders.
        val maxDepth = if (isExternalFuseStorage) 6 else 14
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.addLast(canonSearchRoot to 0)
        outer@ while (queue.isNotEmpty()) {
            val (dir, depth) = queue.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                val name = child.name
                if (!includeHidden && name.startsWith(".")) continue
                if (child.isDirectory) {
                    if (depth >= maxDepth) continue
                    if (name in DEFAULT_IGNORED_DIRS) continue
                    if (isExternalFuseStorage && name == "Android" && canonSearchRoot == root) continue
                    val canonDir = runCatching { child.canonicalFile }.getOrNull() ?: continue
                    if (isInsideRoot(canonDir)) {
                        queue.addLast(canonDir to (depth + 1))
                    }
                    continue
                }
                if (!child.isFile) continue
                filesVisited++
                if (filesVisited > 15_000) {
                    truncated = true
                    break@outer
                }
                val relFromSearch = child.relativeToOrNull(searchRoot)?.path?.replace('\\', '/') ?: continue
                val target = if (matchFilenameOnly) name else relFromSearch
                if (matcher.matches(target) || (matchFilenameOnly && matcher.matches(relFromSearch))) {
                    val canonFile = runCatching { child.canonicalFile }.getOrNull() ?: child
                    if (!isInsideRoot(canonFile)) continue
                    val relFromRoot = canonFile.relativeToOrNull(root)?.path?.replace('\\', '/') ?: relFromSearch
                    matches += GlobMatch(
                        relativePath = relFromRoot,
                        sizeBytes = canonFile.length(),
                        lastModifiedEpochMs = canonFile.lastModified()
                    )
                    if (matches.size >= collectBudget) {
                        truncated = true
                        break@outer
                    }
                }
            }
        }

        val sorted = matches
            .sortedByDescending { it.lastModifiedEpochMs }
            .take(cappedLimit)
        GlobOutcome(
            matches = sorted,
            truncated = truncated || matches.size > sorted.size,
            filesScanned = filesVisited
        )
    }

    private fun tryNativeFindGlob(
        searchRoot: File,
        filenamePattern: String,
        includeHidden: Boolean,
        maxResults: Int
    ): List<GlobMatch>? = runCatching {
        val cmd = buildList {
            add("find")
            add(searchRoot.path)
            add("-maxdepth")
            add("6")
            add("(")
            add("-name"); add(".git")
            add("-o"); add("-name"); add(".neuron")
            add("-o"); add("-name"); add("node_modules")
            add("-o"); add("-name"); add("build")
            add("-o"); add("-name"); add(".gradle")
            add("-o"); add("-name"); add("dist")
            add(")")
            add("-prune")
            add("-o")
            add("-type"); add("f")
            add("-iname"); add(filenamePattern)
            add("-print")
        }
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val lines = ArrayList<String>(64)
        proc.inputStream.bufferedReader().use { r ->
            while (lines.size < maxResults) {
                val line = r.readLine() ?: break
                if (line.isNotBlank()) lines += line.trim()
            }
        }
        val finished = proc.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return null
        }
        if (proc.exitValue() != 0 && lines.isEmpty()) return null
        lines.mapNotNull { abs ->
            val f = File(abs)
            if (!includeHidden && f.name.startsWith(".")) return@mapNotNull null
            if (!f.isFile || !isInsideRoot(f.canonicalFile)) return@mapNotNull null
            val rel = f.relativeToOrNull(root)?.path?.replace('\\', '/') ?: f.name
            GlobMatch(
                relativePath = rel,
                sizeBytes = f.length(),
                lastModifiedEpochMs = f.lastModified()
            )
        }
    }.getOrNull()

    /**
     * Streaming line-level content search across workspace source files, returning exact
     * `relativePath`, 1-based `lineNumber`, and trimmed `lineText`.
     */
    suspend fun grep(
        pattern: String,
        basePath: String? = null,
        includeGlob: String? = null,
        literal: Boolean = false,
        caseSensitive: Boolean = false,
        maxMatches: Int = 120
    ): GrepOutcome = withIo {
        if (pattern.isEmpty()) return@withIo GrepOutcome(emptyList(), false, 0, error = "Empty search pattern.")
        val searchRoot = if (basePath.isNullOrBlank()) root else (resolve(basePath) ?: return@withIo GrepOutcome(emptyList(), false, 0, error = "Invalid path: $basePath"))
        if (!searchRoot.exists()) {
            return@withIo GrepOutcome(emptyList(), false, 0, error = "Path not found: ${basePath ?: "."}")
        }

        val regex = if (literal) {
            val flags = if (caseSensitive) setOf(RegexOption.LITERAL) else setOf(RegexOption.LITERAL, RegexOption.IGNORE_CASE)
            Regex(pattern, flags)
        } else {
            val flags = if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
            try {
                Regex(pattern, flags)
            } catch (e: java.util.regex.PatternSyntaxException) {
                return@withIo GrepOutcome(
                    emptyList(),
                    false,
                    0,
                    error = "Invalid regex pattern: ${e.description} (pass literal: true for plain text search)."
                )
            }
        }

        val includeMatcher = includeGlob?.trim()?.takeIf { it.isNotEmpty() }?.let { g ->
            g.split(',').map { it.trim().replace('\\', '/') }.filter { it.isNotEmpty() }
                .map { raw -> (!raw.contains('/')) to compileGlobRegex(raw) }
        }

        val candidateFiles = if (searchRoot.isFile) {
            listOf(searchRoot)
        } else {
            searchRoot.walkTopDown()
                .onEnter { dir ->
                    dir == searchRoot || (
                        dir.name !in DEFAULT_IGNORED_DIRS &&
                            !dir.name.startsWith(".") &&
                            isInsideRoot(dir.canonicalFile) &&
                            dir.listFiles() != null
                        )
                }
                .filter { file ->
                    file.isFile &&
                        !file.name.startsWith(".") &&
                        file.length() in 1..1_048_576L &&
                        isInsideRoot(file.canonicalFile)
                }
                .filter { file ->
                    if (includeMatcher.isNullOrEmpty()) true
                    else {
                        val rel = file.relativeToOrNull(searchRoot)?.path?.replace('\\', '/') ?: file.name
                        includeMatcher.any { (nameOnly, re) ->
                            re.matches(if (nameOnly) file.name else rel)
                        }
                    }
                }
                .take(10_000)
                .toList()
                .sortedByDescending { it.lastModified() }
        }

        val capped = maxMatches.coerceIn(1, 300)
        val hits = mutableListOf<GrepMatch>()
        var filesScanned = 0
        var binaryFilesSkipped = 0
        var truncated = false

        for (file in candidateFiles) {
            if (hits.size >= capped) {
                truncated = true
                break
            }
            if (looksBinary(file)) {
                binaryFilesSkipped++
                continue
            }
            filesScanned++
            val rel = file.relativeToOrNull(root)?.path?.replace('\\', '/') ?: file.name
            runCatching {
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    var lineNum = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        lineNum++
                        if (regex.containsMatchIn(line)) {
                            hits += GrepMatch(
                                relativePath = rel,
                                lineNumber = lineNum,
                                lineText = line.trimEnd().let { if (it.length > 220) it.take(220) + "…" else it }
                            )
                            if (hits.size >= capped) {
                                truncated = true
                                break
                            }
                        }
                    }
                }
            }
        }

        GrepOutcome(matches = hits, truncated = truncated, filesScanned = filesScanned, binaryFilesSkipped = binaryFilesSkipped)
    }

    private fun compileGlobRegex(globPattern: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < globPattern.length) {
            val c = globPattern[i]
            when {
                c == '*' && i + 1 < globPattern.length && globPattern[i + 1] == '*' -> {
                    if (i + 2 < globPattern.length && globPattern[i + 2] == '/') {
                        sb.append("(?:.*/)?")
                        i += 3
                    } else {
                        sb.append(".*")
                        i += 2
                    }
                }
                c == '*' -> {
                    sb.append("[^/]*")
                    i++
                }
                c == '?' -> {
                    sb.append("[^/]")
                    i++
                }
                c == '{' -> {
                    val close = globPattern.indexOf('}', i + 1)
                    if (close > i) {
                        val alts = globPattern.substring(i + 1, close)
                            .split(',')
                            .joinToString("|") { Regex.escape(it.trim()) }
                        sb.append("(?:").append(alts).append(")")
                        i = close + 1
                    } else {
                        sb.append("\\{")
                        i++
                    }
                }
                c in ".+^$()[]|\\{}" -> {
                    sb.append('\\').append(c)
                    i++
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    suspend fun metadata(path: String): Metadata? = withIo {
        val file = resolve(path) ?: return@withIo null
        if (!file.exists()) return@withIo null
        Metadata(
            relativePath = file.relativeToOrNull(root)?.path ?: file.name,
            isDirectory = file.isDirectory,
            sizeBytes = if (file.isFile) file.length() else null,
            lastModifiedEpochMs = file.lastModified(),
            canRead = file.canRead(),
            canWrite = file.canWrite()
        )
    }

    private fun looksBinary(file: File): Boolean = runCatching {
        val head = file.inputStream().use { stream ->
            val buffer = ByteArray(1024)
            val read = stream.read(buffer)
            buffer.copyOf(read.coerceAtLeast(0))
        }
        head.any { it == 0.toByte() }
    }.getOrDefault(true)

    private suspend fun <T> withIo(block: suspend () -> T): T =
        kotlinx.coroutines.withContext(io) { block() }

    /** Serializes mutations so concurrent tasks never corrupt workspace data. */
    private suspend fun <T> withWriteLock(block: suspend () -> T): T =
        kotlinx.coroutines.withContext(io) {
            writeMutex.withLock { block() }
        }

    data class Entry(
        val name: String,
        val relativePath: String,
        val isDirectory: Boolean,
        val sizeBytes: Long?,
        val lastModifiedEpochMs: Long
    )

    data class SearchHit(val relativePath: String, val kind: Kind) {
        enum class Kind { NAME, CONTENT }
    }

    data class GlobMatch(
        val relativePath: String,
        val sizeBytes: Long,
        val lastModifiedEpochMs: Long
    )

    data class GlobOutcome(
        val matches: List<GlobMatch>,
        val truncated: Boolean,
        val filesScanned: Int,
        val error: String? = null
    )

    data class GrepMatch(
        val relativePath: String,
        val lineNumber: Int,
        val lineText: String
    )

    data class GrepOutcome(
        val matches: List<GrepMatch>,
        val truncated: Boolean,
        val filesScanned: Int,
        val binaryFilesSkipped: Int = 0,
        val error: String? = null
    )

    data class Metadata(
        val relativePath: String,
        val isDirectory: Boolean,
        val sizeBytes: Long?,
        val lastModifiedEpochMs: Long,
        val canRead: Boolean,
        val canWrite: Boolean
    )

    companion object {
        val DEFAULT_IGNORED_DIRS = setOf(
            ".git", ".neuron", ".gradle", ".idea", "build", "node_modules", ".next",
            "dist", "target", ".dart_tool", "__pycache__", ".venv", "venv", "out"
        )
    }
}
