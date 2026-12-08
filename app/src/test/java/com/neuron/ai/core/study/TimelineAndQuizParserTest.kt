package com.neuron.ai.core.study

import com.neuron.ai.core.conversation.TimelineParser
import com.neuron.ai.ui.markdown.MarkdownParser
import com.neuron.ai.ui.markdown.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineAndQuizParserTest {

    @Test
    fun `parses timeline json and markdown fence`() {
        val json = """
            {
              "title": "Evolution of Mobile AI",
              "subtitle": "Key Milestones",
              "events": [
                {"date": "2017", "title": "Transformers", "summary": "Attention is all you need", "milestone": true, "tag": "Paper"},
                {"date": "2024", "title": "On-Device LLMs", "summary": "4-bit GGUF quantization runs locally"}
              ]
            }
        """.trimIndent()
        val parsed = TimelineParser.parse(json)
        assertNotNull(parsed)
        assertEquals("Evolution of Mobile AI", parsed!!.title)
        assertEquals(2, parsed.events.size)
        assertTrue(parsed.events[0].milestone)

        val blocks = MarkdownParser.parse("```timeline\n$json\n```")
        assertTrue(blocks.any { it is MdBlock.TimelineBlock })
    }

    @Test
    fun `parses quiz json calculates negative marking and matches fence`() {
        val json = """
            {
              "title": "Kotlin Coroutines Check",
              "topic": "Android",
              "timeLimitMinutes": 5,
              "negativeMarking": 0.25,
              "questions": [
                {"prompt": "Which dispatcher is for disk I/O?", "options": ["Main", "IO", "Default"], "correctIndex": 1, "explanation": "Dispatchers.IO offloads blocking I/O."},
                {"prompt": "Suspend functions can be called from?", "options": ["Any thread", "Coroutine or another suspend fn"], "correctAnswer": "B"}
              ]
            }
        """.trimIndent()
        val spec = QuizParser.parse(json)
        assertNotNull(spec)
        assertEquals(2, spec!!.questions.size)
        assertEquals(1, spec.questions[1].correctIndex)

        // 1 right, 1 wrong -> 1.0 - 0.25 = 0.75 (37.5%)
        val summary = spec.scoreAttempt(mapOf(0 to 1, 1 to 0), applyNegativeMarking = true)
        assertEquals(1, summary.correctCount)
        assertEquals(1, summary.wrongCount)
        assertEquals(0.75, summary.scorePoints, 0.001)

        val blocks = MarkdownParser.parse("```quiz\n$json\n```")
        assertTrue(blocks.any { it is MdBlock.QuizBlock })
    }
}
