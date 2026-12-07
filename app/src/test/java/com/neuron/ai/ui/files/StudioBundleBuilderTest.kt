package com.neuron.ai.ui.files

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class StudioBundleBuilderTest {

    @Test
    fun `buildPreviewHtml inlines sibling css and js into html`() {
        val files = listOf(
            StudioFile("index.html", "html", "<html><head><link rel=\"stylesheet\" href=\"style.css\"></head><body><h1 id='t'>Hi</h1><script src=\"app.js\"></script></body></html>"),
            StudioFile("style.css", "css", "body { color: red; }"),
            StudioFile("app.js", "js", "console.log('ready');")
        )
        val html = StudioBundleBuilder.buildPreviewHtml(files, "index.html")
        assertTrue(html.contains("<style>"))
        assertTrue(html.contains("body { color: red; }"))
        assertTrue(html.contains("<script>"))
        assertTrue(html.contains("console.log('ready');"))
    }

    @Test
    fun `buildZipBytes bundles all studio files into valid zip archive`() {
        val files = listOf(
            StudioFile("index.html", "html", "<h1>Hello</h1>"),
            StudioFile("style.css", "css", "h1 { color: blue; }")
        )
        val zipBytes = StudioBundleBuilder.buildZipBytes(files)
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                names += entry.name
                entry = zis.nextEntry
            }
        }
        assertEqualsSet(setOf("index.html", "style.css"), names.toSet())
    }

    private fun assertEqualsSet(expected: Set<String>, actual: Set<String>) {
        assertTrue("Expected $expected but got $actual", expected == actual)
    }
}
