package com.neuron.ai.core.schedule

import kotlinx.serialization.Serializable

enum class ScheduleKind {
    ONCE,
    INTERVAL,
    DAILY
}

enum class ScheduledRunStatus {
    IDLE,
    RUNNING,
    SUCCESS,
    FAILED
}

@Serializable
data class ScheduledRunRecord(
    val atEpochMs: Long,
    val status: ScheduledRunStatus,
    val durationMs: Long = 0L,
    val toolsUsed: List<String> = emptyList(),
    val summary: String? = null
)

@Serializable
data class ScheduledTask(
    val id: String,
    val title: String,
    val prompt: String,
    val scheduleKind: ScheduleKind = ScheduleKind.INTERVAL,
    /** Minutes between runs (INTERVAL >= 15m per WorkManager, or delay in minutes for ONCE). */
    val intervalMinutes: Long = 60L,
    /** Daily local time in `HH:mm` format when [scheduleKind] == [ScheduleKind.DAILY]. */
    val dailyTimeHhMm: String? = null,
    /** Optional sub-minute delay in seconds for fast ONCE triggers / self-requests. */
    val delaySeconds: Long? = null,
    val runCount: Int = 0,
    val maxRuns: Int? = null,
    val notifyOnComplete: Boolean = true,
    val requireNetwork: Boolean = true,
    val requireCharging: Boolean = false,
    val nextRunAtEpochMs: Long? = null,
    val lastRunAtEpochMs: Long? = null,
    val lastRunStatus: ScheduledRunStatus = ScheduledRunStatus.IDLE,
    val lastRunSummary: String? = null,
    val lastDurationMs: Long? = null,
    val lastToolsUsed: List<String> = emptyList(),
    val recentLogs: List<ScheduledRunRecord> = emptyList(),
    val conversationId: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val enabled: Boolean = true,
    val createdAtEpochMs: Long = 0L
)
