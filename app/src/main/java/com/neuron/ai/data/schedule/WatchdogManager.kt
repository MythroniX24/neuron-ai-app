package com.neuron.ai.data.schedule

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.schedule.WatchdogCheckResult
import com.neuron.ai.core.schedule.WatchdogDiff
import com.neuron.ai.core.schedule.WatchdogMode
import com.neuron.ai.core.schedule.WatchdogMonitor
import com.neuron.ai.core.web.PageFetcher
import com.neuron.ai.data.db.WatchdogDao
import com.neuron.ai.data.db.WatchdogEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Manages live Web / GitHub Release / Price Drop Watchdogs (#18):
 * persists monitors in Room, schedules periodic WorkManager checks,
 * computes normalized SHA-256 + content diff summaries, and only notifies
 * when real changes happen.
 */
class WatchdogManager(
    private val context: Context,
    private val dao: WatchdogDao,
    private val pageFetcher: PageFetcher,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null
) {
    val monitors: Flow<List<WatchdogMonitor>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    suspend fun getById(id: String): WatchdogMonitor? = withContext(dispatchers.io) {
        dao.getById(id)?.toDomain()
    }

    suspend fun create(
        title: String,
        targetUrl: String,
        mode: WatchdogMode = WatchdogMode.WEB_DIFF,
        targetThreshold: Double? = null,
        intervalMinutes: Int = 60
    ): WatchdogMonitor = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        val normalizedUrl = normalizeTargetUrl(targetUrl, mode)
        val clampedInterval = intervalMinutes.coerceAtLeast(15)
        val entity = WatchdogEntity(
            id = "wd-" + UUID.randomUUID().toString().take(8),
            title = title.trim().ifBlank { normalizedUrl },
            targetUrl = normalizedUrl,
            mode = mode.name,
            targetThreshold = targetThreshold,
            intervalMinutes = clampedInterval,
            enabled = true,
            lastSnapshotHash = null,
            lastSnapshotText = null,
            lastCheckedAtEpochMs = null,
            lastChangedAtEpochMs = null,
            lastDiffSummary = "Pending initial check",
            createdAtEpochMs = now
        )
        dao.upsert(entity)
        enqueuePeriodicWork(entity.id, clampedInterval)
        entity.toDomain()
    }

    suspend fun toggle(id: String, enabled: Boolean) = withContext(dispatchers.io) {
        val existing = dao.getById(id) ?: return@withContext
        dao.upsert(existing.copy(enabled = enabled))
        if (enabled) enqueuePeriodicWork(id, existing.intervalMinutes)
        else cancelWork(id)
    }

    suspend fun delete(id: String) = withContext(dispatchers.io) {
        cancelWork(id)
        dao.delete(id)
    }

    /**
     * Fetches the live target URL, compares normalized snapshot hash against
     * the saved baseline, updates Room, and returns [WatchdogCheckResult].
     */
    suspend fun checkNow(id: String): WatchdogCheckResult? = withContext(dispatchers.io) {
        val entity = dao.getById(id) ?: return@withContext null
        val monitor = entity.toDomain()
        val fetched = runCatching { pageFetcher.fetch(monitor.targetUrl) }.getOrNull()
        val now = System.currentTimeMillis()
        if (fetched == null || fetched.text.isBlank()) {
            dao.upsert(
                entity.copy(
                    lastCheckedAtEpochMs = now,
                    lastDiffSummary = "Fetch failed (offline or blocked)"
                )
            )
            return@withContext null
        }

        val result = WatchdogDiff.evaluate(monitor, fetched.text)
        dao.upsert(
            entity.copy(
                lastSnapshotHash = result.newHash,
                lastSnapshotText = result.normalizedText,
                lastCheckedAtEpochMs = now,
                lastChangedAtEpochMs = if (result.changed) now else entity.lastChangedAtEpochMs,
                lastDiffSummary = result.summary
            )
        )
        logger?.d("Watchdog", "Checked ${monitor.title}: changed=${result.changed}, notify=${result.shouldNotify}")
        result
    }

    private fun enqueuePeriodicWork(watchdogId: String, intervalMinutes: Int) {
        val req = PeriodicWorkRequestBuilder<WatchdogWorker>(
            intervalMinutes.toLong().coerceAtLeast(15L),
            TimeUnit.MINUTES
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInputData(workDataOf(WatchdogWorker.KEY_WATCHDOG_ID to watchdogId))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "neuron-watchdog-$watchdogId",
            ExistingPeriodicWorkPolicy.UPDATE,
            req
        )
    }

    private fun cancelWork(watchdogId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("neuron-watchdog-$watchdogId")
    }

    companion object {
        fun normalizeTargetUrl(raw: String, mode: WatchdogMode): String {
            val trimmed = raw.trim()
            if (mode == WatchdogMode.GITHUB_RELEASE && !trimmed.startsWith("http", ignoreCase = true)) {
                val repo = trimmed.trim('/')
                return "https://github.com/$repo/releases"
            }
            return if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }
    }

    private fun WatchdogEntity.toDomain(): WatchdogMonitor = WatchdogMonitor(
        id = id,
        title = title,
        targetUrl = targetUrl,
        mode = runCatching { WatchdogMode.valueOf(mode) }.getOrDefault(WatchdogMode.WEB_DIFF),
        targetThreshold = targetThreshold,
        intervalMinutes = intervalMinutes,
        enabled = enabled,
        lastSnapshotHash = lastSnapshotHash,
        lastSnapshotText = lastSnapshotText,
        lastCheckedAtEpochMs = lastCheckedAtEpochMs,
        lastChangedAtEpochMs = lastChangedAtEpochMs,
        lastDiffSummary = lastDiffSummary,
        createdAtEpochMs = createdAtEpochMs
    )
}
