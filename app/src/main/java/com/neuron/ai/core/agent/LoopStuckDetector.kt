package com.neuron.ai.core.agent

/**
 * Pure, unit-tested 4-pattern stuck & cycle detector inspired by OpenHands V1
 * `StuckDetector` + Cline's `LoopDetectionTracker`.
 *
 * Detects within a sliding window of the last [MAX_SCAN_STEPS] steps:
 * 1. [Pattern.SAME_ACTION_OBSERVATION]: identical tool+args+output repeated >= 4x
 * 2. [Pattern.ACTION_ERROR_STREAK]: identical failing call — injects a 1-time
 *    corrective nudge on streak == 3, and aborts cleanly on streak >= 4
 * 3. [Pattern.ALTERNATING_CYCLE]: A -> B -> A -> B -> A -> B (period-2 cycle >= 6)
 * 4. [Pattern.MONOLOGUE_PROMISE_LOOP]: >= 3 consecutive text-only promise loops
 */
class LoopStuckDetector {

    enum class Pattern {
        SAME_ACTION_OBSERVATION,
        ACTION_ERROR_STREAK,
        ALTERNATING_CYCLE,
        MONOLOGUE_PROMISE_LOOP
    }

    data class ActionStep(
        val step: Int,
        val toolId: String,
        val normalizedArgs: String,
        val outcomeSignature: String,
        val failed: Boolean
    ) {
        val actionKey: String get() = "$toolId|$normalizedArgs"
        val fullKey: String get() = "$toolId|$normalizedArgs|$outcomeSignature"
    }

    sealed class Verdict {
        data object Ok : Verdict()
        data class Nudge(val pattern: Pattern, val instruction: String, val detail: String) : Verdict()
        data class Abort(val pattern: Pattern, val reason: String) : Verdict()
    }

    private val actions = ArrayList<ActionStep>()
    private val nudgedSignatures = HashSet<String>()
    private var consecutivePromiseTurns = 0

    fun recordToolStep(
        step: Int,
        toolId: String,
        normalizedArgs: String,
        outcomeText: String,
        failed: Boolean
    ) {
        consecutivePromiseTurns = 0
        val sig = outcomeText.replace(Regex("\\s+"), " ").trim().take(240)
        actions += ActionStep(
            step = step,
            toolId = toolId,
            normalizedArgs = normalizedArgs,
            outcomeSignature = if (failed) "ERR:$sig" else "OK:$sig",
            failed = failed
        )
        if (actions.size > MAX_HISTORY) {
            actions.removeAt(0)
        }
    }

    fun recordPromiseOnlyTurn(step: Int): Verdict {
        consecutivePromiseTurns++
        return if (consecutivePromiseTurns >= PROMISE_LOOP_LIMIT) {
            Verdict.Abort(
                pattern = Pattern.MONOLOGUE_PROMISE_LOOP,
                reason = "Model promised work $consecutivePromiseTurns consecutive turns without executing a tool at step $step."
            )
        } else {
            Verdict.Ok
        }
    }

    fun resetPromiseCounter() {
        consecutivePromiseTurns = 0
    }

    fun evaluate(): Verdict {
        if (actions.isEmpty()) return Verdict.Ok
        val window = actions.takeLast(MAX_SCAN_STEPS)

        // 1. Check trailing action+error streak (3 = one-time nudge, >=4 = abort)
        val last = window.last()
        if (last.failed) {
            var errStreak = 0
            for (i in window.indices.reversed()) {
                val item = window[i]
                if (item.failed && item.actionKey == last.actionKey) {
                    errStreak++
                } else {
                    break
                }
            }
            if (errStreak >= ERROR_ABORT_THRESHOLD) {
                return Verdict.Abort(
                    pattern = Pattern.ACTION_ERROR_STREAK,
                    reason = "Tool '${last.toolId}' failed $errStreak consecutive times with identical arguments."
                )
            }
            if (errStreak == ERROR_NUDGE_THRESHOLD) {
                val nudgeKey = "err:${last.actionKey}"
                if (nudgedSignatures.add(nudgeKey)) {
                    return Verdict.Nudge(
                        pattern = Pattern.ACTION_ERROR_STREAK,
                        detail = "${last.toolId} x$errStreak",
                        instruction = "SYSTEM STUCK GUARD: '${last.toolId}' has failed $errStreak times in a row with the same arguments. " +
                            "Do NOT retry the same call again. Either diagnose the missing precondition, switch to a different tool/approach, or explain the blocker honestly."
                    )
                }
            }
        }

        // 2. Check trailing identical action+observation (e.g. fs.list/read returning identical output 4x)
        var sameObsStreak = 0
        for (i in window.indices.reversed()) {
            if (window[i].fullKey == last.fullKey) sameObsStreak++ else break
        }
        if (sameObsStreak >= SAME_ACTION_OBS_THRESHOLD) {
            val nudgeKey = "obs:${last.fullKey}"
            return if (nudgedSignatures.add(nudgeKey)) {
                Verdict.Nudge(
                    pattern = Pattern.SAME_ACTION_OBSERVATION,
                    detail = "${last.toolId} x$sameObsStreak",
                    instruction = "SYSTEM STUCK GUARD: You repeated '${last.toolId}' $sameObsStreak times receiving the exact same output. " +
                        "Synthesize what you already observed or pick a genuinely different next step."
                )
            } else {
                Verdict.Abort(
                    pattern = Pattern.SAME_ACTION_OBSERVATION,
                    reason = "Repeated identical call & observation for '${last.toolId}' ($sameObsStreak times)."
                )
            }
        }

        // 3. Check period-2 alternating cycle: A -> B -> A -> B -> A -> B (>= 6 trailing items)
        if (window.size >= ALTERNATING_THRESHOLD) {
            val tail = window.takeLast(ALTERNATING_THRESHOLD)
            val isAlternating = tail[0].actionKey != tail[1].actionKey &&
                tail[0].fullKey == tail[2].fullKey &&
                tail[2].fullKey == tail[4].fullKey &&
                tail[1].fullKey == tail[3].fullKey &&
                tail[3].fullKey == tail[5].fullKey
            if (isAlternating) {
                val cycleKey = "alt:${tail[0].actionKey}<->${tail[1].actionKey}"
                return if (nudgedSignatures.add(cycleKey)) {
                    Verdict.Nudge(
                        pattern = Pattern.ALTERNATING_CYCLE,
                        detail = "${tail[0].toolId}<->${tail[1].toolId}",
                        instruction = "SYSTEM STUCK GUARD: Alternating loop detected (${tail[0].toolId} <-> ${tail[1].toolId}). " +
                            "Break out of this cycle immediately — re-read the error/state carefully and change strategy or ask the user."
                    )
                } else {
                    Verdict.Abort(
                        pattern = Pattern.ALTERNATING_CYCLE,
                        reason = "Stuck in alternating cycle between '${tail[0].toolId}' and '${tail[1].toolId}'."
                    )
                }
            }
        }

        return Verdict.Ok
    }

    companion object {
        const val MAX_SCAN_STEPS = 20
        const val MAX_HISTORY = 40
        const val SAME_ACTION_OBS_THRESHOLD = 4
        const val ERROR_NUDGE_THRESHOLD = 3
        const val ERROR_ABORT_THRESHOLD = 4
        const val ALTERNATING_THRESHOLD = 6
        const val PROMISE_LOOP_LIMIT = 3
    }
}
