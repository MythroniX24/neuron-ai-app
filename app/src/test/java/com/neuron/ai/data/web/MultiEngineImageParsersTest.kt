package com.neuron.ai.data.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiEngineImageParsersTest {

    @Test
    fun `parseYandexImageHtml extracts origUrl, fast avatars thumb, and drops watermarked stock`() {
        val stateBad = """{"initialState":{"serpList":{"items":{"entities":{"e1":{"origUrl":"https://www.shutterstock.com/watermarked.jpg","origWidth":1000,"origHeight":800,"image":"//avatars.mds.yandex.net/i?id=wm1&n=13","alt":"Ferrari red car"},"e2":{"origUrl":"https://cdn.motors.org/ferrari-sf90-red.jpg","origWidth":1600,"origHeight":1066,"image":"//avatars.mds.yandex.net/i?id=abc123&n=13","alt":"Ferrari SF90 Stradale red coupe","viewerData":{"snippet":{"title":"Ferrari SF90 Stradale Red","text":"Official coupe review","url":"https://motors.org/sf90"}}},"e3":{"origUrl":"https://cdn.tiny.org/icon.png","origWidth":64,"origHeight":64,"image":"//avatars.mds.yandex.net/i?id=tiny&n=13","alt":"Tiny Ferrari icon"}}}}}}"""
            .replace("\"", "&quot;")
        val html = """<html><body><div data-state="$stateBad"></div></body></html>"""

        val candidates = MultiEngineImageParsers.parseYandexImageHtml("Ferrari SF90 Stradale red", html, count = 8)
        assertEquals(1, candidates.size)
        val picked = candidates.first()
        assertEquals("https://cdn.motors.org/ferrari-sf90-red.jpg", picked.hit.url)
        assertEquals("https://avatars.mds.yandex.net/i?id=abc123&n=13", picked.hit.thumbnailUrl)
        assertEquals("yandex", picked.hit.source)
        assertEquals(1600, picked.width)
        assertFalse(candidates.any { it.hit.url.contains("shutterstock") })
    }

    @Test
    fun `parsePexelsJson extracts curated photos and fallback titles`() {
        val body = """
            {
              "data": [
                {
                  "id": "99",
                  "attributes": {
                    "slug": "cozy-minimalist-room",
                    "title": "Minimalist Living Room",
                    "description": "Warm sunlight apartment interior",
                    "width": 1920,
                    "height": 1280,
                    "image": {
                      "small": "https://images.pexels.com/photos/99/pexels-photo-99.jpeg?w=600",
                      "download_link": "https://images.pexels.com/photos/99/pexels-photo-99.jpeg"
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val candidates = MultiEngineImageParsers.parsePexelsJson("minimalist room", body, count = 4)
        assertEquals(1, candidates.size)
        assertEquals("Minimalist Living Room", candidates.first().hit.title)
        assertEquals("pexels", candidates.first().hit.source)
        assertTrue(candidates.first().hit.url.startsWith("https://images.pexels.com/photos/99/"))
    }

    @Test
    fun `parseFlickrHtml walks modelExport legend to pick high-res image`() {
        val html = """
            <script>
            modelExport: {"legend":[["photos","0","p","0","0","0","0","item"]],"main":{"photos":[{"p":{"0":{"0":{"0":[{"item":{"title":"SpaceX Starship orbital launch","sizes":{"data":{"b":{"data":{"url":"//live.staticflickr.com/65535/starship_b.jpg","width":1024,"height":683}},"n":{"data":{"url":"//live.staticflickr.com/65535/starship_n.jpg","width":320,"height":213}}}}}}]}}}}]}},
            </script>
        """.trimIndent()

        val candidates = MultiEngineImageParsers.parseFlickrHtml("SpaceX Starship", html, count = 4)
        assertEquals(1, candidates.size)
        assertEquals("https://live.staticflickr.com/65535/starship_b.jpg", candidates.first().hit.url)
        assertEquals("https://live.staticflickr.com/65535/starship_n.jpg", candidates.first().hit.thumbnailUrl)
        assertEquals("flickr", candidates.first().hit.source)
    }
}
