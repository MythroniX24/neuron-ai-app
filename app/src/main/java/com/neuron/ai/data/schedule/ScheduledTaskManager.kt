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
import com.neuron.ai.core.schedule.ScheduledRunRecord
import com.neuron.ai.core.schedule.ScheduledRunStatus
import com.neuron.ai.core.schedule.ScheduledTask
import com.neuron.ai.data.db.ScheduledTaskDao
import com.neuron.ai.data.db.ScheduledTaskEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Manages persisted scheduled AI workers backed by Room + Jetpack WorkManager.
 * Supports one-shot delayed triggers (minutes or seconds), recurring periodic intervals,
 * daily HH:mm schedules, max-run bounds, constraints, execution history logs,
 * immediate manual/AI triggers, and autonomous self-request chaining.
 */
class ScheduledTaskManager(
    private val context: Context,
    private val dao: ScheduledTaskDao,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null
) {

    private val json = Json { ignoreUnknownKeys = true }
    private val stateMutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + dispatchers.io)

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
        enabled: Boolean = true,
        dailyTimeHhMm: String? = null,
        delaySeconds: Long? = null,
        maxRuns: Int? = null,
        notifyOnComplete: Boolean = true,
        requireNetwork: Boolean = true,
        requireCharging: Boolean = false,
        chainDepth: Int = 0
    ): ScheduledTask = withContext(dispatchers.io) {
        val ambientDepth = coroutineContext[WorkerChainDepthElement]?.depth
        val effectiveChainDepth = if (ambientDepth != null) maxOf(chainDepth, ambientDepth + 1) else chainDepth
        stateMutex.withLock {
            val now = System.currentTimeMillis()
            val normalizedDaily = if (scheduleKind == ScheduleKind.DAILY) {
                normalizeDailyTime(dailyTimeHhMm) ?: "09:00"
            } else {
                dailyTimeHhMm?.let(::normalizeDailyTime)
            }
            val effectiveSeconds = delaySeconds?.coerceAtLeast(0L)
            val effectiveMinutes = when (scheduleKind) {
                ScheduleKind.INTERVAL -> maxOf(intervalMinutes, 15L)
                ScheduleKind.DAILY -> 1440L
                ScheduleKind.ONCE -> maxOf(intervalMinutes, 1L)
            }
            val nextRunAt = computeNextRunEpochMs(
                kind = scheduleKind,
                enabled = enabled,
                intervalMinutes = effectiveMinutes,
                dailyTimeHhMm = normalizedDaily,
                delaySeconds = effectiveSeconds,
                nowMs = now
            )
            val taskId = "sched-" + UUID.randomUUID().toString().take(8)
            val task = ScheduledTask(
                id = taskId,
                title = title.trim().ifBlank { "Scheduled task" },
                prompt = prompt.trim(),
                scheduleKind = scheduleKind,
                intervalMinutes = effectiveMinutes,
                dailyTimeHhMm = normalizedDaily,
                delaySeconds = effectiveSeconds,
                runCount = 0,
                maxRuns = maxRuns?.takeIf { it > 0 },
                notifyOnComplete = notifyOnComplete,
                requireNetwork = requireNetwork,
                requireCharging = requireCharging,
                nextRunAtEpochMs = nextRunAt,
                lastRunStatus = ScheduledRunStatus.IDLE,
                conversationId = conversationId ?: "sched-chat-$taskId",
                providerId = providerId,
                modelId = modelId,
                enabled = enabled,
                createdAtEpochMs = now
            )
            dao.upsert(task.toEntity())
            if (enabled) {
                enqueueWork(task, chainDepth = effectiveChainDepth)
            }
            com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.refreshAll(context)
            task
        }
    }

    /**
     * Dispatches an autonomous AI self-request worker (immediate when [delaySeconds] == 0,
     * or delayed by [delaySeconds]) that executes with full app tools and notifies upon completion.
     */
    suspend fun triggerSelfRequest(
        title: String,
        prompt: String,
        delaySeconds: Long = 0L,
        conversationId: String? = null,
        providerId: String? = null,
        modelId: String? = null,
        notifyOnComplete: Boolean = true,
        chainDepth: Int? = null
    ): ScheduledTask {
        val ambientDepth = coroutineContext[WorkerChainDepthElement]?.depth
        val nextDepth = chainDepth ?: ((ambientDepth ?: 0) + 1)
        return createTask(
            title = title.trim().ifBlank { "AI Self-Request" },
            prompt = prompt,
            scheduleKind = ScheduleKind.ONCE,
            intervalMinutes = maxOf(delaySeconds / 60L, 1L),
            providerId = providerId,
            modelId = modelId,
            conversationId = conversationId,
            enabled = true,
            delaySeconds = delaySeconds.coerceAtLeast(0L),
            maxRuns = 1,
            notifyOnComplete = notifyOnComplete,
            requireNetwork = true,
            requireCharging = false,
            chainDepth = nextDepth
        )
    }

    suspend fun updateTask(
        id: String,
        title: String? = null,
        prompt: String? = null,
        scheduleKind: ScheduleKind? = null,
        intervalMinutes: Long? = null,
        enabled: Boolean? = null,
        dailyTimeHhMm: String? = null,
        maxRuns: Int? = null,
        notifyOnComplete: Boolean? = null,
        requireNetwork: Boolean? = null,
        requireCharging: Boolean? = null
    ): ScheduledTask? = withContext(dispatchers.io) {
        stateMutex.withLock {
            val existing = dao.getById(id)?.toDomain() ?: return@withContext null
            val kind = scheduleKind ?: existing.scheduleKind
            val rawMin = intervalMinutes ?: existing.intervalMinutes
            val effectiveMin = when (kind) {
                ScheduleKind.INTERVAL -> maxOf(rawMin, 15L)
                ScheduleKind.DAILY -> 1440L
                ScheduleKind.ONCE -> maxOf(rawMin, 1L)
            }
            val nextDaily = if (kind == ScheduleKind.DAILY) {
                normalizeDailyTime(dailyTimeHhMm ?: existing.dailyTimeHhMm) ?: "09:00"
            } else {
                dailyTimeHhMm?.let(::normalizeDailyTime) ?: existing.dailyTimeHhMm
            }
            val now = System.currentTimeMillis()
            val nextEnabled = enabled ?: existing.enabled
            val nextRunAt = computeNextRunEpochMs(
                kind = kind,
                enabled = nextEnabled,
                intervalMinutes = effectiveMin,
                dailyTimeHhMm = nextDaily,
                delaySeconds = if (intervalMinutes != null) null else existing.delaySeconds,
                nowMs = now
            )
            val updated = existing.copy(
                title = title?.trim()?.takeIf { it.isNotBlank() } ?: existing.title,
                prompt = prompt?.trim()?.takeIf { it.isNotBlank() } ?: existing.prompt,
                scheduleKind = kind,
                intervalMinutes = effectiveMin,
                dailyTimeHhMm = nextDaily,
                delaySeconds = if (intervalMinutes != null) null else existing.delaySeconds,
                maxRuns = maxRuns?.takeIf { it > 0 } ?: existing.maxRuns,
                notifyOnComplete = notifyOnComplete ?: existing.notifyOnComplete,
                requireNetwork = requireNetwork ?: existing.requireNetwork,
                requireCharging = requireCharging ?: existing.requireCharging,
                enabled = nextEnabled,
                nextRunAtEpochMs = nextRunAt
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
    }

    suspend fun deleteTask(id: String): Boolean = withContext(dispatchers.io) {
        stateMutex.withLock {
            val existing = dao.getById(id) ?: return@withContext false
            cancelWork(existing.id)
            dao.delete(existing.id)
            com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.refreshAll(context)
            true
        }
    }

    suspend fun markRunning(id: String) = withContext(dispatchers.io) {
        stateMutex.withLock {
            val existing = dao.getById(id)?.toDomain() ?: return@withContext
            dao.upsert(
                existing.copy(
                    lastRunStatus = ScheduledRunStatus.RUNNING,
                    lastRunAtEpochMs = System.currentTimeMillis()
                ).toEntity()
            )
        }
    }

    suspend fun markCompleted(
        id: String,
        status: ScheduledRunStatus,
        summary: String?,
        durationMs: Long? = null,
        toolsUsed: List<String> = emptyList()
    ) = withContext(dispatchers.io) {
        stateMutex.withLock {
            val existing = dao.getById(id)?.toDomain() ?: return@withContext
            val now = System.currentTimeMillis()
            val nextRunCount = existing.runCount + 1
            val underRunCap = existing.maxRuns == null || nextRunCount < existing.maxRuns
            val keepEnabled = existing.enabled &&
                underRunCap &&
                (existing.scheduleKind == ScheduleKind.INTERVAL || existing.scheduleKind == ScheduleKind.DAILY)
            val nextRun = computeNextRunEpochMs(
                kind = existing.scheduleKind,
                enabled = keepEnabled,
                intervalMinutes = existing.intervalMinutes,
                dailyTimeHhMm = existing.dailyTimeHhMm,
                delaySeconds = null,
                nowMs = now
            )
            val cleanTools = toolsUsed.distinct().take(20)
            val newRecord = ScheduledRunRecord(
                atEpochMs = now,
                status = status,
                durationMs = durationMs ?: 0L,
                toolsUsed = cleanTools,
                summary = summary?.take(320)
            )
            val updatedLogs = (existing.recentLogs + newRecord).takeLast(10)
            val updatedTask = existing.copy(
                runCount = nextRunCount,
                lastRunAtEpochMs = now,
                lastRunStatus = status,
                lastRunSummary = summary?.take(500),
                lastDurationMs = durationMs,
                lastToolsUsed = cleanTools,
                recentLogs = updatedLogs,
                nextRunAtEpochMs = nextRun,
                enabled = keepEnabled
            )
            dao.upsert(updatedTask.toEntity())
            if (keepEnabled && existing.scheduleKind == ScheduleKind.DAILY) {
                enqueueWork(updatedTask)
            } else if (!keepEnabled) {
                cancelWork(updatedTask.id)
            }
            com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.refreshAll(context)
        }
    }

    fun runNow(id: String, chainDepth: Int = 0) {
        runCatching {
            val data = Data.Builder()
                .putString(ScheduledTaskWorker.KEY_TASK_ID, id)
                .putBoolean(ScheduledTaskWorker.KEY_MANUAL_RUN, true)
                .putInt(ScheduledTaskWorker.KEY_CHAIN_DEPTH, chainDepth)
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
        ioScope.launch {
            stateMutex.withLock {
                dao.getAll()
                    .map { it.toDomain() }
                    .filter { it.enabled && (it.scheduleKind == ScheduleKind.INTERVAL || it.scheduleKind == ScheduleKind.DAILY) }
                    .forEach { enqueueWork(it) }
            }
        }
    }

    private fun enqueueWork(task: ScheduledTask, chainDepth: Int = 0) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            val data = Data.Builder()
                .putString(ScheduledTaskWorker.KEY_TASK_ID, task.id)
                .putBoolean(ScheduledTaskWorker.KEY_MANUAL_RUN, false)
                .putInt(ScheduledTaskWorker.KEY_CHAIN_DEPTH, chainDepth)
                .build()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (task.requireNetwork) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
                .setRequiresCharging(task.requireCharging)
                .build()
            val uniqueName = "neuron_schedule_${task.id}"
            when (task.scheduleKind) {
                ScheduleKind.INTERVAL -> {
                    val period = maxOf(task.intervalMinutes, 15L)
                    val req = PeriodicWorkRequestBuilder<ScheduledTaskWorker>(period, TimeUnit.MINUTES)
                        .setInitialDelay(period, TimeUnit.MINUTES)
                        .setInputData(data)
                        .setConstraints(constraints)
                        .addTag(workTag(task.id))
                        .build()
                    wm.enqueueUniquePeriodicWork(uniqueName, ExistingPeriodicWorkPolicy.UPDATE, req)
                }
                ScheduleKind.DAILY -> {
                    val (hour, minute) = parseDailyTime(task.dailyTimeHhMm) ?: (9 to 0)
                    val delayMs = computeDailyDelayMs(hour, minute, System.currentTimeMillis())
                    val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                        .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setInputData(data)
                        .setConstraints(constraints)
                        .addTag(workTag(task.id))
                        .build()
                    wm.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, req)
                }
                ScheduleKind.ONCE -> {
                    val secDelay = task.delaySeconds
                    val builder = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                        .setInputData(data)
                        .setConstraints(constraints)
                        .addTag(workTag(task.id))
                    if (secDelay != null) {
                        if (secDelay > 0L) builder.setInitialDelay(secDelay, TimeUnit.SECONDS)
                    } else {
                        val delayMin = maxOf(task.intervalMinutes, 1L)
                        builder.setInitialDelay(delayMin, TimeUnit.MINUTES)
                    }
                    wm.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, builder.build())
                }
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
        dailyTimeHhMm = dailyTimeHhMm,
        delaySeconds = delaySeconds,
        runCount = runCount,
        maxRuns = maxRuns,
        notifyOnComplete = notifyOnComplete,
        requireNetwork = requireNetwork,
        requireCharging = requireCharging,
        nextRunAtEpochMs = nextRunAtEpochMs,
        lastRunAtEpochMs = lastRunAtEpochMs,
        lastRunStatus = runCatching { ScheduledRunStatus.valueOf(lastRunStatus) }.getOrDefault(ScheduledRunStatus.IDLE),
        lastRunSummary = lastRunSummary,
        lastDurationMs = lastDurationMs,
        lastToolsUsed = lastToolsUsedJson?.let { raw ->
            runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
        }.orEmpty(),
        recentLogs = recentLogsJson?.let { raw ->
            runCatching { json.decodeFromString<List<ScheduledRunRecord>>(raw) }.getOrDefault(emptyList())
        }.orEmpty(),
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
        createdAtEpochMs = createdAtEpochMs,
        dailyTimeHhMm = dailyTimeHhMm,
        delaySeconds = delaySeconds,
        runCount = runCount,
        maxRuns = maxRuns,
        notifyOnComplete = notifyOnComplete,
        requireNetwork = requireNetwork,
        requireCharging = requireCharging,
        lastDurationMs = lastDurationMs,
        lastToolsUsedJson = if (lastToolsUsed.isEmpty()) null else json.encodeToString(lastToolsUsed),
        recentLogsJson = if (recentLogs.isEmpty()) null else json.encodeToString(recentLogs)
    )

    internal class WorkerChainDepthElement(val depth: Int) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<WorkerChainDepthElement>
    }

    companion object {
        fun normalizeDailyTime(raw: String?): String? {
            val (h, m) = parseDailyTime(raw) ?: return null
            return String.format(Locale.US, "%02d:%02d", h, m)
        }

        fun parseDailyTime(raw: String?): Pair<Int, Int>? {
            val s = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
            val parts = s.split(":")
            if (parts.size != 2) return null
            val h = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
            val m = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
            return h to m
        }

        fun computeDailyDelayMs(hour: Int, minute: Int, nowMs: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= nowMs + 1_000L) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            return (cal.timeInMillis - nowMs).coerceAtLeast(1_000L)
        }

        internal fun computeNextRunEpochMs(
            kind: ScheduleKind,
            enabled: Boolean,
            intervalMinutes: Long,
            dailyTimeHhMm: String?,
            delaySeconds: Long?,
            nowMs: Long
        ): Long? {
            if (!enabled) return null
            return when (kind) {
                ScheduleKind.DAILY -> {
                    val (h, m) = parseDailyTime(dailyTimeHhMm) ?: (9 to 0)
                    nowMs + computeDailyDelayMs(h, m, nowMs)
                }
                ScheduleKind.ONCE -> {
                    if (delaySeconds != null) nowMs + delaySeconds.coerceAtLeast(0L) * 1_000L
                    else nowMs + maxOf(intervalMinutes, 1L) * 60_000L
                }
                ScheduleKind.INTERVAL -> nowMs + maxOf(intervalMinutes, 15L) * 60_000L
            }
        }
    }
}
