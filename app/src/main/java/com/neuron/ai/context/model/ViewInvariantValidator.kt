package com.neuron.ai.context.model

import com.neuron.ai.core.provider.ChatMessage

/**
 * Pure structural invariant checker inspired by OpenHands V1 `View` properties
 * (`ToolCallMatchingProperty`, `ObservationUniquenessProperty`, `BatchAtomicityProperty`,
 * `ToolLoopAtomicityProperty`).
 *
 * Ensures that after context assembly, compaction, or overflow trimming, the wire
 * message sequence never contains:
 * 1. Duplicate `TOOL` results for the same `toolCallId`
 * 2. Orphan `TOOL` results whose parent `ASSISTANT` tool call was evicted
 * 3. Unpaired `ASSISTANT` `toolCalls` whose `TOOL` responses were interrupted or dropped
 * 4. Unsafe cut points that split an `(ASSISTANT + TOOL*)` atomic batch
 */
object ViewInvariantValidator {

    data class ValidationReport(
        val duplicateToolsRemoved: Int,
        val orphanToolsRemoved: Int,
        val missingToolResultsSynthesized: Int
    ) {
        val totalRepairs: Int
            get() = duplicateToolsRemoved + orphanToolsRemoved + missingToolResultsSynthesized
    }

    /**
     * Enforces all view invariants on [history] in place, preserving `history[0]`
     * system prefix and chronological order while repairing broken tool-call chains.
     */
    fun enforceInPlace(history: MutableList<ChatMessage>): ValidationReport {
        if (history.isEmpty()) return ValidationReport(0, 0, 0)

        var duplicatesRemoved = 0
        var orphansRemoved = 0
        var missingSynthesized = 0

        val result = ArrayList<ChatMessage>(history.size + 4)
        var activePendingCallIds: MutableSet<String>? = null
        val seenToolCallIdsInActiveBatch = HashSet<String>()

        fun closeOpenToolBatch(insertList: MutableList<ChatMessage>) {
            val pending = activePendingCallIds ?: return
            for (missingId in pending) {
                if (missingId !in seenToolCallIdsInActiveBatch) {
                    insertList += ChatMessage(
                        role = ChatMessage.Role.TOOL,
                        content = "[Tool execution was interrupted or evicted before a result was produced.]",
                        toolCallId = missingId
                    )
                    missingSynthesized++
                }
            }
            activePendingCallIds = null
            seenToolCallIdsInActiveBatch.clear()
        }

        for (msg in history) {
            when (msg.role) {
                ChatMessage.Role.SYSTEM -> {
                    closeOpenToolBatch(result)
                    result += msg
                }
                ChatMessage.Role.USER -> {
                    closeOpenToolBatch(result)
                    result += msg
                }
                ChatMessage.Role.ASSISTANT -> {
                    closeOpenToolBatch(result)
                    result += msg
                    if (msg.toolCalls.isNotEmpty()) {
                        activePendingCallIds = msg.toolCalls.mapTo(LinkedHashSet()) { it.callId }
                        seenToolCallIdsInActiveBatch.clear()
                    }
                }
                ChatMessage.Role.TOOL -> {
                    val cid = msg.toolCallId
                    val pending = activePendingCallIds
                    when {
                        pending == null || cid == null || cid !in pending -> {
                            // Orphan TOOL row (its assistant batch was dropped/compacted earlier).
                            orphansRemoved++
                        }
                        cid in seenToolCallIdsInActiveBatch -> {
                            // ObservationUniqueness: keep only first outcome per callId.
                            duplicatesRemoved++
                        }
                        else -> {
                            seenToolCallIdsInActiveBatch.add(cid)
                            result += msg
                            if (seenToolCallIdsInActiveBatch.containsAll(pending)) {
                                activePendingCallIds = null
                                seenToolCallIdsInActiveBatch.clear()
                            }
                        }
                    }
                }
            }
        }
        // Only synthesize missing tool results if a dangling tool call ends the history AND
        // another message isn't pending live execution — wait: if there is an active user
        // turn after an unpaired assistant call, closeOpenToolBatch already handled it above!
        // If history ends on an unpaired ASSISTANT(toolCalls) right before a live request,
        // providers reject dangling assistant tool_use without tool_result as HTTP 400!
        closeOpenToolBatch(result)

        if (duplicatesRemoved > 0 || orphansRemoved > 0 || missingSynthesized > 0 || result.size != history.size) {
            history.clear()
            history.addAll(result)
        }
        return ValidationReport(
            duplicateToolsRemoved = duplicatesRemoved,
            orphanToolsRemoved = orphansRemoved,
            missingToolResultsSynthesized = missingSynthesized
        )
    }

    /**
     * Returns indices in [history] where it is structurally safe to cut/fold:
     * never inside `history[0]` system block and never before or inside a `TOOL` chain.
     */
    fun safeCutIndices(history: List<ChatMessage>): Set<Int> {
        val safe = LinkedHashSet<Int>()
        for (i in 1 until history.size) {
            val prev = history[i - 1]
            val curr = history[i]
            if (curr.role == ChatMessage.Role.TOOL) continue
            if (prev.role == ChatMessage.Role.ASSISTANT && prev.toolCalls.isNotEmpty()) continue
            safe += i
        }
        return safe
    }
}
