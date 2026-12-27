package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.schedule.ScheduleKind
import com.neuron.ai.data.schedule.ScheduledTaskManager
import com.neuron.ai.data.schedule.ScheduledTaskWorker
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.text.DateFormat
import java.util.Date

/**
 * Advanced AI scheduling tools: empowers the model to create/manage one-shot,
 * interval, and daily workers, trigger workers immediately, inspect worker run
 * history & telemetry, and dispatch asynchronous self-requests across all app tools.
 */
object ScheduledTaskTools {

    private val json = Json { ignoreUnknownKeys = true }

    fun all(
        manager: ScheduledTaskManager,
        activeConversationProvider: () -> String? = { null },
        defaultModelProvider: () -> Pair<String?, String?> = { null to null }
    ): List<Tool> = listOf(
        CreateSchedule(manager, activeConversationProvider, defaultModelProvider),
        ListSchedules(manager),
        UpdateSchedule(manager),
        RunNowSchedule(manager),
        SendSelfRequest(manager, activeConversationProvider, defaultModelProvider),
        ScheduleHistory(manager),
        DeleteSchedule(manager)
    )

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }

    private fun longVal(obj: JsonObject, key: String): Long? =
        (obj[key] as? JsonPrimitive)?.content?.toLongOrNull()

    private fun intVal(obj: JsonObject, key: String): Int? =
        (obj[key] as? JsonPrimitive)?.content?.toIntOrNull()

    private fun boolVal(obj: JsonObject, key: String): Boolean? =
        (obj[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()

    class CreateSchedule(
        private val manager: ScheduledTaskManager,
        private val activeConversationProvider: () -> String?,
        private val defaultModelProvider: () -> Pair<String?, String?>
    ) : Tool {
        override val id = "schedule.create"
        override val title = "Scheduling AI worker"
        override val description =
            "Creates an autonomous background AI worker via WorkManager with full app tool access. " +
                "Supports 'interval' (recurring every N>=15m), 'daily' (every day at HH:mm atTime), " +
                "and 'once' (delayMinutes or sub-minute delaySeconds), plus maxRuns, constraints, and immediate runNow."
        override val requiredCapabilities = setOf(Capability.NOTIFICATIONS)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"title":{"type":"string","description":"Short worker title"},"prompt":{"type":"string","description":"Full autonomous instruction the AI worker will execute"},"kind":{"type":"string","enum":["once","interval","daily"],"description":"'interval' for recurring, 'daily' for daily at HH:mm, 'once' for one-time delayed execution"},"intervalMinutes":{"type":"integer","description":"Interval or delay in minutes (recurring minimum is 15)"},"delaySeconds":{"type":"integer","description":"Optional sub-minute delay in seconds for 'once' triggers"},"atTime":{"type":"string","description":"24h local time HH:mm for 'daily' schedules, e.g. '08:30'"},"maxRuns":{"type":"integer","description":"Optional max number of runs before auto-pausing"},"notifyOnComplete":{"type":"boolean"},"requireNetwork":{"type":"boolean"},"requireCharging":{"type":"boolean"},"useCurrentChat":{"type":"boolean","description":"Run in active chat (default true) or a dedicated worker chat (false)"},"runNow":{"type":"boolean","description":"Trigger an immediate first run right now in addition to the schedule"}},"required":["title","prompt"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val title = str(obj, "title") ?: return ToolResult.Failure("Missing schedule title.")
            val prompt = str(obj, "prompt") ?: return ToolResult.Failure("Missing worker prompt.")
            val kindStr = str(obj, "kind")?.lowercase()
            val atTime = str(obj, "atTime") ?: str(obj, "dailyTime")
            val kind = when {
                kindStr == "daily" || (kindStr == null && atTime != null) -> ScheduleKind.DAILY
                kindStr == "once" -> ScheduleKind.ONCE
                else -> ScheduleKind.INTERVAL
            }
            if (kind == ScheduleKind.DAILY && atTime != null && ScheduledTaskManager.parseDailyTime(atTime) == null) {
                return ToolResult.Failure("Invalid atTime '$atTime'. Use 24-hour HH:mm format like '08:30'.")
            }

            val mins = longVal(obj, "intervalMinutes") ?: longVal(obj, "delayMinutes") ?: 60L
            val delaySec = longVal(obj, "delaySeconds")
            val maxRuns = intVal(obj, "maxRuns")
            val notifyOnComplete = boolVal(obj, "notifyOnComplete") ?: true
            val requireNetwork = boolVal(obj, "requireNetwork") ?: true
            val requireCharging = boolVal(obj, "requireCharging") ?: false
            val useCurrentChat = boolVal(obj, "useCurrentChat") ?: true
            val runNow = boolVal(obj, "runNow") ?: false

            val ambientDepth = coroutineContext[ScheduledTaskManager.WorkerChainDepthElement]?.depth
            if (ambientDepth != null && ambientDepth >= ScheduledTaskWorker.MAX_CHAIN_DEPTH) {
                return ToolResult.Failure("Blocked: exceeded max worker chain depth (${ScheduledTaskWorker.MAX_CHAIN_DEPTH}).")
            }
            val (providerId, modelId) = defaultModelProvider()
            val task = manager.createTask(
                title = title,
                prompt = prompt,
                scheduleKind = kind,
                intervalMinutes = mins,
                providerId = providerId,
                modelId = modelId,
                conversationId = if (useCurrentChat) activeConversationProvider() else null,
                dailyTimeHhMm = atTime,
                delaySeconds = delaySec,
                maxRuns = maxRuns,
                notifyOnComplete = notifyOnComplete,
                requireNetwork = requireNetwork,
                requireCharging = requireCharging
            )
            if (runNow) {
                manager.runNow(task.id)
            }
            val cadence = when (task.scheduleKind) {
                ScheduleKind.DAILY -> "Daily at ${task.dailyTimeHhMm ?: "09:00"}"
                ScheduleKind.ONCE -> task.delaySeconds?.let { "Once in ${it}s" } ?: "Once in ${task.intervalMinutes} min"
                ScheduleKind.INTERVAL -> "Every ${task.intervalMinutes} min"
            }
            val maxSuffix = task.maxRuns?.let { " · max $it runs" }.orEmpty()
            val nowSuffix = if (runNow) " (also triggered right now)" else ""
            return ToolResult.Success("Scheduled worker '${task.title}' (id=${task.id}, $cadence$maxSuffix).$nowSuffix")
        }
    }

    class SendSelfRequest(
        private val manager: ScheduledTaskManager,
        private val activeConversationProvider: () -> String?,
        private val defaultModelProvider: () -> Pair<String?, String?>
    ) : Tool {
        override val id = "schedule.send_self"
        override val title = "Dispatching self-request"
        override val description =
            "Sends an autonomous background request to Neuron AI itself (immediately or after delaySeconds), " +
                "allowing the model to trigger async multi-step follow-ups, chained workflows, or delayed checks with full tools."
        override val requiredCapabilities = setOf(Capability.NOTIFICATIONS)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"title":{"type":"string","description":"Short label for the autonomous request"},"prompt":{"type":"string","description":"Self-instruction Neuron AI will execute asynchronously"},"delaySeconds":{"type":"integer","description":"Delay before running in seconds (0 = immediate)"},"useCurrentChat":{"type":"boolean","description":"Deliver output into this chat (default true) or a dedicated worker chat (false)"},"notifyOnComplete":{"type":"boolean"}},"required":["prompt"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val prompt = str(obj, "prompt") ?: return ToolResult.Failure("Missing self-request prompt.")
            val title = str(obj, "title") ?: "AI Autonomous Task"
            val delaySec = (longVal(obj, "delaySeconds") ?: 0L).coerceIn(0L, 86_400L)
            val useCurrentChat = boolVal(obj, "useCurrentChat") ?: true
            val notify = boolVal(obj, "notifyOnComplete") ?: true
            val ambientDepth = coroutineContext[ScheduledTaskManager.WorkerChainDepthElement]?.depth
            if (ambientDepth != null && ambientDepth >= ScheduledTaskWorker.MAX_CHAIN_DEPTH) {
                return ToolResult.Failure("Blocked: exceeded max worker chain depth (${ScheduledTaskWorker.MAX_CHAIN_DEPTH}).")
            }
            val (providerId, modelId) = defaultModelProvider()
            val task = manager.triggerSelfRequest(
                title = title,
                prompt = prompt,
                delaySeconds = delaySec,
                conversationId = if (useCurrentChat) activeConversationProvider() else null,
                providerId = providerId,
                modelId = modelId,
                notifyOnComplete = notify
            )
            val timing = if (delaySec == 0L) "immediately" else "in ${delaySec}s"
            return ToolResult.Success("Dispatched AI self-request '${task.title}' (id=${task.id}) to execute $timing.")
        }
    }

    class RunNowSchedule(private val manager: ScheduledTaskManager) : Tool {
        override val id = "schedule.run_now"
        override val title = "Running worker now"
        override val description = "Triggers an existing scheduled AI worker immediately on demand by id or title."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"task":{"type":"string","description":"Task id or title"}},"required":["task"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val key = str(obj, "task") ?: str(obj, "id") ?: str(obj, "title")
                ?: return ToolResult.Failure("Missing task id or title.")
            val ambientDepth = coroutineContext[ScheduledTaskManager.WorkerChainDepthElement]?.depth
            if (ambientDepth != null && ambientDepth >= ScheduledTaskWorker.MAX_CHAIN_DEPTH) {
                return ToolResult.Failure("Blocked: exceeded max worker chain depth (${ScheduledTaskWorker.MAX_CHAIN_DEPTH}).")
            }
            val existing = manager.findByIdOrTitle(key)
                ?: return ToolResult.Failure("Scheduled task '$key' not found.")
            manager.runNow(existing.id, chainDepth = (ambientDepth ?: 0) + if (ambientDepth != null) 1 else 0)
            return ToolResult.Success("Triggered worker '${existing.title}' (id=${existing.id}) immediately.")
        }
    }

    class ListSchedules(private val manager: ScheduledTaskManager) : Tool {
        override val id = "schedule.list"
        override val title = "Checking schedules"
        override val description = "Lists all scheduled background AI workers with cadence, run counts, tools used, and status."
        override val requiredCapabilities = emptySet<Capability>()
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val list = manager.listTasks()
            if (list.isEmpty()) {
                return ToolResult.Success("No scheduled tasks configured yet.")
            }
            return ToolResult.Success(
                list.joinToString("\n\n") { t ->
                    val state = if (t.enabled) "Active" else "Paused"
                    val cadence = when (t.scheduleKind) {
                        ScheduleKind.DAILY -> "Daily ${t.dailyTimeHhMm ?: "09:00"}"
                        ScheduleKind.ONCE -> t.delaySeconds?.let { "Once (${it}s)" } ?: "Once (${t.intervalMinutes}m)"
                        ScheduleKind.INTERVAL -> "Every ${t.intervalMinutes}m"
                    }
                    val runs = t.maxRuns?.let { "${t.runCount}/$it" } ?: "${t.runCount}"
                    val tools = if (t.lastToolsUsed.isNotEmpty()) "\n  Tools used: ${t.lastToolsUsed.joinToString(", ")}" else ""
                    val last = t.lastRunSummary?.let { "\n  Last result: $it" }.orEmpty()
                    "${t.title} (id=${t.id}) [$state · $cadence · ${t.lastRunStatus.name} · runs=$runs]\n  Prompt: ${t.prompt}$tools$last"
                }
            )
        }
    }

    class ScheduleHistory(private val manager: ScheduledTaskManager) : Tool {
        override val id = "schedule.history"
        override val title = "Reading worker history"
        override val description = "Inspects recent execution history logs (status, duration, tools used, summaries) for a scheduled worker or all workers."
        override val requiredCapabilities = emptySet<Capability>()
        override val parametersSchemaJson =
            """{"type":"object","properties":{"task":{"type":"string","description":"Optional task id or title (omit for all)"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val key = obj?.let { str(it, "task") ?: str(it, "id") ?: str(it, "title") }
            val targets = if (key != null) {
                listOfNotNull(manager.findByIdOrTitle(key))
            } else {
                manager.listTasks()
            }
            if (targets.isEmpty()) {
                return ToolResult.Failure(if (key != null) "Scheduled task '$key' not found." else "No scheduled tasks found.")
            }
            val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            val lines = targets.joinToString("\n\n") { t ->
                if (t.recentLogs.isEmpty()) {
                    "${t.title}: No runs recorded yet."
                } else {
                    val entries = t.recentLogs.reversed().joinToString("\n") { rec ->
                        val tools = if (rec.toolsUsed.isNotEmpty()) " [tools: ${rec.toolsUsed.joinToString(", ")}]" else ""
                        "  - ${df.format(Date(rec.atEpochMs))} · ${rec.status.name} · ${rec.durationMs}ms$tools: ${rec.summary ?: "done"}"
                    }
                    "${t.title} (${t.runCount} total runs):\n$entries"
                }
            }
            return ToolResult.Success(lines)
        }
    }

    class UpdateSchedule(private val manager: ScheduledTaskManager) : Tool {
        override val id = "schedule.update"
        override val title = "Updating schedule"
        override val description = "Updates a scheduled worker (pause/resume, prompt, interval, daily atTime, maxRuns, notifications) by id or title."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"task":{"type":"string","description":"Task id or title"},"title":{"type":"string"},"prompt":{"type":"string"},"intervalMinutes":{"type":"integer"},"atTime":{"type":"string"},"maxRuns":{"type":"integer"},"enabled":{"type":"boolean"},"notifyOnComplete":{"type":"boolean"}},"required":["task"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val key = str(obj, "task") ?: str(obj, "id") ?: str(obj, "title")
                ?: return ToolResult.Failure("Missing task id or title.")
            val existing = manager.findByIdOrTitle(key)
                ?: return ToolResult.Failure("Scheduled task '$key' not found.")
            val atTime = str(obj, "atTime") ?: str(obj, "dailyTime")
            if (atTime != null && ScheduledTaskManager.parseDailyTime(atTime) == null) {
                return ToolResult.Failure("Invalid atTime '$atTime'. Use HH:mm.")
            }

            val updated = manager.updateTask(
                id = existing.id,
                title = str(obj, "title"),
                prompt = str(obj, "prompt"),
                scheduleKind = if (atTime != null) ScheduleKind.DAILY else null,
                intervalMinutes = longVal(obj, "intervalMinutes"),
                enabled = boolVal(obj, "enabled"),
                dailyTimeHhMm = atTime,
                maxRuns = intVal(obj, "maxRuns"),
                notifyOnComplete = boolVal(obj, "notifyOnComplete")
            ) ?: return ToolResult.Failure("Failed updating schedule.")

            val state = if (updated.enabled) "Active" else "Paused"
            return ToolResult.Success("Updated schedule '${updated.title}' — $state.")
        }
    }

    class DeleteSchedule(private val manager: ScheduledTaskManager) : Tool {
        override val id = "schedule.delete"
        override val title = "Removing schedule"
        override val description = "Cancels and deletes a scheduled background AI worker by id or title."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"task":{"type":"string","description":"Task id or title to delete"}},"required":["task"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val key = str(obj, "task") ?: str(obj, "id") ?: str(obj, "title")
                ?: return ToolResult.Failure("Missing task id or title.")
            val existing = manager.findByIdOrTitle(key)
                ?: return ToolResult.Failure("Scheduled task '$key' not found.")
            manager.deleteTask(existing.id)
            return ToolResult.Success("Deleted scheduled task '${existing.title}'.")
        }
    }
}
