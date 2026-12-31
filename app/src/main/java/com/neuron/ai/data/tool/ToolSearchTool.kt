package com.neuron.ai.data.tool

import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolDiscoveryEngine
import com.neuron.ai.core.agent.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Dynamic on-demand Tool Discovery tool (`tool.search`).
 * Searches all registered tools by intent/keyword/category/name, returns concise
 * usage details, and emits `UNLOCKED_TOOLS:...` so [com.neuron.ai.data.agent.ToolUsingAgent]
 * immediately loads full schemas for the next step.
 */
class ToolSearchTool(
    private val toolsProvider: suspend () -> List<Tool>
) : Tool {

    override val id: String = ToolDiscoveryEngine.TOOL_SEARCH_ID
    override val title: String = "Finding tools"
    override val description: String =
        "Search and dynamically unlock specialized Neuron tools on demand (browser automation, " +
            "localhost server, Gmail/Drive/Docs/Sheets/Slides/Calendar, GitHub, ADB & device control, " +
            "PDF/DOCX/XLSX Doc Studio, flashcards & quizzes, cron schedules, watchdog monitors, " +
            "memory & chat history search, image/video analysis, code patching/build/test, agent teams, " +
            "knowledge RAG, MCP tools). Matching tools unlock immediately for your next step."
    override val requiredCapabilities: Set<Capability> = emptySet()
    override val parametersSchemaJson: String = """
        {
          "type": "object",
          "properties": {
            "query": {
              "type": "string",
              "description": "Natural-language task or keywords describing the tool needed (e.g. 'send gmail email', 'browser click button', 'adb logcat', 'create excel spreadsheet', 'flashcards', 'search old chats')."
            },
            "category": {
              "type": "string",
              "description": "Optional domain filter: browser, web, files, code, terminal, google, github, adb, device, docs, study, memory, history, schedule, watchdog, media, ui, team, rag, skills, mcp, all."
            },
            "names": {
              "type": "array",
              "items": { "type": "string" },
              "description": "Optional exact tool IDs or prefixes to unlock directly (e.g. [\"google.gmail.send\", \"browser.open\"])."
            },
            "limit": {
              "type": "integer",
              "description": "Maximum tools to unlock (1-16, default 8)."
            }
          },
          "required": ["query"]
        }
    """.trimIndent()
    override val riskLevel: RiskLevel = RiskLevel.SAFE
    override val timeoutMs: Long = 10_000L

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching {
            json.parseToJsonElement(argumentsJson) as? JsonObject
        }.getOrNull() ?: JsonObject(emptyMap())

        val query = (obj["query"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val category = (obj["category"] as? JsonPrimitive)?.contentOrNull?.trim()
        val names = (obj["names"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .orEmpty()
        val limit = (obj["limit"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 8

        val allTools = runCatching { toolsProvider() }.getOrDefault(emptyList())
        if (allTools.isEmpty()) {
            return ToolResult.Failure("No tools are currently registered in the runtime.")
        }

        val effectiveQuery = if (query.isBlank() && names.isNotEmpty()) {
            names.joinToString(" ")
        } else {
            query
        }

        val result = ToolDiscoveryEngine.search(
            query = effectiveQuery,
            category = category,
            explicitNames = names,
            tools = allTools,
            limit = limit
        )

        if (result.matches.isEmpty()) {
            val cats = result.categoryCounts.entries.joinToString(", ") { "${it.key} (${it.value})" }
            return ToolResult.Success(
                "No tools matched query=\"$effectiveQuery\"" +
                    (category?.let { " category=\"$it\"" } ?: "") +
                    ".\nAvailable categories (${result.totalCatalogSize} total tools): $cats.\n" +
                    "Try a broader keyword or pass `category`."
            )
        }

        val allIdsMap = allTools.associateBy { it.id }
        val baseIds = result.matches.map { it.tool.id }
        val unlockedIds = (baseIds + baseIds.flatMap { ToolDiscoveryEngine.atomicBundleFor(it) })
            .filter { it in allIdsMap }
            .distinct()
        val body = buildString {
            if (result.isCatalogOverview) {
                val cats = result.categoryCounts.entries.joinToString(", ") { "${it.key} (${it.value})" }
                append("Catalog overview (${result.totalCatalogSize} total tools across categories: $cats).\n")
                append("Unlocked ${unlockedIds.size} representative tool(s):\n")
            } else {
                append("Found and unlocked ${unlockedIds.size} tool(s) [slot budget: up to ${ToolDiscoveryEngine.MAX_UNLOCKED_TOOLS}]")
                if (effectiveQuery.isNotBlank()) append(" for \"$effectiveQuery\"")
                append(":\n")
            }
            result.matches.forEach { m ->
                val paramsText = if (m.paramNames.isEmpty()) {
                    "no params"
                } else {
                    m.paramNames.joinToString(", ") { p ->
                        if (p in m.requiredParams) "$p*" else p
                    }
                }
                val wireAlias = m.tool.id.replace('.', '_')
                val aliasNote = if (wireAlias != m.tool.id) " (wire: $wireAlias)" else ""
                append("• ${m.tool.id}$aliasNote [${m.category}] — ${m.tool.title}: ${m.tool.description.take(140)}")
                append(" (params: $paramsText)\n")
            }
            val companionOnly = unlockedIds.filterNot { id -> result.matches.any { it.tool.id == id } }
            if (companionOnly.isNotEmpty()) {
                append("Co-unlocked companion workflow tools: ${companionOnly.joinToString(", ")}\n")
            }
            if (result.isCatalogOverview) {
                append("\nCall `tool.search` with a specific `category` or keyword query to load a full domain.\n")
            } else {
                append("\nFull schemas for all ${unlockedIds.size} unlocked tools are loaded — call them directly on your next step.\n")
            }
            append("${ToolDiscoveryEngine.UNLOCKED_MARKER_PREFIX}${unlockedIds.joinToString(",")}")
        }
        return ToolResult.Success(body)
    }
}
