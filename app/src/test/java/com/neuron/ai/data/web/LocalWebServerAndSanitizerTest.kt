package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.ui.markdown.StreamingMarkdownSanitizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class LocalWebServerAndSanitizerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    @Test
    fun `local web server serves index html assets and spa fallback`() {
        val siteDir = tempFolder.newFolder("site")
        File(siteDir, "index.html").writeText("<html><body><h1>Hello Localhost</h1></body></html>")
        File(siteDir, "app.js").writeText("console.log('ready');")

        val manager = LocalWebServerManager(testDispatchers)
        val server = manager.startServer(siteDir, requestedPort = 0, spaFallback = true).getOrThrow()
        try {
            val conn = URL("${server.url}/").openConnection() as HttpURLConnection
            assertEquals(200, conn.responseCode)
            val html = conn.inputStream.bufferedReader().readText()
            assertTrue(html.contains("Hello Localhost"))

            val jsConn = URL("${server.url}/app.js").openConnection() as HttpURLConnection
            assertEquals(200, jsConn.responseCode)
            assertTrue(jsConn.contentType.orEmpty().contains("javascript"))
            assertEquals("console.log('ready');", jsConn.inputStream.bufferedReader().readText())

            // SPA fallback route serves index.html
            val spaConn = URL("${server.url}/dashboard/settings").openConnection() as HttpURLConnection
            assertEquals(200, spaConn.responseCode)
            assertTrue(spaConn.inputStream.bufferedReader().readText().contains("Hello Localhost"))
        } finally {
            manager.stopAll()
        }
    }

    @Test
    fun `streaming sanitizer hides incomplete card and question fences until closed`() {
        val partialQuestion = "Sure, let's pick one:\n```question\n{\"questions\":[{\"question\":\"Color?\""
        assertEquals("Sure, let's pick one:", StreamingMarkdownSanitizer.sanitizeForStreaming(partialQuestion))

        val partialA2ui = "Here is the card:\n```a2ui\n{\"version\":\"1.0\",\"createSurface\""
        assertEquals("Here is the card:", StreamingMarkdownSanitizer.sanitizeForStreaming(partialA2ui))

        val partialJsonCard = "Look:\n```json\n{\"createSurface\":{\"surfaceId\":\"s1\""
        assertEquals("Look:", StreamingMarkdownSanitizer.sanitizeForStreaming(partialJsonCard))

        val partialToolCall = "Checking...\n[TOOL_CALL]{\"name\":\"ui.rich_items\""
        assertEquals("Checking...", StreamingMarkdownSanitizer.sanitizeForStreaming(partialToolCall))

        val partialFenceStart = "Wait\n```ques"
        assertEquals("Wait", StreamingMarkdownSanitizer.sanitizeForStreaming(partialFenceStart))

        // Closed complete fence must remain intact so MarkdownParser renders the native card
        val completeQuestion = "Sure!\n```question\n{\"questions\":[{\"question\":\"Pick?\",\"options\":[\"A\",\"B\"]}]}\n```"
        assertEquals(completeQuestion, StreamingMarkdownSanitizer.sanitizeForStreaming(completeQuestion))

        // Normal code block (like kotlin) should still stream visibly once non-UI tag is complete
        val kotlinStream = "Example:\n```kotlin\nfun main() { println(1) }"
        assertFalse(StreamingMarkdownSanitizer.sanitizeForStreaming(kotlinStream).isEmpty())
        assertTrue(StreamingMarkdownSanitizer.sanitizeForStreaming(kotlinStream).contains("fun main()"))
    }
}
