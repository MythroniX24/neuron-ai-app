package com.neuron.ai.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlAppUnwrapTest {

    @Test
    fun `unwraps full json payload with title and escaped html newlines`() {
        val raw = """{ "title": "Neural Network Balance Game", "html": "\n<!DOCTYPE html><html><body><h1>Weight Balancer AI</h1>\n<p>Epoch: 0</p></body></html>\n" }"""
        val (title, html) = unwrapHtmlAppPayload(raw)
        assertEquals("Neural Network Balance Game", title)
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertFalse(html.contains("\\n"))
        assertTrue(html.contains("<h1>Weight Balancer AI</h1>"))
    }

    @Test
    fun `unwraps streaming partial json html payload cleanly`() {
        val partial = """{"title": "Quick Calculator", "html": "<div class=\"calc\">\n<span>42</span></div>"""
        val (title, html) = unwrapHtmlAppPayload(partial)
        assertEquals("Quick Calculator", title)
        assertTrue(html.contains("<div class=\"calc\">"))
        assertTrue(html.contains("<span>42</span>"))
    }

    @Test
    fun `wraps plain fragment cleanly while keeping full html document intact`() {
        val wrapped = wrapHtmlDocumentIfFragment("<div>Hello</div>")
        assertTrue(wrapped.contains("<!DOCTYPE html>"))
        assertTrue(wrapped.contains("<div>Hello</div>"))

        val rawDoc = "<!DOCTYPE html><html><body>OK</body></html>"
        assertEquals(rawDoc, wrapHtmlDocumentIfFragment(rawDoc))
    }
}
