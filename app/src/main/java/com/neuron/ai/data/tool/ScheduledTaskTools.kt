package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.schedule.ScheduleKind
import com.neuron.ai.data.schedule.ScheduledTaskManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Scheduling tools so the AI can schedule one-shot or recurring background workers
 * right from chat (and render clear timeline cards showing what was scheduled).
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
        DeleteSchedule(manager)
    )

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }

    class CreateSchedule(
        private val manager: ScheduledTaskManager,
        private val activeConversationProvider: () -> String?,
        private val defaultModelProvider: () -> Pair<String?, String?>
    ) : Tool {
        override val id = "schedule.create"
        override val title = "Scheduling task"
        override val description =
            "Schedules an autonomous background AI task or recurring worker via WorkManager. " +
                "Runs the prompt on schedule, saves output into a chat, and notifies the user."
        override val requiredCapabilities = setOf(Capability.NOTIFICATIONS)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"title":{"type":"string","description":"Short task title"},"prompt":{"type":"string","description":"Full instruction the AI worker will execute"},"kind":{"type":"string","enum":["once","interval"],"description":"'interval' for recurring, 'once' for one-time delay"},"intervalMinutes":{"type":"integer","description":"Interval or delay in minutes (recurring minimum is 15)"}},"required":["title","prompt"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val title = str(obj, "title") ?: return ToolResult.Failure("Missing schedule title.")
            val prompt = str(obj, "prompt") ?: return ToolResult.Failure("Missing worker prompt.")
            val kindStr = str(obj, "kind")?.lowercase()
            val kind = if (kindStr == "once") ScheduleKind.ONCE else ScheduleKind.INTERVAL
            val mins = (obj["intervalMinutes"] as? JsonPrimitive)?.content?.toLongOrNull()
                ?: (obj["delayMinutes"] as? JsonPrimitive)?.content?.toLongOrNull()
                ?: 60L

            val (providerId, modelId) = defaultModelProvider()
            val task = manager.createTask(
                title = title,
                prompt = prompt,
                scheduleKind = kind,
                intervalMinutes = mins,
                providerId = providerId,
                modelId = modelId,
                conversationId = activeConversationProvider()
            )
            val cadence = if (task.scheduleKind == ScheduleKind.ONCE) {
                "Once in ${task.intervalMinutes} min"
            } else {
                "Every ${task.intervalMinutes} min"
            }
            return ToolResult.Success("Scheduled '${task.title}' ($cadence). Worker active.")
        }
    }

    class ListSchedules(private val manager: ScheduledTaskManager) : Tool {
        override val id = "schedule.list"
        override val title = "Checking schedules"
        override val description = "Lists all scheduled background AI workers and their latest run status."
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
                    val cadence = if (t.scheduleKind == ScheduleKind.ONCE) "Once (${t.intervalMinutes}m)" else "Every ${t.intervalMinutes}m"
                    val last = t.lastRunSummary?.let { "\n  Last result: $it" }.orEmpty()
                    "${t.title} [$state · $cadence · ${t.lastRunStatus.name}]\n  Prompt: ${t.prompt}$last"
                }
            )
        }
    }

    class UpdateSchedule(private val manager: ScheduledTaskManager) : Tool {
        override val id = "schedule.update"
        override val title = "Updating schedule"
        override val description = "Updates a scheduled task (pause/resume, change interval or prompt) by id or title."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"task":{"type":"string","description":"Task id or title"},"title":{"type":"string"},"prompt":{"type":"string"},"intervalMinutes":{"type":"integer"},"enabled":{"type":"boolean"}},"required":["task"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val key = str(obj, "task") ?: str(obj, "id") ?: str(obj, "title")
                ?: return ToolResult.Failure("Missing task id or title.")
            val existing = manager.findByIdOrTitle(key)
                ?: return ToolResult.Failure("Scheduled task '$key' not found.")
            val mins = (obj["intervalMinutes"] as? JsonPrimitive)?.content?.toLongOrNull()
            val enabled = (obj["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()

            val updated = manager.updateTask(
                id = existing.id,
                title = str(obj, "title"),
                prompt = str(obj, "prompt"),
                intervalMinutes = mins,
                enabled = enabled
            ) ?: return ToolResult.Failure("Failed updating schedule.")

            val state = if (updated.enabled) "Active (every ${updated.intervalMinutes}m)" else "Paused"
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
