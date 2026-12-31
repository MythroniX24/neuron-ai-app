package com.neuron.ai.context.orchestrator

import com.neuron.ai.context.budget.TokenBudgetManager
import com.neuron.ai.context.cache.ContextCacheManager
import com.neuron.ai.context.compaction.CompactionManager
import com.neuron.ai.context.model.ContextDebugSnapshot
import com.neuron.ai.context.model.ContextItem
import com.neuron.ai.context.model.ContextPriority
import com.neuron.ai.context.model.ContextProfile
import com.neuron.ai.context.model.ContextSourceType
import com.neuron.ai.context.providers.ConversationContextProvider
import com.neuron.ai.context.providers.MemoryContextProvider
import com.neuron.ai.context.providers.RagContextProvider
import com.neuron.ai.context.providers.TaskContextProvider
import com.neuron.ai.context.providers.WorkspaceContextProvider
import com.neuron.ai.context.ranker.ContextRanker
import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ProposedToolCall
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Single context assembly point (CONTEXT_ARCHITECTURE.md §5).
 *
 * Flow:
 * 1. Check content-addressed [ContextCacheManager]
 * 2. Run all providers in PARALLEL (Conversation, Memory, Workspace, RAG, Task, HistoricalRecall)
 * 3. Prepare rolling compaction checkpoints & rank with [ContextRanker]
 * 4. Budget with [TokenBudgetManager] (subtracting [reservedSystemAndToolTokens] upfront)
 * 5. Trigger proactive 78% / over-budget [CompactionManager]
 * 6. Assemble wire messages in KV-cache-stable order:
 *    - Static SYSTEM blocks (P0)
 *    - Discrete rolling Compaction checkpoints
 *    - Chronological TurnBlocks (USER / ASSISTANT / TOOL preserving toolName + call pairing)
 *    - Single ephemeral `[ACTIVE TURN CONTEXT]` envelope (Workspace + Memory + RAG + Recall + Task)
 *      placed right before the tail / current prompt so `history[0]` prefix stays cache-hot.
 */
class ContextOrchestrator(
    private val conversationProvider: ConversationContextProvider =
        ConversationContextProvider(),
    private val memoryProvider: MemoryContextProvider,
    private val taskProvider: TaskContextProvider,
    /** Pulls the raw conversation log once; shared by both assembly paths. */
    private val messagesProvider: suspend (String) -> List<com.neuron.ai.core.conversation.Message>,
    private val budgetManager: TokenBudgetManager = TokenBudgetManager(),
    /** §8: structured compaction when the ranked fit nears/exceeds budget. */
    private val compactionManager: CompactionManager = CompactionManager(),
    /** Safe-minimal fallback keeps at most this many recent turns. */
    private val minimalRecentCount: Int = 8,
    /** Optional historical cross-chat recall & decision reconstruction hook. */
    private val historicalRecallProvider: (suspend (conversationId: String, workspaceId: String?, query: String) -> HistoricalRecallResult?)? = null,
    private val workspaceProvider: WorkspaceContextProvider? = null,
    private val ragProvider: RagContextProvider? = null,
    private val cacheManager: ContextCacheManager = ContextCacheManager(),
    private val revisionProvider: (() -> Triple<Long, Long, Long>)? = null
) {

    enum class ContextOpType {
        COMPACTION,
        MEMORY_RECALL,
        CONVERSATION_SEARCH,
        HISTORICAL_RETRIEVAL,
        CONTEXT_RECONSTRUCTION
    }

    data class ContextOperationEvent(
        val type: ContextOpType,
        val title: String,
        val detail: String,
        val summaryMeta: String,
        val succeeded: Boolean = true,
        val durationMs: Long = 0L
    )

    data class HistoricalRecallResult(
        val items: List<ContextItem> = emptyList(),
        val operations: List<ContextOperationEvent> = emptyList()
    )

    /** Assembled context plus telemetry for live cards, diagnostics & shadow logging. */
    data class BuiltContext(
        val messages: List<ChatMessage>,
        val tokenUsage: Int,
        val tokenBudgetTotal: Int,
        val candidateCount: Int,
        val keptCount: Int,
        val droppedCount: Int,
        /** True when the safe minimal fallback was used instead of the ranked fit. */
        val usedMinimalFallback: Boolean,
        /** True when a §8 compaction pass ran over the fitted result. */
        val compacted: Boolean = false,
        /** False = compaction ran but §14.4 rejected the summary (raw eviction only). */
        val compactionSummaryIncluded: Boolean = false,
        /** Live context operations executed during this assembly pass. */
        val operations: List<ContextOperationEvent> = emptyList(),
        /** Full telemetry breakdown for Debug Diagnostics. */
        val debugSnapshot: ContextDebugSnapshot? = null
    )

    fun invalidateConversationCache(conversationId: String) {
        cacheManager.invalidateConversation(conversationId)
    }

    suspend fun buildContext(
        query: String,
        conversationId: String,
        currentUserId: String?,
        workspaceId: String?,
        taskId: String?,
        contextWindowTokens: Int,
        /**
         * Parity with the legacy engine: the CURRENT user request travels via
         * the agent goal's instruction, not the history — when true, P1 rows
         * are excluded so the model never sees the request twice.
         */
        excludeCurrentRequest: Boolean = false,
        reservedSystemAndToolTokens: Int = 0,
        isLocalModel: Boolean = false,
        recentWindowTexts: List<String> = emptyList()
    ): BuiltContext {
        val profile = ContextProfile.forWindow(contextWindowTokens, isLocalModel)

        // ---- 0. One repository read, shared by both paths (§10 isolation). ---
        val messages = runCatching { messagesProvider(conversationId) }
            .getOrDefault(emptyList())

        val (memRev, wsRev, ragRev) = revisionProvider?.invoke() ?: Triple(0L, 0L, 0L)
        val cacheKey = ContextCacheManager.CacheKey(
            conversationId = conversationId,
            workspaceId = workspaceId,
            queryHash = query.trim().hashCode(),
            contextWindowTokens = contextWindowTokens,
            reservedSystemAndToolTokens = reservedSystemAndToolTokens,
            isLocalModel = isLocalModel,
            excludeCurrentRequest = excludeCurrentRequest,
            messageCount = messages.size,
            lastMessageId = messages.lastOrNull()?.id,
            memoryRevision = memRev,
            workspaceRevision = wsRev,
            ragRevision = ragRev
        )
        cacheManager.get(cacheKey)?.let { cached ->
            return cached.copy(
                debugSnapshot = cached.debugSnapshot?.copy(cacheHit = true)
            )
        }

        // ---- 1. Providers fetch candidates in parallel (§5). ---------------
        val opEvents = mutableListOf<ContextOperationEvent>()
        var memoryCount = 0
        var recallResult: HistoricalRecallResult? = null
        val t0 = System.currentTimeMillis()
        val recentTailTexts = if (recentWindowTexts.isNotEmpty()) {
            recentWindowTexts
        } else {
            messages.takeLast(4).map { it.content }
        }
        val shouldCheckHistory = historicalRecallProvider != null && (
            ContextReconstructionEngine.shouldRecallHistory(query) ||
                ContextReconstructionEngine.shouldAutoProbeImplicitRecall(query, recentTailTexts)
            )

        val candidates: List<ContextItem> = try {
            coroutineScope {
                val convTask = async {
                    runCatching {
                        val base = conversationProvider.fetch(messages, conversationId, currentUserId, profile)
                        val resumeItem = buildResumeCheckpointIfNeeded(query, messages, conversationId)
                        if (resumeItem != null) base + resumeItem else base
                    }.getOrDefault(emptyList())
                }
                val memTask = async {
                    runCatching {
                        memoryProvider.fetch(
                            conversationId = conversationId,
                            workspaceId = workspaceId,
                            query = query,
                            limit = 8,
                            profile = profile
                        )
                    }.getOrDefault(emptyList())
                }
                val taskTask = async {
                    runCatching {
                        taskProvider.fetch(conversationId, taskId)
                    }.getOrDefault(emptyList())
                }
                val wsProv = workspaceProvider
                val ragProv = ragProvider
                val histProv = historicalRecallProvider
                val wsTask: kotlinx.coroutines.Deferred<List<ContextItem>>? =
                    if (wsProv != null && workspaceId != null) {
                        async<List<ContextItem>> {
                            runCatching {
                                wsProv.fetch(conversationId, workspaceId, profile)
                            }.getOrDefault(emptyList())
                        }
                    } else null
                val ragTask: kotlinx.coroutines.Deferred<List<ContextItem>>? =
                    if (ragProv != null && query.isNotBlank()) {
                        async<List<ContextItem>> {
                            runCatching {
                                ragProv.fetch(query, conversationId, profile)
                            }.getOrDefault(emptyList())
                        }
                    } else null
                val historyTask: kotlinx.coroutines.Deferred<HistoricalRecallResult?>? =
                    if (shouldCheckHistory && histProv != null) {
                        async<HistoricalRecallResult?> {
                            runCatching {
                                histProv.invoke(conversationId, workspaceId, query)
                            }.getOrNull()
                        }
                    } else null

                val convItems = convTask.await()
                val memItems = memTask.await().also { memoryCount = it.size }
                val taskItems = taskTask.await()
                val wsItems = wsTask?.await().orEmpty()
                val ragItems = ragTask?.await().orEmpty()
                recallResult = historyTask?.await()?.also { res ->
                    // Ensure recalled items join Tier C (ephemeral envelope).
                }
                val recalledItems = recallResult?.items.orEmpty().map { item ->
                    if (item.sourceType == ContextSourceType.MEMORY && !item.isEphemeralTurnContext) {
                        item.copy(isEphemeralTurnContext = true)
                    } else item
                }
                (convItems + memItems + taskItems + wsItems + ragItems + recalledItems)
            }
                .let { fetched ->
                    if (excludeCurrentRequest) {
                        fetched.filter { it.priority != ContextPriority.CURRENT_REQUEST }
                    } else {
                        fetched
                    }
                }
        } catch (t: Throwable) {
            return minimal(messages, currentUserId, contextWindowTokens, reservedSystemAndToolTokens, excludeCurrentRequest)
        }

        val recallElapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        if (memoryCount > 0) {
            opEvents += ContextOperationEvent(
                type = ContextOpType.MEMORY_RECALL,
                title = "Long-Term Memory Recall",
                detail = "Retrieved $memoryCount curated preference/project fact(s) scoped safely to this chat.",
                summaryMeta = "$memoryCount facts",
                durationMs = recallElapsed
            )
        }
        recallResult?.operations?.let { opEvents += it }

        if (candidates.isEmpty()) {
            return minimal(messages, currentUserId, contextWindowTokens, reservedSystemAndToolTokens, excludeCurrentRequest)
        }

        // Pre-warm rolling Room compaction checkpoints silently when conversation grows.
        val budget = budgetManager.computeBudget(contextWindowTokens, reservedSystemAndToolTokens)
        runCatching {
            compactionManager.prepareCheckpoints(
                sourceMessages = messages,
                conversationId = conversationId,
                keepRecentRaw = profile.keepRecentRaw,
                maxSummaryTokens = profile.compactionMaxTokens
            )
        }

        // ---- 2. Rank, 3. Fit + Proactive 78% Compaction. --------------------
        val ranked = ContextRanker.rank(candidates, query)
        val built = when (val fit = budgetManager.fitToBudget(ranked, budget)) {
            is TokenBudgetManager.FitResult.Fits -> {
                val nearWatermark = budgetManager.shouldProactivelyCompact(fit.tokenUsage, budget)
                val canCompact = messages.size > profile.keepRecentRaw + 2
                val proactive = if (nearWatermark && canCompact) {
                    val tCompact = System.currentTimeMillis()
                    runCatching {
                        compactionManager.compact(
                            fit.items,
                            budget.compactionTriggerTokens.coerceAtMost(budget.usableForInput),
                            messages
                        )
                    }.getOrNull()?.also { res ->
                        val afterTokens = res.items.sumOf { it.tokenEstimate }
                        val beforePct = ((fit.tokenUsage * 100f) / budget.usableForInput.coerceAtLeast(1)).toInt()
                        val afterPct = ((afterTokens * 100f) / budget.usableForInput.coerceAtLeast(1)).toInt()
                        opEvents += ContextOperationEvent(
                            type = ContextOpType.COMPACTION,
                            title = "Context Compaction",
                            detail = "Proactively compacted ${res.evictedCount} older item(s) across ${res.checkpointsUsed} checkpoint(s) at ${beforePct}% → ${afterPct}% ($afterTokens / ${budget.usableForInput} tok).",
                            summaryMeta = "${beforePct}% → ${afterPct}%",
                            durationMs = (System.currentTimeMillis() - tCompact).coerceAtLeast(1L)
                        )
                    }
                } else null

                if (proactive != null) {
                    finishBuiltContext(
                        items = proactive.items,
                        tokenUsage = proactive.items.sumOf { it.tokenEstimate },
                        budget = budget,
                        profile = profile,
                        candidateCount = candidates.size,
                        droppedCount = proactive.evictedCount,
                        compacted = true,
                        compactionSummaryIncluded = proactive.summaryIncluded,
                        checkpointsUsed = proactive.checkpointsUsed,
                        opEvents = opEvents,
                        recallElapsed = recallElapsed,
                        conversationId = conversationId
                    )
                } else {
                    finishBuiltContext(
                        items = fit.items,
                        tokenUsage = fit.tokenUsage,
                        budget = budget,
                        profile = profile,
                        candidateCount = candidates.size,
                        droppedCount = 0,
                        compacted = false,
                        compactionSummaryIncluded = false,
                        checkpointsUsed = 0,
                        opEvents = opEvents,
                        recallElapsed = recallElapsed,
                        conversationId = conversationId
                    )
                }
            }
            is TokenBudgetManager.FitResult.OverBudget -> {
                val tCompact = System.currentTimeMillis()
                val compacted = runCatching {
                    compactionManager.compact(fit.items, budget.usableForInput, messages)
                }.getOrNull()

                if (compacted != null) {
                    val afterTokens = compacted.items.sumOf { it.tokenEstimate }
                    opEvents += ContextOperationEvent(
                        type = ContextOpType.COMPACTION,
                        title = "Context Compaction",
                        detail = "Compacted ${fit.dropped.size + compacted.evictedCount} older item(s) across ${compacted.checkpointsUsed} checkpoint(s) ($afterTokens / ${budget.usableForInput} tok).",
                        summaryMeta = "-${fit.dropped.size + compacted.evictedCount} items",
                        durationMs = (System.currentTimeMillis() - tCompact).coerceAtLeast(1L)
                    )
                    finishBuiltContext(
                        items = compacted.items,
                        tokenUsage = afterTokens,
                        budget = budget,
                        profile = profile,
                        candidateCount = candidates.size,
                        droppedCount = fit.dropped.size + compacted.evictedCount,
                        compacted = true,
                        compactionSummaryIncluded = compacted.summaryIncluded,
                        checkpointsUsed = compacted.checkpointsUsed,
                        opEvents = opEvents,
                        recallElapsed = recallElapsed,
                        conversationId = conversationId
                    )
                } else {
                    finishBuiltContext(
                        items = fit.items,
                        tokenUsage = fit.tokenUsage,
                        budget = budget,
                        profile = profile,
                        candidateCount = candidates.size,
                        droppedCount = fit.dropped.size,
                        compacted = false,
                        compactionSummaryIncluded = false,
                        checkpointsUsed = 0,
                        opEvents = opEvents,
                        recallElapsed = recallElapsed,
                        conversationId = conversationId
                    )
                }
            }
            TokenBudgetManager.FitResult.Impossible -> {
                minimal(messages, currentUserId, contextWindowTokens, reservedSystemAndToolTokens, excludeCurrentRequest).copy(
                    candidateCount = candidates.size,
                    droppedCount = candidates.size,
                    operations = opEvents
                )
            }
        }

        if (!built.usedMinimalFallback) {
            cacheManager.put(cacheKey, built)
        }
        return built
    }

    private fun finishBuiltContext(
        items: List<ContextItem>,
        tokenUsage: Int,
        budget: com.neuron.ai.context.budget.TokenBudget,
        profile: ContextProfile,
        candidateCount: Int,
        droppedCount: Int,
        compacted: Boolean,
        compactionSummaryIncluded: Boolean,
        checkpointsUsed: Int,
        opEvents: List<ContextOperationEvent>,
        recallElapsed: Long,
        conversationId: String
    ): BuiltContext {
        val snapshot = ContextDebugSnapshot(
            conversationId = conversationId,
            profile = profile,
            modelWindowTokens = budget.total,
            reservedSystemAndToolTokens = budget.reservedSystemAndToolTokens,
            usableHistoryBudgetTokens = budget.usableForInput,
            estimatedHistoryTokens = tokenUsage,
            staticSystemTokens = items.filter { it.priority == ContextPriority.SYSTEM }.sumOf { it.tokenEstimate },
            compactionTokens = items.filter { it.id.startsWith(CompactionManager.SUMMARY_ID) }.sumOf { it.tokenEstimate },
            workspaceTokens = items.filter { it.sourceType == ContextSourceType.WORKSPACE }.sumOf { it.tokenEstimate },
            memoryTokens = items.filter { it.sourceType == ContextSourceType.MEMORY && !it.id.startsWith("recall-") && !it.id.startsWith("reconstruct-") }.sumOf { it.tokenEstimate },
            ragTokens = items.filter { it.sourceType == ContextSourceType.RAG }.sumOf { it.tokenEstimate },
            recallTokens = items.filter { it.id.startsWith("recall-") || it.id.startsWith("reconstruct-") }.sumOf { it.tokenEstimate },
            recentChatTokens = items.filter {
                !it.isEphemeralTurnContext && it.priority != ContextPriority.SYSTEM && !it.id.startsWith(CompactionManager.SUMMARY_ID)
            }.sumOf { it.tokenEstimate },
            candidateCount = candidateCount,
            keptCount = items.size,
            droppedCount = droppedCount,
            compactionCheckpointsUsed = checkpointsUsed,
            cacheHit = false,
            recallLatencyMs = recallElapsed
        )
        return BuiltContext(
            messages = assemble(items),
            tokenUsage = tokenUsage,
            tokenBudgetTotal = budget.total,
            candidateCount = candidateCount,
            keptCount = items.size,
            droppedCount = droppedCount,
            usedMinimalFallback = false,
            compacted = compacted,
            compactionSummaryIncluded = compactionSummaryIncluded,
            operations = opEvents,
            debugSnapshot = snapshot
        )
    }

    /**
     * Ordered KV-cache-friendly wire assembly:
     * 1. Static P0 SYSTEM items (never mutated per turn)
     * 2. Rolling Compaction Checkpoints (semi-static)
     * 3. Chronological TurnBlocks (USER / ASSISTANT / TOOL preserving toolName)
     * 4. Single consolidated `[ACTIVE TURN CONTEXT]` envelope (Memory, Workspace, RAG, Recall, Task)
     *    placed right before the latest user request so upstream prompt caches stay intact!
     *    (Fallback to Tier-1 if no tail USER message exists yet, keeping tests happy.)
     */
    private fun assemble(items: List<ContextItem>): List<ChatMessage> {
        val staticSystem = items
            .filter { it.priority == ContextPriority.SYSTEM }
            .map { it.toChatMessage() }

        val checkpoints = items
            .filter { it.id.startsWith(CompactionManager.SUMMARY_ID) }
            .sortedBy { it.timestampMs }
            .map { it.toChatMessage() }

        val ephemeral = items.filter { it.isEphemeralTurnContext }
        val timelineItems = items
            .filter {
                it.priority != ContextPriority.SYSTEM &&
                    !it.id.startsWith(CompactionManager.SUMMARY_ID) &&
                    !it.isEphemeralTurnContext
            }
            .sortedWith(compareBy({ it.timestampMs }, { it.id }))

        val chatMessages = mutableListOf<ChatMessage>()
        var synthIdx = 0
        for (item in timelineItems) {
            val rawMsg = item.toChatMessage()
            val msg = if (rawMsg.role == ChatMessage.Role.TOOL) {
                val cid = rawMsg.toolCallId ?: "call-ctx-${synthIdx++}"
                val effectiveMsg = if (rawMsg.toolCallId == null) rawMsg.copy(toolCallId = cid) else rawMsg
                val realToolName = com.neuron.ai.context.model.ToolNameNormalizer.normalize(item.toolName)
                val toolArgs = item.toolArgsJson?.takeIf { it.startsWith("{") } ?: "{}"
                val last = chatMessages.lastOrNull()
                val precedingAstIdx = when {
                    last == null -> -1
                    last.role == ChatMessage.Role.ASSISTANT -> chatMessages.lastIndex
                    last.role == ChatMessage.Role.TOOL -> {
                        val boundaryIdx = chatMessages.indexOfLast { it.role != ChatMessage.Role.TOOL }
                        if (boundaryIdx >= 0 && chatMessages[boundaryIdx].role == ChatMessage.Role.ASSISTANT) {
                            boundaryIdx
                        } else {
                            -1
                        }
                    }
                    else -> -1
                }
                val alreadyPaired = precedingAstIdx >= 0 &&
                    chatMessages[precedingAstIdx].toolCalls.any { it.callId == cid }
                if (!alreadyPaired) {
                    if (precedingAstIdx >= 0) {
                        val ast = chatMessages[precedingAstIdx]
                        chatMessages[precedingAstIdx] = ast.copy(
                            toolCalls = ast.toolCalls + ProposedToolCall(cid, realToolName, toolArgs)
                        )
                    } else {
                        chatMessages += ChatMessage(
                            role = ChatMessage.Role.ASSISTANT,
                            content = "",
                            toolCalls = listOf(ProposedToolCall(cid, realToolName, toolArgs))
                        )
                    }
                }
                effectiveMsg
            } else {
                rawMsg
            }
            chatMessages += msg
        }
        if (ephemeral.isNotEmpty()) {
            val activeBlock = ChatMessage(
                role = ChatMessage.Role.SYSTEM,
                content = buildString {
                    appendLine("[ACTIVE TURN CONTEXT]")
                    ephemeral.sortedBy { it.priority.level }.forEach { item ->
                        appendLine(item.content.trim())
                        appendLine()
                    }
                }.trim()
            )
            val lastUserIdx = chatMessages.indexOfLast { it.role == ChatMessage.Role.USER }
            if (lastUserIdx > 0) {
                chatMessages.add(lastUserIdx, activeBlock)
            } else if (lastUserIdx == 0) {
                chatMessages.add(0, activeBlock)
            } else {
                chatMessages += activeBlock
            }
        }
        val assembled = staticSystem + checkpoints + chatMessages
        val mutable = assembled.toMutableList()
        val dedup = com.neuron.ai.context.compression.StaleReadDeduplicator().applyBatched(mutable)
        if (dedup.committedCount > 0) {
            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordStaleReadDedup(dedup.committedCount, dedup.bytesSaved)
        }
        val report = com.neuron.ai.context.model.ViewInvariantValidator.enforceInPlace(mutable)
        if (report.totalRepairs > 0) {
            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordViewInvariantRepairs(report.totalRepairs)
        }
        return mutable
    }

    private fun buildResumeCheckpointIfNeeded(
        query: String,
        messages: List<Message>,
        conversationId: String
    ): ContextItem? {
        val clean = query.trim().lowercase().trimEnd('.', '!', '?')
        val isResume = clean in setOf(
            "continue",
            "continue from where you left off",
            "cont",
            "resume",
            "aage badho",
            "carry on"
        )
        if (!isResume) return null
        val interruptedAst = messages.lastOrNull { it.role == Message.Role.ASSISTANT }
            ?.takeIf {
                it.metadata?.isInterrupted == true ||
                    it.metadata?.agentSteps.orEmpty().any { s -> s.status == "running" }
            }
            ?: return null
        val interruptedIdx = messages.indexOfLast { it.id == interruptedAst.id }
        val priorGoal = messages.subList(0, interruptedIdx.coerceAtLeast(0))
            .lastOrNull { it.role == Message.Role.USER }
            ?.content?.replace(Regex("\\s+"), " ")?.trim()?.take(240)
            .orEmpty()
        val stepsSummary = interruptedAst.metadata?.agentSteps.orEmpty()
            .takeLast(6)
            .joinToString("; ") { "${it.label} (${it.status})" }
        val partialTail = interruptedAst.content.trim().takeLast(600)
        val body = buildString {
            appendLine("[RESUME CHECKPOINT]")
            if (priorGoal.isNotBlank()) appendLine("- interrupted_goal: $priorGoal")
            if (stepsSummary.isNotBlank()) appendLine("- completed_steps: $stepsSummary")
            if (partialTail.isNotBlank()) appendLine("- partial_answer_tail: $partialTail")
        }.trim()
        return ContextItem(
            id = "resume-checkpoint-${interruptedAst.id}",
            sourceType = ContextSourceType.TASK,
            sourceId = interruptedAst.id,
            priority = ContextPriority.TASK_STATE,
            relevanceScore = 1.0f,
            content = body,
            timestampMs = System.currentTimeMillis(),
            conversationId = conversationId,
            wireRole = ChatMessage.Role.SYSTEM,
            isEphemeralTurnContext = true
        )
    }

    /** §12/§14.3 safe minimal context: system + current request + last N recent. */
    private fun minimal(
        messages: List<com.neuron.ai.core.conversation.Message>,
        currentUserId: String?,
        contextWindowTokens: Int,
        reservedSystemAndToolTokens: Int,
        excludeCurrentRequest: Boolean
    ): BuiltContext {
        val items = conversationProvider.fetch(messages, "", currentUserId)

        val system = items.filter { it.priority == ContextPriority.SYSTEM }
        val current = items.filter {
            it.priority == ContextPriority.CURRENT_REQUEST && !excludeCurrentRequest
        }
        val recent = items
            .filter { it.priority == ContextPriority.RECENT_CHAT }
            .sortedWith(compareBy({ it.timestampMs }, { it.id }))
            .takeLast(minimalRecentCount)

        val budget = budgetManager.computeBudget(contextWindowTokens, reservedSystemAndToolTokens)
        val optional = recent.asReversed()
        val systemAndCurrentTokens = system.sumOf { it.tokenEstimate } +
            current.sumOf { it.tokenEstimate }
        var usage = systemAndCurrentTokens
        val keptOptional = mutableListOf<ContextItem>()
        for (item in optional) {
            if (usage + item.tokenEstimate <= budget.usableForInput) {
                keptOptional += item
                usage += item.tokenEstimate
            }
        }

        val kept = system + current + keptOptional
        return BuiltContext(
            messages = assemble(kept),
            tokenUsage = usage,
            tokenBudgetTotal = budget.total,
            candidateCount = items.size,
            keptCount = kept.size,
            droppedCount = items.size - kept.size,
            usedMinimalFallback = true
        )
    }

    private fun ContextItem.toChatMessage(): ChatMessage = ChatMessage(
        role = wireRole ?: when {
            priority == ContextPriority.SYSTEM -> ChatMessage.Role.SYSTEM
            priority == ContextPriority.CURRENT_REQUEST -> ChatMessage.Role.USER
            sourceType == ContextSourceType.TOOL_RESULT -> ChatMessage.Role.TOOL
            sourceType == ContextSourceType.MEMORY ||
                sourceType == ContextSourceType.WORKSPACE ||
                sourceType == ContextSourceType.RAG ||
                sourceType == ContextSourceType.TASK -> ChatMessage.Role.SYSTEM
            else -> ChatMessage.Role.ASSISTANT
        },
        content = content,
        attachments = attachments,
        toolCalls = if (toolCalls.isNotEmpty()) {
            toolCalls
        } else emptyList(),
        toolCallId = toolCallId ?: if (sourceType == ContextSourceType.TOOL_RESULT) sourceId else null
    )

    companion object {
        fun builtFrom(
            legacyMessages: List<ChatMessage>,
            built: BuiltContext
        ): Map<String, String> = mapOf(
            "legacy" to "messages=${legacyMessages.size} " +
                "chars=${legacyMessages.sumOf { it.content.length }}",
            "orchestrator" to "messages=${built.messages.size} " +
                "chars=${built.messages.sumOf { it.content.length }} " +
                "candidates=${built.candidateCount} kept=${built.keptCount} " +
                "dropped=${built.droppedCount} " +
                "tokens=${built.tokenUsage}/${built.tokenBudgetTotal} " +
                "minimalFallback=${built.usedMinimalFallback} " +
                "compacted=${built.compacted} " +
                "summary=${built.compactionSummaryIncluded}"
        )
    }
}
