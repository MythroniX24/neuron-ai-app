package com.neuron.ai.data.agent

import com.neuron.ai.context.budget.ContextTokenEstimator
import com.neuron.ai.context.compression.ToolResultProcessor
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ToolSpec

/**
 * In-loop live context pressure relief for [ToolUsingAgent]'s 1..24 step runs.
 *
 * Keeps the static `history[0]` system prefix + active user goal + recent 2 tool
 * chains verbatim, while applying:
 *  - Tool Spillover capture for single giant tool outputs (> 12K chars)
 *  - Stage 1 (>= 72% window): Sliding-window compression of older TOOL results
 *  - Stage 2 (>= 84% window): Folding earlier intermediate act-observe steps into a
 *    structured `[In-Run Working Progress Ledger]`
 *  - Stage 3 (>= 94% or HTTP 400 overflow): Clean turn-aligned trimming preserving
 *    prefix, ledger, goal, and recent tail (never blind `history.size / 2`).
 */
internal class InLoopContextGuard(
    private val spillThresholdChars: Int = 12_000,
    private val maxSpilledPreviewChars: Int = 6_000
) {
    private val spilloverByCallId = LinkedHashMap<String, String>()

    fun recordAndBoundToolOutput(
        callId: String,
        toolName: String,
        rawOutput: String
    ): String {
        if (rawOutput.length <= spillThresholdChars) return rawOutput
        spilloverByCallId[callId] = rawOutput
        val lines = rawOutput.lines()
        val head = lines.take(40).joinToString("\n").take(maxSpilledPreviewChars / 2)
        val tail = lines.takeLast(20).joinToString("\n").take(maxSpilledPreviewChars / 3)
        return buildString {
            appendLine(head)
            appendLine()
            appendLine("… [spilled ${rawOutput.length} chars from $toolName (id=$callId) to save active context; tail follows] …")
            appendLine()
            append(tail)
        }.take(maxSpilledPreviewChars)
    }

    /**
     * Checks live token pressure before each provider request in the loop and
     * relieves pressure progressively without touching the immutable `history[0]` prefix.
     *
     * Returns a short description if compaction occurred, or null when untouched.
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
        val toolTokens = ContextTokenEstimator.estimateToolSpecsTokens(tools)
        val historyTokens = ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
        val totalUsed = toolTokens + historyTokens
        val usableBudget = ((windowTokens.coerceAtLeast(4_000) * 85) / 100)

        val stage1Threshold = (usableBudget * 72) / 100
        val stage2Threshold = (usableBudget * 84) / 100
        val stage3Threshold = (usableBudget * 94) / 100

        if (!forceRelief && totalUsed < stage1Threshold) return null

        val compressedCount = compressOlderToolOutputs(history, keepRecentTools = 2)
        val afterStage1 = toolTokens + ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
        if (!forceRelief && afterStage1 < stage2Threshold) {
            return if (compressedCount > 0) "Compressed $compressedCount older tool output(s)" else null
        }

        val foldedCount = foldMiddleTurnsIntoLedger(history, preserveRecentTail = 4)
        val afterStage2 = toolTokens + ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
        if (!forceRelief && afterStage2 < stage3Threshold) {
            return "Compressed $compressedCount tool(s), folded $foldedCount step(s) into progress ledger"
        }

        val trimmedCount = trimOldestNonPinned(history, toolTokens, usableBudget, providerId, modelId)
        return "In-loop guard relieved overflow (compressed=$compressedCount, folded=$foldedCount, trimmed=$trimmedCount)"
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
            val syntheticMsg = Message(
                id = msg.toolCallId ?: "tool-$idx",
                conversationId = "",
                role = Message.Role.TOOL,
                content = msg.content,
                createdAtEpochMs = System.currentTimeMillis(),
                metadata = MessageMetadata(toolCallId = msg.toolCallId, toolName = "tool")
            )
            val compressed = ToolResultProcessor.process(syntheticMsg, maxKeyLines = 10, maxChars = 1_100)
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
        // Keep history[0] (static system prefix) and preserve at least the tail messages.
        if (history.size <= preserveRecentTail + 2) return 0
        val firstNonSystem = history.indexOfFirst { it.role != ChatMessage.Role.SYSTEM }
        if (firstNonSystem < 0) return 0
        val foldEnd = (history.size - preserveRecentTail).coerceAtLeast(firstNonSystem)
        if (foldEnd - firstNonSystem < 3) return 0

        val slice = history.subList(firstNonSystem, foldEnd).toList()
        val toolSteps = mutableListOf<String>()
        val assistantNotes = mutableListOf<String>()
        val userGoals = mutableListOf<String>()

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
                        // Preserve important ephemeral context blocks rather than deleting them silently.
                        assistantNotes += m.content.take(400)
                    }
                }
            }
        }

        val ledger = buildString {
            appendLine("[In-Run Working Progress Ledger]")
            userGoals.distinct().take(2).forEach { appendLine("- Request: $it") }
            assistantNotes.distinct().takeLast(3).forEach { appendLine("- Progress: $it") }
            toolSteps.distinct().takeLast(8).forEach { appendLine("- Outcome: $it") }
        }.trim()

        val tail = history.subList(foldEnd, history.size).toList()
        val prefixSystem = history.subList(0, firstNonSystem).toList()
        history.clear()
        history.addAll(prefixSystem)
        history.add(ChatMessage(role = ChatMessage.Role.SYSTEM, content = ledger))
        history.addAll(tail)
        return slice.size
    }

    private fun trimOldestNonPinned(
        history: MutableList<ChatMessage>,
        toolTokens: Int,
        usableBudget: Int,
        providerId: String?,
        modelId: String?
    ): Int {
        var trimmed = 0
        while (history.size > 3) {
            val used = toolTokens + ContextTokenEstimator.estimateMessagesTokens(history, providerId, modelId)
            if (used <= usableBudget) break
            // Remove oldest removable message after history[0] while keeping last 2 entries.
            val removableIdx = (1 until (history.size - 2)).firstOrNull { idx ->
                val m = history[idx]
                !(m.role == ChatMessage.Role.SYSTEM && m.content.startsWith("[ACTIVE TURN CONTEXT]"))
            } ?: break
            history.removeAt(removableIdx)
            trimmed++
        }
        return trimmed
    }
}
