package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearxngImageEngineTest {

    private val dispatchers = object : DispatcherProvider {
        override val main = Dispatchers.Unconfined
        override val io = Dispatchers.Unconfined
        override val default = Dispatchers.Unconfined
    }

    private val engine = SearxngImageEngine(dispatchers)

    @Test
    fun `parseSearxngImageJson extracts verified https img_src and filters stock watermarks`() {
        val payload = """
            {
              "results": [
                {
                  "title": "Shutterstock preview",
                  "img_src": "https://www.shutterstock.com/sample.jpg",
                  "thumbnail_src": "https://tse1.mm.bing.net/th?id=wm",
                  "engines": ["bing"]
                },
                {
                  "title": "Elon Musk SpaceX Starship keynote",
                  "img_src": "http://cdn.news.org/elon.jpg",
                  "thumbnail_src": "https://cdn.news.org/elon_thumb.jpg",
                  "engines": ["google", "bing"]
                }
              ]
            }
        """.trimIndent()

        val hits = engine.parseSearxngImageJson(payload, limit = 6)
        assertEquals(1, hits.size)
        assertEquals("https://cdn.news.org/elon.jpg", hits.first().url)
        assertEquals("https://cdn.news.org/elon_thumb.jpg", hits.first().thumbnailUrl)
        assertEquals("searxng:google,bing", hits.first().source)
        assertFalse(hits.any { it.url.contains("shutterstock") })
    }

    @Test
    fun `parseSearxngImageHtml parses simple theme image articles cleanly`() {
        val html = """
            <article class="result result-images">
              <a href="https://example.org/photo/starship.jpg">
                <img class="image_thumbnail" src="https://thumb.example.org/starship_t.jpg" alt="SpaceX Starship launch" />
              </a>
            </article>
        """.trimIndent()

        val hits = engine.parseSearxngImageHtml("Starship launch", html, limit = 4)
        assertEquals(1, hits.size)
        assertEquals("https://example.org/photo/starship.jpg", hits.first().url)
        assertEquals("https://thumb.example.org/starship_t.jpg", hits.first().thumbnailUrl)
        assertEquals("SpaceX Starship launch", hits.first().title)
    }

    @Test
    fun `parseSearxSpaceInstances ranks fastest normal instances`() {
        val jsonBody = """
            {
              "instances": {
                "https://slow.org/": { "network_type": "normal", "http": {"status_code": 200}, "timing": {"search": {"all": {"mean": 2.9}}} },
                "https://fast.org/": { "network_type": "normal", "http": {"status_code": 200}, "timing": {"search": {"all": {"mean": 0.45}}} },
                "https://down.org/": { "network_type": "normal", "http": {"status_code": 503}, "timing": {"search": {"all": {"mean": 0.1}}} },
                "http://tor.onion/": { "network_type": "tor", "http": {"status_code": 200}, "timing": {"search": {"all": {"mean": 0.5}}} }
              }
            }
        """.trimIndent()

        val picked = engine.parseSearxSpaceInstances(jsonBody)
        assertEquals(listOf("https://fast.org", "https://slow.org"), picked)
        assertTrue(picked.none { it.contains("down.org") || it.contains("tor.onion") })
    }
}
