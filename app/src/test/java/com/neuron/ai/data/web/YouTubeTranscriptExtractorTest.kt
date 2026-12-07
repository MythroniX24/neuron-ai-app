package com.neuron.ai.data.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeTranscriptExtractorTest {

    @Test
    fun `extractVideoId supports standard, short, shorts, live, embed, and raw ids`() {
        assertEquals("dQw4w9WgXcQ", YouTubeTranscriptExtractor.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s"))
        assertEquals("dQw4w9WgXcQ", YouTubeTranscriptExtractor.extractVideoId("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", YouTubeTranscriptExtractor.extractVideoId("https://youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeTranscriptExtractor.extractVideoId("https://youtube.com/live/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeTranscriptExtractor.extractVideoId("dQw4w9WgXcQ"))
    }

    @Test
    fun `parseChaptersFromDescription extracts timestamped chapters`() {
        val desc = """
            Welcome to the course!
            00:00 Introduction
            04:15 Architecture Overview
            1:02:30 Live Benchmarking
        """.trimIndent()
        val chapters = YouTubeTranscriptExtractor.parseChaptersFromDescription(desc)
        assertEquals(3, chapters.size)
        assertEquals("00:00", chapters[0].timestampLabel)
        assertEquals("Introduction", chapters[0].title)
        assertEquals("1:02:30", chapters[2].timestampLabel)
    }

    @Test
    fun `parseJson3Captions and parseTimedTextXml build clean timestamped lines`() {
        val json3 = """
            {"events":[
              {"tStartMs":12000,"segs":[{"utf8":"Hello "},{"utf8":"everyone"}]},
              {"tStartMs":65000,"segs":[{"utf8":"Let's inspect Kotlin"}]}
            ]}
        """.trimIndent()
        val jLines = YouTubeTranscriptExtractor.parseJson3Captions(json3)
        assertEquals(2, jLines.size)
        assertEquals("[00:12] Hello everyone", jLines[0])
        assertEquals("[01:05] Let's inspect Kotlin", jLines[1])

        val xml = """<transcript><text start="5.2" dur="2.0">First &amp; best step</text></transcript>"""
        val xLines = YouTubeTranscriptExtractor.parseTimedTextXml(xml)
        assertEquals(listOf("[00:05] First & best step"), xLines)
    }

    @Test
    fun `extractPlayerJsonFromHtml extracts balanced ytInitialPlayerResponse object`() {
        val html = """<script>var ytInitialPlayerResponse = {"videoDetails":{"title":"Demo Talk","lengthSeconds":"180"}};</script>"""
        val obj = YouTubeTranscriptExtractor.extractPlayerJsonFromHtml(html)
        assertNotNull(obj)
        assertTrue(obj.toString().contains("Demo Talk"))
    }
}
