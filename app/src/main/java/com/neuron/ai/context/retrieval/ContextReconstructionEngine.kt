package com.neuron.ai.context.retrieval

import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.memory.MemoryEntry
import kotlin.math.exp

/**
 * Pure hybrid retrieval & decision-reconstruction engine:
 * combines exact phrase, keyword, lightweight stem/synonym semantic matching,
 * and temporal recency weighting, plus chronological Active vs. Outdated
 * decision reconstruction across historical messages & memories.
 */
object ContextReconstructionEngine {

    enum class DecisionStatus { ACTIVE, OUTDATED }

    data class ReconstructedDecision(
        val topic: String,
        val statement: String,
        val status: DecisionStatus,
        val timestampMs: Long,
        val sourceLabel: String,
        val supersededBy: String? = null
    )

    data class ScoredTextResult(
        val score: Double,
        val exactMatch: Boolean,
        val matchedTerms: Int,
        val snippet: String
    )

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "are", "was", "were",
        "have", "has", "had", "what", "when", "where", "which", "who", "why", "how",
        "you", "your", "can", "will", "not", "but", "all", "any", "did", "does"
    )

    private val SYNONYM_GROUPS = listOf(
        setOf("auth", "authentication", "authenticated", "authorize", "login", "oauth", "signin", "session", "credential", "jwt"),
        setOf("db", "database", "room", "sqlite", "dao", "migration", "table"),
        setOf("ui", "screen", "compose", "layout", "card", "button", "theme"),
        setOf("bug", "crash", "error", "fix", "issue", "fail", "exception"),
        setOf("speed", "fast", "latency", "lag", "smooth", "performance", "slow"),
        setOf("browser", "webview", "web", "page", "url", "tab"),
        setOf("terminal", "shell", "proot", "termux", "alpine", "linux", "bash"),
        setOf("memory", "remember", "recall", "fact", "preference", "history"),
        setOf("parallel", "concurrent", "async", "thread", "task", "scheduler"),
        setOf("model", "provider", "route", "routing", "benchmark", "token")
    )

    private val SYNONYM_MAP: Map<String, Set<String>> = buildMap {
        for (group in SYNONYM_GROUPS) {
            for (word in group) {
                put(word, group)
            }
        }
    }

    internal fun tokenizeAndStem(text: String): List<String> = text
        .lowercase()
        .split(Regex("[^a-z0-9]+"))
        .asSequence()
        .filter { it.length >= 2 && it !in STOP_WORDS }
        .map { stem(it) }
        .toList()

    private fun stem(word: String): String = when {
        word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
        word.length > 4 && word.endsWith("ied") -> word.dropLast(3) + "y"
        word.length > 4 && word.endsWith("ed") -> word.dropLast(2)
        word.length > 5 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 4 && word.endsWith("es") -> word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }

    private fun expandQueryTerms(query: String): Set<String> {
        val rawTokens = tokenizeAndStem(query)
        val expanded = LinkedHashSet<String>(rawTokens)
        for (t in rawTokens) {
            SYNONYM_MAP[t]?.forEach { syn -> expanded += stem(syn) }
        }
        return expanded
    }

    /**
     * Hybrid score combining exact substring hit, keyword/stem overlap, semantic
     * synonym cluster expansion, and temporal recency weighting.
     */
    fun scoreHybrid(
        query: String,
        content: String,
        title: String = "",
        timestampMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): ScoredTextResult {
        val cleanQuery = query.trim().lowercase()
        val lowerContent = content.lowercase()
        val lowerTitle = title.lowercase()

        val queryStems = tokenizeAndStem(query).toSet()
        val expandedStems = expandQueryTerms(query)
        if (cleanQuery.isEmpty() || (queryStems.isEmpty() && expandedStems.isEmpty())) {
            return ScoredTextResult(0.0, false, 0, extractSnippet(content, emptyList()))
        }

        val contentStems = tokenizeAndStem(content).toSet()
        val titleStems = tokenizeAndStem(title).toSet()

        var score = 0.0
        val exactContent = lowerContent.contains(cleanQuery)
        val exactTitle = lowerTitle.isNotBlank() && lowerTitle.contains(cleanQuery)
        if (exactContent) score += 12.0
        if (exactTitle) score += 9.0

        var directHits = 0
        for (qt in queryStems) {
            if (qt in contentStems) {
                directHits++
                score += 3.5
            }
            if (qt in titleStems) {
                score += 2.5
            }
        }

        // Semantic synonym expansion (weighted slightly lower than direct stem matches)
        var semanticHits = 0
        for (st in expandedStems) {
            if (st !in queryStems && (st in contentStems || st in titleStems)) {
                semanticHits++
                score += 1.4
            }
        }

        // Bigram proximity boost
        val orderedTerms = cleanQuery.split(Regex("\\s+")).filter { it.length >= 2 }
        if (orderedTerms.size >= 2) {
            val hitsInOrder = orderedTerms.zipWithNext().count { (a, b) ->
                val idxA = lowerContent.indexOf(a)
                val idxB = if (idxA >= 0) lowerContent.indexOf(b, idxA) else -1
                idxA >= 0 && idxB in (idxA + a.length)..(idxA + a.length + 48)
            }
            score += hitsInOrder * 2.2
        }

        if (score <= 0.0) {
            return ScoredTextResult(0.0, false, 0, extractSnippet(content, orderedTerms))
        }

        // Temporal boost: exponential decay over a 30-day window (0.1 .. 2.0)
        val ageDays = if (timestampMs > 0L) ((nowMs - timestampMs).coerceAtLeast(0L) / 86_400_000.0) else 30.0
        val temporalFactor = 0.25 + 1.75 * exp(-ageDays / 30.0)

        return ScoredTextResult(
            score = score + temporalFactor,
            exactMatch = exactContent || exactTitle,
            matchedTerms = directHits + semanticHits,
            snippet = extractSnippet(content, orderedTerms.ifEmpty { expandedStems.toList() })
        )
    }

    /**
     * Combines deterministic hybrid score with an optional ONNX/subword cosine similarity `[0.0 .. 1.0]`.
     */
    fun scoreHybridWithSemantic(
        query: String,
        content: String,
        title: String = "",
        timestampMs: Long = 0L,
        semanticSimilarity: Double? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ScoredTextResult {
        val base = scoreHybrid(query, content, title, timestampMs, nowMs)
        val sim = semanticSimilarity?.coerceIn(0.0, 1.0) ?: return base
        val semanticBoost = if (sim >= 0.35) (sim - 0.35) * 24.0 else 0.0
        return base.copy(score = base.score + semanticBoost)
    }

    fun extractSnippet(content: String, terms: List<String>, maxLen: Int = 260): String {
        val compact = content.replace(Regex("\\s+"), " ").trim()
        if (compact.length <= maxLen) return compact
        val firstHit = terms.mapNotNull { t ->
            compact.indexOf(t, ignoreCase = true).takeIf { it >= 0 }
        }.minOrNull() ?: 0
        val start = (firstHit - 72).coerceAtLeast(0)
        val end = (start + maxLen).coerceAtMost(compact.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < compact.length) "…" else ""
        return prefix + compact.substring(start, end) + suffix
    }

    private val DECISION_LINE_REGEX = Regex(
        "(?i)\\b(decided to|we decided|decision:|final choice:|switching from|switched to|use\\s+.{1,40}\\s+instead of|replaced\\s+.{1,40}\\s+with|prefer\\s+.{1,40}\\s+over|agreed (?:to|on)|configured\\s+.{1,40}\\s+(?:to|as)|always use|never use)\\b"
    )

    private val NON_DECISION_PREFIX_REGEX = Regex(
        "(?i)^(?:\\*{0,2}(?:fix|reason|impact|root cause|observed bug|observed issue|note|warning|example|summary|verdict)\\*{0,2}\\s*:|\\||#{1,6}\\s)"
    )

    private val TOPIC_PATTERNS = listOf(
        "package_manager" to Regex("(?i)\\b(pnpm|npm|yarn|bun)\\b"),
        "database" to Regex("(?i)\\b(room|sqlite|realm|postgres|mysql|mongo)\\b"),
        "ui_framework" to Regex("(?i)\\b(jetpack compose|compose|xml views|flutter|react)\\b"),
        "language" to Regex("(?i)\\b(kotlin|java|python|typescript|javascript|hinglish|hindi|english)\\b"),
        "routing_mode" to Regex("(?i)\\b(auto|balanced|max quality|fastest|low cost|omniroute)\\b"),
        "build_ci" to Regex("(?i)\\b(github actions|gradle|android-ci|maven)\\b"),
        "browser_engine" to Regex("(?i)\\b(live browser|webview|search engine|searxng|duckduckgo)\\b"),
        "runtime" to Regex("(?i)\\b(termux|alpine|proot|busybox)\\b"),
        "compaction" to Regex("(?i)\\b(compaction|structuredstate|summary|checkpoint)\\b"),
        "tool_history" to Regex("(?i)\\b(tool_search|tool\\.search|canonicalname|history replay|functioncall)\\b"),
        "cache_uri" to Regex("(?i)\\b(neuron://cache|spillover|truncat)\\b"),
        "math_evaluate" to Regex("(?i)\\b(math\\.evaluate|math_evaluate|arithmeticevaluator)\\b"),
        "schema" to Regex("(?i)\\b(json schema|additionalproperties|parameterschema|_placeholder)\\b")
    )

    /**
     * Reconstructs a chronological list of decisions from historical messages and
     * saved memories, marking earlier choices on the same topic as OUTDATED when a
     * newer decision supersedes them.
     */
    fun reconstructDecisions(
        messages: List<Message>,
        memories: List<MemoryEntry> = emptyList(),
        query: String = "",
        maxDecisions: Int = 12
    ): List<ReconstructedDecision> {
        data class RawDecision(
            val topic: String,
            val statement: String,
            val timestampMs: Long,
            val sourceLabel: String
        )

        val candidates = mutableListOf<RawDecision>()
        val queryTerms = tokenizeAndStem(query).toSet()

        fun detectTopic(text: String, fallbackKey: String = "general"): String {
            TOPIC_PATTERNS.forEach { (topic, rx) ->
                if (rx.containsMatchIn(text)) return topic
            }
            val cleanedKey = fallbackKey.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
            return cleanedKey.takeIf { it.isNotBlank() } ?: "general"
        }

        messages.sortedBy { it.createdAtEpochMs }.forEach { msg ->
            if (msg.role == Message.Role.TOOL || msg.metadata?.isError == true) return@forEach
            val lines = msg.content.lineSequence()
                .map { it.trim().trimStart('-', '*', '•', ' ') }
                .filter { line ->
                    line.length in 16..240 &&
                        !line.contains(" | ") &&
                        !NON_DECISION_PREFIX_REGEX.containsMatchIn(line) &&
                        DECISION_LINE_REGEX.containsMatchIn(line)
                }
                .take(4)
            lines.forEach { line ->
                val topic = detectTopic(line)
                if (queryTerms.isEmpty() || tokenizeAndStem("$topic $line").any { it in queryTerms }) {
                    candidates += RawDecision(
                        topic = topic,
                        statement = line,
                        timestampMs = msg.createdAtEpochMs,
                        sourceLabel = if (msg.role == Message.Role.USER) "User" else "Assistant"
                    )
                }
            }
        }

        memories.sortedBy { it.updatedAtEpochMs }.forEach { mem ->
            val topic = if (mem.key.startsWith("previous_")) {
                mem.key.removePrefix("previous_")
            } else {
                detectTopic("${mem.key} ${mem.value}", mem.key)
            }
            if (queryTerms.isEmpty() || tokenizeAndStem("$topic ${mem.key} ${mem.value}").any { it in queryTerms }) {
                candidates += RawDecision(
                    topic = topic,
                    statement = "${mem.key}: ${mem.value}",
                    timestampMs = mem.updatedAtEpochMs,
                    sourceLabel = if (mem.key.startsWith("previous_")) "Memory (prior)" else "Memory"
                )
            }
        }

        if (candidates.isEmpty()) return emptyList()

        val sorted = candidates.sortedBy { it.timestampMs }
        val latestByTopic = HashMap<String, RawDecision>()
        sorted.forEach { dec ->
            if (dec.topic != "general") {
                latestByTopic[dec.topic] = dec
            }
        }

        return sorted.map { dec ->
            val latest = if (dec.topic != "general") latestByTopic[dec.topic] else null
            val isOutdated = (latest != null &&
                latest.statement != dec.statement &&
                latest.timestampMs > dec.timestampMs) ||
                dec.sourceLabel == "Memory (prior)"
            ReconstructedDecision(
                topic = dec.topic,
                statement = dec.statement,
                status = if (isOutdated) DecisionStatus.OUTDATED else DecisionStatus.ACTIVE,
                timestampMs = dec.timestampMs,
                sourceLabel = dec.sourceLabel,
                supersededBy = if (isOutdated && latest != null && latest.statement != dec.statement) {
                    latest.statement
                } else null
            )
        }.takeLast(maxDecisions)
    }

    /**
     * Heuristic trigger checking if a user prompt benefits from automatic cross-chat
     * historical recall & decision reconstruction.
     */
    fun shouldRecallHistory(query: String): Boolean {
        val q = query.lowercase()
        return HISTORICAL_CUE_REGEX.containsMatchIn(q)
    }

    /**
     * Implicit continuity gate: returns true when the query references concrete
     * technical identifiers, file paths, or multi-word entities (>= 3 stem tokens)
     * that do NOT appear in the recent tail turns — prompting a fast (<5ms) FTS probe.
     */
    fun shouldAutoProbeImplicitRecall(
        query: String,
        recentMessages: List<String>
    ): Boolean {
        val clean = query.trim()
        if (clean.length < 12) return false
        val queryStems = tokenizeAndStem(clean).toSet()
        if (queryStems.size < 3) return false
        val recentVocab = recentMessages
            .takeLast(4)
            .flatMap { tokenizeAndStem(it) }
            .toSet()
        val novelStems = queryStems.count { it !in recentVocab }
        return novelStems >= 2
    }

    /**
     * Reciprocal Rank Fusion (RRF) across ranked ID lists (e.g., FTS4 lexical ranks +
     * cached ONNX E5 semantic cosine ranks + recency ranks).
     */
    fun fuseReciprocalRank(
        rankedLists: List<Pair<Double, List<String>>>,
        k: Double = 60.0
    ): Map<String, Double> {
        val scores = LinkedHashMap<String, Double>()
        for ((weight, ids) in rankedLists) {
            ids.forEachIndexed { idx, id ->
                val contrib = weight / (k + (idx + 1).toDouble())
                scores[id] = (scores[id] ?: 0.0) + contrib
            }
        }
        return scores
    }

    private val HISTORICAL_CUE_REGEX = Regex(
        "(?i)\\b(remember|earlier|previous|before|last time|past chat|history|previously|we decided|what did we|what did i|earlier chat|pehle|pichli|yaad)\\b"
    )
}
