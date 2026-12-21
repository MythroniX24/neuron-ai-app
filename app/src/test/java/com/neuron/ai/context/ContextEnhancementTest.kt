package com.neuron.ai.context

import com.neuron.ai.context.budget.ContextTokenEstimator
import com.neuron.ai.context.budget.TokenBudgetManager
import com.neuron.ai.context.cache.ContextCacheManager
import com.neuron.ai.context.compaction.CompactionCheckpointStore
import com.neuron.ai.context.compaction.CompactionManager
import com.neuron.ai.context.compaction.SealedCheckpoint
import com.neuron.ai.context.model.ContextItem
import com.neuron.ai.context.model.ContextPriority
import com.neuron.ai.context.model.ContextProfile
import com.neuron.ai.context.model.ContextSourceType
import com.neuron.ai.context.orchestrator.ContextOrchestrator
import com.neuron.ai.context.providers.ConversationContextProvider
import com.neuron.ai.context.providers.MemoryContextProvider
import com.neuron.ai.context.providers.RagContextProvider
import com.neuron.ai.context.providers.RagPassageCandidate
import com.neuron.ai.context.providers.TaskContextProvider
import com.neuron.ai.context.providers.WorkspaceContextProvider
import com.neuron.ai.context.providers.WorkspaceContextSnapshot
import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.memory.MemoryEntry
import com.neuron.ai.core.memory.MemoryType
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ProposedToolCall
import com.neuron.ai.data.agent.InLoopContextGuard
import com.neuron.ai.data.context.ContextCoordinatorBridge
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextEnhancementTest {

    @Test
    fun `token estimator weights non-ascii Devanagari higher than ASCII prose and calibrates`() {
        val english = ContextTokenEstimator.estimateTextTokens("Hello world this is plain ASCII prose text")
        val hindi = ContextTokenEstimator.estimateTextTokens("नमस्ते दुनिया यह हिंदी पाठ है जो अधिक टोकन लेता है")
        assertTrue(hindi > english)

        ContextTokenEstimator.recordUsageCalibration("prov-1", "model-a", 1_000, 1_400)
        val factor = ContextTokenEstimator.calibrationFactorFor("prov-1", "model-a")
        assertTrue(factor > 1.05f)
    }

    @Test
    fun `bounded P2 recent tool protection prevents starvation in 50-tool conversation`() = runTest {
        val messages = buildList {
            add(Message("sys", "c1", Message.Role.SYSTEM, "Base prompt", 10L))
            repeat(50) { idx ->
                add(Message("u$idx", "c1", Message.Role.USER, "run step $idx", (100 + idx * 3).toLong()))
                add(Message("a$idx", "c1", Message.Role.ASSISTANT, "", (101 + idx * 3).toLong()))
                add(
                    Message(
                        "t$idx", "c1", Message.Role.TOOL,
                        "exit=0\n" + "line ".repeat(350),
                        (102 + idx * 3).toLong(),
                        metadata = MessageMetadata(toolCallId = "call-$idx", toolName = "terminal.run")
                    )
                )
            }
            add(Message("u-now", "c1", Message.Role.USER, "final question", 5_000L))
        }

        val items = ConversationContextProvider().fetch(messages, "c1", "u-now", ContextProfile.CLOUD_MEDIUM)
        val p2Tools = items.filter { it.sourceType == ContextSourceType.TOOL_RESULT && it.priority == ContextPriority.TASK_STATE }
        assertTrue(p2Tools.size <= ConversationContextProvider.MAX_PROTECTED_RECENT_TOOLS)
        val repairedTool = items.first { it.id == "t10" }
        assertEquals("terminal.run", repairedTool.toolName)

        // Fits cleanly without hitting Impossible fallback.
        val budget = TokenBudgetManager().computeBudget(32_000, reservedSystemAndToolTokens = 2_000)
        val fit = TokenBudgetManager().fitToBudget(items, budget)
        assertFalse(fit is TokenBudgetManager.FitResult.Impossible)
    }

    @Test
    fun `turnGroupId keeps user and assistant items atomic during over-budget eviction`() {
        val budget = TokenBudgetManager().computeBudget(4_000)
        val items = listOf(
            ContextItem("u1", ContextSourceType.CONVERSATION, "u1", ContextPriority.RECENT_CHAT, 0.2f, "a".repeat(300), timestampMs = 1L, turnGroupId = "g1"),
            ContextItem("a1", ContextSourceType.CONVERSATION, "a1", ContextPriority.RECENT_CHAT, 0.2f, "b".repeat(12_000), timestampMs = 2L, turnGroupId = "g1"),
            ContextItem("u2", ContextSourceType.CONVERSATION, "u2", ContextPriority.RECENT_CHAT, 0.9f, "recent user", timestampMs = 3L, turnGroupId = "g2"),
            ContextItem("a2", ContextSourceType.CONVERSATION, "a2", ContextPriority.RECENT_CHAT, 0.9f, "recent answer", timestampMs = 4L, turnGroupId = "g2")
        )
        val fit = TokenBudgetManager().fitToBudget(items, budget) as TokenBudgetManager.FitResult.OverBudget
        val keptIds = fit.items.map { it.id }
        val droppedIds = fit.dropped.map { it.id }
        assertTrue("u1" in droppedIds && "a1" in droppedIds)
        assertTrue("u2" in keptIds && "a2" in keptIds)
    }

    @Test
    fun `orchestrator orders static system, checkpoints, chat turns, then active turn context`() = runTest {
        val messages = listOf(
            Message("sys", "c1", Message.Role.SYSTEM, "Static base instruction", 10L),
            Message("u1", "c1", Message.Role.USER, "hello", 20L),
            Message("a1", "c1", Message.Role.ASSISTANT, "hi!", 30L),
            Message("u2", "c1", Message.Role.USER, "check README", 40L)
        )
        val cache = ContextCacheManager()
        val orch = ContextOrchestrator(
            memoryProvider = MemoryContextProvider.withQuerySearch(
                relevant = { type, _, _ ->
                    if (type == MemoryType.USER_PREFERENCE) {
                        listOf(MemoryEntry("m1", MemoryType.USER_PREFERENCE, "global", "lang", "Kotlin", 1L, 1L))
                    } else emptyList()
                },
                querySearch = { _, _, _, _ -> emptyList() }
            ),
            taskProvider = TaskContextProvider { emptyList() },
            messagesProvider = { messages },
            workspaceProvider = WorkspaceContextProvider { wsId, _ ->
                WorkspaceContextSnapshot(
                    workspaceId = wsId ?: "ws",
                    name = "Demo",
                    rootPath = "/ws",
                    modeLabel = "App Workspace",
                    allowOutsideWorkspace = false,
                    activeFilePath = "README.md"
                )
            },
            ragProvider = RagContextProvider { _, _ ->
                listOf(RagPassageCandidate("c1", "Spec", "Section 1", "Kotlin spec rule", 0.9f))
            },
            cacheManager = cache
        )

        val built = orch.buildContext(
            query = "check README",
            conversationId = "c1",
            currentUserId = "u2",
            workspaceId = "ws-1",
            taskId = null,
            contextWindowTokens = 64_000,
            reservedSystemAndToolTokens = 3_000
        )

        assertNotNull(built.debugSnapshot)
        assertFalse(built.debugSnapshot!!.cacheHit)
        assertEquals("Static base instruction", built.messages.first().content)
        val activeIdx = built.messages.indexOfFirst { it.content.contains("[ACTIVE TURN CONTEXT]") }
        assertTrue(activeIdx > 0 && activeIdx < built.messages.lastIndex)
        assertTrue(built.messages[activeIdx].content.contains("README.md"))
        assertTrue(built.messages[activeIdx].content.contains("Kotlin"))

        // Second identical call hits content-addressed cache cleanly.
        val cached = orch.buildContext(
            query = "check README",
            conversationId = "c1",
            currentUserId = "u2",
            workspaceId = "ws-1",
            taskId = null,
            contextWindowTokens = 64_000,
            reservedSystemAndToolTokens = 3_000
        )
        assertTrue(cached.debugSnapshot!!.cacheHit)
    }

    @Test
    fun `compaction v2 rolls past 40 messages and persists sealed 20-message checkpoints`() = runTest {
        val saved = mutableListOf<SealedCheckpoint>()
        val store = object : CompactionCheckpointStore {
            override suspend fun loadCheckpoints(conversationId: String): List<SealedCheckpoint> = saved
            override suspend fun saveCheckpoint(checkpoint: SealedCheckpoint) { saved += checkpoint }
        }
        val manager = CompactionManager(checkpointStore = store)
        val messages = (1..55).map { idx ->
            Message(
                id = "m$idx",
                conversationId = "c1",
                role = if (idx % 2 == 1) Message.Role.USER else Message.Role.ASSISTANT,
                content = "step $idx modifying app/src/Module$idx.kt cleanly",
                createdAtEpochMs = idx.toLong() * 1_000L
            )
        }

        val count = manager.prepareCheckpoints(messages, "c1", keepRecentRaw = 8, maxSummaryTokens = 1_200)
        assertEquals(3, count) // 47 pre-recent messages -> 20 + 20 + 7
        assertEquals(2, saved.size) // Both full 20-msg chunks sealed & persisted
    }

    @Test
    fun `in-loop guard spills large tool output, compresses older tools, and builds progress ledger`() {
        val guard = InLoopContextGuard(spillThresholdChars = 5_000, maxSpilledPreviewChars = 2_000)
        val spilled = guard.recordAndBoundToolOutput("call-1", "fs.readfile", "line\n".repeat(4_000))
        assertTrue(spilled.length <= 2_000)
        assertTrue(spilled.contains("spilled"))

        val history = mutableListOf(
            ChatMessage(ChatMessage.Role.SYSTEM, "Immutable prefix"),
            ChatMessage(ChatMessage.Role.USER, "Refactor auth and UI")
        )
        repeat(5) { idx ->
            history += ChatMessage(
                ChatMessage.Role.ASSISTANT,
                "Running tool step $idx",
                toolCalls = listOf(ProposedToolCall("c-$idx", "fs.readfile", "{}"))
            )
            history += ChatMessage(
                ChatMessage.Role.TOOL,
                "exit=0\n" + "heavy payload line $idx ".repeat(300),
                toolCallId = "c-$idx"
            )
        }

        val note = guard.applyIfNeeded(
            history = history,
            windowTokens = 6_000,
            tools = emptyList(),
            providerId = "p",
            modelId = "m"
        )
        assertNotNull(note)
        assertEquals("Immutable prefix", history.first().content)
        // Newest tool output stays intact while older ones shrink or fold into ledger.
        assertTrue(history.any { it.role == ChatMessage.Role.TOOL && it.content.contains("heavy payload line 4") })
    }

    @Test
    fun `implicit recall detection and RRF fusion score multi-signal hits cleanly`() {
        assertTrue(
            ContextReconstructionEngine.shouldAutoProbeImplicitRecall(
                "continue the OmniRoute migration plan",
                listOf("hi", "hello there")
            )
        )
        val fused = ContextReconstructionEngine.fuseReciprocalRank(
            listOf(
                1.0 to listOf("m2", "m1"),
                1.0 to listOf("m1", "m3")
            )
        )
        assertTrue(fused.getValue("m1") > fused.getValue("m3"))
        assertEquals("omniroute* OR migration*", ContextCoordinatorBridge.buildSafeFtsQuery("OmniRoute!!! migration??"))
    }
}
