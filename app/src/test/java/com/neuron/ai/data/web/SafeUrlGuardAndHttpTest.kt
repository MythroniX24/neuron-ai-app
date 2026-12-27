package com.neuron.ai.data.web

import com.neuron.ai.TestDispatchers
import com.neuron.ai.core.security.SafeUrlGuard
import com.neuron.ai.core.web.PageFetchOutcome
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SafeUrlGuardAndHttpTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `blocks loopback metadata private CGNAT ipv4-mapped-ipv6 and local hostnames`() {
        val blockedUrls = listOf(
            "http://127.0.0.1:8080/",
            "http://[::1]/",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/status",
            "http://172.16.0.5/",
            "http://192.168.1.1/",
            "http://100.64.0.1/",
            "http://[::ffff:127.0.0.1]/",
            "http://localhost/admin",
            "http://printer.local/index.html",
            "https://metadata.google.internal/",
            "file:///etc/passwd"
        )
        blockedUrls.forEach { url ->
            assertNotNull("Expected SSRF block for $url", SafeUrlGuard.validatePublicHttpUrl(url))
            assertFalse(SafeUrlGuard.isPublicHttpUrl(url))
        }

        assertNull(SafeUrlGuard.validatePublicHttpUrl("https://8.8.8.8/dns-query"))
        assertTrue(SafeUrlGuard.isPublicHttpUrl("https://1.1.1.1/"))
    }

    @Test
    fun `httpPageFetcher blocks loopback when enforcePublicNetwork default is active`() = runTest {
        val fetcher = HttpPageFetcher(TestDispatchers)
        assertEquals(PageFetchOutcome.BlockedOrInvalid, fetcher.fetchDetailed("http://127.0.0.1:${server.port}/secret"))
        assertEquals(PageFetchOutcome.BlockedOrInvalid, fetcher.fetchDetailed("http://169.254.169.254/latest/meta-data/"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `httpPageFetcher allows 3 redirects and blocks 4th redirect hop`() = runTest {
        val fetcher = HttpPageFetcher(TestDispatchers, httpClient = OkHttpClient(), enforcePublicNetwork = false)

        // 3 redirects -> hop 3 reaches 200 OK
        repeat(3) { step ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/step/${step + 1}"))
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><head><title>Final Hop</title></head><body><main><p>Arrived cleanly after redirects.</p></main></body></html>")
        )
        val ok = fetcher.fetchDetailed(server.url("/start").toString())
        assertTrue("Expected Success on 3rd redirect, got $ok", ok is PageFetchOutcome.Success)
        assertEquals("Final Hop", (ok as PageFetchOutcome.Success).content.title)

        // 4 redirects exceeds MAX_REDIRECTS (3)
        repeat(4) { step ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/loop/$step"))
        }
        val blocked = fetcher.fetchDetailed(server.url("/loop-start").toString())
        assertEquals(PageFetchOutcome.BlockedOrInvalid, blocked)
    }

    @Test
    fun `youtube caption url guard permits official https hosts only`() {
        assertTrue(YouTubeTranscriptExtractor.isTrustedCaptionUrl("https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ"))
        assertTrue(YouTubeTranscriptExtractor.isTrustedCaptionUrl("https://video.googlevideo.com/timedtext"))
        assertFalse(YouTubeTranscriptExtractor.isTrustedCaptionUrl("http://www.youtube.com/api/timedtext"))
        assertFalse(YouTubeTranscriptExtractor.isTrustedCaptionUrl("https://169.254.169.254/latest"))
        assertFalse(YouTubeTranscriptExtractor.isTrustedCaptionUrl("https://evil.example.com/captions"))
    }
}
