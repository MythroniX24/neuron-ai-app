package com.neuron.ai.data.agent

import com.neuron.ai.context.budget.ContextTokenEstimator
import com.neuron.ai.context.compaction.BackgroundPrecomputeManager
import com.neuron.ai.context.compression.SpilloverResultStore
import com.neuron.ai.context.compression.StaleReadDeduplicator
import com.neuron.ai.context.compression.ToolResultProcessor
import com.neuron.ai.context.model.ViewInvariantValidator
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.diagnostics.CodingEngineTelemetry
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ToolSpec

/**
 * In-loop live context pressure relief for [ToolUsingAgent]'s 1..24 step runs.
 *
 * Keeps the static `history[0]` system prefix + `[ACTIVE TURN CONTEXT]` + active user
 * goal + recent tool chains intact, while applying:
 *  - Tool Spillover capture for single giant tool outputs (> 12K chars)
 *  - Stage 1 (>= 72% window): Sliding-window compression of older TOOL results (>2 steps old)
 *  - Stage 2 (>= 84% window with substantial non-system history): Folding older intermediate
 *    act-observe blocks into `[In-Run Working Progress Ledger]` without splitting tool chains
 *    or removing the final user request
 *  - Stage 3 (>= 94% or HTTP 400 `forceRelief = true`): Guarantees substantial non-system
 *    reduction while keeping system prefix, active user request, and coherent tail pairs.
 */
internal class InLoopContextGuard(
    private val spillThresholdChars: Int = 12_000,
    private val maxSpilledPreviewChars: Int = 6_000,
    private val spilloverStore: SpilloverResultStore? = null,
    private val precomputeManager: BackgroundPrecomputeManager? = null,
    private val conversationId: String = "active"
) {
    private val spilloverByCallId = LinkedHashMap<String, String>()
    private val staleReadDeduplicator = StaleReadDeduplicator()

    fun recordAndBoundToolOutput(
        callId: String,
        toolName: String,
        rawOutput: String
    ): String {
        if (rawOutput.length <= spillThresholdChars) return rawOutput
        synchronized(spilloverByCallId) {
            if (spilloverByCallId.size >= 64 && !spilloverByCallId.containsKey(callId)) {
                val it = spilloverByCallId.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            spilloverByCallId[callId] = rawOutput
        }
        val cacheUri = spilloverStore?.put(conversationId, callId, toolName, rawOutput)
        if (cacheUri != null) {
            CodingEngineTelemetry.recordSpilloverStored(toolName, rawOutput.length)
        }
        val lines = rawOutput.lines()
        val head = lines.take(40).joinToString("\n").take(maxSpilledPreviewChars / 2)
        val tail = lines.takeLast(20).joinToString("\n").take(maxSpilledPreviewChars / 3)
        return buildString {
            appendLine(head)
            appendLine()
            if (cacheUri != null) {
                appendLine(
                    "… [spilled ${rawOutput.length} chars / ${lines.size} lines from $toolName to $cacheUri. " +
                        "Call fs.readfile(path=\"$cacheUri\", start_line=41, end_line=200) to read any section; tail follows] …"
                )
            } else {
                appendLine("… [spilled ${rawOutput.length} chars from $toolName (id=$callId) to save active context; tail follows] …")
            }
            appendLine()
            append(tail)
        }.take(maxSpilledPreviewChars)
    }

    /**
     * Checks live token pressure before each provider request in the loop (or on HTTP 400
     * with [forceRelief] = true) without ever corrupting the immutable `history[0]` prefix,
     * the last `USER` prompt, or `(ASSISTANT toolCalls + TOOL)` pairing.
     */
    fun applyIfNeeded(
        history: MutableList<ChatMessage>,
        windowTokens: Int,
        tools: List<ToolSpec>,
        providerId: String?,
        modelId: String?,
        forceRelief: Boolean = false
    ): String? {
        if (history.size <= 3) return null

        // Enforce View invariants (no orphan TOOL rows or duplicate toolCallIds)
        val invariantReport = ViewInvariantValidator.enforceInPlace(history)
        if (invariantReport.totalRepairs > 0) {
            CodingEngineTelemetry.recordViewInvariantRepairs(invariantReport.totalRepairs)
        }

        // Batched KV-cache-friendly stale-read deduplication (32 KB hysteresis)
        val dedup = staleReadDeduplicator.applyBatched(history)
        if (dedup.committedCount > 0) {
            CodingEngineTelemetry.recordStaleReadDedup(dedup.committedCount, dedup.bytesSaved)
        }

        val toolTokens = ContextTokenEstimator.estimateToolSpecsTokens(tools)
        val nonSystemMsgs = history.filter { it.role != ChatMessage.Role.SYSTEM }
        val nonSystemTokens = ContextTokenEstimator.estimateMessagesTokens(nonSystemMsgs, providerId, modelId)
        val totalUsed = toolTokens + ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
        val usableBudget = ((windowTokens.coerceAtLeast(4_000) * 85) / 100)

        val precomputeThreshold = (usableBudget * 65) / 100
        val stage1Threshold = (usableBudget * 72) / 100
        val stage2Threshold = (usableBudget * 84) / 100
        val stage3Threshold = (usableBudget * 94) / 100

        // Schedule background prefix precompute asynchronously ahead of compaction.
        if (!forceRelief && totalUsed >= precomputeThreshold && history.size > 6) {
            val safeCut = ViewInvariantValidator.safeCutIndices(history)
                .filter { it <= history.size - 4 }
                .maxOrNull()
            if (safeCut != null) {
                precomputeManager?.maybePrecompute(conversationId, history, safeCut) { durMs ->
                    CodingEngineTelemetry.recordBackgroundPrecompute(hit = false, durationMs = durMs)
                }
            }
        }

        if (!forceRelief && (totalUsed < stage1Threshold || nonSystemTokens < 600)) {
            return if (dedup.committedCount > 0) {
                "Deduped ${dedup.committedCount} stale file read(s) (saved ${dedup.bytesSaved}B)"
            } else null
        }

        val compressedCount = compressOlderToolOutputs(history, keepRecentTools = 2)

        // Proactive Stage 2/3 only fires when non-system turns themselves are genuinely large,
        // so normal short turns on small-window models never get prematurely folded before running.
        if (!forceRelief) {
            val afterStage1 = toolTokens + ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
            val currentNonSysTokens = ContextTokenEstimator.estimateMessagesTokens(
                history.filter { it.role != ChatMessage.Role.SYSTEM },
                providerId,
                modelId
            )
            if (afterStage1 < stage2Threshold || nonSystemMsgs.size < 6 || currentNonSysTokens < 1_800) {
                return if (compressedCount > 0 || dedup.committedCount > 0) {
                    "Compressed $compressedCount older tool output(s), deduped=${dedup.committedCount}"
                } else null
            }

            val foldedCount = foldMiddleTurnsIntoLedger(history, preserveRecentTail = 4)
            val afterStage2 = toolTokens + ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
            if (afterStage2 < stage3Threshold) {
                return if (foldedCount > 0 || compressedCount > 0) {
                    "Compressed $compressedCount tool(s), folded $foldedCount step(s) into progress ledger"
                } else null
            }

            val trimmedCount = trimToFitOrHalf(history, toolTokens, usableBudget, providerId, modelId, forceHalve = false)
            ViewInvariantValidator.enforceInPlace(history)
            return "In-loop guard relieved pressure (dedup=${dedup.committedCount}, compressed=$compressedCount, folded=$foldedCount, trimmed=$trimmedCount)"
        }

        // Reactive HTTP 400 recovery: provider rejected payload size regardless of our estimate.
        // Force deterministic reduction guaranteed strictly smaller in UTF-8 bytes than before.
        val bytesBefore = BackgroundPrecomputeManager.totalUtf8Bytes(history)
        val trimmedCount = trimToFitOrHalf(history, toolTokens, usableBudget, providerId, modelId, forceHalve = true)
        if (BackgroundPrecomputeManager.totalUtf8Bytes(history) >= bytesBefore && history.size > 3) {
            // Deterministic basic shrink fallback: fold everything before last user message.
            foldMiddleTurnsIntoLedger(history, preserveRecentTail = 2)
        }
        val repairedPost = ViewInvariantValidator.enforceInPlace(history)
        if (repairedPost.totalRepairs > 0) {
            CodingEngineTelemetry.recordViewInvariantRepairs(repairedPost.totalRepairs)
        }
        CodingEngineTelemetry.recordBasicOverflowFallback("forceRelief trimmed=$trimmedCount")
        return "Recovered context overflow (compressed=$compressedCount, trimmed=$trimmedCount)"
    }

    private fun compressOlderToolOutputs(
        history: MutableList<ChatMessage>,
        keepRecentTools: Int
    ): Int {
        val toolIndices = history.indices.filter { history[it].role == ChatMessage.Role.TOOL }
        if (toolIndices.size <= keepRecentTools) return 0
        val cutoff = toolIndices.size - keepRecentTools
        var changed = 0
        for (k in 0 until cutoff) {
            val idx = toolIndices[k]
            val msg = history[idx]
            if (msg.content.length <= 1_200) continue
            val pairedToolName = history.subList(0, idx)
                .lastOrNull { it.role == ChatMessage.Role.ASSISTANT }
                ?.toolCalls?.firstOrNull { it.callId == msg.toolCallId }?.toolId
                ?: "tool"
            val spillUri = spilloverStore?.put(
                conversationId = conversationId,
                callId = msg.toolCallId ?: "tool-$idx",
                toolName = pairedToolName,
                rawOutput = msg.content
            )
            val syntheticMsg = Message(
                id = msg.toolCallId ?: "tool-$idx",
                conversationId = conversationId,
                role = Message.Role.TOOL,
                content = msg.content,
                createdAtEpochMs = System.currentTimeMillis(),
                metadata = MessageMetadata(toolCallId = msg.toolCallId, toolName = pairedToolName)
            )
            val compressed = ToolResultProcessor.process(
                message = syntheticMsg,
                maxKeyLines = 10,
                maxChars = 1_100,
                spillUri = spillUri
            )
            if (compressed.length < msg.content.length) {
                history[idx] = msg.copy(content = compressed)
                changed++
            }
        }
        return changed
    }

    private fun foldMiddleTurnsIntoLedger(
        history: MutableList<ChatMessage>,
        preserveRecentTail: Int
    ): Int {
        val nonSystemIndices = history.indices.filter { history[it].role != ChatMessage.Role.SYSTEM }
        val userIndices = history.indices.filter { history[it].role == ChatMessage.Role.USER }
        if (nonSystemIndices.size <= preserveRecentTail + 2 || userIndices.size <= 1) return 0

        val firstNonSystem = nonSystemIndices.first()
        val firstUserIdx = history.indexOfFirst { it.role != ChatMessage.Role.SYSTEM }
        val lastUserIdx = userIndices.last()
        var foldEnd = (history.size - preserveRecentTail).coerceAtMost(lastUserIdx)
        // Never break inside an ASSISTANT(toolCalls) -> TOOL chain.
        while (foldEnd in (firstNonSystem + 1) until history.size &&
            history[foldEnd].role == ChatMessage.Role.TOOL
        ) {
            foldEnd--
        }
        if (foldEnd - firstNonSystem < 3) return 0

        val slice = history.subList(firstNonSystem, foldEnd).toList()
        // Never remove the active USER request if all USER messages sit inside slice.
        val remainingUsers = history.subList(foldEnd, history.size).count { it.role == ChatMessage.Role.USER }
        if (remainingUsers == 0) return 0

        // Prefer instant precomputed prefix ledger if available and hash-valid!
        val precomputed = if (firstNonSystem == 1) {
            precomputeManager?.consumeIfValid(conversationId, history, foldEnd)
        } else null
        if (precomputed != null) {
            CodingEngineTelemetry.recordBackgroundPrecompute(hit = true, durationMs = 0L)
        }

        val toolSteps = mutableListOf<String>()
        val assistantNotes = mutableListOf<String>()
        val userGoals = mutableListOf<String>()

        if (precomputed == null) {
            for (m in slice) {
                when (m.role) {
                    ChatMessage.Role.USER -> userGoals += m.content.replace('\n', ' ').trim().take(160)
                    ChatMessage.Role.ASSISTANT -> {
                        val toolsCalled = m.toolCalls.joinToString(", ") { it.toolId }
                        if (toolsCalled.isNotBlank()) toolSteps += "Called: $toolsCalled"
                        if (m.content.isNotBlank()) assistantNotes += m.content.replace('\n', ' ').trim().take(160)
                    }
                    ChatMessage.Role.TOOL -> {
                        val firstLine = m.content.lineSequence().firstOrNull { it.isNotBlank() }?.take(140)
                        if (!firstLine.isNullOrBlank()) toolSteps += firstLine
                    }
                    ChatMessage.Role.SYSTEM -> {
                        if (m.content.startsWith("[In-Run Working Progress Ledger]") ||
                            m.content.startsWith("[ACTIVE TURN CONTEXT]")
                        ) {
                            assistantNotes += m.content.take(400)
                        }
                    }
                }
            }
        }

        val ledger = precomputed?.ledgerSummary ?: buildString {
            appendLine("[In-Run Working Progress Ledger]")
            userGoals.distinct().take(2).forEach { appendLine("- Request: $it") }
            assistantNotes.distinct().takeLast(3).forEach { appendLine("- Progress: $it") }
            toolSteps.distinct().takeLast(8).forEach { appendLine("- Outcome: $it") }
        }.trim()
        @Suppress("UNUSED_VARIABLE") val _keepCompilerHappy = firstUserIdx

        val tail = history.subList(foldEnd, history.size).toList()
        val prefixSystem = history.subList(0, firstNonSystem).toList()
        history.clear()
        history.addAll(prefixSystem)
        history.add(ChatMessage(role = ChatMessage.Role.SYSTEM, content = ledger))
        history.addAll(tail)
        return slice.size
    }

    private fun trimToFitOrHalf(
        history: MutableList<ChatMessage>,
        toolTokens: Int,
        usableBudget: Int,
        providerId: String?,
        modelId: String?,
        forceHalve: Boolean
    ): Int {
        val systemPrefix = history.takeWhile { it.role == ChatMessage.Role.SYSTEM }
        val nonSystem = history.filterNot { it.role == ChatMessage.Role.SYSTEM }
        if (nonSystem.size <= 2) return 0

        val targetTailCount = if (forceHalve) maxOf(2, nonSystem.size / 2) else (nonSystem.size - 2)
        var keepFrom = (nonSystem.size - targetTailCount).coerceIn(0, nonSystem.size - 1)
        // Align start to never orphan a TOOL row or leave zero USER messages.
        while (keepFrom > 0 && nonSystem[keepFrom].role == ChatMessage.Role.TOOL) {
            keepFrom--
        }
        if (nonSystem.subList(keepFrom, nonSystem.size).none { it.role == ChatMessage.Role.USER }) {
            val prevUser = nonSystem.subList(0, keepFrom + 1).indexOfLast { it.role == ChatMessage.Role.USER }
            if (prevUser >= 0) keepFrom = prevUser
        }

        var trimmed = keepFrom
        val keptTail = nonSystem.subList(keepFrom, nonSystem.size).toMutableList()
        while (keptTail.size > 2) {
            val candidate = systemPrefix + keptTail
            val used = toolTokens + ContextTokenEstimator.estimateMessagesTokens(candidate, providerId, modelId)
            if (used <= usableBudget && (!forceHalve || trimmed >= nonSystem.size / 2)) break
            // Never drop the last remaining USER message or split a TOOL chain.
            val first = keptTail.first()
            if (first.role == ChatMessage.Role.USER && keptTail.count { it.role == ChatMessage.Role.USER } <= 1) {
                break
            }
            keptTail.removeAt(0)
            trimmed++
            while (keptTail.size > 1 && keptTail.first().role == ChatMessage.Role.TOOL) {
                keptTail.removeAt(0)
                trimmed++
            }
        }

        if (trimmed > 0) {
            history.clear()
            history.addAll(systemPrefix)
            history.addAll(keptTail)
        }
        return trimmed
    }
}
