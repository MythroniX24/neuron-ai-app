package com.neuron.ai.context.compression

import com.neuron.ai.core.provider.ChatMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * KV-cache-friendly batched stale-read deduplicator (inspired by Cline's
 * `MessageBuilder.commitOutdatedRewrites`).
 *
 * When an agent reads the same file multiple times across a session, rewriting
 * older reads immediately on every turn invalidates provider prefix KV caches.
 * Instead, this tracks outdated read indices and only commits sticky rewrites
 * once total reclaimable bytes cross [minRewriteBytes] (default 32 KB).
 */
class StaleReadDeduplicator(
    private val minRewriteBytes: Int = DEFAULT_MIN_REWRITE_BYTES
) {
    private val committedCallIds = HashSet<String>()

    data class DeduplicationOutcome(
        val committedCount: Int,
        val bytesSaved: Long,
        val pendingReclaimableBytes: Long
    )

    fun reset() {
        committedCallIds.clear()
    }

    /**
     * Evaluates read tool calls in [history]. Re-applies already-committed sticky
     * rewrites first, then checks if newly superseded reads accumulate at least
     * [minRewriteBytes] before committing another batch.
     */
    fun applyBatched(history: MutableList<ChatMessage>): DeduplicationOutcome {
        val locatorByCallId = LinkedHashMap<String, String>()
        for (msg in history) {
            if (msg.role != ChatMessage.Role.ASSISTANT || msg.toolCalls.isEmpty()) continue
            for (tc in msg.toolCalls) {
                if (tc.toolId in READ_TOOL_IDS) {
                    extractLocator(tc.argumentsJson)?.let { locator ->
                        locatorByCallId[tc.callId] = locator
                    }
                }
            }
        }
        if (locatorByCallId.isEmpty()) {
            return DeduplicationOutcome(0, 0L, 0L)
        }

        // Map each locator to the indices of TOOL responses in chronological order.
        val indicesByLocator = LinkedHashMap<String, MutableList<Int>>()
        for (i in history.indices) {
            val msg = history[i]
            if (msg.role != ChatMessage.Role.TOOL) continue
            val callId = msg.toolCallId ?: continue
            val locator = locatorByCallId[callId] ?: continue
            indicesByLocator.getOrPut(locator) { mutableListOf() }.add(i)
        }

        var newlyCommitted = 0
        var bytesSaved = 0L
        val pendingCandidates = mutableListOf<Triple<Int, String, Pair<String, Int>>>() // (index, callId, locator to savedBytes)

        for ((locator, indices) in indicesByLocator) {
            if (indices.size <= 1) continue
            // Keep the newest read intact; all earlier indices are superseded.
            for (k in 0 until indices.size - 1) {
                val idx = indices[k]
                val msg = history[idx]
                val callId = msg.toolCallId ?: continue
                val replacement = outdatedPlaceholder(locator)
                if (msg.content == replacement) {
                    committedCallIds.add(callId)
                    continue
                }
                val saved = (msg.content.length - replacement.length).coerceAtLeast(0)
                if (saved <= 0) continue

                if (callId in committedCallIds) {
                    // Re-apply sticky rewrite so prefix matches earlier batches cleanly.
                    history[idx] = msg.copy(content = replacement)
                } else {
                    pendingCandidates += Triple(idx, callId, locator to saved)
                }
            }
        }

        val pendingBytes = pendingCandidates.sumOf { it.third.second.toLong() }
        if (pendingBytes >= minRewriteBytes) {
            for ((idx, callId, meta) in pendingCandidates) {
                val (locator, saved) = meta
                val msg = history[idx]
                val replacement = outdatedPlaceholder(locator)
                history[idx] = msg.copy(content = replacement)
                committedCallIds.add(callId)
                newlyCommitted++
                bytesSaved += saved.toLong()
            }
            return DeduplicationOutcome(
                committedCount = newlyCommitted,
                bytesSaved = bytesSaved,
                pendingReclaimableBytes = 0L
            )
        }

        return DeduplicationOutcome(
            committedCount = 0,
            bytesSaved = 0L,
            pendingReclaimableBytes = pendingBytes
        )
    }

    companion object {
        const val DEFAULT_MIN_REWRITE_BYTES = 32_768
        private val READ_TOOL_IDS = setOf("fs.readfile", "fs.read", "code.read")
        private val json = Json { ignoreUnknownKeys = true }

        fun outdatedPlaceholder(locator: String): String =
            "[outdated read of $locator — see latest read later in conversation]"

        internal fun extractLocator(argumentsJson: String): String? = runCatching {
            val obj = json.parseToJsonElement(argumentsJson).jsonObject
            val path = (obj["path"] ?: obj["file"] ?: obj["filePath"])
                ?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return@runCatching null
            // Never deduplicate neuron://cache paging reads against disk reads, normalize each range.
            val start = obj["start_line"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["startLine"]?.jsonPrimitive?.contentOrNull?.trim()
            val end = obj["end_line"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["endLine"]?.jsonPrimitive?.contentOrNull?.trim()
            val offset = obj["offset"]?.jsonPrimitive?.contentOrNull?.trim()
            val limit = obj["limit"]?.jsonPrimitive?.contentOrNull?.trim()
            val normPath = path.replace('\\', '/')
            when {
                start != null || end != null -> "$normPath:${start ?: "1"}-${end ?: "eof"}"
                offset != null || limit != null -> "$normPath:off${offset ?: "0"}-lim${limit ?: "eof"}"
                else -> normPath
            }
        }.getOrNull()
    }
}
