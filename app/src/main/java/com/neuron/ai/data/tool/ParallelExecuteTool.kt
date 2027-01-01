package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.AgentMode
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolExecutor
import com.neuron.ai.core.agent.ToolRegistry
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.agent.ParallelTaskScheduler
import com.neuron.ai.data.agent.ToolUsingAgent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Explicit DAG parallel execution tool (`parallel_execute`):
 * lets the AI execute multiple independent or dependency-linked tasks
 * (e.g., web search + reading project files + searching past chats +
 * dependent editing) concurrently inside a single step while emitting
 * live per-lane progress updates for the chat timeline.
 */
class ParallelExecuteTool(
    private val toolRegistry: ToolRegistry,
    private val toolExecutor: ToolExecutor,
    private val scheduler: ParallelTaskScheduler = ParallelTaskScheduler(),
    private val activeModeProvider: () -> AgentMode = { AgentMode.ACT },
    private val secretRedactor: (String) -> String = { it }
) : Tool {

    data class LiveBatchSnapshot(
        val batchTitle: String,
        val nodes: List<ParallelTaskScheduler.NodeSnapshot>
    )

    private val _liveUpdates = MutableSharedFlow<LiveBatchSnapshot>(extraBufferCapacity = 32)
    val liveUpdates = _liveUpdates.asSharedFlow()

    private val json = Json { ignoreUnknownKeys = true }

    override val id = "parallel_execute"
    override val title = "Parallel Task Execution"
    override val description =
        "Executes multiple tool tasks concurrently with optional `depends_on` DAG ordering and `{{taskId.output}}` substitution. " +
            "Independent tasks run simultaneously; dependent tasks wait for prerequisites and skip automatically if a prerequisite fails."
    override val requiredCapabilities = emptySet<Capability>()
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 120_000L
    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "title": { "type": "string", "description": "Short label for this parallel task batch" },
            "tasks": {
              "type": "array",
              "description": "Tasks to run concurrently or as a dependency DAG",
              "items": {
                "type": "object",
                "properties": {
                  "id": { "type": "string", "description": "Unique task identifier (e.g. 'web1', 'files1')" },
                  "tool": { "type": "string", "description": "Canonical tool ID to execute (e.g. 'fs_readfile', 'code_grep', 'web_read', never 'parallel_execute')" },
                  "args": {
                    "type": "object",
                    "properties": {
                      "path": { "type": "string", "description": "File or directory path if applicable" },
                      "query": { "type": "string", "description": "Search query or pattern if applicable" },
                      "command": { "type": "string", "description": "Shell command if applicable" },
                      "url": { "type": "string", "description": "Target URL if applicable" },
                      "content": { "type": "string", "description": "Text content if applicable" }
                    },
                    "additionalProperties": true,
                    "description": "JSON arguments object (or serialized JSON string) for the tool"
                  },
                  "depends_on": {
                    "type": "array",
                    "items": { "type": "string" },
                    "description": "Task IDs that must succeed before this task runs"
                  },
                  "timeout_ms": { "type": "integer", "description": "Optional per-task timeout in ms" }
                },
                "required": ["id", "tool"]
              }
            }
          },
          "required": ["tasks"]
        }
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val root = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments.")
        val batchTitle = (root["title"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotBlank() } ?: "Parallel Batch"
        val rawTasks = (root["tasks"] as? JsonArray)
            ?: return ToolResult.Failure("Missing required 'tasks' array.")
        if (rawTasks.isEmpty()) return ToolResult.Failure("'tasks' array cannot be empty.")
        if (rawTasks.size > 12) return ToolResult.Failure("At most 12 tasks supported per parallel_execute batch.")

        val availableMap = toolRegistry.tools.first().associateBy { it.id }
        val mode = activeModeProvider()
        val nodes = mutableListOf<ParallelTaskScheduler.ScheduledNode>()

        for ((idx, el) in rawTasks.withIndex()) {
            val obj = el as? JsonObject ?: return ToolResult.Failure("Task at index $idx must be an object.")
            val nodeId = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() } ?: "t${idx + 1}"
            val rawToolId = (obj["tool"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: return ToolResult.Failure("Task '$nodeId' is missing 'tool'.")
            val toolDef = availableMap[rawToolId]
                ?: availableMap[rawToolId.replace('_', '.')]
                ?: availableMap.values.firstOrNull {
                    it.id.equals(rawToolId, ignoreCase = true) ||
                        it.id.replace('.', '_').equals(rawToolId, ignoreCase = true)
                }
                ?: return ToolResult.Failure("Task '$nodeId' references unknown tool '$rawToolId'.")
            val toolId = toolDef.id
            if (toolId == id || toolId == "team.run" || toolId == "ui.ask_question") {
                return ToolResult.Failure("Tool '$toolId' is not permitted inside $id.")
            }
            if (mode == AgentMode.PLAN && toolId in ToolUsingAgent.PLAN_BLOCKED_TOOLS) {
                return ToolResult.Denied("Blocked in PLAN mode: '$toolId' cannot run inside $id while planning.")
            }
            val rawArgsEl = obj["args"]
            val argsJson = when (rawArgsEl) {
                is JsonObject -> rawArgsEl.toString()
                is JsonPrimitive -> if (rawArgsEl.isString) rawArgsEl.content else "{}"
                else -> "{}"
            }
            val deps = (obj["depends_on"] as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() }
            }.orEmpty()
            val taskTimeout = (obj["timeout_ms"] as? JsonPrimitive)?.let {
                it.longOrNull ?: it.contentOrNull?.toLongOrNull()
            }?.coerceIn(1_000L, 120_000L) ?: toolDef.timeoutMs

            nodes += ParallelTaskScheduler.ScheduledNode(
                id = nodeId,
                toolId = toolId,
                argumentsJson = argsJson,
                dependsOn = deps,
                timeoutMs = taskTimeout,
                isCacheableReadOnly = toolDef.riskLevel == RiskLevel.SAFE,
                allowParallel = toolDef.riskLevel == RiskLevel.SAFE,
                riskLevel = toolDef.riskLevel,
                label = toolDef.title
            )
        }

        val stateMap = ConcurrentHashMap<String, ParallelTaskScheduler.NodeSnapshot>()
        nodes.forEach { n ->
            stateMap[n.id] = ParallelTaskScheduler.NodeSnapshot(
                nodeId = n.id,
                toolId = n.toolId,
                label = n.label,
                status = ParallelTaskScheduler.NodeStatus.PENDING,
                dependsOn = n.dependsOn
            )
        }

        val outcomes = scheduler.executeDag(
            nodes = nodes,
            runner = { node, resolvedArgs -> toolExecutor.execute(node.toolId, resolvedArgs) },
            onStatusChanged = { snap ->
                stateMap[snap.nodeId] = snap
                _liveUpdates.tryEmit(
                    LiveBatchSnapshot(
                        batchTitle = batchTitle,
                        nodes = nodes.mapNotNull { stateMap[it.id] }
                    )
                )
            }
        )

        val anySuccess = outcomes.any { it.result is ToolResult.Success }
        val summary = buildString {
            appendLine("PARALLEL_BATCH: $batchTitle (${outcomes.count { it.result is ToolResult.Success }}/${outcomes.size} succeeded)")
            for (o in outcomes) {
                val durMs = (o.finishedAtMs - o.startedAtMs).coerceAtLeast(0L)
                val statusTag = when (o.result) {
                    is ToolResult.Success -> "DONE"
                    is ToolResult.TimedOut -> "TIMED_OUT"
                    is ToolResult.Denied -> "DENIED"
                    is ToolResult.Failure -> "FAILED"
                }
                val body = secretRedactor(
                    when (val r = o.result) {
                        is ToolResult.Success -> r.output
                        is ToolResult.Failure -> r.message
                        is ToolResult.Denied -> r.message
                        is ToolResult.TimedOut -> r.message
                    }
                ).take(2_500)
                appendLine("\n--- Task [${o.node.id}] (${o.node.toolId}) [$statusTag · ${durMs}ms] ---")
                appendLine(body)
            }
        }.trim()

        val scrubbed = secretRedactor(summary)
        return if (anySuccess) ToolResult.Success(scrubbed) else ToolResult.Failure(scrubbed)
    }
}
