package com.neuron.ai.core.study

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashcardAndSpacedRepetitionTest {

    @Test
    fun `SM-2 scheduler handles AGAIN reset, GOOD progression, and EASY boost`() {
        val base = Flashcard(
            id = "c1",
            deckId = "d1",
            front = "What is CoroutineScope?",
            back = "Keeps track of coroutines and manages structured concurrency."
        )
        val firstGood = SpacedRepetition.schedule(base, ReviewRating.GOOD, nowMs = 1_000L)
        assertEquals(1, firstGood.intervalDays)
        assertEquals(1, firstGood.repetitions)

        val secondGood = SpacedRepetition.schedule(firstGood, ReviewRating.GOOD, nowMs = 2_000L)
        assertEquals(6, secondGood.intervalDays)
        assertEquals(2, secondGood.repetitions)

        val easyBoost = SpacedRepetition.schedule(secondGood, ReviewRating.EASY, nowMs = 3_000L)
        assertTrue(easyBoost.intervalDays > 6)

        val forgotten = SpacedRepetition.schedule(easyBoost, ReviewRating.AGAIN, nowMs = 4_000L)
        assertEquals(0, forgotten.intervalDays)
        assertEquals(0, forgotten.repetitions)
        assertEquals("10m", SpacedRepetition.nextIntervalPreview(base, ReviewRating.AGAIN))
    }

    @Test
    fun `FlashcardParser parses structured deck JSON cleanly`() {
        val raw = """
            {
              "title": "Kotlin Flow",
              "topic": "Android",
              "cards": [
                {"front": "StateFlow vs SharedFlow", "back": "StateFlow holds latest value; SharedFlow broadcasts events.", "hint": "Hot streams"}
              ]
            }
        """.trimIndent()
        val parsed = FlashcardParser.parse(raw)
        assertNotNull(parsed)
        assertEquals("Kotlin Flow", parsed!!.title)
        assertEquals(1, parsed.cards.size)
        assertEquals("Hot streams", parsed.cards[0].hint)
    }
}
