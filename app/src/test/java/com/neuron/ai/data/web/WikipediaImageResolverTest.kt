package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WikipediaImageResolverTest {

    private val dispatchers = object : DispatcherProvider {
        override val main = Dispatchers.Unconfined
        override val io = Dispatchers.Unconfined
        override val default = Dispatchers.Unconfined
    }

    private val resolver = WikipediaImageResolver(dispatchers)

    @Test
    fun `parseWikipediaThumbnails sorts by search index instead of array order`() {
        val body = """
            {
              "query": {
                "pages": [
                  {
                    "pageid": 100,
                    "index": 3,
                    "title": "Wrong Match",
                    "thumbnail": { "source": "https://upload.wikimedia.org/wrong.jpg", "width": 500, "height": 400 }
                  },
                  {
                    "pageid": 200,
                    "index": 1,
                    "title": "Top Match",
                    "thumbnail": { "source": "https://upload.wikimedia.org/top.jpg", "width": 800, "height": 600 }
                  }
                ]
              }
            }
        """.trimIndent()

        val hits = resolver.parseWikipediaThumbnails(body, count = 4)
        assertEquals(2, hits.size)
        assertEquals("https://upload.wikimedia.org/top.jpg", hits.first().url)
        assertEquals("Top Match", hits.first().title)
    }

    @Test
    fun `parseBingImageAsyncHtml filters watermarked stock domains and prioritizes matches`() {
        val html = """
            <a class="iusc" m="{&quot;murl&quot;:&quot;https://www.shutterstock.com/watermarked.jpg&quot;,&quot;turl&quot;:&quot;https://tse1.mm.bing.net/th?id=OIP.wm&quot;,&quot;t&quot;:&quot;cozy cottage&quot;}"></a>
            <a class="iusc" m="{&quot;murl&quot;:&quot;https://images.unsplash.com/photo-123.jpg&quot;,&quot;turl&quot;:&quot;https://tse2.mm.bing.net/th?id=OIP.ok&quot;,&quot;t&quot;:&quot;Stone cozy cottage garden&quot;}"></a>
        """.trimIndent()

        val hits = resolver.parseBingImageAsyncHtml("cozy cottage garden", html, count = 4)
        assertTrue(hits.isNotEmpty())
        assertEquals("https://images.unsplash.com/photo-123.jpg", hits.first().url)
        assertEquals("https://tse2.mm.bing.net/th?id=OIP.ok", hits.first().thumbnailUrl)
        assertFalse(hits.any { it.url.contains("shutterstock.com") })
    }

    @Test
    fun `parseBingImageAsyncHtml filters unrelated zero-overlap items and inlineblock thumbnails`() {
        val html = """
            <a class="iusc" m="{&quot;murl&quot;:&quot;https://example.org/house-key.jpg&quot;,&quot;turl&quot;:&quot;https://tse1.mm.bing.net/th?id=OIP.key&quot;,&quot;t&quot;:&quot;Metal house door key isolated&quot;}"></a>
            <a class="iusc" m="{&quot;murl&quot;:&quot;https://example.org/elon-portrait.jpg&quot;,&quot;turl&quot;:&quot;https://tse2.mm.bing.net/th?id=OIP.elon&quot;,&quot;t&quot;:&quot;Elon Musk at SpaceX launch&quot;}"></a>
            <img src="https://tse1.mm.bing.net/th?q=Car&w=38&h=38&pid=InlineBlock">
        """.trimIndent()

        val hits = resolver.parseBingImageAsyncHtml("Elon Musk", html, count = 4)
        assertEquals(1, hits.size)
        assertEquals("https://example.org/elon-portrait.jpg", hits.first().url)
        assertFalse(hits.any { it.url.contains("house-key") })
    }
}
