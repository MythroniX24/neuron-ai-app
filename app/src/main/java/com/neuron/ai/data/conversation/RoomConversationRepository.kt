package com.neuron.ai.data.conversation

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.core.conversation.ConversationRepository
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.MessageCodec
import com.neuron.ai.data.db.toDomain
import com.neuron.ai.data.db.toEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Room-backed source of truth for conversations (Phase 1).
 * All writes happen off the main dispatcher; search matches titles and contents.
 */
class RoomConversationRepository(
    private val dao: ConversationDao,
    dispatchers: DispatcherProvider,
    json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
    private val database: RoomDatabase? = null
) : ConversationRepository {

    private val io = dispatchers.io
    private val codec = MessageCodec(json)

    override val conversations: Flow<List<Conversation>> =
        dao.observeConversations()
            .map { list -> list.map { it.toDomain() } }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()

    override fun messagesOf(conversationId: String): Flow<List<Message>> =
        dao.observeMessages(conversationId)
            .map { list -> list.map { it.toDomain(codec) } }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()

    override suspend fun getConversation(conversationId: String): Conversation? =
        withContext(io) { dao.getConversation(conversationId)?.toDomain() }

    override suspend fun createConversation(
        title: String,
        providerId: String?,
        modelId: String?
    ): Conversation = withContext(io) {
        val now = clock()
        val conversation = Conversation(
            id = "conv-" + UUID.randomUUID().toString().take(8),
            title = title.ifBlank { "New chat" },
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            providerId = providerId ?: com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_PROVIDER_ID,
            modelId = modelId ?: com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_MODEL_ID,
            workspaceId = com.neuron.ai.data.workspace.WorkspaceManagerImpl.APP_WORKSPACE_ID
        )
        dao.upsertConversation(conversation.toEntity())
        conversation
    }

    override suspend fun createConversation(
        title: String,
        id: String,
        providerId: String?,
        modelId: String?
    ): Conversation = withContext(io) {
        val now = clock()
        val conversation = Conversation(
            id = id,
            title = title.ifBlank { "New chat" },
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            providerId = providerId ?: com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_PROVIDER_ID,
            modelId = modelId ?: com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_MODEL_ID,
            workspaceId = com.neuron.ai.data.workspace.WorkspaceManagerImpl.APP_WORKSPACE_ID
        )
        dao.upsertConversation(conversation.toEntity())
        conversation
    }

    override suspend fun createConversationInProject(
        projectId: String,
        title: String,
        workspaceId: String?,
        providerId: String?,
        modelId: String?
    ): Conversation = withContext(io) {
        val now = clock()
        val conversation = Conversation(
            id = "conv-" + UUID.randomUUID().toString().take(8),
            title = title.ifBlank { "New chat" },
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            providerId = providerId ?: com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_PROVIDER_ID,
            modelId = modelId ?: com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_MODEL_ID,
            workspaceId = workspaceId,
            projectId = projectId
        )
        dao.upsertConversation(conversation.toEntity())
        conversation
    }

    override suspend fun syncProjectConversationsWorkspace(projectId: String, workspaceId: String?) =
        withContext(io) {
            dao.setConversationsWorkspaceForProject(projectId, workspaceId)
        }

    override suspend fun renameConversation(conversationId: String, title: String) =
        withContext(io) {
            dao.renameConversation(conversationId, title.ifBlank { "Untitled" }, clock())
        }

    override suspend fun setConversationPinned(conversationId: String, pinned: Boolean) =
        withContext(io) { dao.setPinned(conversationId, pinned) }

    override suspend fun setConversationWorkspace(conversationId: String, workspaceId: String?) =
        withContext(io) { dao.setConversationWorkspace(conversationId, workspaceId) }

    override suspend fun setWorkspacePolicy(
        conversationId: String,
        allowOutsideWorkspace: Boolean,
        askPermissionOutsideWorkspace: Boolean
    ) = withContext(io) {
        dao.setWorkspacePolicy(conversationId, allowOutsideWorkspace, askPermissionOutsideWorkspace)
    }

    override suspend fun setConversationTerminal(conversationId: String, enabled: Boolean) =
        withContext(io) { dao.setTerminalEnabled(conversationId, enabled) }

    override suspend fun setConversationBrowser(conversationId: String, enabled: Boolean) =
        withContext(io) { dao.setBrowserEnabled(conversationId, enabled) }

    override suspend fun setConversationModel(
        conversationId: String,
        providerId: String?,
        modelId: String?
    ) = withContext(io) {
        dao.setConversationModel(conversationId, providerId, modelId, clock())
        Unit
    }

    override suspend fun appendMessage(
        conversationId: String,
        role: Message.Role,
        content: String,
        attachments: List<com.neuron.ai.core.conversation.Attachment>,
        metadata: MessageMetadata?
    ): Message = withContext(io) {
        val message = Message(
            id = "msg-" + UUID.randomUUID().toString().take(8),
            conversationId = conversationId,
            role = role,
            content = content,
            createdAtEpochMs = clock(),
            attachments = attachments,
            metadata = metadata
        )
        dao.upsertMessage(message.toEntity(codec))
        dao.touchConversation(conversationId, clock())
        message
    }

    override suspend fun updateMessage(messageId: String, content: String, metadata: MessageMetadata?) =
        updateMessageInternal(messageId, content, metadata, minTimestampMs = null, touchConversation = true)

    override suspend fun updateLiveDraftMessage(
        messageId: String,
        content: String,
        metadata: MessageMetadata?,
        minTimestampMs: Long?,
        touchConversation: Boolean
    ) = updateMessageInternal(
        messageId,
        content,
        metadata,
        minTimestampMs = minTimestampMs ?: clock(),
        touchConversation = touchConversation
    )

    private suspend fun updateMessageInternal(
        messageId: String,
        content: String,
        metadata: MessageMetadata?,
        minTimestampMs: Long?,
        touchConversation: Boolean
    ) = withContext(io) {
        val existing = dao.getMessage(messageId) ?: return@withContext
        val domain = existing.toDomain(codec)
        val updatedTs = if (minTimestampMs != null) {
            maxOf(domain.createdAtEpochMs, minTimestampMs)
        } else {
            domain.createdAtEpochMs
        }
        dao.upsertMessage(
            domain.copy(
                content = content,
                metadata = metadata ?: domain.metadata,
                createdAtEpochMs = updatedTs
            ).toEntity(codec)
        )
        if (touchConversation) {
            dao.touchConversation(existing.conversationId, clock())
        }
    }

    override suspend fun deleteMessage(messageId: String) = withContext(io) {
        dao.deleteMessage(messageId)
        Unit
    }

    override suspend fun deleteConversation(conversationId: String) = withContext(io) {
        dao.deleteConversationWithMessages(conversationId)
    }

    override suspend fun searchConversations(query: String): List<Conversation> =
        withContext(io) {
            if (query.isBlank()) emptyList()
            else dao.searchConversations(query.trim()).map { it.toDomain() }
        }

    /** Deletes the given message and every newer message — used by edit-and-resend. */
    override suspend fun deleteMessagesFrom(conversationId: String, messageId: String) =
        withContext(io) {
            val executeDelete: suspend () -> Unit = {
                val all = dao.getMessages(conversationId)
                val index = all.indexOfFirst { it.id == messageId }
                if (index >= 0) {
                    all.drop(index).forEach { dao.deleteMessage(it.id) }
                }
            }
            if (database != null) {
                database.withTransaction { executeDelete() }
            } else {
                executeDelete()
            }
        }

    override suspend fun forkConversation(
        sourceConversationId: String,
        upToMessageId: String?
    ): Conversation? = withContext(io) {
        val source = dao.getConversation(sourceConversationId)?.toDomain() ?: return@withContext null
        val allMessages = dao.getMessages(sourceConversationId)
        val cutIndex = if (upToMessageId != null) {
            allMessages.indexOfFirst { it.id == upToMessageId }.takeIf { it >= 0 } ?: (allMessages.size - 1)
        } else {
            allMessages.size - 1
        }
        val slice = if (cutIndex >= 0) allMessages.take(cutIndex + 1) else emptyList()
        val now = clock()
        val baseTitle = source.title.removeSuffix(" (Branch)").trim().ifBlank { "Branched Chat" }
        val branch = source.copy(
            id = "conv-" + UUID.randomUUID().toString().take(8),
            title = "$baseTitle (Branch)".take(80),
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            pinned = false
        )
        dao.upsertConversation(branch.toEntity())
        slice.forEachIndexed { idx, entity ->
            dao.upsertMessage(
                entity.copy(
                    id = "msg-" + UUID.randomUUID().toString().take(8),
                    conversationId = branch.id,
                    createdAtEpochMs = now + idx
                )
            )
        }
        branch
    }
}
