package com.neuron.ai.data.web

import com.neuron.ai.core.integration.BrowserInteractiveElement
import com.neuron.ai.core.integration.BrowserPage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebEnhancementAndBrowserTest {

    @Test
    fun `html extractor preserves markdown tables and detects js shells`() {
        val htmlWithTable = """
            <html><body>
              <h1>Benchmarks</h1>
              <table>
                <tr><th>Engine</th><th>Speed</th></tr>
                <tr><td>HttpPageFetcher</td><td>120ms</td></tr>
              </table>
            </body></html>
        """.trimIndent()
        val text = HtmlText.extractText(htmlWithTable, 5000)
        assertTrue(text.contains("| Engine | Speed |"))
        assertTrue(text.contains("| HttpPageFetcher | 120ms |"))
        assertFalse(HtmlText.looksLikeJsShell(htmlWithTable, text))

        val spaShell = """<html><body><div id="root"></div><noscript>Please enable JavaScript to run this app.</noscript></body></html>"""
        val shellText = HtmlText.extractText(spaShell, 5000)
        assertTrue(HtmlText.looksLikeJsShell(spaShell, shellText))
    }

    @Test
    fun `browser page formats set of marks element index cleanly`() {
        val page = BrowserPage(
            url = "https://example.com/login",
            title = "Sign In",
            readableText = "Enter credentials below.",
            truncated = false,
            links = emptyList(),
            elements = listOf(
                BrowserInteractiveElement(1, "input", "email", "Email"),
                BrowserInteractiveElement(2, "button", "button", "Continue")
            ),
            scrollPercent = 0,
            tabCount = 2,
            activeTabIndex = 0,
            tabTitles = listOf("Sign In", "Docs")
        )
        val formatted = page.formatInteractiveIndex()
        assertTrue(formatted.contains("[1] <input> Email"))
        assertTrue(formatted.contains("[2] <button> Continue"))
    }
}
