package com.neuron.ai.core.diagnostics

import com.neuron.ai.core.agent.AgentMode
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe, pure-JVM telemetry registry tracking the upgraded coding-agent
 * subsystems (Context Management, Execution Recovery/Stuck Detection, and
 * Plan vs Act Separation). Surfaced live inside Settings -> Debug console and
 * included in copyable diagnostic reports.
 */
object CodingEngineTelemetry {

    // Context Management counters
    private val staleReadDedupCommitted = AtomicInteger(0)
    private val staleReadBytesSaved = AtomicLong(0L)
    private val spilloverEntriesAdded = AtomicInteger(0)
    private val spilloverPageReads = AtomicInteger(0)
    private val backgroundPrecomputeHits = AtomicInteger(0)
    private val backgroundPrecomputeMisses = AtomicInteger(0)
    private val backgroundPrecomputeMsTotal = AtomicLong(0L)
    private val viewInvariantRepairs = AtomicInteger(0)
    private val basicOverflowFallbacks = AtomicInteger(0)

    // Execution Engine counters
    private val sameActionObsCaught = AtomicInteger(0)
    private val actionErrorNudges = AtomicInteger(0)
    private val actionErrorAborts = AtomicInteger(0)
    private val alternatingCyclesCaught = AtomicInteger(0)
    private val monologueLoopsCaught = AtomicInteger(0)
    private val toolInputRepairs = AtomicInteger(0)
    private val transientRetries = AtomicInteger(0)
    private val maxTokenRecoveries = AtomicInteger(0)
    private val overflowRecoveries = AtomicInteger(0)
    private val userSteers = AtomicInteger(0)
    private val parallelBatches = AtomicInteger(0)
    private val serializedLockWaits = AtomicInteger(0)
    private val checkpointsSaved = AtomicInteger(0)
    private val checkpointsRestored = AtomicInteger(0)

    // Plan vs Execution Separation counters
    private val currentMode = AtomicReference(AgentMode.ACT)
    private val planWrites = AtomicInteger(0)
    private val planGuardAllowed = AtomicInteger(0)
    private val planGuardBlocked = AtomicInteger(0)
    private val planToActHandoffs = AtomicInteger(0)

    // Coding & Editing Core counters
    private val codeEditExact = AtomicInteger(0)
    private val codeEditFuzzy = AtomicInteger(0)
    private val codeEditMissHint = AtomicInteger(0)
    private val multiFilePatchApplied = AtomicInteger(0)
    private val multiFilePatchFiles = AtomicInteger(0)
    private val codeGrepCalls = AtomicInteger(0)
    private val codeGlobCalls = AtomicInteger(0)
    private val codeOutlineCalls = AtomicInteger(0)
    private val blindOverwritesBlocked = AtomicInteger(0)

    // Spillover live cache gauges supplied by active store
    @Volatile
    var spilloverStatsProvider: (() -> Pair<Int, Long>)? = null

    @Volatile
    var diagnosticsLog: DiagnosticsLog? = null

    data class Snapshot(
        val staleReadDedupCommitted: Int,
        val staleReadBytesSaved: Long,
        val spilloverEntriesLive: Int,
        val spilloverBytesLive: Long,
        val spilloverEntriesTotal: Int,
        val spilloverPageReads: Int,
        val backgroundPrecomputeHits: Int,
        val backgroundPrecomputeMisses: Int,
        val backgroundPrecomputeAvgMs: Long,
        val viewInvariantRepairs: Int,
        val basicOverflowFallbacks: Int,
        val sameActionObsCaught: Int,
        val actionErrorNudges: Int,
        val actionErrorAborts: Int,
        val alternatingCyclesCaught: Int,
        val monologueLoopsCaught: Int,
        val toolInputRepairs: Int,
        val transientRetries: Int,
        val maxTokenRecoveries: Int,
        val overflowRecoveries: Int,
        val userSteers: Int,
        val parallelBatches: Int,
        val serializedLockWaits: Int,
        val checkpointsSaved: Int,
        val checkpointsRestored: Int,
        val currentAgentMode: AgentMode,
        val planWrites: Int,
        val planGuardAllowed: Int,
        val planGuardBlocked: Int,
        val planToActHandoffs: Int,
        val codeEditExact: Int,
        val codeEditFuzzy: Int,
        val codeEditMissHint: Int,
        val multiFilePatchApplied: Int,
        val multiFilePatchFiles: Int,
        val codeGrepCalls: Int,
        val codeGlobCalls: Int,
        val codeOutlineCalls: Int,
        val blindOverwritesBlocked: Int
    )

    fun snapshot(): Snapshot {
        val (liveEntries, liveBytes) = spilloverStatsProvider?.invoke() ?: (0 to 0L)
        val hits = backgroundPrecomputeHits.get()
        val misses = backgroundPrecomputeMisses.get()
        val totalPrecomputeRuns = hits + misses
        val avgMs = if (totalPrecomputeRuns > 0) backgroundPrecomputeMsTotal.get() / totalPrecomputeRuns else 0L
        return Snapshot(
            staleReadDedupCommitted = staleReadDedupCommitted.get(),
            staleReadBytesSaved = staleReadBytesSaved.get(),
            spilloverEntriesLive = liveEntries,
            spilloverBytesLive = liveBytes,
            spilloverEntriesTotal = spilloverEntriesAdded.get(),
            spilloverPageReads = spilloverPageReads.get(),
            backgroundPrecomputeHits = hits,
            backgroundPrecomputeMisses = misses,
            backgroundPrecomputeAvgMs = avgMs,
            viewInvariantRepairs = viewInvariantRepairs.get(),
            basicOverflowFallbacks = basicOverflowFallbacks.get(),
            sameActionObsCaught = sameActionObsCaught.get(),
            actionErrorNudges = actionErrorNudges.get(),
            actionErrorAborts = actionErrorAborts.get(),
            alternatingCyclesCaught = alternatingCyclesCaught.get(),
            monologueLoopsCaught = monologueLoopsCaught.get(),
            toolInputRepairs = toolInputRepairs.get(),
            transientRetries = transientRetries.get(),
            maxTokenRecoveries = maxTokenRecoveries.get(),
            overflowRecoveries = overflowRecoveries.get(),
            userSteers = userSteers.get(),
            parallelBatches = parallelBatches.get(),
            serializedLockWaits = serializedLockWaits.get(),
            checkpointsSaved = checkpointsSaved.get(),
            checkpointsRestored = checkpointsRestored.get(),
            currentAgentMode = currentMode.get(),
            planWrites = planWrites.get(),
            planGuardAllowed = planGuardAllowed.get(),
            planGuardBlocked = planGuardBlocked.get(),
            planToActHandoffs = planToActHandoffs.get(),
            codeEditExact = codeEditExact.get(),
            codeEditFuzzy = codeEditFuzzy.get(),
            codeEditMissHint = codeEditMissHint.get(),
            multiFilePatchApplied = multiFilePatchApplied.get(),
            multiFilePatchFiles = multiFilePatchFiles.get(),
            codeGrepCalls = codeGrepCalls.get(),
            codeGlobCalls = codeGlobCalls.get(),
            codeOutlineCalls = codeOutlineCalls.get(),
            blindOverwritesBlocked = blindOverwritesBlocked.get()
        )
    }

    private fun logEvent(tag: String, message: String, detail: String? = null) {
        diagnosticsLog?.log(tag, message, detail)
    }

    fun recordStaleReadDedup(committedCount: Int, bytesSaved: Long) {
        if (committedCount <= 0) return
        staleReadDedupCommitted.addAndGet(committedCount)
        staleReadBytesSaved.addAndGet(bytesSaved.coerceAtLeast(0L))
        logEvent("CONTEXT_GUARD", "Committed $committedCount stale-read dedup(s)", "saved=${bytesSaved}B")
    }

    fun recordSpilloverStored(toolName: String, rawBytes: Int) {
        spilloverEntriesAdded.incrementAndGet()
        logEvent("SPILLOVER", "Spilled oversized output from $toolName", "${rawBytes} chars")
    }

    fun recordSpilloverPageRead(uri: String, startLine: Int, endLine: Int) {
        spilloverPageReads.incrementAndGet()
        logEvent("SPILLOVER", "Paged cached result", "$uri lines=$startLine..$endLine")
    }

    fun recordBackgroundPrecompute(hit: Boolean, durationMs: Long = 0L) {
        if (hit) backgroundPrecomputeHits.incrementAndGet() else backgroundPrecomputeMisses.incrementAndGet()
        if (durationMs > 0L) backgroundPrecomputeMsTotal.addAndGet(durationMs)
    }

    fun recordViewInvariantRepairs(repairedCount: Int) {
        if (repairedCount <= 0) return
        viewInvariantRepairs.addAndGet(repairedCount)
        logEvent("CONTEXT_GUARD", "Repaired $repairedCount view invariant(s)")
    }

    fun recordBasicOverflowFallback(reason: String) {
        basicOverflowFallbacks.incrementAndGet()
        logEvent("CONTEXT_GUARD", "Basic deterministic compaction fallback", reason)
    }

    fun recordStuckPattern(kind: String, detail: String) {
        when (kind) {
            "SAME_ACTION_OBS" -> sameActionObsCaught.incrementAndGet()
            "ACTION_ERROR_NUDGE" -> actionErrorNudges.incrementAndGet()
            "ACTION_ERROR_ABORT" -> actionErrorAborts.incrementAndGet()
            "ALTERNATING_CYCLE" -> alternatingCyclesCaught.incrementAndGet()
            "MONOLOGUE_LOOP" -> monologueLoopsCaught.incrementAndGet()
        }
        logEvent("STUCK_DETECTOR", kind, detail)
    }

    fun recordToolInputRepair(toolId: String, summary: String) {
        toolInputRepairs.incrementAndGet()
        logEvent("TOOL_REPAIR", "Repaired args for $toolId", summary)
    }

    fun recordProviderRecovery(kind: String, detail: String) {
        when (kind) {
            "TRANSIENT" -> transientRetries.incrementAndGet()
            "MAX_TOKENS" -> maxTokenRecoveries.incrementAndGet()
            "OVERFLOW" -> overflowRecoveries.incrementAndGet()
            "STEER" -> userSteers.incrementAndGet()
        }
        logEvent("RECOVERY", kind, detail)
    }

    fun recordParallelBatch(nodeCount: Int, serializedWaits: Int) {
        parallelBatches.incrementAndGet()
        if (serializedWaits > 0) serializedLockWaits.addAndGet(serializedWaits)
    }

    fun recordCheckpointSaved(conversationId: String, fileCount: Int) {
        checkpointsSaved.incrementAndGet()
        logEvent("CHECKPOINT", "Saved turn checkpoint ($fileCount file(s))", conversationId)
    }

    fun recordCheckpointRestored(conversationId: String, fileCount: Int) {
        checkpointsRestored.incrementAndGet()
        logEvent("CHECKPOINT", "Restored turn checkpoint ($fileCount file(s))", conversationId)
    }

    fun recordAgentMode(mode: AgentMode) {
        currentMode.set(mode)
    }

    fun recordPlanWrite(path: String) {
        planWrites.incrementAndGet()
        logEvent("PLAN_GUARD", "Updated plan file", path)
    }

    fun recordPlanShellDecision(allowed: Boolean, command: String, reason: String? = null) {
        if (allowed) {
            planGuardAllowed.incrementAndGet()
        } else {
            planGuardBlocked.incrementAndGet()
            logEvent("PLAN_GUARD", "Blocked mutating shell cmd in PLAN mode", "${command.take(80)} ($reason)")
        }
    }

    fun recordPlanToActHandoff(source: String) {
        planToActHandoffs.incrementAndGet()
        currentMode.set(AgentMode.ACT)
        logEvent("PLAN_GUARD", "Transitioned PLAN -> ACT", source)
    }

    fun recordCodeEditOutcome(tierName: String, missHintEmitted: Boolean) {
        if (missHintEmitted) {
            codeEditMissHint.incrementAndGet()
            logEvent("CODE_EDIT", "Edit mismatch with missHint recovery hint")
        } else if (tierName == "EXACT") {
            codeEditExact.incrementAndGet()
        } else {
            codeEditFuzzy.incrementAndGet()
            logEvent("CODE_EDIT", "Fuzzy edit matched via $tierName")
        }
    }

    fun recordMultiFilePatch(fileCount: Int) {
        multiFilePatchApplied.incrementAndGet()
        multiFilePatchFiles.addAndGet(fileCount.coerceAtLeast(1))
        logEvent("CODE_PATCH", "Applied multi-file patch ($fileCount file(s))")
    }

    fun recordCodeSearchTool(kind: String) {
        when (kind) {
            "GREP" -> codeGrepCalls.incrementAndGet()
            "GLOB" -> codeGlobCalls.incrementAndGet()
            "OUTLINE" -> codeOutlineCalls.incrementAndGet()
        }
    }

    fun recordBlindOverwriteBlocked(path: String) {
        blindOverwritesBlocked.incrementAndGet()
        logEvent("EDIT_GUARD", "Blocked blind overwrite before read", path)
    }

    fun resetForTest() {
        staleReadDedupCommitted.set(0)
        staleReadBytesSaved.set(0L)
        spilloverEntriesAdded.set(0)
        spilloverPageReads.set(0)
        backgroundPrecomputeHits.set(0)
        backgroundPrecomputeMisses.set(0)
        backgroundPrecomputeMsTotal.set(0L)
        viewInvariantRepairs.set(0)
        basicOverflowFallbacks.set(0)
        sameActionObsCaught.set(0)
        actionErrorNudges.set(0)
        actionErrorAborts.set(0)
        alternatingCyclesCaught.set(0)
        monologueLoopsCaught.set(0)
        toolInputRepairs.set(0)
        transientRetries.set(0)
        maxTokenRecoveries.set(0)
        overflowRecoveries.set(0)
        userSteers.set(0)
        parallelBatches.set(0)
        serializedLockWaits.set(0)
        checkpointsSaved.set(0)
        checkpointsRestored.set(0)
        currentMode.set(AgentMode.ACT)
        planWrites.set(0)
        planGuardAllowed.set(0)
        planGuardBlocked.set(0)
        planToActHandoffs.set(0)
        codeEditExact.set(0)
        codeEditFuzzy.set(0)
        codeEditMissHint.set(0)
        multiFilePatchApplied.set(0)
        multiFilePatchFiles.set(0)
        codeGrepCalls.set(0)
        codeGlobCalls.set(0)
        codeOutlineCalls.set(0)
        blindOverwritesBlocked.set(0)
    }
}
