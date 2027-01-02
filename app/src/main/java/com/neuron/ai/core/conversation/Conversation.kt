package com.neuron.ai.core.conversation

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * A file attached to a message. Content lives in app-private storage;
 * only metadata is persisted in the database.
 */
@Serializable
data class Attachment(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    /** Path inside app-private storage; never a raw shared-storage path. */
    val localPath: String,
    val kind: Kind
) {
    enum class Kind { TEXT, IMAGE, PDF, BINARY }

    val isImage: Boolean get() = kind == Kind.IMAGE
    val isText: Boolean get() = kind == Kind.TEXT
}

/**
 * One persisted agent-activity step (live activity timeline). Summary-only:
 * full tool output lives in the conversation's TOOL messages and is resolved
 * by [toolCallId] at display time — no duplicated storage.
 */
@Serializable
data class AgentStepRecord(
    val stepId: String,
    /** thinking | routing | tool_call | command | web_search | file_read | file_edit | build_test */
    val type: String,
    val label: String,
    val detail: String? = null,
    val toolId: String? = null,
    /** Query / command / path the tool was called with (UI-safe, truncated). */
    val actionDetail: String? = null,
    /** Bounded tool arguments JSON for structured diff/file/GitHub rendering in timeline. */
    val toolArgsJson: String? = null,
    /** running | done | failed */
    val status: String,
    val startedAtEpochMs: Long = 0,
    val finishedAtEpochMs: Long? = null
) {
    companion object {
        const val TYPE_THINKING = "thinking"
        /**
         * Milestone 6: the routing RESOLUTION — which model actually runs this
         * turn, with which capabilities, and what got degraded (e.g. tools off,
         * context capped, thermal throttle). Shown as the first timeline row so
         * the user sees WHY an on-device answer looks the way it does.
         */
        const val TYPE_ROUTING = "routing"
        const val TYPE_TOOL_CALL = "tool_call"
        const val TYPE_TOOL_SEARCH = "tool_search"
        /** Mid-loop narration — ongoing progress, distinct from the final answer. */
        const val TYPE_INTERMEDIATE = "intermediate"
        const val TYPE_COMMAND = "command"
        const val TYPE_WEB_SEARCH = "web_search"
        const val TYPE_FILE_READ = "file_read"
        const val TYPE_FILE_CREATE = "file_create"
        const val TYPE_FILE_EDIT = "file_edit"
        const val TYPE_BUILD_TEST = "build_test"
        const val TYPE_GIT_COMMIT = "git_commit"
        const val TYPE_GIT_PUSH = "git_push"
        const val TYPE_GIT_COMMIT_PUSH = "git_commit_push"
        const val TYPE_GITHUB = "github"
        const val TYPE_GOOGLE = "google"
        const val TYPE_SKILL = "skill"
        const val TYPE_MEMORY = "memory"
        const val TYPE_MCP = "mcp"
        const val TYPE_SCHEDULE = "schedule"
        const val TYPE_RAG = "rag"
        const val TYPE_DEVICE = "device"
        const val TYPE_TEAM = "team"
        const val TYPE_WATCHDOG = "watchdog"
        const val TYPE_DOCUMENT = "doc"
        const val TYPE_STUDY = "study"
        const val TYPE_VIDEO = "video"
        const val TYPE_3D_STUDIO = "studio3d"
        const val TYPE_PRESENT = "present"
        const val TYPE_NOTIFICATION = "notification"
        const val TYPE_CONTEXT_COMPACTION = "context_compaction"
        const val TYPE_CONVERSATION_SEARCH = "conversation_search"
        const val TYPE_HISTORICAL_RETRIEVAL = "historical_retrieval"
        const val TYPE_CONTEXT_RECONSTRUCTION = "context_reconstruction"
        const val TYPE_PARALLEL_EXECUTION = "parallel_execution"
        const val TYPE_SECRETS = "secrets"
        const val TYPE_PROVIDERS = "providers"
        const val TYPE_OMNIROUTE = "omniroute"
        const val TYPE_VOICE = "voice"
        const val TYPE_HTTP = "http"
        const val STATUS_RUNNING = "running"
        const val STATUS_DONE = "done"
        const val STATUS_FAILED = "failed"
    }
}

/**
 * A web source visited or cited during search (Perplexica search engine).
 * Stored with message metadata so the user can inspect visited links, favicons,
 * and open them directly in the browser.
 */
@Serializable
data class WebSource(
    val title: String,
    val url: String,
    val snippet: String? = null,
    val domain: String? = null,
    val faviconUrl: String? = null
)

/** Optional, transport-agnostic facts about how a message was produced. */
@Serializable
data class MessageMetadata(
    val providerId: String? = null,
    val modelId: String? = null,
    val isError: Boolean = false,
    val generationMs: Long? = null,
    /** For TOOL-role messages: the call id this message answers. */
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolArgsJson: String? = null,
    /** Steps of the agent turn that produced this assistant message. */
    val agentSteps: List<AgentStepRecord> = emptyList(),
    /** Structured recommendation cards produced by a UI tool call. */
    val richRecommendations: List<RichRecommendationSet> = emptyList(),
    /** Native comparison sections, each anchored where it appeared in the answer. */
    val comparisonBlocks: List<ComparisonPlacement> = emptyList(),
    /** Web sources visited / cited by the AI for this reply (Perplexica search engine). */
    val webSources: List<WebSource> = emptyList(),
    /** Interactive multiple-choice question card attached to this reply. */
    val questionCard: QuestionCardPayload? = null,
    /** Native photo collages, horizontal carousels, and galleries emitted via ui.show_images. */
    val mediaGalleries: List<MediaGallerySet> = emptyList(),
    /** Interactive flashcard study decks created or displayed in this reply. */
    val flashcardDecks: List<com.neuron.ai.core.study.FlashcardDeckPayload> = emptyList(),
    /** Multi-format documents (PDF, DOCX, XLSX, CSV) created by Document Studio. */
    val generatedDocuments: List<com.neuron.ai.core.doc.GeneratedDocumentInfo> = emptyList(),
    /** 3D Studio models, renders, simulations & MP4 videos created during this turn. */
    val generated3dAssets: List<com.neuron.ai.core.studio3d.Studio3DAssetPayload> = emptyList(),
    /** AI-chosen file/card/gallery/app/flashcard presentations with explicit position & slot anchors. */
    val presentedItems: List<PresentedItemPlacement> = emptyList(),
    /** Parallel subagent team summaries executed during this turn. */
    val swarmTeams: List<com.neuron.ai.core.agent.SwarmProgressPayload> = emptyList(),
    /** Provider token accounting & prompt-cache hit telemetry. */
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val cachedTokens: Int? = null,
    /** Legacy whole-reply AI spacing, kept for already-stored messages. */
    val replySpacing: String? = null,
    /** AI-selected line spacing for prose paragraphs. */
    val paragraphSpacing: String? = null,
    /** AI-selected line spacing for lists. */
    val listSpacing: String? = null,
    /** Selected space between paragraph blocks, independent of line spacing. */
    val blockGapSpacing: String? = null,
    /** Auto Router decision identifier & task category for self-learning feedback. */
    val routingDecisionId: String? = null,
    val routingTaskCategory: String? = null,
    val canonicalModelId: String? = null,
    /** Explicit user feedback rating: +1 (helpful), -1 (poor), 0/null (unrated). */
    val userFeedbackRating: Int? = null,
    /** True when the turn was stopped/crashed/interrupted mid-execution (draft persisted in DB). */
    val isInterrupted: Boolean = false
)

/** A chat conversation. */
data class Conversation(
    val id: String,
    val title: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    /** Provider/model this conversation is bound to (null = app default). */
    val providerId: String? = null,
    val modelId: String? = null,
    /** Pinned chats float to the top of drawer/search lists. */
    val pinned: Boolean = false,
    /** Workspace attached to this conversation (null = none). */
    val workspaceId: String? = null,
    /** Per-conversation AI Terminal capability — OFF by default. */
    val terminalEnabled: Boolean = false,
    /** Per-conversation AI Browser capability — ON by default. */
    val browserEnabled: Boolean = true,
    /** Allow AI to read/edit files outside an active workspace. */
    val allowOutsideWorkspace: Boolean = true,
    /** Require user permission when AI accesses files outside workspace. */
    val askPermissionOutsideWorkspace: Boolean = false,
    /** Project this conversation belongs to (null = standalone chat outside projects). */
    val projectId: String? = null
)

/** A message inside a [Conversation]. */
data class Message(
    val id: String,
    val conversationId: String,
    val role: Role,
    val content: String,
    val createdAtEpochMs: Long,
    val attachments: List<Attachment> = emptyList(),
    val metadata: MessageMetadata? = null
) {
    enum class Role { USER, ASSISTANT, SYSTEM, TOOL }
}

/** Source of truth for conversations and their messages. */
interface ConversationRepository {
    val conversations: Flow<List<Conversation>>
    fun messagesOf(conversationId: String): Flow<List<Message>>

    suspend fun getConversation(conversationId: String): Conversation?
    suspend fun createConversation(
        title: String,
        providerId: String? = null,
        modelId: String? = null
    ): Conversation

    /**
     * Creates a conversation with a caller-chosen id (unified new-chat
     * surface) — same contract as [createConversation] otherwise.
     */
    suspend fun createConversation(
        title: String,
        id: String,
        providerId: String? = null,
        modelId: String? = null
    ): Conversation

    /** Creates a conversation bound to a Project (inheriting its workspace). */
    suspend fun createConversationInProject(
        projectId: String,
        title: String = "New chat",
        workspaceId: String? = null,
        providerId: String? = null,
        modelId: String? = null
    ): Conversation {
        return createConversation(title, providerId, modelId)
    }

    /** Updates workspaceId across existing chats belonging to [projectId]. */
    suspend fun syncProjectConversationsWorkspace(projectId: String, workspaceId: String?) {}

    suspend fun renameConversation(conversationId: String, title: String)
    suspend fun setConversationPinned(conversationId: String, pinned: Boolean)
    suspend fun setConversationModel(conversationId: String, providerId: String?, modelId: String?)

    /** Binds/unbinds a workspace to this conversation. */
    suspend fun setConversationWorkspace(conversationId: String, workspaceId: String?)

    /** Updates per-conversation external-workspace file access policy. */
    suspend fun setWorkspacePolicy(
        conversationId: String,
        allowOutsideWorkspace: Boolean,
        askPermissionOutsideWorkspace: Boolean
    ) {}

    /** Enables/disables the AI Terminal capability for this conversation. */
    suspend fun setConversationTerminal(conversationId: String, enabled: Boolean)

    /** Enables/disables the AI Browser capability for this conversation. */
    suspend fun setConversationBrowser(conversationId: String, enabled: Boolean)

    suspend fun appendMessage(
        conversationId: String,
        role: Message.Role,
        content: String,
        attachments: List<Attachment> = emptyList(),
        metadata: MessageMetadata? = null
    ): Message

    suspend fun updateMessage(messageId: String, content: String, metadata: MessageMetadata? = null)
    suspend fun updateLiveDraftMessage(
        messageId: String,
        content: String,
        metadata: MessageMetadata? = null,
        minTimestampMs: Long? = null,
        touchConversation: Boolean = false
    ) = updateMessage(messageId, content, metadata)
    suspend fun deleteMessage(messageId: String)

    /** Deletes [messageId] and every newer message in its conversation (edit-and-resend). */
    suspend fun deleteMessagesFrom(conversationId: String, messageId: String)

    suspend fun deleteConversation(conversationId: String)

    /** Case-insensitive search over titles and message contents. */
    suspend fun searchConversations(query: String): List<Conversation>

    /** Clones a conversation and its messages up to [upToMessageId] into a new branch. */
    suspend fun forkConversation(sourceConversationId: String, upToMessageId: String? = null): Conversation? = null
}
