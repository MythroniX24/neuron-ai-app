package com.neuron.ai.data.schedule

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.schedule.ScheduleKind
import com.neuron.ai.core.schedule.ScheduledRunStatus
import com.neuron.ai.core.schedule.ScheduledTask
import com.neuron.ai.data.db.ScheduledTaskDao
import com.neuron.ai.data.db.ScheduledTaskEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Manages persisted scheduled AI tasks backed by Room + Jetpack WorkManager.
 * Supports one-shot delayed runs, recurring periodic workers (min 15m per Android OS),
 * and immediate manual triggers.
 */
class ScheduledTaskManager(
    private val context: Context,
    private val dao: ScheduledTaskDao,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null
) {

    val tasks: Flow<List<ScheduledTask>> = dao.observeAll().map { list ->
        list.map { it.toDomain() }
    }

    suspend fun listTasks(): List<ScheduledTask> = withContext(dispatchers.io) {
        dao.getAll().map { it.toDomain() }
    }

    suspend fun findByIdOrTitle(idOrTitle: String): ScheduledTask? = withContext(dispatchers.io) {
        val q = idOrTitle.trim()
        val all = dao.getAll().map { it.toDomain() }
        all.firstOrNull { it.id == q }
            ?: all.firstOrNull { it.title.equals(q, ignoreCase = true) }
    }

    suspend fun getById(id: String): ScheduledTask? = withContext(dispatchers.io) {
        dao.getById(id)?.toDomain()
    }

    suspend fun createTask(
        title: String,
        prompt: String,
        scheduleKind: ScheduleKind = ScheduleKind.INTERVAL,
        intervalMinutes: Long = 60L,
        providerId: String? = null,
        modelId: String? = null,
        conversationId: String? = null,
        enabled: Boolean = true
    ): ScheduledTask = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        val effectiveMinutes = if (scheduleKind == ScheduleKind.INTERVAL) {
            maxOf(intervalMinutes, 15L)
        } else {
            maxOf(intervalMinutes, 1L)
        }
        val taskId = "sched-" + UUID.randomUUID().toString().take(8)
        val task = ScheduledTask(
            id = taskId,
            title = title.trim().ifBlank { "Scheduled task" },
            prompt = prompt.trim(),
            scheduleKind = scheduleKind,
            intervalMinutes = effectiveMinutes,
            nextRunAtEpochMs = if (enabled) now + effectiveMinutes * 60_000L else null,
            lastRunStatus = ScheduledRunStatus.IDLE,
            conversationId = conversationId ?: "sched-chat-$taskId",
            providerId = providerId,
            modelId = modelId,
            enabled = enabled,
            createdAtEpochMs = now
        )
        dao.upsert(task.toEntity())
        if (enabled) {
            enqueueWork(task)
        }
        com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.refreshAll(context)
        task
    }

    suspend fun updateTask(
        id: String,
        title: String? = null,
        prompt: String? = null,
        scheduleKind: ScheduleKind? = null,
        intervalMinutes: Long? = null,
        enabled: Boolean? = null
    ): ScheduledTask? = withContext(dispatchers.io) {
        val existing = dao.getById(id)?.toDomain() ?: return@withContext null
        val kind = scheduleKind ?: existing.scheduleKind
        val rawMin = intervalMinutes ?: existing.intervalMinutes
        val effectiveMin = if (kind == ScheduleKind.INTERVAL) maxOf(rawMin, 15L) else maxOf(rawMin, 1L)
        val now = System.currentTimeMillis()
        val nextEnabled = enabled ?: existing.enabled
        val updated = existing.copy(
            title = title?.trim()?.takeIf { it.isNotBlank() } ?: existing.title,
            prompt = prompt?.trim()?.takeIf { it.isNotBlank() } ?: existing.prompt,
            scheduleKind = kind,
            intervalMinutes = effectiveMin,
            enabled = nextEnabled,
            nextRunAtEpochMs = if (nextEnabled) now + effectiveMin * 60_000L else null
        )
        dao.upsert(updated.toEntity())
        if (updated.enabled) {
            enqueueWork(updated)
        } else {
            cancelWork(updated.id)
        }
        com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.refreshAll(context)
        updated
    }

    suspend fun deleteTask(id: String): Boolean = withContext(dispatchers.io) {
        val existing = dao.getById(id) ?: return@withContext false
        cancelWork(existing.id)
        dao.delete(existing.id)
        com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.refreshAll(context)
        true
    }

    suspend fun markRunning(id: String) = withContext(dispatchers.io) {
        val existing = dao.getById(id)?.toDomain() ?: return@withContext
        dao.upsert(
            existing.copy(
                lastRunStatus = ScheduledRunStatus.RUNNING,
                lastRunAtEpochMs = System.currentTimeMillis()
            ).toEntity()
        )
    }

    suspend fun markCompleted(
        id: String,
        status: ScheduledRunStatus,
        summary: String?
    ) = withContext(dispatchers.io) {
        val existing = dao.getById(id)?.toDomain() ?: return@withContext
        val now = System.currentTimeMillis()
        val keepEnabled = existing.enabled && existing.scheduleKind == ScheduleKind.INTERVAL
        val nextRun = if (keepEnabled) now + existing.intervalMinutes * 60_000L else null
        dao.upsert(
            existing.copy(
                lastRunAtEpochMs = now,
                lastRunStatus = status,
                lastRunSummary = summary?.take(500),
                nextRunAtEpochMs = nextRun,
                enabled = keepEnabled
            ).toEntity()
        )
        com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.refreshAll(context)
    }

    fun runNow(id: String) {
        runCatching {
            val data = Data.Builder()
                .putString(ScheduledTaskWorker.KEY_TASK_ID, id)
                .build()
            val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                .setInputData(data)
                .addTag(workTag(id))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "neuron_run_now_$id",
                ExistingWorkPolicy.REPLACE,
                req
            )
        }.onFailure { logger?.w("Schedule", "Failed enqueueing immediate run for $id", it) }
    }

    fun restoreAllActive() {
        runCatching {
            // Re-sync WorkManager on startup cleanly via IO coroutine caller if needed.
        }
    }

    private fun enqueueWork(task: ScheduledTask) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            val data = Data.Builder()
                .putString(ScheduledTaskWorker.KEY_TASK_ID, task.id)
                .build()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val uniqueName = "neuron_schedule_${task.id}"
            if (task.scheduleKind == ScheduleKind.INTERVAL) {
                val period = maxOf(task.intervalMinutes, 15L)
                val req = PeriodicWorkRequestBuilder<ScheduledTaskWorker>(period, TimeUnit.MINUTES)
                    .setInitialDelay(period, TimeUnit.MINUTES)
                    .setInputData(data)
                    .setConstraints(constraints)
                    .addTag(workTag(task.id))
                    .build()
                wm.enqueueUniquePeriodicWork(uniqueName, ExistingPeriodicWorkPolicy.UPDATE, req)
            } else {
                val delay = maxOf(task.intervalMinutes, 1L)
                val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                    .setInitialDelay(delay, TimeUnit.MINUTES)
                    .setInputData(data)
                    .setConstraints(constraints)
                    .addTag(workTag(task.id))
                    .build()
                wm.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, req)
            }
        }.onFailure { logger?.w("Schedule", "Failed scheduling ${task.id}", it) }
    }

    private fun cancelWork(taskId: String) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork("neuron_schedule_$taskId")
            wm.cancelAllWorkByTag(workTag(taskId))
        }
    }

    private fun workTag(taskId: String) = "neuron_sched_tag_$taskId"

    private fun ScheduledTaskEntity.toDomain(): ScheduledTask = ScheduledTask(
        id = id,
        title = title,
        prompt = prompt,
        scheduleKind = runCatching { ScheduleKind.valueOf(scheduleKind) }.getOrDefault(ScheduleKind.INTERVAL),
        intervalMinutes = intervalMinutes,
        nextRunAtEpochMs = nextRunAtEpochMs,
        lastRunAtEpochMs = lastRunAtEpochMs,
        lastRunStatus = runCatching { ScheduledRunStatus.valueOf(lastRunStatus) }.getOrDefault(ScheduledRunStatus.IDLE),
        lastRunSummary = lastRunSummary,
        conversationId = conversationId,
        providerId = providerId,
        modelId = modelId,
        enabled = enabled,
        createdAtEpochMs = createdAtEpochMs
    )

    private fun ScheduledTask.toEntity(): ScheduledTaskEntity = ScheduledTaskEntity(
        id = id,
        title = title,
        prompt = prompt,
        scheduleKind = scheduleKind.name,
        intervalMinutes = intervalMinutes,
        nextRunAtEpochMs = nextRunAtEpochMs,
        lastRunAtEpochMs = lastRunAtEpochMs,
        lastRunStatus = lastRunStatus.name,
        lastRunSummary = lastRunSummary,
        conversationId = conversationId,
        providerId = providerId,
        modelId = modelId,
        enabled = enabled,
        createdAtEpochMs = createdAtEpochMs
    )
}
