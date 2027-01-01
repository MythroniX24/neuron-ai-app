package com.neuron.ai.context.compaction

import com.neuron.ai.context.model.ContextItem
import com.neuron.ai.context.model.ContextPriority
import com.neuron.ai.context.model.ContextSourceType
import com.neuron.ai.context.providers.ConversationContextProvider
import com.neuron.ai.core.conversation.Message
import java.util.concurrent.ConcurrentHashMap

/**
 * Structured compaction state (CONTEXT_ARCHITECTURE.md §8) — a cheap,
 * EXTRACTIVE digest of an older conversation segment. Never deletes the raw
 * messages; the summary is a convenience layer, the raw log stays the source
 * of truth (§14.4).
 */
data class StructuredState(
    /** First user message of the segment — initial goal. */
    val goal: String,
    /** Latest substantive user goal in the segment when multi-task. */
    val activeGoal: String = "",
    /** Final assistant answers — the decisions/replies reached. */
    val decisions: List<String>,
    /** Tool outcomes compressed through the Phase-1 processor. */
    val toolOutcomes: List<String>,
    /** Count of raw messages the state was built from. */
    val sourceCount: Int,
    /** Preserved user instructions and constraints from earlier turns. */
    val instructions: List<String> = emptyList(),
    /** Preserved ongoing or unfinished tasks mentioned in earlier turns. */
    val ongoingTasks: List<String> = emptyList(),
    /** Pinned file paths & code symbols referenced or edited in the segment. */
    val filesAndSymbols: List<String> = emptyList()
) {
    fun render(): String = buildString {
        append("Conversation so far (compacted summary of ")
        append(sourceCount).append(" earlier messages):\n")
        if (goal.isNotBlank()) append("- goal: ").append(goal).append('\n')
        if (activeGoal.isNotBlank() && activeGoal != goal) {
            append("- active_goal: ").append(activeGoal).append('\n')
        }
        instructions.take(4).forEach { append("- instruction: ").append(it).append('\n') }
        if (filesAndSymbols.isNotEmpty()) {
            append("- files: ").append(filesAndSymbols.take(10).joinToString(", ")).append('\n')
        }
        decisions.take(5).forEach { append("- outcome: ").append(it).append('\n') }
        ongoingTasks.take(3).forEach { append("- ongoing: ").append(it).append('\n') }
        toolOutcomes.take(6).forEach { append("- tool: ").append(it).append('\n') }
    }.trimEnd()

    /** Keyword set used by the §14.4 distortion check. */
    val keywords: Set<String> = (
        listOf(goal, activeGoal) + instructions + filesAndSymbols + decisions + ongoingTasks + toolOutcomes
        )
        .joinToString(" ")
        .lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length > 2 }
        .toSet()
}

/** Persistence hook for sealed rolling 20-message checkpoints (KV-cache friendly). */
interface CompactionCheckpointStore {
    suspend fun loadCheckpoints(conversationId: String): List<SealedCheckpoint>
    suspend fun saveCheckpoint(checkpoint: SealedCheckpoint)
}

data class SealedCheckpoint(
    val id: String,
    val conversationId: String,
    val startIdx: Int,
    val endIdx: Int,
    val segmentHash: String,
    val state: StructuredState
)

/**
 * Builds, persists, and validates [StructuredState] compactions (§8, §14.4).
 *
 * v2 removes the old `take(40)` ceiling: [prepareCheckpoints] rolls across ALL
 * pre-recent turns in discrete 20-message blocks (persisted via [checkpointStore]),
 * while keeping synchronous [compact] and [validate] open so unit tests and
 * failure-tolerance overrides continue working seamlessly.
 */
open class CompactionManager(
    private val conversationProvider: ConversationContextProvider =
        ConversationContextProvider(),
    private val maxLineChars: Int = 200,
    private val minOverlapRatio: Double = 0.5,
    private val checkpointStore: CompactionCheckpointStore? = null
) {

    private data class CachedDigest(
        val segmentCount: Int,
        val lastMessageId: String,
        val state: StructuredState
    )

    private data class PreparedRolling(
        val totalMessages: Int,
        val keepRecentRaw: Int,
        val maxSummaryTokens: Int,
        val states: List<StructuredState>
    )

    private val incrementalCache = ConcurrentHashMap<String, CachedDigest>()
    private val rollingCache = ConcurrentHashMap<String, PreparedRolling>()

    /**
     * Extractive digest of pre-recent history (no 40-message drop ceiling).
     */
    open fun buildStructuredState(
        messages: List<Message>,
        conversationId: String,
        maxSourceMessages: Int = Int.MAX_VALUE
    ): StructuredState {
        val eligible = messages.filter { it.metadata?.isError != true }
        val cutoff = computeSafeCutoff(eligible, KEEP_RECENT_RAW)
        val segment = if (cutoff <= 0) {
            emptyList()
        } else {
            eligible.take(cutoff).let { pre ->
                if (maxSourceMessages < pre.size) pre.take(maxSourceMessages) else pre
            }
        }
        return buildStateFromSegment(segment, conversationId, useCache = true)
    }

    private fun computeSafeCutoff(eligible: List<Message>, keepRecent: Int): Int {
        if (eligible.size <= keepRecent) return 0
        var cut = eligible.size - keepRecent
        // Never split inside an ASSISTANT(toolCalls) -> TOOL chain so replayed tool pairs stay intact.
        while (cut > 0 && eligible[cut].role == Message.Role.TOOL) {
            cut--
        }
        return cut
    }

    private fun clipAtWordBoundary(raw: String, maxChars: Int): String {
        val clean = raw.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val slice = clean.substring(0, maxChars - 1)
        val sentenceEnd = slice.lastIndexOfAny(charArrayOf('.', ';', '!', '?'))
        if (sentenceEnd >= maxChars / 2) return slice.substring(0, sentenceEnd + 1)
        val spaceIdx = slice.lastIndexOf(' ')
        return if (spaceIdx >= maxChars / 2) slice.substring(0, spaceIdx).trimEnd('-', ',', ':') + "…" else "$slice…"
    }

    private fun isNoOpToolOutput(text: String): Boolean {
        val lower = text.trim().lowercase()
        return lower == "no memories stored yet." ||
            lower.startsWith("knowledge base is empty") ||
            lower.startsWith("no matching memories found") ||
            lower.startsWith("no matching knowledge") ||
            lower.startsWith("no historical messages matched") ||
            lower.startsWith("no matching conversations found")
    }

    private fun buildStateFromSegment(
        segment: List<Message>,
        conversationId: String,
        useCache: Boolean
    ): StructuredState {
        if (segment.isEmpty()) {
            return StructuredState(goal = "", decisions = emptyList(), toolOutcomes = emptyList(), sourceCount = 0)
        }

        val lastId = segment.last().id
        if (useCache) {
            val cached = incrementalCache[conversationId]
            if (cached != null && cached.segmentCount == segment.size && cached.lastMessageId == lastId) {
                return cached.state
            }
        }

        val userLines = segment
            .filter { it.role == Message.Role.USER }
            .mapNotNull { m ->
                m.content.lineSequence().firstOrNull { it.isNotBlank() }?.let { clipAtWordBoundary(it, maxLineChars) }
            }
        val goal = userLines.firstOrNull().orEmpty()
        val activeGoal = userLines.lastOrNull { line ->
            val l = line.trim().lowercase().trimEnd('.')
            line.length >= 10 && l !in setOf("continue", "continue from where you left off", "ok", "yes", "haan")
        }.orEmpty()

        val instructions = segment
            .filter { it.role == Message.Role.USER && it.content.isNotBlank() }
            .map { it.content.replace(Regex("\\s+"), " ").trim() }
            .filter { INSTRUCTION_CUE_REGEX.containsMatchIn(it) }
            .map { clipAtWordBoundary(it, maxLineChars) }
            .distinct()
            .takeLast(4)

        val decisions = segment
            .filter { it.role == Message.Role.ASSISTANT && it.content.isNotBlank() }
            .map { m ->
                val bestLine = m.content.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { line -> line.length >= 12 && !line.startsWith("[") }
                    ?: m.content
                clipAtWordBoundary(bestLine, maxLineChars)
            }
            .filter { it.isNotBlank() }
            .distinct()
            .takeLast(5)

        val ongoingTasks = segment
            .filter { it.role != Message.Role.TOOL && it.content.isNotBlank() }
            .map { it.content.replace(Regex("\\s+"), " ").trim() }
            .filter { ONGOING_TASK_REGEX.containsMatchIn(it) }
            .map { clipAtWordBoundary(it, maxLineChars) }
            .distinct()
            .takeLast(3)

        val filesAndSymbols = segment
            .asSequence()
            .flatMap { msg ->
                FILE_PATH_REGEX.findAll(msg.content).map { it.value.trim().take(80) }
            }
            .distinct()
            .toList()
            .takeLast(12)

        val toolOutcomes = segment
            .filter { it.role == Message.Role.TOOL && !isNoOpToolOutput(it.content) }
            .map { msg ->
                val raw = conversationProvider.fetch(listOf(msg), conversationId, null)
                    .firstOrNull()?.content
                    ?: msg.content
                com.neuron.ai.context.compression.ToolResultProcessor.stripBoilerplateFooters(raw)
            }
            .map { clipAtWordBoundary(it, maxLineChars) }
            .filter { it.isNotBlank() }
            .distinct()
            .takeLast(6)

        val built = StructuredState(
            goal = goal,
            activeGoal = activeGoal,
            decisions = decisions,
            toolOutcomes = toolOutcomes,
            sourceCount = segment.size,
            instructions = instructions,
            ongoingTasks = ongoingTasks,
            filesAndSymbols = filesAndSymbols
        )
        if (useCache && conversationId.isNotBlank()) {
            if (incrementalCache.size >= MAX_CACHE_CONVERSATIONS && !incrementalCache.containsKey(conversationId)) {
                incrementalCache.keys.firstOrNull()?.let { incrementalCache.remove(it) }
            }
            incrementalCache[conversationId] = CachedDigest(segment.size, lastId, built)
        }
        return built
    }

    /**
     * Pre-computes and persists sealed 20-message rolling checkpoints into [checkpointStore]
     * so subsequent [compact] passes cover the entire history in discrete KV-cache-friendly blocks.
     */
    open suspend fun prepareCheckpoints(
        sourceMessages: List<Message>,
        conversationId: String,
        keepRecentRaw: Int = KEEP_RECENT_RAW,
        maxSummaryTokens: Int = 1_200
    ): Int {
        if (conversationId.isBlank()) return 0
        val eligible = sourceMessages.filter { it.metadata?.isError != true }
        if (eligible.size <= keepRecentRaw) {
            rollingCache.remove(conversationId)
            return 0
        }
        val preRecent = eligible.dropLast(keepRecentRaw)
        val store = checkpointStore
        val existingByRange = store
            ?.let { runCatching { it.loadCheckpoints(conversationId) }.getOrNull() }
            ?.associateBy { it.startIdx to it.endIdx }
            .orEmpty()

        val states = mutableListOf<StructuredState>()
        var start = 0
        while (start < preRecent.size) {
            val end = minOf(start + CHUNK_SIZE, preRecent.size)
            val slice = preRecent.subList(start, end)
            val isSealedChunk = (end - start) == CHUNK_SIZE
            val segHash = "${slice.first().id}:${slice.last().id}:${slice.size}:${slice.sumOf { it.content.length }}"
            val persisted = existingByRange[start to end]?.takeIf { it.segmentHash == segHash }
            val state = persisted?.state ?: buildStateFromSegment(slice, conversationId, useCache = false).also { built ->
                if (isSealedChunk && store != null && validateSegment(built, slice)) {
                    runCatching {
                        store.saveCheckpoint(
                            SealedCheckpoint(
                                id = "ckpt-$conversationId-$start-$end",
                                conversationId = conversationId,
                                startIdx = start,
                                endIdx = end,
                                segmentHash = segHash,
                                state = built
                            )
                        )
                    }
                }
            }
            if (validateSegment(state, slice)) {
                states += state
            }
            start = end
        }
        if (rollingCache.size >= MAX_CACHE_CONVERSATIONS && !rollingCache.containsKey(conversationId)) {
            rollingCache.keys.firstOrNull()?.let { rollingCache.remove(it) }
        }
        rollingCache[conversationId] = PreparedRolling(
            totalMessages = eligible.size,
            keepRecentRaw = keepRecentRaw,
            maxSummaryTokens = maxSummaryTokens,
            states = states
        )
        return states.size
    }

    private val INSTRUCTION_CUE_REGEX = Regex(
        "(?i)\\b(always|never|must|prefer|don't|do not|remember|constraint|rule|hamesha|kabhi)\\b"
    )

    private val ONGOING_TASK_REGEX = Regex(
        "(?i)\\b(todo|pending|in progress|next step|remaining|ongoing|working on|need to finish)\\b"
    )

    private val FILE_PATH_REGEX = Regex(
        """(?:[a-zA-Z0-9_.-]+/)+[a-zA-Z0-9_.-]+\.(?:kt|java|py|ts|tsx|js|jsx|json|md|yml|yaml|xml|kts|gradle|sh|sql|html|css)"""
    )

    /** §14.4 distortion check: keyword overlap against source segment. */
    open fun validate(state: StructuredState, sourceMessages: List<Message>): Boolean {
        val eligible = sourceMessages.filter { it.metadata?.isError != true }
        val sourceSegment = if (eligible.size <= KEEP_RECENT_RAW) {
            emptyList()
        } else {
            eligible.dropLast(KEEP_RECENT_RAW).take(state.sourceCount)
        }
        return validateSegment(state, sourceSegment)
    }

    internal fun validateSegment(state: StructuredState, sourceSegment: List<Message>): Boolean {
        if (state.sourceCount == 0 || state.keywords.isEmpty() || sourceSegment.isEmpty()) return false
        val sourceKeywords = sourceSegment
            .joinToString(" ") { it.content }
            .lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length > 2 }
            .toSet()
        if (sourceKeywords.isEmpty()) return false
        val overlap = state.keywords.count { it in sourceKeywords }.toDouble() / state.keywords.size
        return overlap >= minOverlapRatio
    }

    /** Outcome of one [compact] pass — what the orchestrator logs (§11). */
    data class CompactionResult(
        val items: List<ContextItem>,
        val evictedCount: Int,
        /** Tokens of the [StructuredState] block, 0 when not included. */
        val summaryTokens: Int,
        /** False = §14.4 validation failed and only raw eviction ran. */
        val summaryIncluded: Boolean,
        val checkpointsUsed: Int = 0
    )

    /**
     * One compaction pass over a fitted context: evicts oldest non-protected
     * items (preserving atomic turn groups) and prepends validated [StructuredState]
     * checkpoint(s) as OLDER_HISTORY SYSTEM item(s).
     */
    open fun compact(
        items: List<ContextItem>,
        usableForInput: Int,
        sourceMessages: List<Message>
    ): CompactionResult? {
        val evictable = items.filter {
            it.priority.level > ContextPriority.TASK_STATE.level && !it.pinned
        }
        if (evictable.isEmpty()) return null

        val usage = items.sumOf { it.tokenEstimate }
        val convId = items.firstOrNull { it.conversationId.isNotBlank() }?.conversationId.orEmpty()
        val eligibleCount = sourceMessages.count { it.metadata?.isError != true }
        val prepared = if (convId.isNotBlank()) {
            rollingCache[convId]?.takeIf { it.totalMessages == eligibleCount && it.states.size > 1 }
        } else null

        val summaryItems: List<ContextItem>
        val trusted: Boolean
        if (prepared != null) {
            val chosen = mutableListOf<String>()
            var sumTok = 0
            for (st in prepared.states.asReversed()) {
                val txt = st.render()
                val est = (txt.length / 4).coerceAtLeast(1)
                if (sumTok + est > prepared.maxSummaryTokens && chosen.isNotEmpty()) break
                chosen += txt
                sumTok += est
            }
            val ordered = chosen.asReversed()
            trusted = ordered.isNotEmpty()
            summaryItems = ordered.mapIndexed { idx, body ->
                ContextItem(
                    id = if (idx == 0) SUMMARY_ID else "$SUMMARY_ID-$idx",
                    sourceType = ContextSourceType.CONVERSATION,
                    sourceId = "$SUMMARY_ID-$idx",
                    priority = ContextPriority.OLDER_HISTORY,
                    relevanceScore = 0f,
                    content = body,
                    timestampMs = idx.toLong(),
                    conversationId = convId,
                    wireRole = com.neuron.ai.core.provider.ChatMessage.Role.SYSTEM
                )
            }
        } else {
            val state = buildStructuredState(sourceMessages, conversationId = convId)
            trusted = validate(state, sourceMessages)
            summaryItems = if (trusted) {
                listOf(
                    ContextItem(
                        id = SUMMARY_ID,
                        sourceType = ContextSourceType.CONVERSATION,
                        sourceId = SUMMARY_ID,
                        priority = ContextPriority.OLDER_HISTORY,
                        relevanceScore = 0f,
                        content = state.render(),
                        timestampMs = 0L,
                        conversationId = convId,
                        wireRole = com.neuron.ai.core.provider.ChatMessage.Role.SYSTEM
                    )
                )
            } else {
                emptyList()
            }
        }

        val summaryTokens = summaryItems.sumOf { it.tokenEstimate }
        val target = usableForInput - summaryTokens

        val evict = mutableSetOf<String>()
        var projected = usage
        if (projected > target) {
            for (item in evictable.sortedWith(compareBy({ it.timestampMs }, { it.id }))) {
                if (projected <= target) break
                val grp = item.turnGroupId
                if (!grp.isNullOrBlank()) {
                    evictable.filter { it.turnGroupId == grp }.forEach { peer ->
                        if (evict.add(peer.id)) projected -= peer.tokenEstimate
                    }
                } else if (evict.add(item.id)) {
                    projected -= item.tokenEstimate
                }
            }
            if (projected > target) return null
        } else if (!trusted) {
            return null
        }

        val kept = items.filter { it.id !in evict }
            .sortedWith(compareBy({ it.timestampMs }, { it.id }))

        if (!trusted) {
            return CompactionResult(kept, evict.size, 0, summaryIncluded = false, checkpointsUsed = 0)
        }

        return CompactionResult(
            items = summaryItems + kept,
            evictedCount = evict.size,
            summaryTokens = summaryTokens,
            summaryIncluded = true,
            checkpointsUsed = summaryItems.size
        )
    }

    companion object {
        const val SUMMARY_ID = "compaction-summary"

        /** Newest raw turns never enter the digest — they stay in context raw. */
        const val KEEP_RECENT_RAW = 4

        /** Sealed rolling checkpoint size for cache-stable multi-segment compaction. */
        const val CHUNK_SIZE = 20

        private const val MAX_CACHE_CONVERSATIONS = 48
    }
}
