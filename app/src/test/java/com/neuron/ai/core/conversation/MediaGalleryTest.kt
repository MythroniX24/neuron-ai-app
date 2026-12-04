package com.neuron.ai.core.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGalleryTest {

    @Test
    fun `parses 3-photo collage payload and preserves order`() {
        val raw = """
            {
              "title": "English Cottages",
              "layout": "collage",
              "images": [
                {"title": "Stone Cottage", "imageUrl": "https://example.com/1.jpg"},
                {"title": "Flower Garden", "imageUrl": "http://example.com/2.jpg"},
                {"title": "Fireplace", "imageQuery": "cozy stone fireplace interior"}
              ]
            }
        """.trimIndent()

        val parsed = MediaGalleryParser.parse(raw)
        assertNotNull(parsed)
        assertEquals("English Cottages", parsed!!.title)
        assertEquals(MediaLayout.COLLAGE, parsed.layout)
        assertEquals(3, parsed.items.size)
        assertEquals("https://example.com/2.jpg", parsed.items[1].imageUrl)
        assertEquals("cozy stone fireplace interior", parsed.items[2].effectiveQuery)
    }

    @Test
    fun `parses carousel aliases and extracts fenced blocks cleanly`() {
        val reply = """
            Here are the slides:
            ```carousel
            {"title":"Places","items":[{"title":"Cottage","imageQuery":"english cottage","badge":"Featured"},{"title":"Garden","imageUrl":"https://cdn.test/g.png"}]}
            ```
            Enjoy!
        """.trimIndent()

        val extracted = MediaGalleryParser.extractFenced(reply)
        assertNotNull(extracted)
        val (galleries, visible) = extracted!!
        assertEquals(1, galleries.size)
        assertEquals(MediaLayout.CAROUSEL, galleries.first().layout)
        assertEquals(2, galleries.first().items.size)
        assertTrue(!visible.contains("imageQuery"))
        assertTrue(visible.contains("Here are the slides:"))
    }

    @Test
    fun `rejects javascript or empty payloads safely`() {
        assertNull(MediaGalleryParser.parse("""{"images":[{"imageUrl":"javascript:alert(1)"}]}"""))
        assertNull(MediaGalleryParser.parse("""{"images":[]}"""))
    }

    @Test
    fun `contextualImageQuery prepends gallery subject when tile title is generic`() {
        val genericItem = MediaGalleryItem(title = "Keynote")
        val specificItem = MediaGalleryItem(title = "Elon Musk Portrait")
        assertEquals(
            "Elon Musk Keynote",
            com.neuron.ai.ui.chat.contextualImageQuery("Elon Musk", genericItem)
        )
        assertEquals(
            "Elon Musk Portrait",
            com.neuron.ai.ui.chat.contextualImageQuery("Elon Musk", specificItem)
        )
    }

    @Test
    fun `parses masonry layout hint cleanly`() {
        val parsed = MediaGalleryParser.parse(
            """{"title":"Shots","layout":"masonry","images":[{"imageQuery":"SpaceX rocket"}]}"""
        )
        assertNotNull(parsed)
        assertEquals(MediaLayout.MASONRY, parsed!!.layout)
    }
}
