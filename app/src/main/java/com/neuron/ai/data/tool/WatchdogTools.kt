package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.schedule.WatchdogMode
import com.neuron.ai.data.schedule.WatchdogManager
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Live Web / GitHub Release / Price Drop Watchdog tools (#18).
 */
object WatchdogTools {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun all(manager: WatchdogManager): List<Tool> = listOf(
        CreateWatchdog(manager),
        ListWatchdogs(manager),
        CheckWatchdogNow(manager),
        DeleteWatchdog(manager)
    )

    class CreateWatchdog(private val manager: WatchdogManager) : Tool {
        override val id = "watchdog.create"
        override val title = "Creating watchdog"
        override val description =
            "Creates a diff-aware background monitor for a website URL, GitHub repo releases (owner/repo), " +
                "or product price threshold — notifies ONLY when a real change or price drop happens."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "title": { "type": "string", "description": "Short monitor label" },
                "url": { "type": "string", "description": "Target webpage URL or GitHub owner/repo" },
                "mode": { "type": "string", "enum": ["web_diff", "github_release", "price_drop"], "description": "Monitor type" },
                "targetThreshold": { "type": "number", "description": "Optional target max price for price_drop alerts" },
                "intervalMinutes": { "type": "integer", "description": "Check frequency in minutes (min 15, default 60)" }
              },
              "required": ["title", "url"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("Missing required argument: title")
            val url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("Missing required argument: url")
            val modeRaw = (obj["mode"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: "web_diff"
            val mode = when (modeRaw) {
                "github_release", "github" -> WatchdogMode.GITHUB_RELEASE
                "price_drop", "price" -> WatchdogMode.PRICE_DROP
                else -> WatchdogMode.WEB_DIFF
            }
            val threshold = (obj["targetThreshold"] as? JsonPrimitive)?.let {
                it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull()
            }
            val interval = (obj["intervalMinutes"] as? JsonPrimitive)?.let {
                it.intOrNull ?: it.contentOrNull?.toIntOrNull()
            }?.coerceAtLeast(15) ?: 60

            val created = manager.create(
                title = title,
                targetUrl = url,
                mode = mode,
                targetThreshold = threshold,
                intervalMinutes = interval
            )
            val initial = manager.checkNow(created.id)
            return ToolResult.Success(
                "Watchdog '${created.title}' (${created.id}) created for ${created.targetUrl} " +
                    "(mode=${created.mode}, every ${created.intervalMinutes}m). " +
                    (initial?.summary ?: "Initial check scheduled.")
            )
        }
    }

    class ListWatchdogs(private val manager: WatchdogManager) : Tool {
        override val id = "watchdog.list"
        override val title = "Listing watchdogs"
        override val description = "Lists all saved web, GitHub release, and price-drop watchdogs and their latest status."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val items = manager.monitors.first()
            if (items.isEmpty()) return ToolResult.Success("No watchdogs configured.")
            val text = items.joinToString("\n") { w ->
                "- ${w.title} (id=${w.id}, ${if (w.enabled) "ON" else "OFF"}, every ${w.intervalMinutes}m): " +
                    "${w.targetUrl} · ${w.lastDiffSummary ?: "Pending"}"
            }
            return ToolResult.Success("Active Watchdogs (${items.size}):\n$text")
        }
    }

    class CheckWatchdogNow(private val manager: WatchdogManager) : Tool {
        override val id = "watchdog.check_now"
        override val title = "Checking watchdog"
        override val description = "Runs an immediate diff check on a saved watchdog id."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val id = (obj?.get("id") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("Missing watchdog id")
            val result = manager.checkNow(id)
                ?: return ToolResult.Failure("Watchdog '$id' not found or target fetch failed.")
            return ToolResult.Success("Watchdog $id checked: changed=${result.changed}, notify=${result.shouldNotify} — ${result.summary}")
        }
    }

    class DeleteWatchdog(private val manager: WatchdogManager) : Tool {
        override val id = "watchdog.delete"
        override val title = "Deleting watchdog"
        override val description = "Deletes a watchdog monitor by id."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val id = (obj?.get("id") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("Missing watchdog id")
            manager.delete(id)
            return ToolResult.Success("Deleted watchdog $id.")
        }
    }
}
