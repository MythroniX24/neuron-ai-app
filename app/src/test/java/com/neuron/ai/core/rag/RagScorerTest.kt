package com.neuron.ai.core.rag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RagScorerTest {

    @Test
    fun `chunkText splits long documents with overlap cleanly`() {
        val sample = (1..40).joinToString("\n") { idx ->
            "Paragraph line number $idx containing architecture details about Kotlin and Room database storage."
        }
        val chunks = RagScorer.chunkText(sample, chunkSize = 400, overlap = 80)
        assertTrue(chunks.size > 3)
        assertTrue(chunks.all { it.length <= 420 })
    }

    @Test
    fun `scoreDocuments ranks exact relevant document and chat hits first`() {
        val candidates = listOf(
            RagScorer.Candidate(
                sourceType = RagSourceType.DOCUMENT,
                title = "Gardening Guide.pdf",
                text = "Water tomatoes every morning during dry summer weeks for healthy soil.",
                location = "Section 1"
            ),
            RagScorer.Candidate(
                sourceType = RagSourceType.DOCUMENT,
                title = "Neuron Architecture.pdf",
                text = "Room database migration v5 to v6 adds scheduled_tasks, mcp_servers, and rag_chunks.",
                location = "Section 3"
            ),
            RagScorer.Candidate(
                sourceType = RagSourceType.CHAT,
                title = "Database Migration Chat",
                text = "We updated Room migration 5 to 6 for WorkManager scheduled tasks.",
                location = "Assistant message",
                conversationId = "conv-9"
            )
        )

        val hits = RagScorer.scoreDocuments("Room database migration v5 v6", candidates, limit = 5)
        assertTrue(hits.isNotEmpty())
        assertEquals("Neuron Architecture.pdf", hits.first().title)
        assertTrue(hits.none { it.title == "Gardening Guide.pdf" })
    }

    @Test
    fun `handles empty text, stopword queries, phrase boost, and Hinglish unicode queries`() {
        assertTrue(RagScorer.chunkText("   \n\t ").isEmpty())
        assertEquals(listOf("short note"), RagScorer.chunkText("short note"))

        val candidates = listOf(
            RagScorer.Candidate(
                sourceType = RagSourceType.DOCUMENT,
                title = "Notes A",
                text = "backup engine runs scheduled database jobs before sync completes",
                location = "Section 1"
            ),
            RagScorer.Candidate(
                sourceType = RagSourceType.DOCUMENT,
                title = "Notes B",
                text = "Always enable exact backup sync mode inside WorkManager settings.",
                location = "Section 2"
            )
        )

        // Stopword-only query safely returns empty without dividing by zero
        assertTrue(RagScorer.scoreDocuments("the and for hai ko", candidates).isEmpty())

        // Exact phrase match ("backup sync") ranks Notes B above scattered tokens
        val phraseHits = RagScorer.scoreDocuments("backup sync", candidates)
        assertEquals("Notes B", phraseHits.first().title)
    }
}
