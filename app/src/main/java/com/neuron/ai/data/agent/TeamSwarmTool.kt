package com.neuron.ai.data.agent

import com.neuron.ai.core.agent.AgentEvent
import com.neuron.ai.core.agent.AgentGoal
import com.neuron.ai.core.agent.AgentMode
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.SwarmProgressPayload
import com.neuron.ai.core.agent.SwarmWorkerState
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolExecutor
import com.neuron.ai.core.agent.ToolPolicy
import com.neuron.ai.core.agent.ToolRegistry
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.Model
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/**
 * Parallel Subagent / Multi-Agent Swarm tool (#5): splits complex multi-angle
 * work across 2-4 background specialist workers concurrently (e.g. Researcher,
 * Code Analyst, Fact Checker, Planner), streaming live team status updates into
 * the chat timeline UI.
 */
class TeamSwarmTool(
    private val activeProviderResolver: () -> Pair<AIProvider, Model>?,
    private val toolRegistry: ToolRegistry,
    private val toolExecutor: ToolExecutor,
    private val logger: Logger? = null,
    private val onProgress: ((SwarmProgressPayload) -> Unit)? = null,
    private val activeModeProvider: () -> AgentMode = { AgentMode.ACT },
    private val secretRedactor: (String) -> String = { it }
) : Tool {

    override val id = "team.run"
    override val title = "Running agent team"
    override val description =
        "Spawns 2 to 4 parallel specialist sub-agents (e.g. Researcher, Analyst, Coder, Reviewer) " +
            "to investigate different angles simultaneously and returns their combined findings."
    override val requiredCapabilities = emptySet<Capability>()
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 150_000L
    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "objective": { "type": "string", "description": "Overall team mission or task goal" },
            "workers": {
              "type": "array",
              "minItems": 1,
              "maxItems": 4,
              "items": {
                "type": "object",
                "properties": {
                  "role": { "type": "string", "description": "Short specialist role name (e.g. Researcher, Code Reviewer, Fact Checker)" },
                  "instruction": { "type": "string", "description": "Specific focused sub-task for this worker" }
                },
                "required": ["role", "instruction"]
              }
            }
          },
          "required": ["objective", "workers"]
        }
    """.trimIndent()

    private val _progressUpdates = MutableSharedFlow<SwarmProgressPayload>(extraBufferCapacity = 32)
    val progressUpdates: SharedFlow<SwarmProgressPayload> = _progressUpdates.asSharedFlow()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun execute(argumentsJson: String): ToolResult {
        val root = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid arguments: provide 'objective' and 'workers'.")
        val objective = (root["objective"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotBlank() } ?: "Team Investigation"
        val workersArray = root["workers"] as? JsonArray
            ?: return ToolResult.Failure("Missing required 'workers' array.")

        val specs = workersArray.mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val role = (obj["role"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() } ?: "Worker ${idx + 1}"
            val task = (obj["instruction"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            SwarmWorkerState(
                workerId = "w-${idx + 1}",
                role = role.take(40),
                instruction = task.take(1_200),
                status = "running"
            )
        }.take(4)

        if (specs.isEmpty()) {
            return ToolResult.Failure("Provide at least 1 worker with 'role' and 'instruction'.")
        }

        val resolved = activeProviderResolver()
            ?: return ToolResult.Failure("No active model provider available to run team workers.")
        val (provider, model) = resolved
        val teamId = "team-" + UUID.randomUUID().toString().take(8)

        val mode = activeModeProvider()
        // Prevent recursive team.run nesting inside sub-workers and strip interactive UI cards & plan mutations
        val allToolIds = toolRegistry.tools.first().map { it.id }.toSet()
        val disallowed = buildSet {
            add(id)
            add("ui.ask_question")
            add("ui.rich_items")
            add("ui.show_images")
            add("ui.compare")
            add("parallel_execute")
            if (mode == AgentMode.PLAN) {
                addAll(ToolUsingAgent.PLAN_BLOCKED_TOOLS)
            }
        }
        val workerToolIds = allToolIds - disallowed
        val stateLock = Mutex()
        val states = specs.associateBy { it.workerId }.toMutableMap()

        suspend fun emitSnapshot() {
            val ordered = specs.map { states[it.workerId] ?: it }
            val payload = SwarmProgressPayload(teamId = teamId, objective = objective, workers = ordered)
            _progressUpdates.tryEmit(payload)
            onProgress?.invoke(payload)
        }

        emitSnapshot()

        coroutineScope {
            specs.map { spec ->
                async {
                    val startMs = System.currentTimeMillis()
                    val workerAgent = ToolUsingAgent(
                        provider = provider,
                        model = model,
                        toolRegistry = toolRegistry,
                        toolExecutor = toolExecutor,
                        logger = logger,
                        maxSteps = 8,
                        maxAttemptsPerProblem = 2,
                        maxContinuationNudges = 1,
                        secretRedactor = secretRedactor
                    )
                    val goal = AgentGoal(
                        instruction = "Team Objective: $objective\n" +
                            "Your Role: ${spec.role}\n" +
                            "Your Sub-task: ${spec.instruction}\n\n" +
                            "Complete your focused sub-task accurately and return concise, verified findings.",
                        conversationId = "$teamId-${spec.workerId}",
                        mode = mode,
                        toolPolicy = if (workerToolIds.isEmpty()) ToolPolicy.Only(emptySet()) else ToolPolicy.Only(workerToolIds),
                        systemPromptSuffix = "You are a focused specialist sub-agent (${spec.role}) working in a parallel team. Be factual, concise, and avoid redundant filler."
                    )
                    val resultSummary = runCatching {
                        var lastBuffer = ""
                        var lastFinished: String? = null
                        var lastFailed: String? = null
                        workerAgent.run(goal).collect { event ->
                            when (event) {
                                is AgentEvent.TextDelta -> lastBuffer += event.text
                                is AgentEvent.TextBuffer -> lastBuffer = event.text
                                is AgentEvent.Finished -> lastFinished = event.summary
                                is AgentEvent.Failed -> lastFailed = event.message
                                else -> Unit
                            }
                        }
                        when {
                            !lastFinished.isNullOrBlank() -> "done" to lastFinished!!.trim()
                            lastBuffer.isNotBlank() -> "done" to lastBuffer.trim()
                            !lastFailed.isNullOrBlank() -> "failed" to lastFailed!!.trim()
                            else -> "done" to "Completed sub-task."
                        }
                    }.getOrElse { err ->
                        "failed" to (err.message ?: "Worker failed")
                    }
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    stateLock.withLock {
                        states[spec.workerId] = spec.copy(
                            status = resultSummary.first,
                            summary = resultSummary.second.take(2_500),
                            elapsedMs = elapsed
                        )
                        emitSnapshot()
                    }
                }
            }.awaitAll()
        }

        val finalWorkers = specs.map { states[it.workerId] ?: it }
        val finalPayload = SwarmProgressPayload(teamId = teamId, objective = objective, workers = finalWorkers)
        val report = buildString {
            appendLine("Team Objective: $objective (${finalWorkers.size} workers)")
            finalWorkers.forEach { w ->
                appendLine("\n[${w.role} · ${w.status.uppercase()} · ${w.elapsedMs}ms]")
                appendLine(w.summary.ifBlank { "(No output)" })
            }
            append("\nSWARM_JSON:${json.encodeToString(SwarmProgressPayload.serializer(), finalPayload)}")
        }
        return ToolResult.Success(report.trim())
    }
}
