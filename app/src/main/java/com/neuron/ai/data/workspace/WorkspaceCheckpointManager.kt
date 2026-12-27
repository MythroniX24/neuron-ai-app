package com.neuron.ai.data.workspace

import com.neuron.ai.core.diagnostics.CodingEngineTelemetry
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight per-turn workspace checkpoint & atomic rollback store
 * (adapted for Android from Cline's checkpoint system).
 *
 * Before an AI turn overwrites, renames, or deletes workspace files, this records
 * each file's pre-edit content (or marks it as newly created) so the user can
 * restore a turn cleanly with one tap if an automated coding change goes wrong.
 */
class WorkspaceCheckpointManager(
    private val snapshotRootDir: File,
    private val maxCheckpointsPerConversation: Int = DEFAULT_MAX_CHECKPOINTS
) {
    data class CapturedFile(
        val originalPath: String,
        val existedBefore: Boolean,
        val snapshotFile: File?
    )

    data class TurnCheckpoint(
        val turnId: String,
        val conversationId: String,
        val createdAtMs: Long,
        val capturedFiles: LinkedHashMap<String, CapturedFile>
    )

    data class RestoreResult(
        val turnId: String,
        val restoredFiles: List<String>,
        val deletedNewFiles: List<String>
    ) {
        val totalAffected: Int get() = restoredFiles.size + deletedNewFiles.size
    }

    private val lock = Any()
    private val byConversation = ConcurrentHashMap<String, ArrayDeque<TurnCheckpoint>>()

    /**
     * Captures the pre-edit state of [targetFile] for `(conversationId, turnId)`.
     * Idempotent per file within the same turn: the earliest state in the turn
     * is preserved so restoring the turn undoes all edits made during that turn.
     */
    fun captureBeforeMutation(
        conversationId: String,
        turnId: String,
        displayPath: String,
        targetFile: File
    ) {
        val canonical = runCatching { targetFile.canonicalPath }.getOrDefault(targetFile.absolutePath)
        synchronized(lock) {
            val deque = byConversation.getOrPut(conversationId) { ArrayDeque() }
            var cp = deque.lastOrNull { it.turnId == turnId }
            if (cp == null) {
                cp = TurnCheckpoint(
                    turnId = turnId,
                    conversationId = conversationId,
                    createdAtMs = System.currentTimeMillis(),
                    capturedFiles = LinkedHashMap()
                )
                deque.addLast(cp)
                trimOldCheckpointsLocked(conversationId, deque)
            }
            if (cp.capturedFiles.containsKey(canonical)) return

            val existed = targetFile.exists() && targetFile.isFile
            val snapFile = if (existed && targetFile.length() <= MAX_SINGLE_FILE_BYTES) {
                val dir = File(File(snapshotRootDir, sanitizeKey(conversationId)), sanitizeKey(turnId))
                dir.mkdirs()
                val out = File(dir, "f_${cp.capturedFiles.size}_${targetFile.name.take(40)}")
                runCatching { targetFile.copyTo(out, overwrite = true); out }.getOrNull()
            } else {
                null
            }
            cp.capturedFiles[canonical] = CapturedFile(
                originalPath = displayPath.ifBlank { canonical },
                existedBefore = existed,
                snapshotFile = snapFile
            )
            CodingEngineTelemetry.recordCheckpointSaved(conversationId, cp.capturedFiles.size)
        }
    }

    fun latestCheckpoint(conversationId: String): TurnCheckpoint? = synchronized(lock) {
        byConversation[conversationId]?.lastOrNull()
    }

    fun listCheckpoints(conversationId: String): List<TurnCheckpoint> = synchronized(lock) {
        byConversation[conversationId]?.toList().orEmpty()
    }

    fun restoreLatest(conversationId: String): RestoreResult? {
        val cp = latestCheckpoint(conversationId) ?: return null
        return restore(conversationId, cp.turnId)
    }

    fun restore(conversationId: String, turnId: String): RestoreResult? {
        val entries: List<Pair<String, CapturedFile>>
        val resolvedTurnId: String
        synchronized(lock) {
            val deque = byConversation[conversationId] ?: return null
            val target = deque.firstOrNull { it.turnId == turnId } ?: return null
            resolvedTurnId = target.turnId
            entries = target.capturedFiles.entries.map { it.key to it.value }
        }

        val restored = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        for ((canonical, captured) in entries) {
            val dest = File(canonical)
            if (captured.existedBefore) {
                val src = captured.snapshotFile
                if (src != null && src.exists()) {
                    dest.parentFile?.mkdirs()
                    src.copyTo(dest, overwrite = true)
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
            turnId = resolvedTurnId,
            restoredFiles = restored,
            deletedNewFiles = deleted
        )
    }

    private fun trimOldCheckpointsLocked(conversationId: String, deque: ArrayDeque<TurnCheckpoint>) {
        while (deque.size > maxCheckpointsPerConversation) {
            val oldest = deque.removeFirst()
            val dir = File(File(snapshotRootDir, sanitizeKey(conversationId)), sanitizeKey(oldest.turnId))
            runCatching { dir.deleteRecursively() }
        }
    }

    private fun sanitizeKey(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48).ifBlank { "default" }

    companion object {
        const val DEFAULT_MAX_CHECKPOINTS = 15
        const val MAX_SINGLE_FILE_BYTES = 2L * 1024L * 1024L
    }
}
