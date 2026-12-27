package com.neuron.ai.data.schedule

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.neuron.ai.NeuronApplication
import com.neuron.ai.core.schedule.WatchdogCheckOutcome
import com.neuron.ai.data.agent.AgentRunService

/**
 * Background WorkManager worker running periodic Watchdog checks (#18)
 * and notifying the user ONLY when a meaningful content/release/price change occurs.
 */
class WatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val watchdogId = inputData.getString(KEY_WATCHDOG_ID) ?: return Result.failure()
        val container = (applicationContext as? NeuronApplication)?.container ?: return Result.failure()
        val manager = container.watchdogManager
        val monitor = manager.getById(watchdogId) ?: return Result.success()
        if (!monitor.enabled) return Result.success()

        return when (val outcome = manager.checkDetailed(watchdogId, requireEnabled = true)) {
            is WatchdogCheckOutcome.Checked -> {
                val result = outcome.result
                if (result.changed && result.shouldNotify) {
                    AgentRunService.notifyTaskCompleted(
                        context = applicationContext,
                        conversationId = "watchdog-${monitor.id}",
                        userPrompt = "Watchdog alert: ${monitor.title}",
                        assistantReply = "${monitor.title} changed: ${result.summary}\nSource: ${monitor.targetUrl}",
                        errorMessage = null,
                        provider = null,
                        modelId = null,
                        settingsRepository = container.settingsRepository
                    )
                }
                Result.success()
            }
            WatchdogCheckOutcome.SkippedOrDeleted -> Result.success()
            is WatchdogCheckOutcome.PermanentError -> Result.failure()
            WatchdogCheckOutcome.TransientError -> if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val KEY_WATCHDOG_ID = "watchdog_id"
    }
}
