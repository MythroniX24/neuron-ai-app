package com.neuron.ai.context

import com.neuron.ai.TestDispatchers
import com.neuron.ai.context.budget.TokenBudgetManager
import com.neuron.ai.context.compaction.CompactionManager
import com.neuron.ai.context.orchestrator.ContextOrchestrator
import com.neuron.ai.context.providers.MemoryContextProvider
import com.neuron.ai.context.providers.TaskContextProvider
import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.memory.MemoryEntry
import com.neuron.ai.core.memory.MemoryStore
import com.neuron.ai.core.memory.MemoryType
import com.neuron.ai.data.agent.ParallelTaskScheduler
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.ConversationEntity
import com.neuron.ai.data.db.MessageEntity
import com.neuron.ai.data.memory.MemoryExtractionEngine
import com.neuron.ai.data.memory.MemoryManager
import com.neuron.ai.data.tool.HistoricalContextTools
import com.neuron.ai.data.tool.InMemoryToolRegistry
import com.neuron.ai.data.tool.ParallelExecuteTool
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class ContextIntelligenceAndParallelEngineTest {

    private class InMemoryStore : MemoryStore {
        private val list = MutableStateFlow<List<MemoryEntry>>(emptyList())
        private val enabledFlow = MutableStateFlow(true)
        override val entries: Flow<List<MemoryEntry>> = list
        override val enabled: Flow<Boolean> = enabledFlow

        override suspend fun put(type: MemoryType, scopeId: String, key: String, value: String): MemoryEntry {
            val now = System.currentTimeMillis()
            val cur = list.value.toMutableList()
            val idx = cur.indexOfFirst { it.type == type && it.scopeId == scopeId && it.key == key }
            val entry = if (idx >= 0) {
                cur[idx].copy(value = value, updatedAtEpochMs = now).also { cur[idx] = it }
            } else {
                MemoryEntry(
                    id = "mem-" + UUID.randomUUID().toString().take(8),
                    type = type,
                    scopeId = scopeId,
                    key = key,
                    value = value,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                ).also { cur += it }
            }
            list.value = cur
            return entry
        }

        override suspend fun get(type: MemoryType, scopeId: String, key: String): MemoryEntry? =
            list.value.firstOrNull { it.type == type && it.scopeId == scopeId && it.key == key }

        override suspend fun relevant(type: MemoryType, scopeId: String, limit: Int): List<MemoryEntry> =
            list.value.filter { it.type == type && (it.scopeId == scopeId || it.scopeId == "global") }.take(limit)

        override suspend fun delete(entryId: String) {
            list.value = list.value.filterNot { it.id == entryId }
        }

        override suspend fun clearScope(type: MemoryType, scopeId: String) {
            list.value = list.value.filterNot { it.type == type && it.scopeId == scopeId }
        }

        override suspend fun clearAll() { list.value = emptyList() }
        override suspend fun setEnabled(enabled: Boolean) { enabledFlow.value = enabled }
    }

    private class InMemoryConversationDao : ConversationDao {
        val convs = MutableStateFlow<List<ConversationEntity>>(emptyList())
        val msgs = MutableStateFlow<List<MessageEntity>>(emptyList())

        override fun observeConversations(): Flow<List<ConversationEntity>> = convs
        override suspend fun getConversation(id: String): ConversationEntity? = convs.value.firstOrNull { it.id == id }
        override fun observeConversation(id: String): Flow<ConversationEntity?> = convs.map { l -> l.firstOrNull { it.id == id } }
        override suspend fun upsertConversation(conversation: ConversationEntity) {
            convs.value = convs.value.filterNot { it.id == conversation.id } + conversation
        }
        override suspend fun renameConversation(id: String, title: String, updatedAt: Long) {}
        override suspend fun setConversationModel(id: String, providerId: String?, modelId: String?, updatedAt: Long) {}
        override suspend fun touchConversation(id: String, updatedAt: Long) {}
        override suspend fun setPinned(id: String, pinned: Boolean) {}
        override suspend fun setConversationWorkspace(id: String, workspaceId: String?) {}
        override suspend fun setWorkspacePolicy(id: String, allowOutside: Boolean, askPerm: Boolean) {}
        override suspend fun setTerminalEnabled(id: String, enabled: Boolean) {}
        override suspend fun setBrowserEnabled(id: String, enabled: Boolean) {}
        override suspend fun deleteConversation(id: String) {}
        override suspend fun searchConversations(query: String): List<ConversationEntity> = emptyList()
        override suspend fun upsertMessage(message: MessageEntity) { msgs.value = msgs.value + message }
        override fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
            msgs.map { l -> l.filter { it.conversationId == conversationId } }
        override suspend fun getMessage(id: String): MessageEntity? = msgs.value.firstOrNull { it.id == id }
        override suspend fun getMessages(conversationId: String): List<MessageEntity> =
            msgs.value.filter { it.conversationId == conversationId }.sortedBy { it.createdAtEpochMs }
        override suspend fun deleteMessage(id: String) {}
        override suspend fun deleteMessagesOf(id: String) {}
        override suspend fun allConversationsOnce(): List<ConversationEntity> = convs.value
        override suspend fun recentSearchableMessages(limit: Int): List<MessageEntity> = msgs.value.take(limit)
        override suspend fun searchMessagesBySubstring(query: String, limit: Int): List<MessageEntity> =
            msgs.value.filter { it.content.contains(query, ignoreCase = true) }.take(limit)
        override suspend fun recentSearchableMessagesPaged(limit: Int, offset: Int): List<MessageEntity> =
            msgs.value.drop(offset).take(limit)
        override suspend fun searchMessagesFts(ftsQuery: String, limit: Int): List<MessageEntity> =
            searchMessagesBySubstring(ftsQuery.removeSuffix("*"), limit)

        override suspend fun setConversationsWorkspaceForProject(projectId: String, workspaceId: String?) {}
        override suspend fun clearProjectFromConversations(projectId: String) {}
        override fun observeProjectConversations(projectId: String) =
            kotlinx.coroutines.flow.flowOf(emptyList<ConversationEntity>())
        override suspend fun countFtsHitsPerConversation(ftsQuery: String) =
            emptyList<com.neuron.ai.data.db.ConversationHitCount>()
    }

    @Test
    fun `proactive 78 percent compaction preserves instructions decisions and leaves raw history untouched`() = runTest {
        val rawHistory = mutableListOf<Message>()
        val now = 2_000_000L
        rawHistory += Message("u1", "c1", Message.Role.USER, "Always use Room database and keep architecture layered.", now - 10_000)
        repeat(10) { idx ->
            val pad = "detail ".repeat(140)
            rawHistory += Message("m$idx", "c1", Message.Role.ASSISTANT, "Decision step $idx resolved safely $pad", now - (9_000 - idx * 500))
        }
        rawHistory += Message("u-latest", "c1", Message.Role.USER, "Continue building the next module.", now)
        val originalSize = rawHistory.size

        val orchestrator = ContextOrchestrator(
            memoryProvider = MemoryContextProvider { _, _, _ -> emptyList() },
            taskProvider = TaskContextProvider { emptyList() },
            messagesProvider = { rawHistory.toList() },
            budgetManager = TokenBudgetManager(compactionTriggerPercent = 78)
        )

        val built = orchestrator.buildContext(
            query = "Continue building the next module.",
            conversationId = "c1",
            currentUserId = "u-latest",
            workspaceId = null,
            taskId = null,
            contextWindowTokens = 4_000,
            excludeCurrentRequest = true
        )

        assertTrue(built.compacted)
        assertTrue(built.operations.any { it.type == ContextOrchestrator.ContextOpType.COMPACTION })
        assertEquals(originalSize, rawHistory.size) // original history never deleted/mutated
        val sysDigest = built.messages.firstOrNull { it.content.contains("compacted summary") }?.content.orEmpty()
        assertTrue(sysDigest.contains("Always use Room database"))
    }

    @Test
    fun `memory extraction archives superseded decisions and tools retrieve active vs outdated context`() = runTest {
        val store = InMemoryStore()
        val memManager = MemoryManager(store)
        val extractor = MemoryExtractionEngine(memManager)
        val dao = InMemoryConversationDao()

        dao.upsertConversation(ConversationEntity("c-old", "Auth & Build Setup", 1_000L, 5_000L, null, null))
        dao.upsertMessage(MessageEntity("msg-1", "c-old", "USER", "Always use npm for frontend builds and keep OAuth login simple.", 1_000L, "[]", null))
        dao.upsertMessage(MessageEntity("msg-2", "c-old", "ASSISTANT", "Agreed, configuring npm and OAuth login.", 2_000L, "[]", null))
        dao.upsertMessage(MessageEntity("msg-3", "c-old", "USER", "Switch to pnpm because pnpm is much faster.", 3_000L, "[]", null))
        dao.upsertMessage(MessageEntity("msg-4", "c-old", "ASSISTANT", "Switched to pnpm cleanly.", 4_000L, "[]", null))

        // Automatic extraction with superseded tracking
        val firstRun = extractor.extractAndPersist("Always use npm for builds", "Using npm", "c-old", null)
        assertTrue(firstRun.any { it.key == "package_manager" && it.value == "npm" })

        val secondRun = extractor.extractAndPersist("Switch to pnpm for builds", "Switched to pnpm", "c-old", null)
        assertTrue(secondRun.any { it.key == "package_manager" && it.value == "pnpm" && it.previousValue == "npm" })

        // Secrets must never persist
        val secretRun = extractor.extractAndPersist("My name is Alice and always use api_key=sk-supersecret123456", "ok", "c-old", null)
        assertFalse(secretRun.any { it.value.contains("sk-supersecret") })

        val tools = HistoricalContextTools.all(
            dao = dao,
            memoryManager = memManager,
            workspaceScopeProvider = { null },
            conversationIdProvider = { "c-old" },
            dispatchers = TestDispatchers
        ).associateBy { it.id }

        val convSearch = tools.getValue("search_conversations").execute("""{"query":"OAuth login"}""")
        assertTrue(convSearch is ToolResult.Success && convSearch.output.contains("Auth & Build Setup"))

        val msgSearch = tools.getValue("search_messages").execute("""{"query":"authentication"}""") // semantic synonym -> OAuth/login
        assertTrue(msgSearch is ToolResult.Success && msgSearch.output.contains("msg-1"))

        val getConv = tools.getValue("get_conversation").execute("""{"conversationId":"c-old","limit":10}""")
        assertTrue(getConv is ToolResult.Success && getConv.output.contains("msg-3"))

        val msgCtx = tools.getValue("get_message_context").execute("""{"messageId":"msg-3"}""")
        assertTrue(msgCtx is ToolResult.Success && msgCtx.output.contains("[OUTDATED") && msgCtx.output.contains("[ACTIVE]"))

        val memSearch = tools.getValue("search_memory").execute("""{"query":"package"}""")
        assertTrue(memSearch is ToolResult.Success && memSearch.output.contains("pnpm") && memSearch.output.contains("[OUTDATED/PRIOR]"))
    }

    @Test
    fun `parallel scheduler enforces DAG dependencies, deduplication, and failure gating`() = runTest {
        val scheduler = ParallelTaskScheduler()
        val executionOrder = mutableListOf<String>()
        val callCount = AtomicInteger(0)

        val nodes = listOf(
            ParallelTaskScheduler.ScheduledNode("web", "web.search", """{"query":"kotlin"}""", isCacheableReadOnly = true),
            ParallelTaskScheduler.ScheduledNode("web_dup", "web.search", """{"query":"kotlin"}""", isCacheableReadOnly = true),
            ParallelTaskScheduler.ScheduledNode("file", "fs.readfile", """{"path":"README.md"}""", isCacheableReadOnly = true),
            ParallelTaskScheduler.ScheduledNode("edit", "fs.writefile", """{"path":"out.txt","content":"{{web.output}}"}""", dependsOn = listOf("web", "file"))
        )

        val outcomes = scheduler.executeDag(
            nodes = nodes,
            runner = { node, resolvedArgs ->
                callCount.incrementAndGet()
                if (node.id != "edit") delay(40)
                synchronized(executionOrder) { executionOrder += node.id }
                if (node.id == "edit") {
                    assertTrue(resolvedArgs.contains("WEB_OK"))
                }
                ToolResult.Success("${node.id.uppercase()}_OK")
            }
        )

        // Dependent 'edit' strictly ran AFTER both 'web' and 'file'
        assertTrue(executionOrder.last() == "edit")
        assertTrue(outcomes.all { it.result is ToolResult.Success })
        // Duplicate read call ('web' + 'web_dup') executed only once (+ 'file' + 'edit' = 3 calls)
        assertEquals(3, callCount.get())

        // Cycle validation catches cyclic DAG before execution
        val cycleErr = scheduler.validateDag(
            listOf(
                ParallelTaskScheduler.ScheduledNode("a", "web.search", "{}", dependsOn = listOf("b")),
                ParallelTaskScheduler.ScheduledNode("b", "fs.readfile", "{}", dependsOn = listOf("a"))
            )
        )
        assertTrue(cycleErr?.contains("Cyclic dependency") == true)

        // Failure gating prevents dependent node from running
        val dependentExecuted = AtomicInteger(0)
        val failNodes = listOf(
            ParallelTaskScheduler.ScheduledNode("step1", "web.search", "{}"),
            ParallelTaskScheduler.ScheduledNode("step2", "fs.writefile", "{}", dependsOn = listOf("step1"))
        )
        val failOutcomes = scheduler.executeDag(
            nodes = failNodes,
            runner = { node, _ ->
                if (node.id == "step1") ToolResult.Failure("network down")
                else {
                    dependentExecuted.incrementAndGet()
                    ToolResult.Success("should never run")
                }
            }
        )
        assertEquals(0, dependentExecuted.get())
        assertTrue(failOutcomes[1].result is ToolResult.Failure)
    }

    @Test
    fun `parallel_execute tool runs multi-tool DAG end-to-end via ToolRegistry`() = runTest {
        val registry = InMemoryToolRegistry()
        registry.register(object : Tool {
            override val id = "fake.read"
            override val title = "Read File"
            override val description = "Reads"
            override val requiredCapabilities = emptySet<com.neuron.ai.core.permissions.Capability>()
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchemaJson = "{}"
            override suspend fun execute(argumentsJson: String) = ToolResult.Success("FILE_DATA")
        })
        registry.register(object : Tool {
            override val id = "fake.web"
            override val title = "Web Search"
            override val description = "Searches"
            override val requiredCapabilities = emptySet<com.neuron.ai.core.permissions.Capability>()
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchemaJson = "{}"
            override suspend fun execute(argumentsJson: String) = ToolResult.Success("WEB_DATA")
        })
        val executor = object : com.neuron.ai.core.agent.ToolExecutor {
            override suspend fun execute(toolId: String, argumentsJson: String): ToolResult =
                registry.find(toolId)?.execute(argumentsJson) ?: ToolResult.Failure("Unknown")
        }
        val parallelTool = ParallelExecuteTool(registry, executor)
        val res = parallelTool.execute(
            """
            {
              "title": "Research + Inspect",
              "tasks": [
                {"id": "t1", "tool": "fake.web", "args": {}},
                {"id": "t2", "tool": "fake.read", "args": {}, "depends_on": ["t1"]}
              ]
            }
            """.trimIndent()
        )
        assertTrue(res is ToolResult.Success)
        val output = (res as ToolResult.Success).output
        assertTrue(output.contains("WEB_DATA") && output.contains("FILE_DATA"))
    }
}
