package com.neuron.ai.context.budget

import com.neuron.ai.context.model.ContextItem
import com.neuron.ai.context.model.ContextPriority

/**
 * Per-request token budget derived from the SELECTED model's context window —
 * never a global constant (CONTEXT_ARCHITECTURE.md §6).
 */
data class TokenBudget(
    val total: Int,
    val reservedOutput: Int,
    /** Explicit safety margin so an estimation miss degrades, not overflows. */
    val safetyMarginPercent: Int = 10,
    /** Proactive compaction threshold (% of usable input window, e.g. 78%). */
    val compactionTriggerPercent: Int = 78,
    /** Measured static system prompt + tool declarations subtracted upfront. */
    val reservedSystemAndToolTokens: Int = 0
) {
    val usableForInput: Int
        get() = (((total - reservedOutput) * 100) / (100 + safetyMarginPercent) - reservedSystemAndToolTokens)
            .coerceAtLeast(1_024)

    val compactionTriggerTokens: Int
        get() = (usableForInput * compactionTriggerPercent.coerceIn(50, 95)) / 100
}

/**
 * Fits ranked context items into the model-aware budget while preserving atomic
 * [ContextItem.turnGroupId] turn-blocks (so User/Assistant/Tool chains never split).
 *
 * Invariants (checked, and loudly logged on violation):
 *  - P0–P2 items are NEVER dropped.
 *  - The fitted result never exceeds the usable budget; on violation the
 *    caller falls back to a safe minimal context instead of sending it.
 */
class TokenBudgetManager(
    private val safetyMarginPercent: Int = 10,
    /** Reserved output tokens — conservative default for chat answers. */
    private val reservedOutputTokens: Int = 2_048,
    /** Default proactive compaction watermark (75-80%). */
    private val compactionTriggerPercent: Int = 78
) {

    fun computeBudget(
        contextWindowTokens: Int,
        reservedSystemAndToolTokens: Int = 0
    ): TokenBudget {
        val window = contextWindowTokens.coerceAtLeast(4_000)
        val output = reservedOutputTokens.coerceAtMost(window / 4)
        val maxReservedSys = ((window - output) * 45) / 100
        return TokenBudget(
            total = window,
            reservedOutput = output,
            safetyMarginPercent = safetyMarginPercent,
            compactionTriggerPercent = compactionTriggerPercent,
            reservedSystemAndToolTokens = reservedSystemAndToolTokens.coerceIn(0, maxReservedSys)
        )
    }

    /** True when active token usage reaches the proactive 75–80% compaction threshold. */
    fun shouldProactivelyCompact(tokenUsage: Int, budget: TokenBudget): Boolean =
        tokenUsage >= budget.compactionTriggerTokens && budget.compactionTriggerTokens > 0

    sealed class FitResult {
        data class Fits(val items: List<ContextItem>, val tokenUsage: Int) : FitResult()
        data class OverBudget(
            val items: List<ContextItem>,
            val tokenUsage: Int,
            val dropped: List<ContextItem>
        ) : FitResult()
        /** P0–P2 alone exceed the budget — caller must use safe minimal context. */
        data object Impossible : FitResult()
    }

    /**
     * Greedily fills by priority tier while keeping items sharing a [ContextItem.turnGroupId]
     * atomic so multi-turn User/Assistant/Tool pairs are never torn apart.
     */
    fun fitToBudget(items: List<ContextItem>, budget: TokenBudget): FitResult {
        var usage = 0
        val kept = mutableListOf<ContextItem>()
        val dropped = mutableListOf<ContextItem>()
        var protectedUsed = 0

        // Build atomic fitting units ordered by highest-priority member then caller rank order.
        val units = buildAtomicUnits(items)
        for (unit in units) {
            val unitPriority = unit.minOf { it.priority.level }
            val unitCost = unit.sumOf { it.tokenEstimate }
            if (usage + unitCost <= budget.usableForInput) {
                kept += unit
                usage += unitCost
                unit.forEach { if (it.priority.level <= ContextPriority.TASK_STATE.level) protectedUsed += it.tokenEstimate }
            } else if (unitPriority <= ContextPriority.TASK_STATE.level) {
                // P0–P2 are inviolable: even over budget they stay.
                kept += unit
                usage += unitCost
                unit.forEach { if (it.priority.level <= ContextPriority.TASK_STATE.level) protectedUsed += it.tokenEstimate }
            } else {
                dropped += unit
            }
        }

        // Invariant: protected tiers must fit — otherwise the whole fit is
        // impossible and the caller falls back to minimal context.
        if (protectedUsed > budget.usableForInput) return FitResult.Impossible
        // Invariant: never exceed budget unless protected tiers forced it.
        if (usage > budget.usableForInput && dropped.isEmpty() && kept.any {
                it.priority.level > ContextPriority.TASK_STATE.level
            }
        ) {
            return FitResult.Impossible
        }

        return if (dropped.isEmpty()) {
            FitResult.Fits(kept, usage)
        } else {
            FitResult.OverBudget(kept, usage, dropped)
        }
    }

    private fun buildAtomicUnits(items: List<ContextItem>): List<List<ContextItem>> {
        val grouped = LinkedHashMap<String, MutableList<ContextItem>>()
        items.forEachIndexed { idx, item ->
            val key = item.turnGroupId?.takeIf { it.isNotBlank() }?.let { "g:$it" } ?: "s:$idx"
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }
        return grouped.values.sortedWith(
            compareBy { unit -> unit.minOf { it.priority.level } }
        )
    }
}
