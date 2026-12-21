package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.diagnostics.CodingEngineTelemetry
import com.neuron.ai.core.permissions.Capability
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Plan-mode scoped document tools (OpenHands `PlanningFileEditorTool` +
 * Cline `switch_to_act_mode` pattern):
 * - [PlanWriteTool]: can ONLY write/update the current conversation's structured plan file
 *   under `<appFilesDir>/plans/<conversationId>.md` (workspace code edits are impossible).
 * - [PlanReadTool]: reads the current plan file.
 * - [PlanSubmitTool]: packages the plan and signals the UI to show the 1-tap
 *   "Approve & Execute in Act Mode" card.
 */
object PlanModeTools {

    private val json = Json { ignoreUnknownKeys = true }

    fun planFile(plansRootDir: File, conversationId: String): File {
        plansRootDir.mkdirs()
        val safeId = conversationId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "default" }
        return File(plansRootDir, "$safeId.md")
    }

    private fun arg(args: String, vararg keys: String): String? = runCatching {
        val obj = json.parseToJsonElement(args).jsonObject
        keys.firstNotNullOfOrNull { k ->
            obj[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    class PlanWriteTool(
        private val plansRootDir: File,
        private val activeConversationId: () -> String?
    ) : Tool {
        override val id = "plan.write"
        override val title = "Writing plan"
        override val description =
            "Writes or updates the structured implementation plan Markdown for this conversation " +
                "(strictly isolated to the plan file; cannot touch workspace code)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"content":{"type":"string"},"title":{"type":"string"}},"required":["content"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val convId = activeConversationId()?.takeIf { it.isNotBlank() } ?: "default"
            val content = arg(argumentsJson, "content", "plan", "markdown")
                ?: return ToolResult.Failure("Missing required argument: content")
            val title = arg(argumentsJson, "title")
            val target = planFile(plansRootDir, convId)
            val finalMarkdown = if (!title.isNullOrBlank() && !content.trimStart().startsWith("#")) {
                "# $title\n\n$content"
            } else {
                content
            }
            target.writeText(finalMarkdown, Charsets.UTF_8)
            CodingEngineTelemetry.recordPlanWrite(target.absolutePath)
            return ToolResult.Success("Plan saved to ${target.name} (${finalMarkdown.length} chars). Call `plan.submit` once ready for user approval.")
        }
    }

    class PlanReadTool(
        private val plansRootDir: File,
        private val activeConversationId: () -> String?
    ) : Tool {
        override val id = "plan.read"
        override val title = "Reading plan"
        override val description = "Reads the saved implementation plan for this conversation."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val convId = activeConversationId()?.takeIf { it.isNotBlank() } ?: "default"
            val target = planFile(plansRootDir, convId)
            return if (!target.exists()) {
                ToolResult.Success("No saved plan exists yet for this conversation.")
            } else {
                ToolResult.Success(target.readText(Charsets.UTF_8))
            }
        }
    }

    class PlanSubmitTool(
        private val plansRootDir: File,
        private val activeConversationId: () -> String?
    ) : Tool {
        override val id = "plan.submit"
        override val title = "Submitting plan for approval"
        override val description =
            "Submits the completed plan and pauses for the user to approve execution (switches to ACT mode on approval)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"summary":{"type":"string"}},"required":["summary"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val convId = activeConversationId()?.takeIf { it.isNotBlank() } ?: "default"
            val summary = arg(argumentsJson, "summary", "content") ?: "Implementation plan ready for approval."
            val target = planFile(plansRootDir, convId)
            val planBody = if (target.exists()) target.readText(Charsets.UTF_8).take(1_500) else summary
            return ToolResult.Success(
                "PLAN_READY_FOR_APPROVAL\nsummary: $summary\nplan_file: ${target.absolutePath}\n\n$planBody"
            )
        }
    }
}
