package com.neuron.ai.core.rag

import kotlinx.serialization.Serializable
import kotlin.math.ln

enum class RagSourceType {
    DOCUMENT,
    CHAT
}

@Serializable
data class RagDocument(
    val id: String,
    val title: String,
    val sourcePath: String,
    val sourceType: String = "document",
    val mimeType: String = "text/plain",
    val chunkCount: Int = 0,
    val charCount: Int = 0,
    val createdAtEpochMs: Long = 0L
)

@Serializable
data class RagSearchHit(
    val sourceType: RagSourceType,
    val title: String,
    val snippet: String,
    val score: Double,
    val location: String,
    val conversationId: String? = null
)

/**
 * Pure Kotlin text chunker and BM25 + phrase-boost ranker for offline RAG
 * over indexed PDFs, documents, and past conversation history.
 */
object RagScorer {

    private val STOP_WORDS = setOf(
        "the", "a", "an", "and", "or", "for", "with", "that", "this", "from",
        "are", "was", "were", "have", "has", "had", "not", "but", "what", "when",
        "where", "which", "who", "how", "can", "will", "about", "into", "your",
        "mein", "hai", "hain", "ko", "ka", "ki", "ke", "se", "aur", "par", "kya"
    )

    fun chunkText(
        text: String,
        chunkSize: Int = 650,
        overlap: Int = 100
    ): List<String> {
        val clean = text.replace("\r\n", "\n").trim()
        if (clean.isBlank()) return emptyList()
        if (clean.length <= chunkSize) return listOf(clean)

        val chunks = mutableListOf<String>()
        var start = 0
        val step = maxOf(chunkSize - overlap, 100)
        while (start < clean.length) {
            val rawEnd = minOf(start + chunkSize, clean.length)
            val end = if (rawEnd < clean.length) {
                val breakIdx = clean.lastIndexOfAny(charArrayOf('\n', '.', ' '), rawEnd)
                if (breakIdx > start + chunkSize / 2) breakIdx + 1 else rawEnd
            } else rawEnd

            val slice = clean.substring(start, end).trim()
            if (slice.isNotBlank()) chunks += slice
            if (end >= clean.length) break
            start = maxOf(end - overlap, start + step / 2)
        }
        return chunks
    }

    fun tokenize(text: String): List<String> =
        text.lowercase()
            .split(Regex("[^a-z0-9_]+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }

    fun scoreDocuments(
        query: String,
        candidates: List<Candidate>,
        limit: Int = 6
    ): List<RagSearchHit> {
        val qTokens = tokenize(query).distinct()
        if (qTokens.isEmpty() || candidates.isEmpty()) return emptyList()
        val phrase = query.trim().lowercase()
        val avgLen = candidates.map { maxOf(it.text.length, 1) }.average().coerceAtLeast(1.0)
        val nDocs = candidates.size.toDouble()

        val docFreq = HashMap<String, Int>()
        val tokenizedDocs = candidates.map { cand ->
            val words = tokenize(cand.title + " " + cand.text)
            words.distinct().forEach { w -> docFreq[w] = (docFreq[w] ?: 0) + 1 }
            cand to words
        }

        val k1 = 1.5
        val b = 0.75
        return tokenizedDocs.mapNotNull { (cand, words) ->
            if (words.isEmpty()) return@mapNotNull null
            val tf = words.groupingBy { it }.eachCount()
            val lenRatio = cand.text.length.coerceAtLeast(1) / avgLen
            var bm25 = 0.0
            for (token in qTokens) {
                val freq = tf[token] ?: continue
                val df = (docFreq[token] ?: 0).toDouble()
                val idf = ln(1.0 + (nDocs - df + 0.5) / (df + 0.5))
                bm25 += idf * ((freq * (k1 + 1.0)) / (freq + k1 * (1.0 - b + b * lenRatio)))
            }
            if (bm25 <= 0.0) return@mapNotNull null
            if (phrase.length >= 4 && cand.text.lowercase().contains(phrase)) {
                bm25 += 2.5
            }
            RagSearchHit(
                sourceType = cand.sourceType,
                title = cand.title,
                snippet = extractBestSnippet(cand.text, qTokens),
                score = bm25,
                location = cand.location,
                conversationId = cand.conversationId
            )
        }
            .sortedByDescending { it.score }
            .take(limit)
    }

    private fun extractBestSnippet(text: String, qTokens: List<String>): String {
        val clean = text.trim()
        if (clean.length <= 380) return clean
        val lower = clean.lowercase()
        val hitIdx = qTokens.mapNotNull { t -> lower.indexOf(t).takeIf { it >= 0 } }.minOrNull() ?: 0
        val start = (hitIdx - 110).coerceAtLeast(0)
        val end = (start + 380).coerceAtMost(clean.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < clean.length) "…" else ""
        return prefix + clean.substring(start, end).trim() + suffix
    }

    data class Candidate(
        val sourceType: RagSourceType,
        val title: String,
        val text: String,
        val location: String,
        val conversationId: String? = null
    )
}
