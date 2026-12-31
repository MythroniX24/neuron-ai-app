package com.neuron.ai.context

import com.neuron.ai.context.compaction.CompactionManager
import com.neuron.ai.context.compression.SpilloverResultStore
import com.neuron.ai.context.compression.ToolResultProcessor
import com.neuron.ai.context.model.ToolNameNormalizer
import com.neuron.ai.context.orchestrator.ContextOrchestrator
import com.neuron.ai.context.providers.ConversationContextProvider
import com.neuron.ai.context.providers.MemoryContextProvider
import com.neuron.ai.context.providers.TaskContextProvider
import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.agent.AgentGoal
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.task.Task
import com.neuron.ai.data.agent.DefaultToolExecutor
import com.neuron.ai.data.agent.ToolUsingAgent
import com.neuron.ai.data.permissions.SessionPermissionManager
import com.neuron.ai.data.tool.InMemoryToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextAuditFixesTest {

    @Test
    fun `ToolNameNormalizer maps legacy UI progress titles to canonical tool IDs`() {
        assertEquals("tool.search", ToolNameNormalizer.normalize("Found 5 tools"))
        assertEquals("tool.search", ToolNameNormalizer.normalize("Searching tools"))
        assertEquals("get_message_context", ToolNameNormalizer.normalize("Context Reconstruction"))
        assertEquals("rag.list_docs", ToolNameNormalizer.normalize("Listing knowledge base"))
        assertEquals("rag.search", ToolNameNormalizer.normalize("Searching knowledge"))
        assertEquals("get_conversation", ToolNameNormalizer.normalize("Reading conversation history"))
        assertEquals("rag.search", ToolNameNormalizer.normalize("rag.search"))
    }

    @Test
    fun `ContextOrchestrator replays canonical tool names and preserves tool arguments`() = runTest {
        val spillover = SpilloverResultStore()
        val messages = listOf(
            Message("u1", "c1", Message.Role.USER, "Check context bugs", 1_000L),
            Message("a1", "c1", Message.Role.ASSISTANT, "", 2_000L),
            Message(
                id = "t1",
                conversationId = "c1",
                role = Message.Role.TOOL,
                content = "Found tool.search results",
                createdAtEpochMs = 3_000L,
                metadata = MessageMetadata(
                    toolCallId = "call-1",
                    toolName = "Found 5 tools",
                    toolArgsJson = """{"query":"rag search"}"""
                )
            ),
            Message("u2", "c1", Message.Role.USER, "Now inspect details", 4_000L)
        )
        val built = ContextOrchestrator(
            conversationProvider = ConversationContextProvider(spilloverStore = spillover),
            memoryProvider = MemoryContextProvider { _, _, _ -> emptyList() },
            taskProvider = TaskContextProvider { emptyList() },
            messagesProvider = { messages }
        ).buildContext(
            query = "Now inspect details",
            conversationId = "c1",
            currentUserId = "u2",
            workspaceId = null,
            taskId = null,
            contextWindowTokens = 64_000,
            excludeCurrentRequest = true
        )

        val assistantWithCalls = built.messages.first { it.role == ChatMessage.Role.ASSISTANT && it.toolCalls.isNotEmpty() }
        assertEquals("tool.search", assistantWithCalls.toolCalls.single().toolId)
        assertEquals("""{"query":"rag search"}""", assistantWithCalls.toolCalls.single().argumentsJson)
    }

    @Test
    fun `CompactionManager deduplicates tool outputs filters no-ops and tracks activeGoal`() {
        val messages = listOf(
            Message("u1", "c1", Message.Role.USER, "Task A: audit tools file and fix parser", 1_000L),
            Message("a1", "c1", Message.Role.ASSISTANT, "Completed tool parser fixes across SafeTools.", 2_000L),
            Message(
                "t1", "c1", Message.Role.TOOL, "No memories stored yet.", 3_000L,
                metadata = MessageMetadata(toolCallId = "c-1", toolName = "memory.recall")
            ),
            Message(
                "t2", "c1", Message.Role.TOOL, "No memories stored yet.", 4_000L,
                metadata = MessageMetadata(toolCallId = "c-2", toolName = "search_memory")
            ),
            Message(
                "t3", "c1", Message.Role.TOOL, "exit=0 build succeeded cleanly", 5_000L,
                metadata = MessageMetadata(toolCallId = "c-3", toolName = "terminal.run")
            ),
            Message("u2", "c1", Message.Role.USER, "Task B: now inspect context compaction bugs in detail", 6_000L),
            Message("a2", "c1", Message.Role.ASSISTANT, "Found compaction and reconstruction issues.", 7_000L),
            Message("u3", "c1", Message.Role.USER, "keep1", 8_000L),
            Message("a3", "c1", Message.Role.ASSISTANT, "keep2", 9_000L),
            Message("u4", "c1", Message.Role.USER, "keep3", 10_000L),
            Message("a4", "c1", Message.Role.ASSISTANT, "keep4", 11_000L)
        )
        val state = CompactionManager().buildStructuredState(messages, "c1")
        assertEquals("Task A: audit tools file and fix parser", state.goal)
        assertEquals("Task B: now inspect context compaction bugs in detail", state.activeGoal)
        val rendered = state.render()
        assertTrue(rendered.contains("- active_goal: Task B:"))
        assertFalse(rendered.contains("No memories stored yet."))
        assertTrue(rendered.contains("exit=0 build succeeded cleanly"))
    }

    @Test
    fun `TaskContextProvider skips active current turn RUNNING leak and orchestrator emits Continue checkpoint`() = runTest {
        val currentTurnTask = Task(
            id = "task-now",
            title = "Do the next context fix",
            status = Task.Status.RUNNING,
            conversationId = "c1",
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L
        )
        val backgroundTask = Task(
            id = "task-bg",
            title = "Background indexing",
            status = Task.Status.RUNNING,
            conversationId = "c1",
            createdAtEpochMs = 500L,
            updatedAtEpochMs = 500L
        )
        val taskItems = TaskContextProvider { listOf(currentTurnTask, backgroundTask) }
            .fetch(conversationId = "c1", taskId = "task-now")
        assertEquals(listOf("task-bg"), taskItems.map { it.sourceId })

        val messages = listOf(
            Message("u1", "c1", Message.Role.USER, "Fix compaction and KV cache", 1_000L),
            Message(
                id = "a1",
                conversationId = "c1",
                role = Message.Role.ASSISTANT,
                content = "Partial findings so far...",
                createdAtEpochMs = 2_000L,
                metadata = MessageMetadata(
                    isInterrupted = true,
                    agentSteps = listOf(
                        AgentStepRecord("s1", "code_read", "Read CompactionManager.kt", status = "done", toolId = "code.read")
                    )
                )
            ),
            Message("u2", "c1", Message.Role.USER, "Continue.", 3_000L)
        )
        val built = ContextOrchestrator(
            conversationProvider = ConversationContextProvider(),
            memoryProvider = MemoryContextProvider { _, _, _ -> emptyList() },
            taskProvider = TaskContextProvider { listOf(currentTurnTask) },
            messagesProvider = { messages }
        ).buildContext(
            query = "Continue.",
            conversationId = "c1",
            currentUserId = "u2",
            workspaceId = null,
            taskId = "task-now",
            contextWindowTokens = 64_000,
            excludeCurrentRequest = true
        )
        val activeTurnSystem = built.messages.firstOrNull {
            it.role == ChatMessage.Role.SYSTEM && it.content.startsWith("[ACTIVE TURN CONTEXT]")
        }
        assertNotNull(activeTurnSystem)
        assertTrue(activeTurnSystem!!.content.contains("[RESUME CHECKPOINT]"))
        assertTrue(activeTurnSystem.content.contains("Fix compaction and KV cache"))
        assertFalse(activeTurnSystem.content.contains("Do the next context fix — RUNNING"))
    }

    @Test
    fun `reconstructDecisions ignores markdown Fix and Reason bullets and avoids false general OUTDATED tags`() {
        val messages = listOf(
            Message(
                id = "a1",
                conversationId = "c1",
                role = Message.Role.ASSISTANT,
                createdAtEpochMs = 1_000L,
                content = """
                    - **Fix:** Parse Math.sqrt properly in evaluator.
                    - **Reason:** Previous regex stripped letters silently.
                    | Component | Status | Notes |
                    We decided to use SQLite for local persistence.
                """.trimIndent()
            ),
            Message(
                id = "a2",
                conversationId = "c1",
                role = Message.Role.ASSISTANT,
                createdAtEpochMs = 2_000L,
                content = """
                    - **Fix:** Always use canonical paths in WorkspaceContext.
                    Switched to Room database instead of raw SQLite helpers.
                """.trimIndent()
            )
        )
        val decisions = ContextReconstructionEngine.reconstructDecisions(messages, maxDecisions = 10)
        assertTrue(decisions.none { it.statement.contains("**Fix:**") || it.statement.contains("**Reason:**") })
        assertTrue(decisions.none { it.statement.contains("|") })
        assertEquals(2, decisions.size)
        val outdated = decisions.filter { it.status == ContextReconstructionEngine.DecisionStatus.OUTDATED }
        assertEquals(1, outdated.size)
        assertEquals("database", outdated.single().topic)
    }

    @Test
    fun `ConversationContextProvider spills large tool outputs and exposes neuron cache URI`() = runTest {
        val store = SpilloverResultStore()
        val largeContent = (1..80).joinToString("\n") { "line $it: exit=0 detailed build output payload" }
        val messages = listOf(
            Message(
                id = "t-big",
                conversationId = "conv-9",
                role = Message.Role.TOOL,
                content = largeContent,
                createdAtEpochMs = 1_000L,
                metadata = MessageMetadata(toolCallId = "call-99", toolName = "rag.search")
            )
        )
        val items = ConversationContextProvider(spilloverStore = store)
            .fetch(messages, conversationId = "conv-9", currentUserId = null)
        val rendered = items.single().content
        assertTrue(rendered.contains(SpilloverResultStore.URI_SCHEME_PREFIX))
        val uriMatch = Regex("""neuron://cache/[^\s;)]+""").find(rendered)?.value
        assertNotNull(uriMatch)
        val page = store.readPage(uriMatch!!, startLine = 1, endLine = 10)
        assertNotNull(page)
        assertTrue(page!!.content.contains("line 1:"))
    }

    @Test
    fun `ToolUsingAgent keeps static system prefix byte-identical across non-visual and visual turns`() = runTest {
        val seenPrefixes = mutableListOf<String>()
        val seenHistories = mutableListOf<List<ChatMessage>>()
        val registry = InMemoryToolRegistry()
        registry.register(object : Tool {
            override val id = "time.now"
            override val title = "Time"
            override val description = "Get current time"
            override val requiredCapabilities = emptySet<Capability>()
            override val parametersSchemaJson = """{"type":"object","properties":{}}"""
            override suspend fun execute(argumentsJson: String) = ToolResult.Success("now")
        })
        val fakeProvider = object : AIProvider {
            override val id = "fake"
            override val displayName = "Fake"
            override suspend fun listModels(): List<Model> = emptyList()
            override suspend fun complete(request: CompletionRequest): Completion =
                Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "ok"), request.model.id)
            override fun stream(request: CompletionRequest): Flow<StreamEvent> = flow {
                seenPrefixes += request.messages.first().content
                seenHistories += request.messages
                emit(StreamEvent.Delta("ok"))
                emit(StreamEvent.Completed)
            }
        }
        val agent = ToolUsingAgent(
            provider = fakeProvider,
            model = Model("m1", "M1", contextWindowTokens = 64_000, supportsTools = true),
            toolRegistry = registry,
            toolExecutor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null)
        )
        agent.run(AgentGoal(instruction = "hello there", conversationId = "c1")).toList()
        agent.run(AgentGoal(instruction = "draw a 3D car cone chart diagram", conversationId = "c1")).toList()

        assertEquals(2, seenPrefixes.size)
        assertEquals(seenPrefixes[0], seenPrefixes[1])
        assertTrue(seenHistories[1].any { it.role == ChatMessage.Role.SYSTEM && it.content.startsWith("[TURN FORMAT GUIDES]") })
        assertEquals(ChatMessage.Role.USER, seenHistories[1].last().role)
    }
}
