package com.neuron.ai.context.providers

import com.neuron.ai.context.compression.ToolResultProcessor
import com.neuron.ai.context.model.ContextItem
import com.neuron.ai.context.model.ContextPriority
import com.neuron.ai.context.model.ContextProfile
import com.neuron.ai.context.model.ContextSourceType
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.memory.MemoryEntry
import com.neuron.ai.core.memory.MemoryStore
import com.neuron.ai.core.memory.MemoryType
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.task.Task

/**
 * Context providers (CONTEXT_ARCHITECTURE.md §3–§5): THIN adapters over the
 * existing managers. Each fetches raw candidates and translates them into
 * [ContextItem]s — no business logic is duplicated here.
 *
 * Isolation (§10): every item carries conversationId/workspaceId; memory,
 * workspace, and task providers filter strictly by those ids so nothing crosses scopes.
 */

/**
 * Maps conversation messages into prioritized, atomic-turn-grouped items:
 *  - SYSTEM → P0
 *  - current user message → P1
 *  - newest active TOOL rows (≤ 4 most recent) → P2 (bounded so P2 can never starve history)
 *  - older completed TOOL rows + conversation turns → P3 (grouped under `turnGroupId`,
 *    preserving `toolName` and compressing oversized tool outputs)
 *  - persisted error rows → dropped as noise.
 */
class ConversationContextProvider(
    private val spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null
) {

    fun fetch(
        messages: List<Message>,
        conversationId: String,
        currentUserId: String?,
        profile: ContextProfile = ContextProfile.CLOUD_MEDIUM
    ): List<ContextItem> {
        val eligible = messages.filter { it.metadata?.isError != true }
        // Only the newest few TOOL rows stay protected at P2; older historical
        // tool results live in their TurnBlock's P3 tier so long tool-heavy
        // chats never trigger FitResult.Impossible.
        val protectedToolIds = eligible
            .filter { it.role == Message.Role.TOOL }
            .takeLast(MAX_PROTECTED_RECENT_TOOLS)
            .map { it.id }
            .toSet()

        var activeTurnGroup = "turn-preamble"
        var turnCounter = 0

        return eligible.map { message ->
            if (message.role == Message.Role.USER) {
                turnCounter++
                activeTurnGroup = "turn-$turnCounter-${message.id}"
            }

            val priority = when {
                message.id == currentUserId -> ContextPriority.CURRENT_REQUEST
                message.role == Message.Role.SYSTEM -> ContextPriority.SYSTEM
                message.role == Message.Role.TOOL && message.id in protectedToolIds ->
                    ContextPriority.TASK_STATE
                else -> ContextPriority.RECENT_CHAT
            }

            val normalizedToolName = com.neuron.ai.context.model.ToolNameNormalizer
                .normalize(message.metadata?.toolName)
            val compressedContent = when {
                message.role == Message.Role.TOOL -> {
                    val threshold = minOf(
                        profile.toolCompressThresholdChars,
                        com.neuron.ai.context.compression.ProcessedToolResult.COMPRESS_THRESHOLD_CHARS
                    )
                    val uri = if (message.content.length > threshold && spilloverStore != null) {
                        spilloverStore.put(
                            conversationId = conversationId,
                            callId = message.metadata?.toolCallId ?: message.id,
                            toolName = normalizedToolName,
                            rawOutput = message.content
                        )
                    } else null
                    ToolResultProcessor.process(
                        message = message.copy(
                            metadata = message.metadata?.copy(toolName = normalizedToolName)
                        ),
                        maxKeyLines = if (profile == ContextProfile.LOCAL_COMPACT) 8 else 12,
                        maxChars = profile.toolCompressThresholdChars,
                        spillUri = uri
                    )
                }
                message.role == Message.Role.ASSISTANT &&
                    message.metadata?.isInterrupted == true &&
                    message.content.isBlank() -> {
                    val stepsSummary = message.metadata?.agentSteps.orEmpty()
                        .takeLast(8)
                        .joinToString("; ") { "${it.label} (${it.status})" }
                    if (stepsSummary.isNotBlank()) "[Interrupted mid-turn after: $stepsSummary]"
                    else "[Interrupted mid-turn]"
                }
                else -> message.content
            }

            // Dedup stale heavy document attachments from older non-current turns
            // so huge pasted files stay referenced cleanly without overflowing later turns.
            val effectiveAttachments = if (
                message.id != currentUserId &&
                message.attachments.any { !it.isImage }
            ) {
                message.attachments.filter { it.isImage }
            } else {
                message.attachments
            }

            ContextItem(
                id = message.id,
                sourceType = when (message.role) {
                    Message.Role.TOOL -> ContextSourceType.TOOL_RESULT
                    Message.Role.SYSTEM -> ContextSourceType.SYSTEM
                    else -> ContextSourceType.CONVERSATION
                },
                sourceId = message.id,
                priority = priority,
                relevanceScore = 0f,
                content = compressedContent,
                timestampMs = message.createdAtEpochMs,
                conversationId = conversationId,
                wireRole = when (message.role) {
                    Message.Role.USER -> ChatMessage.Role.USER
                    Message.Role.ASSISTANT -> ChatMessage.Role.ASSISTANT
                    Message.Role.SYSTEM -> ChatMessage.Role.SYSTEM
                    Message.Role.TOOL -> ChatMessage.Role.TOOL
                },
                toolCallId = message.metadata?.toolCallId,
                toolName = if (message.role == Message.Role.TOOL) normalizedToolName else message.metadata?.toolName,
                toolArgsJson = message.metadata?.toolArgsJson,
                turnGroupId = if (message.role == Message.Role.SYSTEM) null else activeTurnGroup,
                attachments = effectiveAttachments
            )
        }
    }

    companion object {
        const val MAX_PROTECTED_RECENT_TOOLS = 4
    }
}

/**
 * Wraps [MemoryStore.relevant] and optional query-aware hybrid search.
 * Scopes strictly by global USER_PREFERENCE, workspace PROJECT, and active CONVERSATION.
 * Marked ephemeral so dynamic memories never invalidate the static `history[0]` KV prefix.
 */
class MemoryContextProvider(
    private val relevant: suspend (type: MemoryType, scopeId: String, limit: Int) -> List<MemoryEntry>
) {
    private var querySearch: (suspend (query: String, conversationId: String, workspaceId: String?, limit: Int) -> List<MemoryEntry>)? = null

    companion object {
        fun withQuerySearch(
            relevant: suspend (type: MemoryType, scopeId: String, limit: Int) -> List<MemoryEntry>,
            querySearch: suspend (query: String, conversationId: String, workspaceId: String?, limit: Int) -> List<MemoryEntry>
        ): MemoryContextProvider = MemoryContextProvider(relevant).also { it.querySearch = querySearch }
    }
    suspend fun fetch(
        conversationId: String,
        workspaceId: String?,
        query: String,
        limit: Int = 8,
        profile: ContextProfile = ContextProfile.CLOUD_MEDIUM
    ): List<ContextItem> {
        val prefs = runCatching {
            relevant(MemoryType.USER_PREFERENCE, "global", limit)
        }.getOrDefault(emptyList())

        val project = workspaceId?.let { ws ->
            runCatching { relevant(MemoryType.PROJECT, ws, limit) }.getOrDefault(emptyList())
        }.orEmpty()

        val qSearch = querySearch
        val matched = if (qSearch != null && query.isNotBlank()) {
            runCatching { qSearch.invoke(query, conversationId, workspaceId, limit) }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }

        // Merge query hits + top baseline preferences/project facts without duplicates,
        // keeping strictly inside the profile memory token budget.
        val merged = (matched + prefs + project)
            .distinctBy { it.id }
            .filter { !it.key.startsWith("previous_") }

        val out = mutableListOf<ContextItem>()
        var usedTokens = 0
        for (entry in merged) {
            val isQueryHit = matched.any { it.id == entry.id }
            val item = ContextItem(
                id = "mem-${entry.id}",
                sourceType = ContextSourceType.MEMORY,
                sourceId = entry.id,
                priority = ContextPriority.MEMORY,
                relevanceScore = if (isQueryHit) 0.92f else 0.5f,
                content = "${entry.key}: ${entry.value}",
                timestampMs = entry.updatedAtEpochMs,
                workspaceId = if (entry.type == MemoryType.PROJECT) entry.scopeId else null,
                conversationId = conversationId,
                wireRole = ChatMessage.Role.SYSTEM,
                isEphemeralTurnContext = true
            )
            if (usedTokens + item.tokenEstimate > profile.memoryMaxTokens && out.isNotEmpty()) break
            usedTokens += item.tokenEstimate
            out += item
        }
        return out
    }
}

/**
 * Surfaces the LIVE task for this conversation (RUNNING / WAITING_FOR_PERMISSION
 * → TASK_STATE) and a recent DONE outcome as context. Tasks of other
 * conversations are never surfaced (§10).
 */
class TaskContextProvider(
    private val tasksProvider: suspend () -> List<Task>
) {
    suspend fun fetch(conversationId: String, taskId: String?): List<ContextItem> {
        val tasks = runCatching { tasksProvider() }.getOrDefault(emptyList())
        return tasks.mapNotNull { task ->
            // Never echo the active synchronous turn's own prompt as "— RUNNING" inside
            // [ACTIVE TURN CONTEXT] — its exact prompt is already the trailing USER turn.
            if (taskId != null && task.id == taskId) return@mapNotNull null

            val relevant = task.conversationId == conversationId
            if (!relevant) return@mapNotNull null

            val live = !task.isFinished
            // Only surface live background tasks, errored tasks, or standalone history when no turn is active.
            if (!live && taskId != null && task.error.isNullOrBlank()) return@mapNotNull null

            val body = buildString {
                append(task.title).append(" — ").append(task.status.name)
                task.activity?.let { append(" · ").append(it) }
                task.error?.let { append(" · error: ").append(it) }
            }
            ContextItem(
                id = "task-${task.id}",
                sourceType = ContextSourceType.TASK,
                sourceId = task.id,
                priority = if (live) ContextPriority.TASK_STATE else ContextPriority.OLDER_HISTORY,
                relevanceScore = if (live) 0.9f else 0.2f,
                content = body,
                timestampMs = task.updatedAtEpochMs,
                conversationId = conversationId,
                taskId = task.id,
                wireRole = ChatMessage.Role.SYSTEM,
                isEphemeralTurnContext = true
            )
        }
    }
}

/** Lightweight snapshot of active workspace + open editor state (no Android deps). */
data class WorkspaceContextSnapshot(
    val workspaceId: String,
    val name: String,
    val rootPath: String,
    val modeLabel: String,
    val allowOutsideWorkspace: Boolean,
    val activeFilePath: String? = null,
    val openTabPaths: List<String> = emptyList(),
    val projectMarkers: List<String> = emptyList(),
    val recentFiles: List<String> = emptyList(),
    val repoMapSummary: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * Provides bounded active Workspace & open Code Editor context (`ContextPriority.WORKSPACE`).
 * Eliminates blind Step-1 `fs.list` overhead when a project workspace is attached.
 */
class WorkspaceContextProvider(
    private val snapshotProvider: suspend (workspaceId: String?, conversationId: String) -> WorkspaceContextSnapshot?
) {
    suspend fun fetch(
        conversationId: String,
        workspaceId: String?,
        profile: ContextProfile = ContextProfile.CLOUD_MEDIUM
    ): List<ContextItem> {
        val snap = runCatching { snapshotProvider(workspaceId, conversationId) }.getOrNull()
            ?: return emptyList()

        val text = buildString {
            appendLine("Active Workspace: ${snap.name} (${snap.modeLabel})")
            appendLine("Root: ${snap.rootPath} · allowOutside=${snap.allowOutsideWorkspace}")
            if (snap.projectMarkers.isNotEmpty()) {
                appendLine("Stack markers: ${snap.projectMarkers.take(6).joinToString(", ")}")
            }
            if (!snap.activeFilePath.isNullOrBlank()) {
                appendLine("Active editor file: ${snap.activeFilePath}")
            }
            if (snap.openTabPaths.isNotEmpty()) {
                appendLine("Open editor tabs: ${snap.openTabPaths.take(6).joinToString(", ")}")
            }
            if (snap.recentFiles.isNotEmpty() && profile != ContextProfile.LOCAL_COMPACT) {
                appendLine("Recent project files: ${snap.recentFiles.take(10).joinToString(", ")}")
            }
            if (!snap.repoMapSummary.isNullOrBlank() && profile != ContextProfile.LOCAL_COMPACT) {
                appendLine(snap.repoMapSummary)
            }
        }.trim()

        val maxChars = profile.workspaceMaxTokens * 4
        val bounded = if (text.length > maxChars) text.take(maxChars) + "…" else text
        return listOf(
            ContextItem(
                id = "ws-${snap.workspaceId}",
                sourceType = ContextSourceType.WORKSPACE,
                sourceId = snap.workspaceId,
                priority = ContextPriority.WORKSPACE,
                relevanceScore = 0.78f,
                content = bounded,
                timestampMs = snap.updatedAtEpochMs,
                workspaceId = snap.workspaceId,
                conversationId = conversationId,
                wireRole = ChatMessage.Role.SYSTEM,
                isEphemeralTurnContext = true
            )
        )
    }
}

/** One retrieved Knowledge Base chunk ready for budget-managed injection. */
data class RagPassageCandidate(
    val chunkId: String,
    val title: String,
    val location: String,
    val snippet: String,
    val score: Float
)

/**
 * Surfaces query-relevant chunks from [com.neuron.ai.data.rag.RagRepository]
 * cleanly under the profile's RAG token cap.
 */
class RagContextProvider(
    private val searchProvider: suspend (query: String, limit: Int) -> List<RagPassageCandidate>
) {
    suspend fun fetch(
        query: String,
        conversationId: String,
        profile: ContextProfile = ContextProfile.CLOUD_MEDIUM
    ): List<ContextItem> {
        if (query.isBlank()) return emptyList()
        val limit = if (profile == ContextProfile.LOCAL_COMPACT) 2 else 4
        val hits = runCatching { searchProvider(query, limit) }.getOrDefault(emptyList())
            .filter { it.score >= 0.25f }
        if (hits.isEmpty()) return emptyList()

        var includedCount = 0
        val body = buildString {
            appendLine("Relevant Knowledge Base Matches:")
            var approxChars = 40
            val maxChars = profile.ragMaxTokens * 4
            for (hit in hits) {
                val line = "- [${hit.title} · ${hit.location}]: ${hit.snippet}"
                if (approxChars + line.length > maxChars) {
                    if (includedCount == 0 && maxChars > approxChars + 24) {
                        val avail = (maxChars - approxChars - 1).coerceAtLeast(24)
                        appendLine(line.take(avail) + "…")
                        includedCount++
                    }
                    break
                }
                appendLine(line)
                approxChars += line.length + 1
                includedCount++
            }
        }.trim()
        if (includedCount == 0) return emptyList()

        return listOf(
            ContextItem(
                id = "rag-$conversationId-${hits.first().chunkId}",
                sourceType = ContextSourceType.RAG,
                sourceId = hits.first().chunkId,
                priority = ContextPriority.MEMORY,
                relevanceScore = hits.maxOf { it.score }.coerceIn(0f, 1f),
                content = body,
                timestampMs = System.currentTimeMillis(),
                conversationId = conversationId,
                wireRole = ChatMessage.Role.SYSTEM,
                isEphemeralTurnContext = true
            )
        )
    }
}
