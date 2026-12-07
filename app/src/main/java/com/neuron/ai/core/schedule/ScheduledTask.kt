package com.neuron.ai.core.schedule

import kotlinx.serialization.Serializable

enum class ScheduleKind {
    ONCE,
    INTERVAL
}

enum class ScheduledRunStatus {
    IDLE,
    RUNNING,
    SUCCESS,
    FAILED
}

@Serializable
data class ScheduledTask(
    val id: String,
    val title: String,
    val prompt: String,
    val scheduleKind: ScheduleKind = ScheduleKind.INTERVAL,
    /** Minutes between runs (INTERVAL >= 15m per WorkManager, or delay in minutes for ONCE). */
    val intervalMinutes: Long = 60L,
    val nextRunAtEpochMs: Long? = null,
    val lastRunAtEpochMs: Long? = null,
    val lastRunStatus: ScheduledRunStatus = ScheduledRunStatus.IDLE,
    val lastRunSummary: String? = null,
    val conversationId: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val enabled: Boolean = true,
    val createdAtEpochMs: Long = 0L
)
