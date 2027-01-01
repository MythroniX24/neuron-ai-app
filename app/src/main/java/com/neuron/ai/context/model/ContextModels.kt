package com.neuron.ai.context.model

import com.neuron.ai.context.budget.ContextTokenEstimator

/**
 * Context-orchestration models (CONTEXT_ARCHITECTURE.md §4).
 *
 * Deliberately lightweight vocabulary: the orchestrator assembles a
 * right-sized context from prioritized items instead of shipping the whole
 * raw conversation.
 */

/** Hard priority tiers — lower level wins and is never dropped first. */
enum class ContextPriority(val level: Int) {
    SYSTEM(0),
    CURRENT_REQUEST(1),
    TASK_STATE(2),
    RECENT_CHAT(3),
    WORKSPACE(4),
    MEMORY(5),
    OLDER_HISTORY(6),
    LOW_VALUE(7)
}

/** Where a context item came from. */
enum class ContextSourceType {
    SYSTEM, CONVERSATION, MEMORY, WORKSPACE, TASK, TOOL_RESULT, ATTACHMENT, RAG
}

/** Adaptive context sizing profile for local on-device vs medium/large cloud windows. */
enum class ContextProfile(
    val keepRecentRaw: Int,
    val workspaceMaxTokens: Int,
    val memoryMaxTokens: Int,
    val ragMaxTokens: Int,
    val compactionMaxTokens: Int,
    val toolCompressThresholdChars: Int
) {
    LOCAL_COMPACT(
        keepRecentRaw = 4,
        workspaceMaxTokens = 220,
        memoryMaxTokens = 320,
        ragMaxTokens = 300,
        compactionMaxTokens = 360,
        toolCompressThresholdChars = 520
    ),
    CLOUD_MEDIUM(
        keepRecentRaw = 12,
        workspaceMaxTokens = 500,
        memoryMaxTokens = 800,
        ragMaxTokens = 800,
        compactionMaxTokens = 900,
        toolCompressThresholdChars = 1_200
    ),
    CLOUD_LARGE(
        keepRecentRaw = 20,
        workspaceMaxTokens = 750,
        memoryMaxTokens = 1_400,
        ragMaxTokens = 1_400,
        compactionMaxTokens = 1_500,
        toolCompressThresholdChars = 1_600
    );

    companion object {
        fun forWindow(windowTokens: Int, isLocalModel: Boolean = false): ContextProfile = when {
            isLocalModel || windowTokens <= 16_000 -> LOCAL_COMPACT
            windowTokens <= 64_000 -> CLOUD_MEDIUM
            else -> CLOUD_LARGE
        }
    }
}

/** One candidate unit of context. */
data class ContextItem(
    val id: String,
    val sourceType: ContextSourceType,
    val sourceId: String,
    val priority: ContextPriority,
    /** 0f when relevance scoring is not applicable (e.g. system context). */
    val relevanceScore: Float = 0f,
    /** Content string; TOOL rows enter pre-compressed when historical. */
    val content: String,
    val timestampMs: Long = 0L,
    val workspaceId: String? = null,
    val conversationId: String = "",
    val taskId: String? = null,
    /** Wire role for chat assembly; null = orchestrator derives from priority. */
    val wireRole: com.neuron.ai.core.provider.ChatMessage.Role? = null,
    /** TOOL rows must reference the assistant tool-call id on the wire. */
    val toolCallId: String? = null,
    /** Images/files attached to the original message (vision input parity). */
    val attachments: List<com.neuron.ai.core.conversation.Attachment> = emptyList(),
    /** Shared turn group identifier so User/Assistant/Tool messages stay atomic when budgeted. */
    val turnGroupId: String? = null,
    /** Tool identifier preserved on persisted TOOL items for wire repair. */
    val toolName: String? = null,
    /** Raw serialized tool arguments preserved on persisted TOOL items for wire replay. */
    val toolArgsJson: String? = null,
    /** Tool calls carried on assistant rows. */
    val toolCalls: List<com.neuron.ai.core.provider.ProposedToolCall> = emptyList(),
    /** True when item should stay pinned across rolling compaction (e.g., hard constraints). */
    val pinned: Boolean = false,
    /** True for turn-static checkpoints vs ephemeral per-turn context. */
    val isEphemeralTurnContext: Boolean = false
) {
    val tokenEstimate: Int
        get() = ContextTokenEstimator.estimateItemTokens(this)
}

/** Per-turn telemetry snapshot for Diagnostics & optimization validation. */
data class ContextDebugSnapshot(
    val conversationId: String,
    val profile: ContextProfile,
    val modelWindowTokens: Int,
    val reservedSystemAndToolTokens: Int,
    val usableHistoryBudgetTokens: Int,
    val estimatedHistoryTokens: Int,
    val staticSystemTokens: Int,
    val compactionTokens: Int,
    val workspaceTokens: Int,
    val memoryTokens: Int,
    val ragTokens: Int,
    val recallTokens: Int,
    val recentChatTokens: Int,
    val candidateCount: Int,
    val keptCount: Int,
    val droppedCount: Int,
    val compactionCheckpointsUsed: Int,
    val cacheHit: Boolean,
    val recallLatencyMs: Long,
    val calibrationFactor: Float = 1.0f,
    val lastApiPromptTokens: Int? = null,
    val lastApiCachedTokens: Int? = null,
    val timestampEpochMs: Long = System.currentTimeMillis()
)

/**
 * Maps legacy persisted UI progress titles (e.g. "Found 5 tools",
 * "Context Reconstruction", "Listing knowledge base") to canonical tool IDs so
 * history replay never exposes fake display-label function names.
 */
object ToolNameNormalizer {
    private val LEGACY_LABEL_TO_ID = mapOf(
        "searching_tools" to "tool.search",
        "finding_tools" to "tool.search",
        "found_tools" to "tool.search",
        "context_reconstruction" to "get_message_context",
        "listing_knowledge" to "rag.list_docs",
        "listing_knowledge_base" to "rag.list_docs",
        "searching_knowledge" to "rag.search",
        "indexing_document" to "rag.index_file",
        "reading_conversation_history" to "get_conversation",
        "searching_historical_messages" to "search_messages",
        "conversation_search" to "search_conversations",
        "searching_long_term_memory" to "search_memory",
        "historical_message_retrieval" to "search_messages",
        "presenting_file" to "ui.present",
        "presented_3d_card" to "studio3d.present",
        "searching_in_files" to "fs.searchfiles",
        "searching_files" to "fs.searchfiles",
        "searching_code" to "code.grep",
        "finding_files" to "code.glob",
        "listing_directory" to "fs.list",
        "reading_file" to "code.read",
        "editing_file" to "code.edit",
        "writing_file" to "fs.writefile",
        "created_file" to "fs.writefile",
        "running_python" to "python.run",
        "running_command" to "terminal.run",
        "searching_web" to "web.search",
        "reading_page" to "web.read"
    )
    private val FOUND_N_TOOLS_REGEX = Regex("^found_\\d+_tools$")

    fun normalize(raw: String?): String {
        val clean = raw?.trim()?.takeIf { it.isNotBlank() } ?: return "tool"
        if ('.' in clean && !clean.contains(' ')) return clean
        val key = clean.lowercase().replace(Regex("[^a-z0-9.]+"), "_").trim('_')
        if (FOUND_N_TOOLS_REGEX.matches(key)) return "tool.search"
        return LEGACY_LABEL_TO_ID[key] ?: clean
    }
}
