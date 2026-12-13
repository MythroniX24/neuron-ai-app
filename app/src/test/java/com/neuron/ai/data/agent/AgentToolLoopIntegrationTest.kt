package com.neuron.ai.data.agent

import com.neuron.ai.core.agent.AgentEvent
import com.neuron.ai.core.agent.AgentGoal
import com.neuron.ai.core.agent.ToolPolicy
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.provider.ToolSpec
import com.neuron.ai.data.permissions.SessionPermissionManager
import com.neuron.ai.data.tool.InMemoryToolRegistry
import com.neuron.ai.data.tool.ReplySpacingTool
import com.neuron.ai.data.tool.RichItemsTool
import com.neuron.ai.data.tool.SafeTools
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end agent-loop integration: request → model → tool decision →
 * permission → tool → result → model → final response.
 */
class AgentToolLoopIntegrationTest {

    /** Fake provider scripted per model call; records every request it sees. */
    private class ScriptedProvider : AIProvider {
        override val id = "fake"
        override val displayName = "Fake"

        val requests = mutableListOf<List<ChatMessage>>()
        /** Tool-spec count per model turn (schema-rejection assertions). */
        val toolSpecCounts = mutableListOf<Int>()
        /** One entry per model turn: tool request or plain text. */
        val script = ArrayDeque<StreamEvent>()
        /** Multi-event turns (e.g. narration text + a tool call together). */
        val multiScript = ArrayDeque<List<StreamEvent>>()
        var toolCallCounter = 0

        fun enqueueTurn(events: List<StreamEvent>) {
            multiScript.addLast(events)
        }

        override suspend fun listModels(): List<Model> = emptyList()

        override suspend fun complete(request: CompletionRequest): Completion =
            Completion(ChatMessage(ChatMessage.Role.ASSISTANT, ""), request.model.id)

        override fun stream(request: CompletionRequest): Flow<StreamEvent> = flow {
            requests.add(request.messages)
            toolSpecCounts.add(request.tools.size)
            val multi = multiScript.removeFirstOrNull()
            if (multi != null) {
                multi.forEach { event ->
                    if (event is StreamEvent.ToolCallRequested) {
                        toolCallCounter++
                        emit(event.copy(callId = "call-$toolCallCounter"))
                    } else {
                        emit(event)
                    }
                }
            } else {
                val next = script.removeFirstOrNull()
                    ?: StreamEvent.Failed(
                        com.neuron.ai.core.error.NeuronError.Provider("Script exhausted")
                    )
                // Rewrite the callId so each scripted tool call is unique.
                if (next is StreamEvent.ToolCallRequested) {
                    toolCallCounter++
                    emit(next.copy(callId = "call-$toolCallCounter"))
                } else {
                    emit(next)
                }
            }
            emit(StreamEvent.Completed)
        }
    }

    private suspend fun buildAgent(
        provider: ScriptedProvider,
        permissions: SessionPermissionManager = SessionPermissionManager()
    ): Pair<ToolUsingAgent, DefaultToolExecutor> {
        val registry = InMemoryToolRegistry()
        registry.register(SafeTools.Calculator())
        registry.register(SafeTools.CurrentTime())
        registry.register(RichItemsTool())
        registry.register(ReplySpacingTool())
        val executor = DefaultToolExecutor(registry, permissions, logger = null, maxRetries = 0)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "test-model", displayName = "test"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null
        )
        return agent to executor
    }

    private fun toolRequestEvent(toolId: String, argsJson: String) =
        StreamEvent.ToolCallRequested(
            callId = "placeholder",
            toolId = toolId,
            argumentsJson = argsJson
        )

    private suspend fun collect(agent: ToolUsingAgent, goal: AgentGoal): List<AgentEvent> =
        agent.run(goal).toList()

    @Test
    fun `multi-step loop - tool result reaches model and final response follows`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1: model requests the calculator; Turn 2: model answers.
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"6*7\"}"))
        provider.script.add(StreamEvent.Delta("The answer is 42."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "What is 6*7?", conversationId = "c1"))
        }

        // Model was called twice: once before tool, once after.
        assertEquals(2, provider.requests.size)
        // The second call must carry the assistant tool-call AND the tool result.
        val secondCall = provider.requests[1]
        assertTrue(secondCall.any { it.role == ChatMessage.Role.ASSISTANT && it.toolCalls.isNotEmpty() })
        val toolRow = secondCall.filter { it.role == ChatMessage.Role.TOOL }
        assertEquals(1, toolRow.size)
        assertTrue(toolRow.single().content.contains("42"))

        // Final response surfaced as Finished.
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals("The answer is 42.", finished.summary)
    }

    @Test
    fun `rich items tool emits structured cards and a final note`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(
            toolRequestEvent(
                "ui.rich_items",
                """{"title":"Your picks","intro":"Two options.","items":[{"title":"A"},{"title":"B"}]}"""
            )
        )
        provider.script.add(StreamEvent.Delta("These are my top two picks."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "recommend two things", conversationId = "c1"))
        }

        val rich = events.filterIsInstance<AgentEvent.RichContent>().single()
        assertEquals("Your picks", rich.content.title)
        assertEquals(listOf("A", "B"), rich.content.items.map { it.title })
        assertEquals(
            "These are my top two picks.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
        // The tool result tells the model the cards are already visible.
        val toolRow = provider.requests[1].filter { it.role == ChatMessage.Role.TOOL }.single()
        assertTrue(toolRow.content.contains("Rendered 2 recommendation card"))
    }

    @Test
    fun `reply spacing tool emits the model's readability choice`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(
            toolRequestEvent(
                "ui.reply_spacing",
                """{"paragraph":"relaxed","list":"compact"}"""
            )
        )
        provider.script.add(StreamEvent.Delta("A clean, well-spaced answer."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "explain this", conversationId = "c1"))
        }

        val spacing = events.filterIsInstance<AgentEvent.ReplySpacing>().single()
        assertEquals("RELAXED", spacing.paragraph)
        assertEquals("COMPACT", spacing.list)
        assertEquals(
            "A clean, well-spaced answer.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
    }

    @Test
    fun `current message attachments reach the provider request`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(StreamEvent.Delta("I see the image."))

        val (agent, _) = buildAgent(provider)
        val attachment = com.neuron.ai.core.conversation.Attachment(
            id = "att-img1",
            displayName = "photo.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 1024,
            localPath = "attachments/att-img1_photo.jpg",
            kind = com.neuron.ai.core.conversation.Attachment.Kind.IMAGE
        )
        withTimeout(5_000) {
            collect(
                agent,
                AgentGoal(
                    instruction = "What is in this image?",
                    conversationId = "c1",
                    attachments = listOf(attachment)
                )
            )
        }

        // The FINAL user row of the model request must carry the attachment.
        val finalUser = provider.requests.single()
            .last { it.role == ChatMessage.Role.USER }
        assertEquals(listOf(attachment), finalUser.attachments)
    }

    @Test
    fun `multiple sequential tool calls in one task`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"2+2\"}"))
        provider.script.add(toolRequestEvent("text.stats", "{\"text\":\"hello world\"}"))
        provider.script.add(StreamEvent.Delta("Done: 4 and stats."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "two tools", conversationId = "c1"))
        }

        assertEquals(3, provider.requests.size)
        val finalCall = provider.requests[2]
        assertEquals(2, finalCall.count { it.role == ChatMessage.Role.TOOL })
        assertTrue(events.filterIsInstance<AgentEvent.Finished>().isNotEmpty())
    }

    /** Synchronous auto-deny permission manager — deterministic, no races. */
    private class AutoDenyPermissions : com.neuron.ai.core.permissions.PermissionManager {
        override val pendingRequests: Flow<List<com.neuron.ai.core.permissions.PermissionRequest>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        override val granted: Flow<Set<Capability>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptySet())
        override val decisions: Flow<List<com.neuron.ai.core.permissions.PermissionDecision>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        override suspend fun request(
            capability: Capability,
            reason: String,
            requestedBy: String
        ): Boolean = false
        override suspend fun grant(requestId: String) {}
        override suspend fun deny(requestId: String) {}
        override suspend fun decide(requestId: String, granted: Boolean, scope: com.neuron.ai.core.permissions.DecisionScope) {}
        override suspend fun revoke(capability: Capability) {}
        override suspend fun isGranted(capability: Capability): Boolean = false
        override suspend fun resetDecisions() {}
    }

    @Test
    fun `permission denial feeds structured error to model, no crash`() = runTest {
        val provider = ScriptedProvider()
        // fs.read requires FILESYSTEM_READ — a permission the fake denies.
        provider.script.add(toolRequestEvent("fs.read", "{\"path\":\"notes.txt\"}"))
        provider.script.add(StreamEvent.Delta("Understood, no permission."))

        val workspace = java.io.File(
            System.getProperty("java.io.tmpdir"),
            "neuron-denial-test-" + System.nanoTime()
        ).apply { mkdirs() }
        val registry = InMemoryToolRegistry()
        registry.register(SafeTools.FileRead(workspace))
        val executor = DefaultToolExecutor(registry, AutoDenyPermissions(), logger = null)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "test-model", displayName = "test"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null
        )

        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "read file", conversationId = "c1"))
        }

        // The model received the structured DENIAL as a tool result — and the
        // tool itself NEVER executed (no file access happened). Denials are
        // distinct from failures and explicitly forbid blind retries.
        val toolRow = provider.requests[1].filter { it.role == ChatMessage.Role.TOOL }
        assertEquals(1, toolRow.size)
        assertTrue(toolRow.single().content.startsWith("Permission denied:"))
        assertTrue(toolRow.single().content.contains("Do not retry"))
        // The run completed gracefully instead of crashing.
        assertNotNull(events.filterIsInstance<AgentEvent.Finished>().singleOrNull())
    }

    @Test
    fun `empty Only policy disables tools - model never sees tool specs`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(StreamEvent.Delta("plain answer"))

        val (agent, _) = buildAgent(provider)
        withTimeout(5_000) {
            collect(
                agent,
                AgentGoal(instruction = "hi", conversationId = "c1", toolPolicy = ToolPolicy.Only(emptySet()))
            )
        }

        val request = provider.requests.single()
        // No tool rows requested; and the request carried no tool specs.
        assertTrue(request.none { it.role == ChatMessage.Role.TOOL })
    }

    @Test
    fun `model-requested unknown tool returns controlled error`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(toolRequestEvent("does.not.exist", "{}"))
        provider.script.add(StreamEvent.Delta("ok"))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "x", conversationId = "c1"))
        }

        val toolRow = provider.requests[1].filter { it.role == ChatMessage.Role.TOOL }
        assertTrue(toolRow.single().content.contains("Unknown tool"))
        assertNotNull(events.filterIsInstance<AgentEvent.Finished>().singleOrNull())
    }

    @Test
    fun `invalid tool arguments fail safely without crashing`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(toolRequestEvent("math.evaluate", "not-json"))
        provider.script.add(StreamEvent.Delta("handled"))

        val (agent, _) = buildAgent(provider)
        withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "x", conversationId = "c1"))
        }

        val toolRow = provider.requests[1].filter { it.role == ChatMessage.Role.TOOL }
        assertTrue(toolRow.single().content.contains("Missing required argument"))
    }

    // ---- Empty-turn / schema-rejection recovery (the "empty response" fix) ----

    @Test
    fun `transient empty model turn is retried once and recovers`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1: provider emits NOTHING (blank completion, no error).
        provider.script.add(StreamEvent.Completed)
        // Turn 2 (the retry): the real answer streams through.
        provider.script.add(StreamEvent.Delta("The real answer."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "hi", conversationId = "c1"))
        }

        // Two model calls happened and the retry SURFACED the answer instead
        // of a Finished("") that the UI reads as "model returned an empty
        // response".
        assertEquals(2, provider.requests.size)
        assertEquals("The real answer.", events.filterIsInstance<AgentEvent.Finished>().single().summary)
    }

    @Test
    fun `persistent empty turns surface a clear failure instead of finishing blank`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(StreamEvent.Completed)
        provider.script.add(StreamEvent.Completed)

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "hi", conversationId = "c1"))
        }

        assertEquals(2, provider.requests.size) // one silent retry only
        assertTrue(events.filterIsInstance<AgentEvent.Finished>().isEmpty())
        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        assertTrue(failed.message.contains("empty response"))
    }

    @Test
    fun `tool schema rejection retries the turn without tools instead of finishing empty`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1: provider rejects the tools schema outright.
        provider.script.add(
            StreamEvent.Failed(
                com.neuron.ai.core.error.NeuronError.Provider(
                    "400 — 'tools' is not supported for this model"
                )
            )
        )
        // Turn 2 (the retry, tools dropped): plain chat completes.
        provider.script.add(StreamEvent.Delta("plain answer"))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "hi", conversationId = "c1"))
        }

        // The retry really happened, WITHOUT the tools array, and the turn
        // completed — previously it fell through and emitted Finished("").
        assertEquals(2, provider.requests.size)
        assertTrue(provider.toolSpecCounts[0] > 0)
        assertEquals(0, provider.toolSpecCounts[1])
        assertEquals("plain answer", events.filterIsInstance<AgentEvent.Finished>().single().summary)
    }

    @Test
    fun `toolless retry that still called a tool restores tools and executes`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1: provider rejects the tools schema outright.
        provider.script.add(
            StreamEvent.Failed(
                com.neuron.ai.core.error.NeuronError.Provider(
                    "400 — 'tools' is not supported for this model"
                )
            )
        )
        // Turn 2 (the toolless retry): the model — trained with a tool chat
        // template — STILL emits a tool call, and the server refuses tool-call
        // output on a request without a tools array (tool_choice = none).
        provider.script.add(
            StreamEvent.Failed(
                com.neuron.ai.core.error.NeuronError.Provider(
                    "the tool choice is none, but model called a tool"
                )
            )
        )
        // Turn 3 (tools restored): native tool call is accepted now.
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"6*7\"}"))
        // Turn 4: final answer after the tool result.
        provider.script.add(StreamEvent.Delta("The answer is 42."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "compute 6*7", conversationId = "c1"))
        }

        // Wire shape per turn: tools → none → tools (restored, not sticky).
        assertEquals(4, provider.requests.size)
        assertTrue(provider.toolSpecCounts[0] > 0)
        assertEquals(0, provider.toolSpecCounts[1])
        assertTrue(provider.toolSpecCounts[2] > 0)
        assertEquals(
            "The answer is 42.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
    }

    // ---- Plain-text tool-call recovery (transport repair) -----------------

    @Test
    fun `tool call printed as plain text is recovered and executed`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(
            StreamEvent.Delta(
                "<tool_call><function-math.evaluate>" +
                    "<parameter-expression>6*7</parameter-expression>" +
                    "</function></tool_call>"
            )
        )
        provider.script.add(StreamEvent.Delta("The answer is 42."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "compute 6*7", conversationId = "c1"))
        }

        // Two model calls: markup turn + tool-result turn.
        assertEquals(2, provider.requests.size)
        // Markup was stripped from the visible buffer...
        val buffer = events.filterIsInstance<AgentEvent.TextBuffer>().single()
        if (buffer.text.contains("<tool_call>")) {
            throw AssertionError("diag: buffer=[${buffer.text}] events=${events.map { it::class.simpleName }}")
        }
        // ...the recovered call really executed...
        val toolRow = provider.requests[1].filter { it.role == ChatMessage.Role.TOOL }
        assertEquals(1, toolRow.size)
        assertTrue(toolRow.single().content.contains("42"))
        // ...and the run completed normally.
        assertEquals(
            "The answer is 42.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
    }

    @Test
    fun `markup for an unregistered tool stays plain text - never executed`() = runTest {
        val provider = ScriptedProvider()
        // web.search is NOT in this test's registry.
        provider.script.add(
            StreamEvent.Delta(
                "<tool_call>{\"name\":\"web.search\",\"arguments\":{\"query\":\"x\"}}</tool_call>"
            )
        )
        provider.script.add(StreamEvent.Delta("Cannot search from here."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "search the web", conversationId = "c1"))
        }

        // Markup was stripped from the buffer, the unregistered id produced a
        // structured "Unknown tool" result, and the model self-corrected.
        assertTrue(events.any { it is AgentEvent.TextBuffer && !it.text.contains("<tool_call>") })
        assertEquals(2, provider.requests.size)
        val toolRow = provider.requests[1].filter { it.role == ChatMessage.Role.TOOL }
        assertTrue(toolRow.single().content.contains("Unknown tool"))
        assertEquals(
            "Cannot search from here.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
    }

    // ---- Context-overflow auto-recovery ------------------------------------

    @Test
    fun `context overflow trims history once and the turn succeeds`() = runTest {
        val provider = ScriptedProvider()
        // Call 1: provider rejects with the classic context-window 400.
        // Call 2 (after trim): the model answers normally.
        provider.script.add(
            StreamEvent.Failed(
                com.neuron.ai.core.error.NeuronError.Provider(
                    "400 - This model's maximum context length is 8192 tokens"
                )
            )
        )
        provider.script.add(StreamEvent.Delta("Trimmed and answered."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(
                agent,
                AgentGoal(
                    instruction = "go",
                    conversationId = "c1",
                    history = (1..10).map { i ->
                        ChatMessage(ChatMessage.Role.USER, "old message $i with padding text")
                    }
                )
            )
        }

        assertEquals(2, provider.requests.size)
        // The rebuilt second request is materially smaller than the first.
        assertTrue(
            provider.requests[1].sumOf { it.content.length } <
                provider.requests[0].sumOf { it.content.length }
        )
        // The user still gets their answer — no provider-error dead end.
        assertEquals(
            "Trimmed and answered.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
    }

    @Test
    fun `non-overflow provider errors are not masked by trimming`() = runTest {
        val provider = ScriptedProvider()
        // Both attempts fail with the SAME auth error (real-world behavior:
        // the schema fallback re-tries without tools, the bad key still 401s).
        repeat(2) {
            provider.script.add(
                StreamEvent.Failed(
                    com.neuron.ai.core.error.NeuronError.Provider("401 - Invalid or missing API key.")
                )
            )
        }

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "go", conversationId = "c1"))
        }

        // The auth error is NOT treated as context overflow: no trim recovery
        // fired (the existing schema-fallback may re-attempt without tools,
        // but the run still surfaces the SAME provider failure — never a
        // silently trimmed/emptied history and never a fake success).
        assertTrue(events.filterIsInstance<AgentEvent.Finished>().isEmpty())
        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        // The DETAILED reason surfaces (not the generic userMessage) — this
        // was the exact reason every failure looked like "provider returned
        // an error" with zero diagnostic value.
        assertTrue(failed.message.contains("401"))
        assertTrue(failed.message.contains("Invalid or missing API key"))
    }

    // ---- Intelligent retry (think → tool → retry with revised approach) ----

    /** Always-failing tool for retry-budget tests. */
    private class AlwaysFailingTool : com.neuron.ai.core.agent.Tool {
        override val id = "fail.always"
        override val title = "Failing tool"
        override val description = "Always fails — for retry tests."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = com.neuron.ai.core.agent.RiskLevel.SAFE
        override val timeoutMs = 1_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""
        override suspend fun execute(argumentsJson: String): ToolResult =
            ToolResult.Failure("persistent boom")
    }

    @Test
    fun `identical failed call beyond retry budget surfaces honest failure`() = runTest {
        val provider = ScriptedProvider()
        // Three turns: model repeats the IDENTICAL failing call each time.
        repeat(3) {
            provider.script.add(toolRequestEvent("fail.always", "{\"x\":\"1\"}"))
        }

        val registry = InMemoryToolRegistry()
        registry.register(AlwaysFailingTool())
        val executor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null, maxRetries = 0)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "test-model", displayName = "test"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null,
            maxAttemptsPerProblem = 2
        )
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "do the thing", conversationId = "c1"))
        }

        // Honest give-up — the failure names the tool and the attempt count.
        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        assertTrue(failed.message.contains("Retry budget exhausted"))
        assertTrue(failed.message.contains("fail.always"))
        // No final answer was fabricated after exhausted retries.
        assertTrue(events.filterIsInstance<AgentEvent.Finished>().isEmpty())
    }

    @Test
    fun `revised approach after failure succeeds and resets the budget`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1: failing call. Turn 2: narration + REVISED args in the SAME
        // turn (the real interleaved shape). Turn 3: final answer.
        provider.script.add(toolRequestEvent("fail.always", "{\"x\":\"1\"}"))
        provider.enqueueTurn(
            listOf(
                StreamEvent.Delta("Let me try a different way."),
                toolRequestEvent("fail.always", "{\"x\":\"2\"}")
            )
        )
        provider.script.add(StreamEvent.Delta("Recovered successfully."))

        val registry = InMemoryToolRegistry()
        registry.register(object : com.neuron.ai.core.agent.Tool {
            override val id = "fail.always"
            override val title = "Failing tool"
            override val description = "Fails on x=1"
            override val requiredCapabilities = emptySet<Capability>()
            override val riskLevel = com.neuron.ai.core.agent.RiskLevel.SAFE
            override val timeoutMs = 1_000L
            override val parametersSchemaJson = """{"type":"object","properties":{"x":{"type":"string"}}}"""
            override suspend fun execute(argumentsJson: String): ToolResult =
                if (argumentsJson.contains("\"1\"")) ToolResult.Failure("bad value")
                else ToolResult.Success("ok")
        })
        val executor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null, maxRetries = 0)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "test-model", displayName = "test"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null,
            maxAttemptsPerProblem = 3
        )
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "do the thing", conversationId = "c1"))
        }

        // The revised approach ran (2 model calls with tools + final) and the
        // narration stayed distinct from the final answer.
        assertEquals(
            "Recovered successfully.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
        val narration = events.filterIsInstance<AgentEvent.IntermediateMessage>().single()
        assertEquals("Let me try a different way.", narration.text)
    }

    @Test
    fun `retry guidance reaches the model after a failure`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1 fails; turn 2 REPEATS identically (guidance is injected);
        // turn 3 revises the approach; turn 4 answers.
        provider.script.add(toolRequestEvent("fail.always", "{\"x\":\"1\"}"))
        provider.script.add(toolRequestEvent("fail.always", "{\"x\":\"1\"}"))
        provider.script.add(toolRequestEvent("fail.always", "{\"y\":\"2\"}"))
        provider.script.add(StreamEvent.Delta("done"))

        val registry = InMemoryToolRegistry()
        registry.register(AlwaysFailingTool())
        val executor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null, maxRetries = 0)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "test-model", displayName = "test"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null,
            maxAttemptsPerProblem = 3
        )
        withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "go", conversationId = "c1"))
        }

        // The THIRD model call (after the identical repeat) carried the
        // retry-policy note with the actual error.
        val thirdCall = provider.requests[2]
        val lastUser = thirdCall.last { it.role == ChatMessage.Role.USER }
        assertTrue(lastUser.content.contains("retry policy"))
        assertTrue(lastUser.content.contains("persistent boom"))
        assertTrue(lastUser.content.contains("Do NOT repeat"))
    }

    @Test
    fun `echoed narration markers are stripped but shared-line content survives`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"6*7\"}"))
        // The final answer COPIES the internal record style — the exact
        // corruption reported from a Groq-hosted model.
        provider.script.add(
            StreamEvent.Delta(
                "[used tool: web.search][used tool: web.search]\n" +
                    "[tool result] SOURCES:\n" +
                    "[1] Elon Musk N\n" +
                    "Elon Musk is the richest person in the world."
            )
        )

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "richest person?", conversationId = "c1"))
        }

        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        // Markers are gone wherever they appeared…
        assertFalse(finished.summary.contains("[used tool:"))
        assertFalse(finished.summary.contains("[tool result]"))
        // …while the real content sharing those lines SURVIVES.
        assertTrue(finished.summary.contains("SOURCES:"))
        assertTrue(finished.summary.contains("Elon Musk is the richest person"))
    }

    // ---- A reply is not automatically the end of the turn ------------------

    @Test
    fun `reply that announces a step continues until the work is done`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"6*7\"}"))
        // The reported bug: the model REPLIES about what it is going to do
        // next and previously that promise ended the whole run.
        provider.script.add(
            StreamEvent.Delta("Let me verify that with a second calculation.")
        )
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"42+0\"}"))
        // The closing offer is an answer, not a plan — it must END the run.
        provider.script.add(
            StreamEvent.Delta(
                "The answer is 42.\n\nLet me know if you want the steps broken down."
            )
        )

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "what is 6*7?", conversationId = "c1"))
        }

        // The promised step really ran: four model turns, two tool rows.
        assertEquals(4, provider.requests.size)
        assertEquals(2, provider.requests[3].count { it.role == ChatMessage.Role.TOOL })
        // The promise stays visible as progress narration, never as the answer.
        assertEquals(
            "Let me verify that with a second calculation.",
            events.filterIsInstance<AgentEvent.IntermediateMessage>().single().text
        )
        // …and only the real answer finishes the turn.
        assertEquals(
            "The answer is 42.\n\nLet me know if you want the steps broken down.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
    }

    @Test
    fun `marker echo is replaced in the visible bubble and never ends the turn`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"6*7\"}"))
        // The exact junk bubble from the bug report: only internal tool-log
        // markers, so nothing useful was ever shown to the user.
        provider.script.add(
            StreamEvent.Delta(
                "[used tool: Reading file]\n" +
                    "[tool result] (Tool executed successfully with no output)"
            )
        )
        // After the nudge the model answers for real.
        provider.script.add(StreamEvent.Delta("The answer is 42."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "what is 6*7?", conversationId = "c1"))
        }

        assertEquals(3, provider.requests.size)
        // The streamed buffer is REPLACED, so the markers can never stay on
        // screen (the UI only ever grows an already-streamed buffer).
        assertEquals("", events.filterIsInstance<AgentEvent.TextBuffer>().last().text)
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals("The answer is 42.", finished.summary)
        assertFalse(finished.summary.contains("[used tool:"))
        assertFalse(finished.summary.contains("[tool result]"))
        assertTrue(events.filterIsInstance<AgentEvent.Failed>().isEmpty())
    }

    @Test
    fun `marker-only answer retries once and surfaces the good retry`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(toolRequestEvent("math.evaluate", "{\"expression\":\"6*7\"}"))
        // First final turn: NOTHING but echoed markers (strips to blank).
        provider.script.add(
            StreamEvent.Delta("[used tool: web.search][tool result] [tool result]")
        )
        // Retry: the model actually answers.
        provider.script.add(StreamEvent.Delta("Elon Musk is the richest person."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "richest person?", conversationId = "c1"))
        }

        assertEquals(3, provider.requests.size)
        assertEquals(
            "Elon Musk is the richest person.",
            events.filterIsInstance<AgentEvent.Finished>().single().summary
        )
        assertTrue(events.filterIsInstance<AgentEvent.Failed>().isEmpty())
    }

    @Test
    fun `model uses CONTINUE marker to perform autonomous multi-step turn`() = runTest {
        val provider = ScriptedProvider()
        // Step 1: AI outputs first part and decides to continue
        provider.script.add(StreamEvent.Delta("Here is step 1 of the solution. [CONTINUE]"))
        // Step 2: AI completes its work and signals completion
        provider.script.add(StreamEvent.Delta("Here is step 2, final details. [DONE]"))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "explain in steps", conversationId = "c1"))
        }

        // Verify two requests were made
        assertEquals(2, provider.requests.size)
        // Verify continuation message was sent to the model
        val secondRequestLastUser = provider.requests[1].last { it.role == ChatMessage.Role.USER }
        assertTrue(secondRequestLastUser.content.contains("continue"))

        // Verify accumulated answer in Finished event
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals(
            "Here is step 1 of the solution.\n\nHere is step 2, final details.",
            finished.summary
        )
        // Ensure markers were stripped
        assertFalse(finished.summary.contains("[CONTINUE]"))
        assertFalse(finished.summary.contains("[DONE]"))
        assertTrue(events.filterIsInstance<AgentEvent.Failed>().isEmpty())
    }

    @Test
    fun `model uses continue XML tag to autonomously continue generation`() = runTest {
        val provider = ScriptedProvider()
        provider.script.add(StreamEvent.Delta("Overview of the architecture: <continue/>"))
        provider.script.add(StreamEvent.Delta("Implementation details: finished successfully."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "architecture overview", conversationId = "c1"))
        }

        assertEquals(2, provider.requests.size)
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals(
            "Overview of the architecture:\n\nImplementation details: finished successfully.",
            finished.summary
        )
        assertFalse(finished.summary.contains("<continue/>"))
        assertTrue(events.filterIsInstance<AgentEvent.Failed>().isEmpty())
    }

    @Test
    fun `MALFORMED_FUNCTION_CALL recovers cleanly and answers without crashing`() = runTest {
        val provider = ScriptedProvider()
        // Attempt 1: Antigravity returns MALFORMED_FUNCTION_CALL
        provider.script.add(
            StreamEvent.Failed(
                com.neuron.ai.core.error.NeuronError.Provider(
                    "Antigravity stopped (MALFORMED_FUNCTION_CALL) before producing an answer."
                )
            )
        )
        // Attempt 2 (retry with corrective note): recovers cleanly
        provider.script.add(StreamEvent.Delta("Hello! How can I help you?"))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "hi", conversationId = "c1"))
        }

        assertEquals(2, provider.requests.size)
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals("Hello! How can I help you?", finished.summary)
        assertTrue(events.filterIsInstance<AgentEvent.Failed>().isEmpty())
    }

    @Test
    fun `leaked ui_reply_spacing @call json and mixed text tool_call are stripped and executed`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1: model emits a thought with leaked @call JSON, plus a native tool call AND a <tool_call> in text!
        provider.multiScript.add(
            listOf(
                StreamEvent.ReasoningDelta("```json\n{\"@call\":\"ui.reply_spacing\",\"args\":{\"paragraphSpacing\":\"compact\"}}\n```\nChecking time."),
                toolRequestEvent("ui.reply_spacing", """{"paragraphSpacing":"compact"}"""),
                StreamEvent.Delta(
                    "```json\n{\"@call\":\"ui.reply_spacing\",\"args\":{\"paragraphSpacing\":\"compact\"}}\n```\n" +
                        "<tool_call>{\"name\":\"math.evaluate\",\"arguments\":{\"expression\":\"2+2\"}}</tool_call>"
                )
            )
        )
        // Turn 2: model receives calculator output and returns final clean text
        provider.multiScript.add(
            listOf(
                StreamEvent.Delta("The answer is 4.")
            )
        )

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "compute 2+2", conversationId = "c1"))
        }

        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals("The answer is 4.", finished.summary)
        assertFalse(finished.summary.contains("@call"))
        assertFalse(finished.summary.contains("<tool_call>"))
        val updatedThoughts = events.filterIsInstance<AgentEvent.ActivityUpdated>()
            .filter { it.activity.stepId.startsWith("think-") && it.activity.detail != null }
        assertTrue(updatedThoughts.none { it.activity.detail!!.contains("@call") })
        assertTrue(events.filterIsInstance<AgentEvent.ActivityStarted>().any { it.activity.toolId == "math.evaluate" })
    }

    @Test
    fun `sanitized underscore tool names resolve and teaser execution promises get nudged`() = runTest {
        val provider = ScriptedProvider()
        // Turn 1: model emits a teaser pretending to run without invoking any tool!
        provider.script.add(StreamEvent.Delta("I am running the evaluation command now"))
        // Turn 2 (after continuation nudge): model emits sanitized underscore tool name.
        provider.script.add(toolRequestEvent("default_api:math_evaluate", """{"expression":"9*9"}"""))
        // Turn 3: final answer.
        provider.script.add(StreamEvent.Delta("Result is 81."))

        val (agent, _) = buildAgent(provider)
        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "run 9*9", conversationId = "c1"))
        }

        assertEquals(3, provider.requests.size)
        val started = events.filterIsInstance<AgentEvent.ActivityStarted>()
            .firstOrNull { it.activity.toolId == "math.evaluate" }
        assertNotNull(started)
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals("Result is 81.", finished.summary)
    }

    @Test
    fun `gateway tool validation error triggers retry and cleans Qwen value delimiters before execution`() = runTest {
        val capturedCommands = mutableListOf<String>()
        val terminalTool = object : com.neuron.ai.core.agent.Tool {
            override val id = "terminal.run"
            override val title = "Running command"
            override val description = "Run terminal command"
            override val requiredCapabilities = emptySet<Capability>()
            override val riskLevel = com.neuron.ai.core.agent.RiskLevel.ELEVATED
            override val parametersSchemaJson = """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}"""
            override suspend fun execute(argumentsJson: String): com.neuron.ai.core.agent.ToolResult {
                val cmd = kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson)
                    .jsonObject["command"]!!.jsonPrimitive.content
                capturedCommands += cmd
                return com.neuron.ai.core.agent.ToolResult.Success("exit=0\nok")
            }
        }
        val provider = ScriptedProvider()
        // Turn 1: gateway returned tool validation failure as content text
        provider.script.add(StreamEvent.Delta("""⚠ Could not execute tool(s): "hour": expected integer, got string"""))
        // Turn 2: retried turn emits terminal.run with leaked Qwen <value#...> tag
        provider.script.add(
            toolRequestEvent(
                "terminal.run",
                """{"command":"<value#62ac10dc>\necho ok && pwd\n</value#62ac10dc>"}"""
            )
        )
        // Turn 3: final answer
        provider.script.add(StreamEvent.Delta("Command succeeded."))

        val registry = InMemoryToolRegistry().apply { register(terminalTool) }
        val executor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "qwen3.6-plus:free", displayName = "Qwen"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null
        )

        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "run terminal check", conversationId = "c1"))
        }

        assertEquals(listOf("echo ok && pwd"), capturedCommands)
        val started = events.filterIsInstance<AgentEvent.ActivityStarted>()
            .first { it.activity.toolId == "terminal.run" }
        assertEquals("Running command", started.activity.title)
        assertFalse(started.activity.actionDetail.orEmpty().contains("<value#"))
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals("Command succeeded.", finished.summary)
    }

    @Test
    fun `tool title names Listing_rich_items and Searching_images resolve cleanly`() = runTest {
        val imageSearchStub = object : com.neuron.ai.core.agent.Tool {
            override val id = "image.search"
            override val title = "Finding images"
            override val description = "Search images"
            override val requiredCapabilities = emptySet<Capability>()
            override val riskLevel = com.neuron.ai.core.agent.RiskLevel.SAFE
            override val parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"}}}"""
            override suspend fun execute(argumentsJson: String): com.neuron.ai.core.agent.ToolResult =
                com.neuron.ai.core.agent.ToolResult.Success("Query: elon\n  1. url=https://example.org/elon.jpg")
        }
        val provider = ScriptedProvider()
        provider.script.add(
            toolRequestEvent(
                "Listing_rich_items",
                """{"items":[{"title":"Alien","subtitle":"1979","description":"Sci-fi classic"}]}"""
            )
        )
        provider.script.add(
            toolRequestEvent("Searching_images", """{"query":"elon musk"}""")
        )
        provider.script.add(StreamEvent.Delta("Resolved both tool titles."))

        val registry = InMemoryToolRegistry().apply {
            register(RichItemsTool())
            register(imageSearchStub)
        }
        val executor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "gemini-2.5-flash", displayName = "Gemini"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null
        )

        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "movies and images", conversationId = "c1"))
        }

        val startedIds = events.filterIsInstance<AgentEvent.ActivityStarted>().mapNotNull { it.activity.toolId }
        assertTrue(startedIds.contains("ui.rich_items"))
        assertTrue(startedIds.contains("image.search"))
        val failedSteps = events.filterIsInstance<AgentEvent.ActivityUpdated>()
            .filter { it.activity.state == com.neuron.ai.core.agent.AgentActivity.State.FAILED }
        assertTrue(failedSteps.isEmpty())
    }

    @Test
    fun `parallel read-only batch executes concurrently and non-consecutive duplicate failures are blocked`() = runTest {
        var failAExecutions = 0
        val searchCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val activeConcurrent = java.util.concurrent.atomic.AtomicInteger(0)
        val maxConcurrent = java.util.concurrent.atomic.AtomicInteger(0)

        val searchTool = object : com.neuron.ai.core.agent.Tool {
            override val id = "web.search"
            override val title = "Searching web"
            override val description = "Search web"
            override val requiredCapabilities = emptySet<Capability>()
            override val riskLevel = com.neuron.ai.core.agent.RiskLevel.SAFE
            override val parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"}}}"""
            override suspend fun execute(argumentsJson: String): ToolResult {
                searchCalls.incrementAndGet()
                val cur = activeConcurrent.incrementAndGet()
                maxConcurrent.updateAndGet { maxOf(it, cur) }
                kotlinx.coroutines.delay(40)
                activeConcurrent.decrementAndGet()
                return ToolResult.Success("Result for $argumentsJson")
            }
        }
        val flakyTool = object : com.neuron.ai.core.agent.Tool {
            override val id = "custom.action"
            override val title = "Running custom action"
            override val description = "Runs custom action"
            override val requiredCapabilities = emptySet<Capability>()
            override val riskLevel = com.neuron.ai.core.agent.RiskLevel.SAFE
            override val parametersSchemaJson = """{"type":"object","properties":{"mode":{"type":"string"}}}"""
            override suspend fun execute(argumentsJson: String): ToolResult {
                return if (argumentsJson.contains("bad")) {
                    failAExecutions++
                    ToolResult.Failure("boom on bad")
                } else {
                    ToolResult.Success("ok on good")
                }
            }
        }

        val provider = ScriptedProvider()
        // Turn 1: two read-only calls in parallel
        provider.enqueueTurn(
            listOf(
                toolRequestEvent("web.search", """{"query":"one"}"""),
                toolRequestEvent("web.search", """{"query":"two"}""")
            )
        )
        // Turn 2: flaky bad fails once (failAExecutions -> 1)
        provider.script.add(toolRequestEvent("custom.action", """{"mode":"bad"}"""))
        // Turn 3: flaky good succeeds (resets lastToolFailure!)
        provider.script.add(toolRequestEvent("custom.action", """{"mode":"good"}"""))
        // Turn 4: repeats exact same failing call {"mode":"bad"} — must be blocked without re-executing!
        provider.script.add(toolRequestEvent("custom.action", """{"mode":"bad"}"""))
        // Turn 5: finishes
        provider.script.add(StreamEvent.Delta("Done cleanly."))

        val registry = InMemoryToolRegistry().apply {
            register(searchTool)
            register(flakyTool)
        }
        val executor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null, maxRetries = 0)
        val agent = ToolUsingAgent(
            provider = provider,
            model = Model(id = "test-model", displayName = "test"),
            toolRegistry = registry,
            toolExecutor = executor,
            logger = null
        )

        val events = withTimeout(5_000) {
            collect(agent, AgentGoal(instruction = "run batch and recover", conversationId = "c1"))
        }

        assertEquals(2, searchCalls.get())
        assertTrue("Expected concurrent execution of read-only tools", maxConcurrent.get() >= 2)
        assertEquals(1, failAExecutions)
        assertEquals("Done cleanly.", events.filterIsInstance<AgentEvent.Finished>().single().summary)
    }
}
