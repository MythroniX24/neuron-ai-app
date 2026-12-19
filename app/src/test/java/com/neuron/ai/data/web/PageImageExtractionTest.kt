package com.neuron.ai.data.web

import com.neuron.ai.TestDispatchers
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.web.EntityImageResolver
import com.neuron.ai.core.web.ImageSearchHit
import com.neuron.ai.core.web.PageContent
import com.neuron.ai.core.web.PageFetcher
import com.neuron.ai.core.web.PageImage
import com.neuron.ai.data.tool.WebTools
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PageImageExtractionTest {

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
    fun `extractImages resolves relative lazy srcset and og images and dedupes`() {
        val html = """
            <html><head>
              <meta property="og:image" content="/hero.jpg">
              <meta name="twitter:image" content="https://cdn.example.com/twitter.png">
            </head><body>
              <img src="images/one.png" alt="One &amp; only" width="640" height="480">
              <img data-src="//cdn.example.com/lazy.webp" alt='Lazy'>
              <img src="data:image/png;base64,AAAA" alt="Inline">
              <img src="https://example.com/hero.jpg" alt="Duplicate hero">
              <img srcset="small.jpg 400w, large.jpg 1200w" src="small.jpg" alt="Responsive">
              <img src="javascript:alert(1)">
            </body></html>
        """.trimIndent()
        val images = HtmlText.extractImages(html, "https://example.com/articles/page.html")

        assertEquals(
            listOf(
                "https://example.com/hero.jpg",
                "https://cdn.example.com/twitter.png",
                "https://example.com/articles/images/one.png",
                "https://cdn.example.com/lazy.webp",
                "https://example.com/articles/large.jpg"
            ),
            images.map { it.url }
        )
        assertEquals("og:image", images[0].source)
        assertEquals("twitter:image", images[1].source)
        assertEquals("One & only", images[2].alt)
        assertEquals(640, images[2].width)
        assertEquals(480, images[2].height)
        assertEquals("img", images[4].source)
    }

    @Test
    fun `extractImages caps results and handles empty markup`() {
        val html = (1..40).joinToString("") { """<img src="/img-$it.jpg">""" }
        val capped = HtmlText.extractImages(html, "https://example.com/", limit = 24)
        assertEquals(24, capped.size)
        assertEquals("https://example.com/img-1.jpg", capped.first().url)
        assertEquals("https://example.com/img-24.jpg", capped.last().url)

        val tiny = HtmlText.extractImages(html, "https://example.com/", limit = 2)
        assertEquals(2, tiny.size)

        assertTrue(HtmlText.extractImages("<html><body>No images</body></html>", "https://example.com/").isEmpty())
    }

    @Test
    fun `page fetcher carries extracted images in PageContent`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head><title>Gallery</title></head><body>
                  <h1>Photos</h1>
                  <p>Some readable words about the gallery.</p>
                  <img src="/one.jpg" alt="First photo" width="800" height="600">
                  <img data-src="/two.png" alt="Second photo">
                </body></html>
                """.trimIndent()
            ).setHeader("Content-Type", "text/html; charset=utf-8")
        )
        val fetcher = HttpPageFetcher(TestDispatchers, OkHttpClient())
        val page = fetcher.fetch(server.url("/gallery").toString(), maxChars = 2_000)

        assertTrue(page != null)
        assertEquals("Gallery", page?.title)
        assertTrue(page?.text?.contains("readable words") == true)
        assertEquals(
            listOf(
                server.url("/one.jpg").toString(),
                server.url("/two.png").toString()
            ),
            page?.images?.map { it.url }
        )
        assertEquals("First photo", page?.images?.get(0)?.alt)
        assertEquals(800, page?.images?.get(0)?.width)
    }

    @Test
    fun `image-only page still returns content with image note`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """<html><body><img src="/only.png" alt="Only image"></body></html>"""
            ).setHeader("Content-Type", "text/html")
        )
        val page = HttpPageFetcher(TestDispatchers, OkHttpClient())
            .fetch(server.url("/empty").toString(), maxChars = 1_000)

        assertTrue(page != null)
        assertEquals(1, page?.images?.size)
        assertTrue(page?.text?.contains("image(s) found on page") == true)
    }

    @Test
    fun `image search lists real page images when pageUrl is provided`() = runTest {
        val page = PageContent(
            url = "https://example.com/gallery",
            title = "Gallery",
            text = "text",
            truncated = false,
            images = listOf(
                PageImage(
                    url = "https://cdn.example.com/a.jpg",
                    alt = "Front view",
                    source = "img",
                    width = 1200,
                    height = 800
                ),
                PageImage(
                    url = "https://cdn.example.com/b.webp",
                    alt = null,
                    source = "og:image"
                )
            )
        )
        val fetcher = object : PageFetcher {
            override suspend fun fetch(url: String, maxChars: Int): PageContent = page
        }
        val resolver = object : EntityImageResolver {
            override suspend fun resolve(query: String): String? = null
            override suspend fun resolveMany(query: String, count: Int): List<ImageSearchHit> = emptyList()
        }
        val result = WebTools.ImageSearch(resolver, fetcher)
            .execute("""{"pageUrl":"https://example.com/gallery"}""")

        assertTrue(result is ToolResult.Success)
        val out = (result as ToolResult.Success).output
        assertTrue(out.contains("Images found: 2"))
        assertTrue(out.contains("url=https://cdn.example.com/a.jpg"))
        assertTrue(out.contains("alt=Front view"))
        assertTrue(out.contains("size=1200x800"))
        assertTrue(out.contains("source=og:image"))
    }

    @Test
    fun `image search page listing fails honestly when page has no images`() = runTest {
        val fetcher = object : PageFetcher {
            override suspend fun fetch(url: String, maxChars: Int): PageContent = PageContent(
                url = url, title = "Empty", text = "No images", truncated = false, images = emptyList()
            )
        }
        val resolver = object : EntityImageResolver {
            override suspend fun resolve(query: String): String? = null
        }
        val result = WebTools.ImageSearch(resolver, fetcher)
            .execute("""{"pageUrl":"https://example.com/empty"}""")
        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("No image URLs"))

        val missing = WebTools.ImageSearch(resolver, null)
            .execute("""{"pageUrl":"not-a-url"}""")
        assertTrue(missing is ToolResult.Failure)
        assertTrue((missing as ToolResult.Failure).message.contains("http(s)"))
    }

    @Test
    fun `extractImages rejects non-http schemes`() {
        val images = HtmlText.extractImages(
            """<img src="file:///etc/passwd"><img src="ftp://example.com/a.png"><img src="//ok.example.com/b.png">""",
            "https://example.com/"
        )
        assertEquals(listOf("https://ok.example.com/b.png"), images.map { it.url })
        assertNull(images.firstOrNull()?.alt)
    }
}
