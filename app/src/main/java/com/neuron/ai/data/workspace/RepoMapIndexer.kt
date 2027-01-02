package com.neuron.ai.data.workspace

import com.neuron.ai.data.tool.BuildDetector
import com.neuron.ai.data.tool.CodeOutlineExtractor
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * WS6: Persistent, incremental workspace Repo Map & dependency graph stored in
 * `<workspaceRoot>/.neuron/repo_map.json`.
 *
 * Indexes stack type, build/test commands, entry points, top modules, symbol declarations,
 * and internal import dependency edges using mtime + file-size change detection so
 * updates run in milliseconds on mobile hardware.
 */
object RepoMapIndexer {

    @Serializable
    data class IndexedFileEntry(
        val path: String,
        val lastModifiedMs: Long,
        val sizeBytes: Long,
        val language: String,
        val symbols: List<String> = emptyList(),
        val imports: List<String> = emptyList(),
        val isEntryPoint: Boolean = false
    )

    @Serializable
    data class RepoMapIndex(
        val version: Int = 1,
        val updatedAtMs: Long = 0L,
        val projectType: String = "unknown",
        val buildCommand: String? = null,
        val testCommand: String? = null,
        val files: LinkedHashMap<String, IndexedFileEntry> = LinkedHashMap()
    )

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private val CODE_EXTENSIONS = setOf(
        "kt", "kts", "java", "py", "ts", "tsx", "js", "jsx", "mjs",
        "go", "rs", "c", "cpp", "h", "hpp", "cs", "rb", "php", "dart", "swift"
    )

    private val ENTRY_FILE_NAMES = setOf(
        "MainActivity.kt", "Application.kt", "NeuronApplication.kt", "AppContainer.kt",
        "main.py", "app.py", "__main__.py", "manage.py",
        "index.ts", "index.js", "main.ts", "main.js", "server.js", "App.tsx",
        "main.go", "main.rs", "lib.rs", "build.gradle.kts", "package.json", "pyproject.toml", "Cargo.toml", "go.mod"
    )

    private val IMPORT_REGEX = Regex(
        """^\s*(?:import\s+(?:[\w.*{},\s]+\s+from\s+)?["']?([A-Za-z0-9_./\-*]+)["']?|from\s+([A-Za-z0-9_.]+)\s+import\b|use\s+([A-Za-z0-9_:]+))"""
    )

    fun refreshIfNeeded(
        workspace: WorkspaceContext,
        forceFull: Boolean = false,
        maxFiles: Int = 350
    ): RepoMapIndex = refreshForRoot(workspace.root, forceFull = forceFull, maxFiles = maxFiles)

    fun refreshForRoot(
        root: File,
        forceFull: Boolean = false,
        maxFiles: Int = 350
    ): RepoMapIndex {
        val indexFile = File(File(root, ".neuron"), "repo_map.json")
        ensureGitExclude(root)

        val previous = if (!forceFull && indexFile.exists()) {
            runCatching { json.decodeFromString<RepoMapIndex>(indexFile.readText()) }.getOrNull()
        } else null

        val prevFiles = previous?.files ?: emptyMap()
        val updatedFiles = LinkedHashMap<String, IndexedFileEntry>()
        var dirty = previous == null

        val discovered = ArrayList<File>(maxFiles)
        collectSourceFiles(root, root, discovered, maxFiles)

        for (file in discovered) {
            val rel = file.relativeTo(root).path.replace('\\', '/')
            val mtime = file.lastModified()
            val size = file.length()
            val prev = prevFiles[rel]
            if (!forceFull && prev != null && prev.lastModifiedMs == mtime && prev.sizeBytes == size) {
                updatedFiles[rel] = prev
            } else {
                updatedFiles[rel] = indexSingleFile(rel, file, mtime, size)
                dirty = true
            }
        }
        if (updatedFiles.size != prevFiles.size) dirty = true

        val projType = detectProjectType(root)
        val buildCmd = detectBuildCommand(root)
        val testCmd = detectTestCommand(root)

        val next = RepoMapIndex(
            version = 1,
            updatedAtMs = if (dirty || previous == null) System.currentTimeMillis() else previous.updatedAtMs,
            projectType = projType,
            buildCommand = buildCmd,
            testCommand = testCmd,
            files = updatedFiles
        )
        if (dirty) {
            runCatching {
                indexFile.parentFile?.mkdirs()
                val tmp = File(indexFile.parentFile, "${indexFile.name}.tmp")
                tmp.writeText(json.encodeToString(next))
                if (!tmp.renameTo(indexFile)) {
                    indexFile.writeText(tmp.readText())
                    tmp.delete()
                }
            }
        }
        return next
    }

    /** Fast incremental touch after a single-file write/delete tool without scanning unchanged files. */
    fun notifyFileMutated(workspace: WorkspaceContext, relativePath: String) {
        val root = workspace.root
        val cleanRel = relativePath.trim().replace('\\', '/').removePrefix("./")
        val indexFile = File(File(root, ".neuron"), "repo_map.json")
        if (!indexFile.exists()) {
            refreshIfNeeded(workspace)
            return
        }
        val existing = runCatching { json.decodeFromString<RepoMapIndex>(indexFile.readText()) }.getOrNull()
        if (existing == null) {
            refreshIfNeeded(workspace)
            return
        }
        val file = workspace.resolve(cleanRel)
        if (file != null && file.isFile) {
            val ext = file.extension.lowercase()
            if (ext in CODE_EXTENSIONS || file.name in ENTRY_FILE_NAMES) {
                existing.files[cleanRel] = indexSingleFile(cleanRel, file, file.lastModified(), file.length())
            }
        } else {
            existing.files.remove(cleanRel)
        }
        val next = existing.copy(updatedAtMs = System.currentTimeMillis())
        runCatching { indexFile.writeText(json.encodeToString(next)) }
    }

    fun renderCompactSummary(
        index: RepoMapIndex,
        pathFilter: String? = null,
        maxTokens: Int = 1000
    ): String {
        val charBudget = (maxTokens.coerceIn(200, 3000) * 4)
        val filterPrefix = pathFilter?.trim()?.replace('\\', '/')?.removePrefix("./")?.takeIf { it.isNotBlank() }
        val filteredEntries = index.files.values.filter {
            filterPrefix == null || it.path.startsWith(filterPrefix)
        }

        val entryPoints = filteredEntries.filter { it.isEntryPoint }.map { it.path }.take(8)
        val topDirs = filteredEntries
            .mapNotNull { entry -> entry.path.substringBefore('/', "").takeIf { it != entry.path && it.isNotBlank() } }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(8)
            .joinToString(", ") { "${it.key}(${it.value})" }

        val sb = StringBuilder()
        sb.appendLine("Repo Map (${index.projectType}, ${filteredEntries.size} indexed files):")
        if (index.buildCommand != null || index.testCommand != null) {
            sb.appendLine("Build: ${index.buildCommand ?: "none"} | Test: ${index.testCommand ?: "none"}")
        }
        if (topDirs.isNotBlank()) sb.appendLine("Modules: $topDirs")
        if (entryPoints.isNotEmpty()) sb.appendLine("Entry points: ${entryPoints.joinToString(", ")}")

        // Prioritized files: entry points first, then files with the most declarations/imports
        val ranked = filteredEntries.sortedWith(
            compareByDescending<IndexedFileEntry> { it.isEntryPoint }
                .thenByDescending { it.symbols.size + it.imports.size }
                .thenBy { it.path }
        )
        sb.appendLine("Key Symbols & Dependencies:")
        for (entry in ranked) {
            if (sb.length >= charBudget - 80) break
            if (entry.symbols.isEmpty() && entry.imports.isEmpty()) continue
            val symStr = if (entry.symbols.isNotEmpty()) "syms=[${entry.symbols.take(6).joinToString(", ")}]" else ""
            val impStr = if (entry.imports.isNotEmpty()) "deps=[${entry.imports.take(4).joinToString(", ")}]" else ""
            val line = listOf(entry.path, symStr, impStr).filter { it.isNotBlank() }.joinToString(" · ")
            if (sb.length + line.length + 2 <= charBudget) {
                sb.appendLine("- $line")
            }
        }
        return sb.toString().trim().take(charBudget)
    }

    private fun indexSingleFile(rel: String, file: File, mtime: Long, size: Long): IndexedFileEntry {
        val ext = file.extension.lowercase()
        val lang = when (ext) {
            "kt", "kts" -> "kotlin"
            "java" -> "java"
            "py" -> "python"
            "ts", "tsx" -> "typescript"
            "js", "jsx", "mjs" -> "javascript"
            "go" -> "go"
            "rs" -> "rust"
            else -> ext.ifBlank { "text" }
        }
        val text = if (size <= 256_000L) runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty() else ""
        val symbols = if (text.isNotEmpty() && ext in CODE_EXTENSIONS) {
            CodeOutlineExtractor.extract(rel, text, maxSymbols = 12).map { s ->
                s.signature.substringBefore('(').substringBefore('{').trim().take(48)
            }.distinct().take(8)
        } else emptyList()

        val imports = if (text.isNotEmpty() && ext in CODE_EXTENSIONS) {
            text.lineSequence().take(80).mapNotNull { ln ->
                val m = IMPORT_REGEX.find(ln) ?: return@mapNotNull null
                val raw = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }
                raw.trim().takeIf { it.isNotBlank() }?.substringAfterLast('.')?.take(36)
            }.distinct().take(8).toList()
        } else emptyList()

        val isEntry = file.name in ENTRY_FILE_NAMES || text.contains("fun main(") || text.contains("if __name__ ==")
        return IndexedFileEntry(rel, mtime, size, lang, symbols, imports, isEntry)
    }

    private fun collectSourceFiles(root: File, dir: File, out: MutableList<File>, maxFiles: Int) {
        if (out.size >= maxFiles || !dir.isDirectory) return
        val children = dir.listFiles()?.sortedBy { it.name } ?: return
        for (child in children) {
            if (out.size >= maxFiles) return
            if (child.isDirectory) {
                if (child.name !in WorkspaceContext.DEFAULT_IGNORED_DIRS && !child.name.startsWith('.')) {
                    collectSourceFiles(root, child, out, maxFiles)
                }
            } else if (child.isFile) {
                val ext = child.extension.lowercase()
                if (ext in CODE_EXTENSIONS || child.name in ENTRY_FILE_NAMES) {
                    out += child
                }
            }
        }
    }

    private fun detectProjectType(root: File): String = when {
        File(root, "gradlew").isFile -> "gradle-kotlin-android"
        File(root, "pom.xml").isFile -> "maven-java"
        File(root, "tsconfig.json").isFile -> "typescript-node"
        File(root, "package.json").isFile -> "javascript-node"
        File(root, "Cargo.toml").isFile -> "rust-cargo"
        File(root, "go.mod").isFile -> "go-module"
        File(root, "pyproject.toml").isFile || File(root, "requirements.txt").isFile -> "python"
        else -> "workspace"
    }

    private fun detectBuildCommand(root: File): String? = when {
        File(root, "gradlew").isFile -> "./gradlew assembleDebug -q"
        File(root, "pom.xml").isFile -> "mvn -q package"
        File(root, "pnpm-lock.yaml").isFile -> "pnpm run build"
        File(root, "package.json").isFile -> "npm run build"
        File(root, "Cargo.toml").isFile -> "cargo build"
        File(root, "go.mod").isFile -> "go build ./..."
        File(root, "Makefile").isFile -> "make -j2"
        File(root, "requirements.txt").isFile -> "pip install -r requirements.txt"
        else -> null
    }

    private fun detectTestCommand(root: File): String? = when {
        File(root, "gradlew").isFile -> "./gradlew testDebugUnitTest -q"
        File(root, "pom.xml").isFile -> "mvn -q test"
        File(root, "pnpm-lock.yaml").isFile -> "pnpm test"
        File(root, "package.json").isFile -> "npm test"
        File(root, "Cargo.toml").isFile -> "cargo test"
        File(root, "go.mod").isFile -> "go test ./..."
        File(root, "pytest.ini").isFile || File(root, "pyproject.toml").isFile -> "pytest -q"
        File(root, "Makefile").isFile -> "make test"
        else -> null
    }

    private fun ensureGitExclude(wsRoot: File) {
        val gitDir = File(wsRoot, ".git")
        if (!gitDir.isDirectory) return
        val infoDir = File(gitDir, "info").apply { mkdirs() }
        val excludeFile = File(infoDir, "exclude")
        val existing = if (excludeFile.exists()) runCatching { excludeFile.readText() }.getOrDefault("") else ""
        if (existing.lines().none { it.trim() == ".neuron/" || it.trim() == ".neuron" }) {
            runCatching {
                val prefix = if (existing.isEmpty() || existing.endsWith("\n")) "" else "\n"
                excludeFile.appendText("$prefix.neuron/\n")
            }
        }
    }
}
