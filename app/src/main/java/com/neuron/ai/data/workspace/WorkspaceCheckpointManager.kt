package com.neuron.ai.data.workspace

import com.neuron.ai.core.diagnostics.CodingEngineTelemetry
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Turn-based shadow checkpoint & atomic rollback store (WS2).
 *
 * When a workspace root is bound, snapshots are stored inside `<workspaceRoot>/.neuron/checkpoints/`
 * with content-addressed GZIP blobs so:
 * - User `.git` history and `git status` remain completely untouched (`.neuron/` added to `.git/info/exclude`).
 * - Multiple turns persist cleanly across app restarts with retention caps (`maxCheckpoints = 20`, `maxBytes = 32 MB`).
 * - `code.rollback` can inspect/preview diffs (`dryRun = true`) or atomically restore full turns or subsets of `paths`.
 */
class WorkspaceCheckpointManager(
    private val snapshotRootDir: File,
    private val maxCheckpointsPerConversation: Int = DEFAULT_MAX_CHECKPOINTS,
    private val maxStoreBytes: Long = DEFAULT_MAX_STORE_BYTES
) {
    @Serializable
    data class CapturedFile(
        val originalPath: String,
        val canonicalPath: String = originalPath,
        val existedBefore: Boolean,
        val blobHash: String? = null,
        val snapshotFilePath: String? = null
    ) {
        val snapshotFile: File? get() = snapshotFilePath?.let(::File)
    }

    @Serializable
    data class TurnCheckpoint(
        val turnId: String,
        val conversationId: String,
        val createdAtMs: Long,
        val workspaceRootPath: String? = null,
        val capturedFiles: LinkedHashMap<String, CapturedFile>
    )

    data class RestoreResult(
        val turnId: String,
        val restoredFiles: List<String>,
        val deletedNewFiles: List<String>
    ) {
        val totalAffected: Int get() = restoredFiles.size + deletedNewFiles.size
    }

    data class RollbackPreview(
        val turnId: String,
        val willRestore: List<String>,
        val willDeleteNew: List<String>,
        val summary: String
    )

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val lock = Any()
    private val byConversation = ConcurrentHashMap<String, ArrayDeque<TurnCheckpoint>>()
    private val loadedWorkspaces = HashSet<String>()

    /**
     * Captures pre-edit state of [targetFile] for `(conversationId, turnId)`.
     * Idempotent per file inside a turn so reverting restores the pre-turn state cleanly.
     */
    fun captureBeforeMutation(
        conversationId: String,
        turnId: String,
        displayPath: String,
        targetFile: File,
        workspaceRoot: File? = null
    ) {
        val canonical = runCatching { targetFile.canonicalPath }.getOrDefault(targetFile.absolutePath)
        val wsRoot = workspaceRoot ?: inferWorkspaceRoot(targetFile)
        val wsRootCanon = wsRoot?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        synchronized(lock) {
            if (wsRoot != null) ensureWorkspaceLoadedLocked(conversationId, wsRoot)

            val deque = byConversation.getOrPut(conversationId) { ArrayDeque() }
            var cp = deque.lastOrNull { it.turnId == turnId }
            if (cp == null) {
                cp = TurnCheckpoint(
                    turnId = turnId,
                    conversationId = conversationId,
                    createdAtMs = System.currentTimeMillis(),
                    workspaceRootPath = wsRootCanon,
                    capturedFiles = LinkedHashMap()
                )
                deque.addLast(cp)
                trimOldCheckpointsLocked(conversationId, deque, wsRoot)
            }
            if (cp.capturedFiles.containsKey(canonical)) return

            val existed = targetFile.exists() && targetFile.isFile
            var blobHash: String? = null
            var snapFilePath: String? = null
            if (existed && targetFile.length() <= MAX_SINGLE_FILE_BYTES) {
                val bytes = runCatching { targetFile.readBytes() }.getOrNull()
                if (bytes != null) {
                    if (wsRoot != null) {
                        ensureGitExcludeIgnored(wsRoot)
                        val hash = sha256Hex(bytes)
                        val blobFile = workspaceBlobFile(wsRoot, hash)
                        blobFile.parentFile?.mkdirs()
                        if (!blobFile.exists()) {
                            runCatching { blobFile.writeBytes(gzipCompress(bytes)) }
                        }
                        if (blobFile.exists()) blobHash = hash
                    } else {
                        val dir = File(File(snapshotRootDir, sanitizeKey(conversationId)), sanitizeKey(turnId))
                        dir.mkdirs()
                        val out = File(dir, "f_${cp.capturedFiles.size}_${targetFile.name.take(40)}")
                        if (runCatching { out.writeBytes(bytes); true }.getOrDefault(false)) {
                            snapFilePath = out.absolutePath
                        }
                    }
                }
            }

            cp.capturedFiles[canonical] = CapturedFile(
                originalPath = displayPath.ifBlank { canonical },
                canonicalPath = canonical,
                existedBefore = existed,
                blobHash = blobHash,
                snapshotFilePath = snapFilePath
            )
            if (wsRoot != null) {
                persistWorkspaceIndexLocked(conversationId, deque, wsRoot)
                trimWorkspaceBytesLocked(conversationId, deque, wsRoot)
            }
            CodingEngineTelemetry.recordCheckpointSaved(conversationId, cp.capturedFiles.size)
        }
    }

    fun latestCheckpoint(conversationId: String, workspaceRoot: File? = null): TurnCheckpoint? = synchronized(lock) {
        if (workspaceRoot != null) ensureWorkspaceLoadedLocked(conversationId, workspaceRoot)
        byConversation[conversationId]?.lastOrNull()
    }

    fun listCheckpoints(conversationId: String, workspaceRoot: File? = null): List<TurnCheckpoint> = synchronized(lock) {
        if (workspaceRoot != null) ensureWorkspaceLoadedLocked(conversationId, workspaceRoot)
        byConversation[conversationId]?.toList().orEmpty()
    }

    fun previewRollback(
        conversationId: String,
        turnId: String? = null,
        pathsFilter: Set<String>? = null,
        workspaceRoot: File? = null
    ): RollbackPreview? {
        val target = synchronized(lock) {
            if (workspaceRoot != null) ensureWorkspaceLoadedLocked(conversationId, workspaceRoot)
            val deque = byConversation[conversationId] ?: return null
            if (turnId.isNullOrBlank()) deque.lastOrNull() else deque.firstOrNull { it.turnId == turnId }
        } ?: return null

        val filtered = filterCapturedEntries(target, pathsFilter)
        val willRestore = mutableListOf<String>()
        val willDelete = mutableListOf<String>()
        val summary = buildString {
            appendLine("Dry-run preview for checkpoint '${target.turnId}':")
            for ((canonical, captured) in filtered) {
                if (captured.existedBefore) {
                    willRestore += captured.originalPath
                    appendLine("  ~ RESTORE ${captured.originalPath} (${File(canonical).name})")
                } else if (File(canonical).exists()) {
                    willDelete += captured.originalPath
                    appendLine("  - DELETE new file ${captured.originalPath}")
                }
            }
            if (willRestore.isEmpty() && willDelete.isEmpty()) {
                append("  (no matching file changes to revert)")
            }
        }.trim()

        return RollbackPreview(
            turnId = target.turnId,
            willRestore = willRestore,
            willDeleteNew = willDelete,
            summary = summary
        )
    }

    fun restoreLatest(conversationId: String, workspaceRoot: File? = null): RestoreResult? {
        val cp = latestCheckpoint(conversationId, workspaceRoot) ?: return null
        return restore(conversationId, cp.turnId, pathsFilter = null, workspaceRoot = workspaceRoot)
    }

    fun restore(
        conversationId: String,
        turnId: String,
        pathsFilter: Set<String>? = null,
        workspaceRoot: File? = null
    ): RestoreResult? {
        val resolvedTarget: TurnCheckpoint
        val entries: List<Pair<String, CapturedFile>>
        synchronized(lock) {
            if (workspaceRoot != null) ensureWorkspaceLoadedLocked(conversationId, workspaceRoot)
            val deque = byConversation[conversationId] ?: return null
            resolvedTarget = deque.firstOrNull { it.turnId == turnId } ?: return null
            entries = filterCapturedEntries(resolvedTarget, pathsFilter)
        }

        val wsRoot = workspaceRoot ?: resolvedTarget.workspaceRootPath?.let(::File)
        val restored = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        for ((canonical, captured) in entries) {
            val dest = File(canonical)
            if (captured.existedBefore) {
                val restoredBytes = readCapturedBytes(captured, wsRoot)
                if (restoredBytes != null) {
                    dest.parentFile?.mkdirs()
                    dest.writeBytes(restoredBytes)
                    restored += captured.originalPath
                }
            } else if (dest.exists()) {
                if (dest.delete()) {
                    deleted += captured.originalPath
                }
            }
        }
        CodingEngineTelemetry.recordCheckpointRestored(conversationId, restored.size + deleted.size)
        return RestoreResult(
            turnId = resolvedTarget.turnId,
            restoredFiles = restored,
            deletedNewFiles = deleted
        )
    }

    private fun filterCapturedEntries(
        cp: TurnCheckpoint,
        pathsFilter: Set<String>?
    ): List<Pair<String, CapturedFile>> {
        if (pathsFilter.isNullOrEmpty()) return cp.capturedFiles.entries.map { it.key to it.value }
        val norms = pathsFilter.map { it.trim().replace('\\', '/').removePrefix("./") }.toSet()
        return cp.capturedFiles.entries.filter { (canonical, cap) ->
            val normOrig = cap.originalPath.trim().replace('\\', '/').removePrefix("./")
            normOrig in norms || canonical.replace('\\', '/') in norms || norms.any { normOrig.endsWith("/$it") || canonical.endsWith("/$it") }
        }.map { it.key to it.value }
    }

    private fun readCapturedBytes(captured: CapturedFile, wsRoot: File?): ByteArray? {
        if (captured.blobHash != null && wsRoot != null) {
            val blob = workspaceBlobFile(wsRoot, captured.blobHash)
            if (blob.exists()) {
                return runCatching { gzipDecompress(blob.readBytes()) }.getOrNull()
            }
        }
        val legacy = captured.snapshotFile
        if (legacy != null && legacy.exists()) {
            return runCatching { legacy.readBytes() }.getOrNull()
        }
        return null
    }

    private fun ensureWorkspaceLoadedLocked(conversationId: String, wsRoot: File) {
        val wsCanon = runCatching { wsRoot.canonicalPath }.getOrDefault(wsRoot.absolutePath)
        val cacheKey = "$conversationId|$wsCanon"
        if (!loadedWorkspaces.add(cacheKey)) return
        val indexFile = workspaceIndexFile(wsRoot)
        if (!indexFile.exists()) return
        val loaded = runCatching {
            json.decodeFromString<List<TurnCheckpoint>>(indexFile.readText())
        }.getOrDefault(emptyList())
        if (loaded.isEmpty()) return
        val deque = byConversation.getOrPut(conversationId) { ArrayDeque() }
        val existingIds = deque.map { it.turnId }.toHashSet()
        loaded.filter { it.conversationId == conversationId && it.turnId !in existingIds }
            .forEach { deque.addLast(it) }
    }

    private fun persistWorkspaceIndexLocked(conversationId: String, deque: ArrayDeque<TurnCheckpoint>, wsRoot: File) {
        runCatching {
            val wsCanon = runCatching { wsRoot.canonicalPath }.getOrDefault(wsRoot.absolutePath)
            val indexFile = workspaceIndexFile(wsRoot)
            indexFile.parentFile?.mkdirs()
            val toSave = deque.filter { it.workspaceRootPath == null || it.workspaceRootPath == wsCanon }
            val tmp = File(indexFile.parentFile, "${indexFile.name}.tmp")
            tmp.writeText(json.encodeToString(toSave))
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    private fun trimOldCheckpointsLocked(conversationId: String, deque: ArrayDeque<TurnCheckpoint>, wsRoot: File?) {
        while (deque.size > maxCheckpointsPerConversation) {
            val oldest = deque.removeFirst()
            val dir = File(File(snapshotRootDir, sanitizeKey(conversationId)), sanitizeKey(oldest.turnId))
            runCatching { dir.deleteRecursively() }
        }
        if (wsRoot != null) {
            pruneUnreferencedBlobsLocked(deque, wsRoot)
            persistWorkspaceIndexLocked(conversationId, deque, wsRoot)
        }
    }

    private fun trimWorkspaceBytesLocked(conversationId: String, deque: ArrayDeque<TurnCheckpoint>, wsRoot: File) {
        val blobsDir = workspaceBlobsDir(wsRoot)
        if (!blobsDir.exists()) return
        fun totalSize(): Long = blobsDir.listFiles()?.sumOf { it.length() } ?: 0L
        while (totalSize() > maxStoreBytes && deque.size > 1) {
            deque.removeFirst()
            pruneUnreferencedBlobsLocked(deque, wsRoot)
        }
        persistWorkspaceIndexLocked(conversationId, deque, wsRoot)
    }

    private fun pruneUnreferencedBlobsLocked(deque: ArrayDeque<TurnCheckpoint>, wsRoot: File) {
        val blobsDir = workspaceBlobsDir(wsRoot)
        if (!blobsDir.exists()) return
        val activeHashes = deque.flatMap { it.capturedFiles.values }.mapNotNull { it.blobHash }.toHashSet()
        blobsDir.listFiles()?.forEach { f ->
            val hash = f.name.removeSuffix(".gz")
            if (hash !in activeHashes) runCatching { f.delete() }
        }
    }

    private fun ensureGitExcludeIgnored(wsRoot: File) {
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

    private fun inferWorkspaceRoot(file: File): File? {
        var cur = file.parentFile
        repeat(8) {
            if (cur == null) return null
            if (File(cur, ".neuron").isDirectory || File(cur, ".git").exists() ||
                File(cur, "gradlew").isFile || File(cur, "package.json").isFile || File(cur, "pyproject.toml").isFile
            ) {
                return cur
            }
            cur = cur.parentFile
        }
        return null
    }

    private fun workspaceCheckpointsDir(wsRoot: File): File = File(File(wsRoot, ".neuron"), "checkpoints")
    private fun workspaceIndexFile(wsRoot: File): File = File(workspaceCheckpointsDir(wsRoot), "checkpoints.json")
    private fun workspaceBlobsDir(wsRoot: File): File = File(workspaceCheckpointsDir(wsRoot), "blobs")
    private fun workspaceBlobFile(wsRoot: File, hash: String): File = File(workspaceBlobsDir(wsRoot), "$hash.gz")

    private fun gzipCompress(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private fun gzipDecompress(compressed: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }

    private fun sha256Hex(raw: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }

    private fun sanitizeKey(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48).ifBlank { "default" }

    companion object {
        const val DEFAULT_MAX_CHECKPOINTS = 20
        const val DEFAULT_MAX_STORE_BYTES = 32L * 1024L * 1024L
        const val MAX_SINGLE_FILE_BYTES = 2L * 1024L * 1024L
    }
}
