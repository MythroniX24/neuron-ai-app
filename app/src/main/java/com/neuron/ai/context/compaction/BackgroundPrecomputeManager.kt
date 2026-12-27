package com.neuron.ai.context.compaction

import com.neuron.ai.context.budget.ContextTokenEstimator
import com.neuron.ai.core.provider.ChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Asynchronous background prefix precomputer (inspired by OpenCode's
 * `SessionCompaction.precompute`).
 *
 * When a conversation approaches the proactive compaction threshold (~65% of window),
 * this forks a background summarization job over `[1..anchorIdx]` keyed by prefix hash
 * so when the active window hits synchronous compaction (78%+), the compacted ledger is
 * already waiting in memory with ~0ms UI stall.
 */
class BackgroundPrecomputeManager(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    data class PrecomputedPrefix(
        val conversationId: String,
        val prefixHash: String,
        val anchorCount: Int,
        val ledgerSummary: String,
        val createdAtMs: Long,
        val durationMs: Long
    )

    private val readyByConversation = ConcurrentHashMap<String, PrecomputedPrefix>()
    private val inFlightJobs = ConcurrentHashMap<String, Pair<String, Job>>()

    /**
     * Schedules background folding of `history[1 until anchorEnd]` if not already queued/cached
     * for the exact prefix hash. Non-blocking; safe to invoke every agent step.
     */
    fun maybePrecompute(
        conversationId: String,
        history: List<ChatMessage>,
        anchorEnd: Int,
        onCompleted: ((durationMs: Long) -> Unit)? = null
    ) {
        if (anchorEnd <= 2 || anchorEnd >= history.size) return
        val slice = history.subList(1, anchorEnd).toList()
        val hash = hashMessages(slice)
        val existing = readyByConversation[conversationId]
        if (existing != null && existing.prefixHash == hash) return
        val current = inFlightJobs[conversationId]
        if (current != null && current.first == hash && current.second.isActive) return
        current?.second?.cancel()

        val job = scope.launch {
            val t0 = System.currentTimeMillis()
            val summary = buildExtractiveRunLedger(slice)
            val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            if (summary.isNotBlank()) {
                if (readyByConversation.size >= MAX_CACHED_CONVERSATIONS && !readyByConversation.containsKey(conversationId)) {
                    readyByConversation.entries.minByOrNull { it.value.createdAtMs }?.key?.let { oldest ->
                        readyByConversation.remove(oldest)
                    }
                }
                readyByConversation[conversationId] = PrecomputedPrefix(
                    conversationId = conversationId,
                    prefixHash = hash,
                    anchorCount = anchorEnd,
                    ledgerSummary = summary,
                    createdAtMs = System.currentTimeMillis(),
                    durationMs = elapsed
                )
                onCompleted?.invoke(elapsed)
            }
        }
        val entry = hash to job
        inFlightJobs[conversationId] = entry
        job.invokeOnCompletion { inFlightJobs.remove(conversationId, entry) }
    }

    /**
     * Returns a ready precomputed prefix ONLY if the current `history[1 until anchorEnd]`
     * still matches the hashed prefix exactly.
     */
    fun consumeIfValid(
        conversationId: String,
        history: List<ChatMessage>,
        anchorEnd: Int
    ): PrecomputedPrefix? {
        if (anchorEnd <= 2 || anchorEnd >= history.size) return null
        val candidate = readyByConversation[conversationId] ?: return null
        val currentHash = hashMessages(history.subList(1, anchorEnd))
        if (candidate.prefixHash != currentHash) return null
        readyByConversation.remove(conversationId)
        return candidate
    }

    fun invalidate(conversationId: String) {
        inFlightJobs.remove(conversationId)?.second?.cancel()
        readyByConversation.remove(conversationId)
    }

    fun shutdown() {
        inFlightJobs.values.forEach { it.second.cancel() }
        inFlightJobs.clear()
        readyByConversation.clear()
    }

    companion object {
        private const val MAX_CACHED_CONVERSATIONS = 32

        fun hashMessages(messages: List<ChatMessage>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (m in messages) {
                digest.update(m.role.name.toByteArray(Charsets.UTF_8))
                digest.update(0)
                digest.update(m.content.take(512).toByteArray(Charsets.UTF_8))
                digest.update(m.content.length.toString().toByteArray(Charsets.UTF_8))
                digest.update(0)
                m.toolCallId?.let { digest.update(it.toByteArray(Charsets.UTF_8)) }
                digest.update(0)
                for (tc in m.toolCalls) {
                    digest.update(tc.callId.toByteArray(Charsets.UTF_8))
                    digest.update(0)
                    digest.update(tc.toolId.toByteArray(Charsets.UTF_8))
                    digest.update(0)
                    digest.update(tc.argumentsJson.take(256).toByteArray(Charsets.UTF_8))
                    digest.update(0)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }.take(24)
        }

        fun buildExtractiveRunLedger(slice: List<ChatMessage>): String {
            val goals = mutableListOf<String>()
            val actions = mutableListOf<String>()
            val outcomes = mutableListOf<String>()
            for (msg in slice) {
                when (msg.role) {
                    ChatMessage.Role.USER -> {
                        val line = msg.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                        if (!line.isNullOrBlank() && !line.startsWith("SYSTEM ")) {
                            goals += line.take(160)
                        }
                    }
                    ChatMessage.Role.ASSISTANT -> {
                        if (msg.toolCalls.isNotEmpty()) {
                            actions += msg.toolCalls.joinToString(", ") { it.toolId }
                        } else if (msg.content.isNotBlank()) {
                            outcomes += msg.content.replace(Regex("\\s+"), " ").trim().take(180)
                        }
                    }
                    ChatMessage.Role.TOOL -> {
                        val firstLine = msg.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                        if (!firstLine.isNullOrBlank()) {
                            outcomes += firstLine.take(140)
                        }
                    }
                    ChatMessage.Role.SYSTEM -> {
                        if (msg.content.startsWith("[In-Run Working Progress Ledger]") ||
                            msg.content.startsWith("Conversation so far")
                        ) {
                            outcomes += msg.content.take(360)
                        }
                    }
                }
            }
            if (goals.isEmpty() && actions.isEmpty() && outcomes.isEmpty()) return ""
            return buildString {
                appendLine("[In-Run Working Progress Ledger — ${slice.size} earlier step(s) pre-compacted]")
                if (goals.isNotEmpty()) appendLine("- Goals: ${goals.distinct().takeLast(3).joinToString(" | ")}")
                if (actions.isNotEmpty()) appendLine("- Tools used: ${actions.distinct().takeLast(8).joinToString(", ")}")
                if (outcomes.isNotEmpty()) {
                    appendLine("- Key outcomes:")
                    outcomes.distinct().takeLast(6).forEach { appendLine("  • $it") }
                }
            }.trimEnd()
        }

        fun totalUtf8Bytes(history: List<ChatMessage>): Long =
            history.sumOf {
                it.content.toByteArray(Charsets.UTF_8).size.toLong() +
                    it.toolCalls.sumOf { tc -> (tc.toolId.length + tc.argumentsJson.length).toLong() }
            }

        fun estimateTokens(history: List<ChatMessage>, providerId: String?, modelId: String?): Int =
            ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
    }
}
