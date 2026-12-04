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

    @Test
    fun `parseTopWikidataEntity and extractWikidataP18Filename resolve primary subject and skip books`() {
        val searchJson = """
            {
              "search": [
                { "id": "Q121968158", "label": "Elon Musk: Tesla, SpaceX", "description": "book edition published in 2015" },
                { "id": "Q317521", "label": "Elon Musk", "description": "American businessman (born 1971)" }
              ]
            }
        """.trimIndent()
        val picked = resolver.parseTopWikidataEntity("Elon Musk", searchJson)
        assertEquals("Q317521" to "Elon Musk", picked)

        val claimsJson = """
            {
              "claims": {
                "P18": [
                  { "mainsnak": { "datavalue": { "value": "Elon Musk Portrait.jpg" } } }
                ]
              }
            }
        """.trimIndent()
        assertEquals("Elon Musk Portrait.jpg", resolver.extractWikidataP18Filename(claimsJson))
    }

    @Test
    fun `mergeAndRankHybridHits boosts multi-engine consensus and prefers wikidata portrait for single hit`() {
        val searx = listOf(
            com.neuron.ai.core.web.ImageSearchHit("https://cdn.site/elon-consensus.jpg", title = "Elon Musk interview", source = "searxng:google"),
            com.neuron.ai.core.web.ImageSearchHit("https://cdn.site/other.jpg", title = "Elon Musk factory", source = "searxng:bing")
        )
        val bing = listOf(
            com.neuron.ai.core.web.ImageSearchHit("https://cdn.site/elon-consensus.jpg", title = "Elon Musk photo", source = "bing-images")
        )
        val wikidata = listOf(
            com.neuron.ai.core.web.ImageSearchHit("https://upload.wikimedia.org/elon_p18.jpg", title = "Elon Musk", source = "wikidata")
        )

        val single = resolver.mergeAndRankHybridHits("Elon Musk", 1, searx, wikidata, emptyList(), bing)
        assertEquals("https://upload.wikimedia.org/elon_p18.jpg", single.first().url)

        val multi = resolver.mergeAndRankHybridHits("Elon Musk", 4, searx, emptyList(), emptyList(), bing)
        assertEquals("https://cdn.site/elon-consensus.jpg", multi.first().url)
    }

    @Test
    fun `mergeAndRankHybridHits does not let generic portrait overwrite specific visual modifier query`() {
        val bing = listOf(
            com.neuron.ai.core.web.ImageSearchHit(
                url = "https://cdn.site/elon-starship-stage.jpg",
                title = "Elon Musk SpaceX Starship keynote presentation",
                source = "bing-images"
            )
        )
        val wikidata = listOf(
            com.neuron.ai.core.web.ImageSearchHit(
                url = "https://upload.wikimedia.org/elon_p18.jpg",
                title = "Elon Musk",
                source = "wikidata"
            )
        )

        val picked = resolver.mergeAndRankHybridHits(
            query = "Elon Musk SpaceX Starship keynote",
            requestedCount = 1,
            searxHits = emptyList(),
            wikidataHits = wikidata,
            wikiHits = emptyList(),
            bingHits = bing
        )
        assertEquals("https://cdn.site/elon-starship-stage.jpg", picked.first().url)
    }
}
