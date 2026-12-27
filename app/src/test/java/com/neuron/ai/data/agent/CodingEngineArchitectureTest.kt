package com.neuron.ai.data.agent

import com.neuron.ai.context.compaction.BackgroundPrecomputeManager
import com.neuron.ai.context.compression.SpilloverResultStore
import com.neuron.ai.context.compression.StaleReadDeduplicator
import com.neuron.ai.context.model.ViewInvariantValidator
import com.neuron.ai.core.agent.AgentEvent
import com.neuron.ai.core.agent.AgentGoal
import com.neuron.ai.core.agent.AgentMode
import com.neuron.ai.core.agent.LoopStuckDetector
import com.neuron.ai.core.agent.PlanShellCommandGuard
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolPolicy
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProposedToolCall
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.data.diagnostics.CodingEngineSelfTest
import com.neuron.ai.data.tool.InMemoryToolRegistry
import com.neuron.ai.data.tool.PlanModeTools
import com.neuron.ai.data.workspace.WorkspaceCheckpointManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class CodingEngineArchitectureTest {

    @Test
    fun codingEngineSelfTestAllProbesPass() = runBlocking {
        val tmp = Files.createTempDirectory("neuron-selftest").toFile()
        try {
            val results = CodingEngineSelfTest.runAll(tmp)
            assertEquals(12, results.size)
            results.forEach { probe ->
                assertTrue("${probe.name} failed: ${probe.detail}", probe.passed)
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun backgroundPrecomputeComputesAndValidatesPrefixHash() = runBlocking {
        val mgr = BackgroundPrecomputeManager()
        val history = listOf(
            ChatMessage(ChatMessage.Role.SYSTEM, "sys"),
            ChatMessage(ChatMessage.Role.USER, "build feature X"),
            ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(ProposedToolCall("c1", "fs.readfile", """{"path":"a.kt"}"""))),
            ChatMessage(ChatMessage.Role.TOOL, "class A", toolCallId = "c1"),
            ChatMessage(ChatMessage.Role.ASSISTANT, "Read a.kt"),
            ChatMessage(ChatMessage.Role.USER, "now do step 2"),
            ChatMessage(ChatMessage.Role.ASSISTANT, "working"),
            ChatMessage(ChatMessage.Role.USER, "final check")
        )
        mgr.maybePrecompute("conv-bg", history, anchorEnd = 5)
        // Wait briefly for coroutine on Default dispatcher
        var ready: BackgroundPrecomputeManager.PrecomputedPrefix? = null
        for (i in 0 until 20) {
            ready = mgr.consumeIfValid("conv-bg", history, anchorEnd = 5)
            if (ready != null) break
            kotlinx.coroutines.delay(25)
        }
        assertNotNull(ready)
        assertTrue(ready!!.ledgerSummary.contains("fs.readfile"))

        // Mutated prefix must not hit stale precompute
        val mutated = history.toMutableList().also {
            it[1] = ChatMessage(ChatMessage.Role.USER, "different prompt")
        }
        assertNull(mgr.consumeIfValid("conv-bg", mutated, anchorEnd = 5))
    }

    @Test
    fun planShellGuardBlocksMutationsAndAllowsReadOnlyCommands() {
        val allowed = listOf(
            "ls -la app/src",
            "git status && git diff HEAD~1",
            "git log --oneline -n 10",
            "rg 'ToolUsingAgent' app/src",
            "find app/src -name '*.kt' | head -n 20",
            "./gradlew tasks --all",
            "python3 --version"
        )
        allowed.forEach { cmd ->
            val v = PlanShellCommandGuard.evaluate(cmd)
            assertTrue("Expected allowed for '$cmd' but got: ${v.reason}", v.allowed)
        }

        val blocked = listOf(
            "rm -rf build/",
            "mv a.kt b.kt",
            "cp a.kt b.kt",
            "git commit -m 'hack'",
            "git push origin main",
            "sed -i 's/x/y/g' file.kt",
            "python3 -c \"open('x','w').write('z')\"",
            "node -e \"require('fs').writeFileSync('x','y')\"",
            "bash -c 'rm -rf .'",
            "echo hi > evil.txt",
            "cat foo >> bar.txt",
            "cat \$(whoami)",
            "curl -o out.zip https://example.com"
        )
        blocked.forEach { cmd ->
            val v = PlanShellCommandGuard.evaluate(cmd)
            assertFalse("Expected blocked for '$cmd'", v.allowed)
        }
    }

    @Test
    fun providerRecoveryPolicyHonorsPreOutputTransientAndOverflow() {
        val rateErr = NeuronError.Provider("HTTP 429 Too Many Requests retry-after: 3")
        assertTrue(ProviderRecoveryPolicy.isTransientRetryable(rateErr, outputStarted = false))
        assertFalse(ProviderRecoveryPolicy.isTransientRetryable(rateErr, outputStarted = true))
        assertEquals(3_000L, ProviderRecoveryPolicy.computeBackoffMs(1, rateErr))

        val authErr = NeuronError.Provider("HTTP 401 Invalid API key")
        assertFalse(ProviderRecoveryPolicy.isTransientRetryable(authErr, outputStarted = false))

        val ctxErr = NeuronError.Provider("HTTP 400 maximum context length exceeded")
        assertTrue(ProviderRecoveryPolicy.isContextOverflow(ctxErr))
        assertFalse(ProviderRecoveryPolicy.isTransientRetryable(ctxErr, outputStarted = false))

        val lenErr = NeuronError.Provider("Response truncated finish_reason=length max_tokens reached")
        assertTrue(ProviderRecoveryPolicy.isTruncatedMaxTokensError(lenErr))
    }

    @Test
    fun toolUsingAgentFiltersPlanModeToolsAndRepairsArguments() = runBlocking {
        val plansDir = Files.createTempDirectory("neuron-plans").toFile()
        try {
            val registry = InMemoryToolRegistry()
            registry.register(dummyTool("fs.readfile", """{"type":"object","properties":{"path":{"type":"string"},"start_line":{"type":"integer"}},"required":["path"]}"""))
            registry.register(dummyTool("fs.writefile", """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""))
            registry.register(dummyTool("python.run", """{"type":"object","properties":{"code":{"type":"string"}}}"""))
            registry.register(PlanModeTools.PlanWriteTool(plansDir) { "conv-plan" })
            registry.register(PlanModeTools.PlanSubmitTool(plansDir) { "conv-plan" })

            val observedToolLists = mutableListOf<List<String>>()
            var turn = 0
            val provider = object : AIProvider {
                override val id = "test"
                override val displayName = "Test"
                override suspend fun listModels(): List<Model> = emptyList()
                override suspend fun complete(request: CompletionRequest): Completion =
                    Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "ok"), request.model.id)

                override fun stream(request: CompletionRequest): Flow<StreamEvent> = flow {
                    observedToolLists += request.tools.map { it.id }
                    turn++
                    if (turn == 1) {
                        // Emit malformed alias + stringified integer to verify ToolInputRepair works end-to-end
                        emit(StreamEvent.ToolCallRequested("c1", "fs.readfile", """{"filePath":"App.kt","start_line":"5"}"""))
                        emit(StreamEvent.Completed)
                    } else {
                        emit(StreamEvent.Delta("Done inspecting."))
                        emit(StreamEvent.Completed)
                    }
                }
            }

            val model = Model(id = "test-model", displayName = "Test", supportsTools = true)
            val executor = object : com.neuron.ai.core.agent.ToolExecutor {
                override suspend fun execute(toolId: String, argumentsJson: String): ToolResult {
                    val tool = registry.find(toolId) ?: return ToolResult.Failure("missing")
                    return tool.execute(argumentsJson)
                }
            }
            val agent = ToolUsingAgent(
                provider = provider,
                model = model,
                toolRegistry = registry,
                toolExecutor = executor,
                spilloverStore = SpilloverResultStore(),
                precomputeManager = BackgroundPrecomputeManager()
            )
            val events = agent.run(
                AgentGoal(
                    instruction = "Inspect App.kt and plan",
                    conversationId = "conv-plan",
                    toolPolicy = ToolPolicy.All,
                    mode = AgentMode.PLAN
                )
            ).toList()

            assertTrue(observedToolLists.isNotEmpty())
            val firstOffer = observedToolLists.first().toSet()
            assertTrue("fs.readfile" in firstOffer)
            assertTrue("plan.write" in firstOffer)
            assertTrue("plan.submit" in firstOffer)
            assertFalse("fs.writefile" in firstOffer)
            assertFalse("python.run" in firstOffer)
            assertTrue(events.any { it is AgentEvent.Finished && it.summary.contains("Done inspecting") })
        } finally {
            plansDir.deleteRecursively()
        }
    }

    private fun dummyTool(id: String, schema: String): Tool = object : Tool {
        override val id = id
        override val title = id
        override val description = id
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = schema
        override suspend fun execute(argumentsJson: String): ToolResult = ToolResult.Success("ok:$argumentsJson")
    }

    @Test
    fun staleReadDeduplicatorKeysByCallIdAcrossIndexShifts() {
        val dedup = StaleReadDeduplicator(minRewriteBytes = 100)
        val bigContent = "line\n".repeat(100)
        val ast1 = ChatMessage(
            role = ChatMessage.Role.ASSISTANT,
            content = "",
            toolCalls = listOf(ProposedToolCall("read-1", "fs.readfile", """{"path":"src/App.kt"}"""))
        )
        val tool1 = ChatMessage(role = ChatMessage.Role.TOOL, content = bigContent, toolCallId = "read-1")
        val ast2 = ChatMessage(
            role = ChatMessage.Role.ASSISTANT,
            content = "",
            toolCalls = listOf(ProposedToolCall("read-2", "fs.readfile", """{"path":"src/App.kt"}"""))
        )
        val tool2 = ChatMessage(role = ChatMessage.Role.TOOL, content = "latest-content", toolCallId = "read-2")
        val history = mutableListOf(
            ChatMessage(ChatMessage.Role.USER, "older unrelated prompt"),
            ast1,
            tool1,
            ast2,
            tool2
        )
        val first = dedup.applyBatched(history)
        assertEquals(1, first.committedCount)
        assertTrue(history[2].content.startsWith("[outdated read of src/App.kt"))
        assertEquals("latest-content", history[4].content)

        // Compact away two leading messages + middle assistant row so tool2 moves into old slot
        val shifted = mutableListOf(ast1, history[2], ast2, tool2)
        dedup.applyBatched(shifted)
        assertTrue(shifted[1].content.startsWith("[outdated read of src/App.kt"))
        assertEquals("latest-content", shifted[3].content)
    }
}
