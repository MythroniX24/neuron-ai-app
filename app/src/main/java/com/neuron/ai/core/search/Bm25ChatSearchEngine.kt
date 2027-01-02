package com.neuron.ai.core.search

import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import kotlin.math.exp
import kotlin.math.ln

/**
 * Pure-JVM Okapi BM25 (`k1 = 1.5, b = 0.75`) + Hybrid Semantic Search Engine
 * adapted from MIT-licensed Okapi BM25 ranking (`stephanj/BM25`) with
 * multi-field boosting (Title / Project / Message Body), SQLite FTS4 +
 * Semantic Embedding Reciprocal Rank Fusion (RRF), and snippet highlighting.
 */
object Bm25ChatSearchEngine {

    enum class SearchFilter {
        ALL,
        INSIDE_MESSAGES,
        TITLES_ONLY,
        PINNED
    }

    data class IndexedMessageDoc(
        val messageId: String,
        val role: String,
        val content: String,
        val createdAtEpochMs: Long
    )

    data class ConversationSearchInput(
        val conversationId: String,
        val title: String,
        val pinned: Boolean,
        val updatedAtEpochMs: Long,
        val projectId: String?,
        val projectName: String?,
        val projectColorHex: Long?,
        val messages: List<IndexedMessageDoc>
    )

    data class ChatSearchHit(
        val conversationId: String,
        val title: String,
        val pinned: Boolean,
        val updatedAtEpochMs: Long,
        val projectId: String?,
        val projectName: String?,
        val projectColorHex: Long?,
        val score: Double,
        val matchedMessageCount: Int,
        val bestSnippet: String,
        val highlightTerms: List<String>,
        val matchedSpeaker: String?,
        val matchedTimestampMs: Long?,
        val titleMatched: Boolean,
        val engineLabel: String
    )

    private const val K1 = 1.5
    private const val B = 0.75

    private val ENGLISH_STOPWORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "but", "by", "for", "from",
        "had", "has", "have", "he", "her", "his", "how", "i", "in", "is", "it",
        "its", "me", "my", "no", "not", "of", "on", "or", "our", "out", "she",
        "so", "that", "the", "their", "them", "then", "there", "these", "they",
        "this", "to", "up", "was", "we", "were", "what", "when", "where", "which",
        "who", "why", "will", "with", "you", "your"
    )

    fun tokenize(text: String, includeStopwords: Boolean = false): List<String> = text
        .lowercase()
        .split(Regex("[^\\p{L}\\p{N}_+.#-]+"))
        .asSequence()
        .map { it.trim('.', '-', '_') }
        .filter { it.isNotEmpty() && (includeStopwords || (it.length >= 2 && it !in ENGLISH_STOPWORDS)) }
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

    /**
     * Builds a safe SQLite FTS4 MATCH expression from free-form user input
     * using prefix tokens joined with OR for broad recall (then BM25 ranks exact AND higher).
     */
    fun buildFtsMatchQuery(rawQuery: String): String? {
        val tokens = rawQuery.trim()
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^\\p{L}\\p{N}_]"), "").trim() }
            .filter { it.length >= 2 }
            .distinct()
            .take(8)
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" OR ") { "$it*" }
    }

    /**
     * Ranks candidate conversations using Okapi BM25 over `(title + project + message bodies)`
     * fused with semantic similarity scores (if available) via Reciprocal Rank Fusion.
     */
    fun rankConversations(
        query: String,
        candidates: List<ConversationSearchInput>,
        semanticScoresByConvId: Map<String, Double> = emptyMap(),
        filter: SearchFilter = SearchFilter.ALL,
        projectFilterId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 40
    ): List<ChatSearchHit> {
        val trimmedQuery = query.trim()
        val scopedCandidates = candidates.filter { c ->
            (projectFilterId == null || c.projectId == projectFilterId) &&
                (filter != SearchFilter.PINNED || c.pinned)
        }
        if (scopedCandidates.isEmpty()) return emptyList()

        // Blank query shows recent scoped items cleanly
        if (trimmedQuery.isEmpty()) {
            return scopedCandidates
                .sortedWith(compareByDescending<ConversationSearchInput> { it.pinned }.thenByDescending { it.updatedAtEpochMs })
                .take(limit)
                .map { c ->
                    val latest = c.messages.maxByOrNull { it.createdAtEpochMs }
                    ChatSearchHit(
                        conversationId = c.conversationId,
                        title = c.title,
                        pinned = c.pinned,
                        updatedAtEpochMs = c.updatedAtEpochMs,
                        projectId = c.projectId,
                        projectName = c.projectName,
                        projectColorHex = c.projectColorHex,
                        score = if (c.pinned) 1.0 else 0.5,
                        matchedMessageCount = c.messages.size,
                        bestSnippet = latest?.content?.trim()?.replace(Regex("\\s+"), " ")?.take(140)
                            ?: "No messages yet",
                        highlightTerms = emptyList(),
                        matchedSpeaker = latest?.role?.let(::speakerLabel),
                        matchedTimestampMs = latest?.createdAtEpochMs ?: c.updatedAtEpochMs,
                        titleMatched = false,
                        engineLabel = "Recent"
                    )
                }
        }

        val queryLower = trimmedQuery.lowercase()
        val rawTerms = trimmedQuery.split(Regex("\\s+")).filter { it.isNotBlank() }
        val queryStems = tokenize(trimmedQuery).ifEmpty { tokenize(trimmedQuery, includeStopwords = true) }.distinct()

        // Build per-conversation combined document token bags for BM25 IDF/TF computation
        val docTermFreqs = ArrayList<Map<String, Int>>(scopedCandidates.size)
        val docLengths = IntArray(scopedCandidates.size)
        val docFreq = HashMap<String, Int>()

        for (i in scopedCandidates.indices) {
            val c = scopedCandidates[i]
            val tfMap = HashMap<String, Int>()
            // Weight title & project tokens higher by counting them carefully in BM25
            val titleTokens = tokenize(c.title, includeStopwords = true)
            titleTokens.forEach { t -> tfMap[t] = (tfMap[t] ?: 0) + 3 }
            c.projectName?.let { pName ->
                tokenize(pName, includeStopwords = true).forEach { t -> tfMap[t] = (tfMap[t] ?: 0) + 2 }
            }
            var totalLen = titleTokens.size
            for (m in c.messages) {
                val msgTokens = tokenize(m.content, includeStopwords = true)
                totalLen += msgTokens.size
                for (t in msgTokens) {
                    tfMap[t] = (tfMap[t] ?: 0) + 1
                }
            }
            docTermFreqs += tfMap
            docLengths[i] = totalLen.coerceAtLeast(1)
            for (term in tfMap.keys) {
                docFreq[term] = (docFreq[term] ?: 0) + 1
            }
        }

        val corpusSize = scopedCandidates.size
        val avgDocLen = docLengths.average().coerceAtLeast(1.0)
        val idf = HashMap<String, Double>(queryStems.size)
        for (qt in queryStems) {
            val df = docFreq[qt] ?: 0
            idf[qt] = ln((corpusSize - df + 0.5) / (df + 0.5) + 1.0)
        }

        data class RawCandidateScore(
            val conv: ConversationSearchInput,
            val bm25Score: Double,
            val semanticScore: Double,
            val matchedMsgCount: Int,
            val bestSnippet: String,
            val matchedSpeaker: String?,
            val matchedTimestampMs: Long?,
            val titleMatched: Boolean
        )

        val scored = ArrayList<RawCandidateScore>()
        for (i in scopedCandidates.indices) {
            val c = scopedCandidates[i]
            val tfMap = docTermFreqs[i]
            val dl = docLengths[i].toDouble()

            var bm25 = 0.0
            for (qt in queryStems) {
                val tf = tfMap[qt]?.toDouble() ?: 0.0
                if (tf > 0.0) {
                    val termIdf = idf[qt] ?: 0.5
                    val num = termIdf * (tf * (K1 + 1.0))
                    val den = tf + K1 * (1.0 - B + B * (dl / avgDocLen))
                    bm25 += num / den
                } else {
                    // Prefix partial bonus for incremental typing ("neuro" matching "neuron")
                    val prefixHit = tfMap.keys.any { k -> k.startsWith(qt) || (qt.length >= 3 && k.contains(qt)) }
                    if (prefixHit) bm25 += 0.65
                }
            }

            val titleContainsExact = c.title.lowercase().contains(queryLower)
            val titleTokenHits = rawTerms.count { rt -> c.title.contains(rt, ignoreCase = true) }
            val titleMatched = titleContainsExact || titleTokenHits > 0
            if (titleContainsExact) bm25 += 6.0 else if (titleTokenHits > 0) bm25 += titleTokenHits * 2.2
            if (c.projectName?.contains(queryLower, ignoreCase = true) == true) bm25 += 2.5

            // Evaluate best matching message snippet inside the conversation
            var bestMsg: IndexedMessageDoc? = null
            var bestMsgScore = 0.0
            var msgHitCount = 0

            for (m in c.messages) {
                val hybrid = ContextReconstructionEngine.scoreHybrid(
                    query = trimmedQuery,
                    content = m.content,
                    title = "",
                    timestampMs = m.createdAtEpochMs,
                    nowMs = nowMs
                )
                val exactSub = m.content.contains(queryLower, ignoreCase = true)
                val tokenSub = rawTerms.any { rt -> rt.length >= 2 && m.content.contains(rt, ignoreCase = true) }
                val msgTotal = hybrid.score + (if (exactSub) 4.0 else 0.0)
                if (hybrid.matchedTerms > 0 || exactSub || tokenSub) {
                    msgHitCount++
                    if (msgTotal > bestMsgScore || bestMsg == null) {
                        bestMsgScore = msgTotal
                        bestMsg = m
                    }
                }
            }

            if (filter == SearchFilter.INSIDE_MESSAGES && msgHitCount == 0) continue
            if (filter == SearchFilter.TITLES_ONLY && !titleMatched) continue

            val semScore = semanticScoresByConvId[c.conversationId] ?: 0.0
            val ageDays = ((nowMs - c.updatedAtEpochMs).coerceAtLeast(0L)).toDouble() / 86_400_000.0
            val recencyBoost = 0.45 * exp(-0.04 * ageDays)

            val totalLexical = bm25 + (bestMsgScore * 0.65) + (msgHitCount.coerceAtMost(5) * 0.35) + recencyBoost
            if (bm25 <= 0.0 && msgHitCount == 0 && !titleMatched && semScore < 0.45) {
                continue
            }

            val snippetText = if (bestMsg != null) {
                extractHighlightedSnippet(bestMsg.content, rawTerms)
            } else {
                c.messages.maxByOrNull { it.createdAtEpochMs }?.content
                    ?.trim()?.replace(Regex("\\s+"), " ")?.take(140)
                    ?: c.title
            }

            scored += RawCandidateScore(
                conv = c,
                bm25Score = totalLexical,
                semanticScore = semScore,
                matchedMsgCount = msgHitCount,
                bestSnippet = snippetText,
                matchedSpeaker = bestMsg?.role?.let(::speakerLabel),
                matchedTimestampMs = bestMsg?.createdAtEpochMs ?: c.updatedAtEpochMs,
                titleMatched = titleMatched
            )
        }

        if (scored.isEmpty()) return emptyList()

        // Fuse BM25 rank + Semantic rank via Reciprocal Rank Fusion (RRF)
        val hasSemantic = semanticScoresByConvId.isNotEmpty()
        val lexOrder = scored.sortedByDescending { it.bm25Score }.map { it.conv.conversationId }
        val semOrder = if (hasSemantic) {
            scored.filter { it.semanticScore > 0.0 }.sortedByDescending { it.semanticScore }.map { it.conv.conversationId }
        } else emptyList()
        val rrfScores = ContextReconstructionEngine.fuseReciprocalRank(
            buildList {
                add(1.25 to lexOrder)
                if (semOrder.isNotEmpty()) add(1.0 to semOrder)
            }
        )

        return scored.sortedWith(
            compareByDescending<RawCandidateScore> { rrfScores[it.conv.conversationId] ?: 0.0 }
                .thenByDescending { it.bm25Score }
                .thenByDescending { it.conv.updatedAtEpochMs }
        ).take(limit).map { item ->
            val usedSemantic = hasSemantic && item.semanticScore >= 0.42
            ChatSearchHit(
                conversationId = item.conv.conversationId,
                title = item.conv.title,
                pinned = item.conv.pinned,
                updatedAtEpochMs = item.conv.updatedAtEpochMs,
                projectId = item.conv.projectId,
                projectName = item.conv.projectName,
                projectColorHex = item.conv.projectColorHex,
                score = item.bm25Score,
                matchedMessageCount = item.matchedMsgCount,
                bestSnippet = item.bestSnippet,
                highlightTerms = rawTerms,
                matchedSpeaker = item.matchedSpeaker,
                matchedTimestampMs = item.matchedTimestampMs,
                titleMatched = item.titleMatched,
                engineLabel = if (usedSemantic) "AI Hybrid" else "BM25 + FTS4"
            )
        }
    }

    internal fun extractHighlightedSnippet(content: String, queryTerms: List<String>, maxLen: Int = 180): String {
        val compact = content.replace(Regex("\\s+"), " ").trim()
        if (compact.length <= maxLen) return compact
        val lower = compact.lowercase()
        val firstHit = queryTerms
            .mapNotNull { t -> lower.indexOf(t.lowercase()).takeIf { it >= 0 } }
            .minOrNull()
            ?: 0
        val start = (firstHit - 48).coerceAtLeast(0)
        val end = (start + maxLen).coerceAtMost(compact.length)
        return buildString {
            if (start > 0) append("…")
            append(compact.substring(start, end).trim())
            if (end < compact.length) append("…")
        }
    }

    private fun speakerLabel(role: String): String = when (role.uppercase()) {
        "USER" -> "You"
        "ASSISTANT" -> "AI"
        else -> role
    }
}
