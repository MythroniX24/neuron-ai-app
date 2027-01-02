package com.neuron.ai.data.rag

import com.neuron.ai.TestDispatchers
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.ConversationEntity
import com.neuron.ai.data.db.MessageEntity
import com.neuron.ai.data.db.RagChunkEntity
import com.neuron.ai.data.db.RagDao
import com.neuron.ai.data.db.RagDocumentEntity
import com.neuron.ai.data.tool.RagTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RagRepositoryAndToolsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeRagDao : RagDao {
        private val docs = MutableStateFlow<List<RagDocumentEntity>>(emptyList())
        private val chunks = MutableStateFlow<List<RagChunkEntity>>(emptyList())

        override fun observeDocuments(): Flow<List<RagDocumentEntity>> =
            docs.map { it.sortedByDescending { d -> d.createdAtEpochMs } }

        override suspend fun getAllDocuments(): List<RagDocumentEntity> =
            docs.value.sortedByDescending { it.createdAtEpochMs }

        override suspend fun getAllChunks(): List<RagChunkEntity> = chunks.value

        override suspend fun insertDocument(doc: RagDocumentEntity) {
            docs.value = docs.value.filterNot { it.id == doc.id } + doc
        }

        override suspend fun insertChunks(chunks: List<RagChunkEntity>) {
            this.chunks.value = this.chunks.value + chunks
        }

        override suspend fun deleteChunksByDocument(documentId: String) {
            chunks.value = chunks.value.filterNot { it.documentId == documentId }
        }

        override suspend fun deleteDocument(documentId: String) {
            docs.value = docs.value.filterNot { it.id == documentId }
        }
    }

    private class FakeHistoryDao : ConversationDao {
        val convs = mutableMapOf<String, ConversationEntity>()
        val msgs = mutableListOf<MessageEntity>()

        override fun observeConversations(): Flow<List<ConversationEntity>> = MutableStateFlow(convs.values.toList())
        override suspend fun getConversation(id: String): ConversationEntity? = convs[id]
        override fun observeConversation(id: String): Flow<ConversationEntity?> = MutableStateFlow(convs[id])
        override suspend fun upsertConversation(conversation: ConversationEntity) { convs[conversation.id] = conversation }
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
        override suspend fun upsertMessage(message: MessageEntity) { msgs += message }
        override fun observeMessages(conversationId: String): Flow<List<MessageEntity>> = MutableStateFlow(emptyList())
        override suspend fun getMessage(id: String): MessageEntity? = null
        override suspend fun getMessages(conversationId: String): List<MessageEntity> = emptyList()
        override suspend fun deleteMessage(id: String) {}
        override suspend fun deleteMessagesOf(id: String) {}
        override suspend fun allConversationsOnce(): List<ConversationEntity> = convs.values.toList()
        override suspend fun recentSearchableMessages(limit: Int): List<MessageEntity> =
            msgs.filter { it.role == "USER" || it.role == "ASSISTANT" }.take(limit)
        override suspend fun searchMessagesBySubstring(query: String, limit: Int): List<MessageEntity> =
            msgs.filter { (it.role == "USER" || it.role == "ASSISTANT") && it.content.contains(query, ignoreCase = true) }.take(limit)
        override suspend fun recentSearchableMessagesPaged(limit: Int, offset: Int): List<MessageEntity> =
            msgs.filter { it.role == "USER" || it.role == "ASSISTANT" }.drop(offset).take(limit)
        override suspend fun searchMessagesFts(ftsQuery: String, limit: Int): List<MessageEntity> =
            searchMessagesBySubstring(ftsQuery.removeSuffix("*"), limit)

        override suspend fun setConversationsWorkspaceForProject(projectId: String, workspaceId: String?) {}
        override suspend fun clearProjectFromConversations(projectId: String) {}
        override fun observeProjectConversations(projectId: String) =
            kotlinx.coroutines.flow.flowOf(emptyList<ConversationEntity>())
        override suspend fun countFtsHitsPerConversation(ftsQuery: String) =
            emptyList<com.neuron.ai.data.db.ConversationHitCount>()
    }

    private lateinit var ragDao: FakeRagDao
    private lateinit var historyDao: FakeHistoryDao
    private lateinit var storageRoot: File
    private lateinit var repo: RagRepository

    @Before
    fun setUp() {
        ragDao = FakeRagDao()
        historyDao = FakeHistoryDao()
        storageRoot = tempFolder.newFolder("storage")
        repo = RagRepository(
            ragDao = ragDao,
            conversationDao = historyDao,
            dispatchers = TestDispatchers,
            textExtractor = { file -> file.readText() }
        )
    }

    @Test
    fun `rag tools index documents, search across docs and chats, prevent path traversal, and delete`() = runBlocking {
        // Seed past conversation
        historyDao.upsertConversation(
            ConversationEntity("c-old", "Vulkan Setup Chat", 100L, 100L, null, null)
        )
        historyDao.upsertMessage(
            MessageEntity("m-1", "c-old", "ASSISTANT", "Enable VK_KHR_shader_float16_int8 on Adreno GPU for fast llama.cpp inference.", 100L, "[]", null)
        )

        val notesFile = File(storageRoot, "architecture.md").apply {
            writeText("Neuron AI uses WorkManager for scheduled background prompts and ML Kit for offline OCR.")
        }
        val tools = RagTools.all(repo, { storageRoot }, TestDispatchers).associateBy { it.id }

        // 1. Index relative path inside storage root
        val idxRes = tools.getValue("rag.index_file").execute("""{"path":"architecture.md","title":"App Arch"}""")
        assertTrue(idxRes is ToolResult.Success)
        assertTrue((idxRes as ToolResult.Success).output.contains("App Arch"))

        // 2. Re-indexing same file overwrites cleanly without duplicating docs
        notesFile.writeText("Updated notes: Neuron AI uses WorkManager plus Jetpack Compose.")
        tools.getValue("rag.index_file").execute("""{"path":"architecture.md","title":"App Arch"}""")
        assertEquals(1, repo.listDocuments().size)

        // 3. Search docs only
        val docHit = tools.getValue("rag.search").execute("""{"query":"WorkManager","scope":"docs"}""") as ToolResult.Success
        assertTrue(docHit.output.contains("App Arch"))
        assertFalse(docHit.output.contains("Vulkan Setup Chat"))

        // 4. Search chats only
        val chatHit = tools.getValue("rag.search").execute("""{"query":"Adreno llama.cpp","scope":"chats"}""") as ToolResult.Success
        assertTrue(chatHit.output.contains("Vulkan Setup Chat"))
        assertFalse(chatHit.output.contains("App Arch"))

        // 5. Path traversal outside root must fail safely
        val outside = File(tempFolder.root, "secret.txt").apply { writeText("top secret") }
        val escapeRes = tools.getValue("rag.index_file").execute("""{"path":"../secret.txt"}""")
        assertTrue(escapeRes is ToolResult.Failure)

        // 6. Blank file should fail cleanly
        File(storageRoot, "empty.txt").writeText("   ")
        val blankRes = tools.getValue("rag.index_file").execute("""{"path":"empty.txt"}""")
        assertTrue(blankRes is ToolResult.Failure)

        // 7. List & remove
        val listRes = tools.getValue("rag.list_docs").execute("{}") as ToolResult.Success
        assertTrue(listRes.output.contains("App Arch"))
        val remRes = tools.getValue("rag.remove_doc").execute("""{"document":"App Arch"}""")
        assertTrue(remRes is ToolResult.Success)
        assertTrue(repo.listDocuments().isEmpty())
    }
}
