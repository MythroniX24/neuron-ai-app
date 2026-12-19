package com.neuron.ai.data.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class MediaVisionFormattingTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `formatVisionLines renders dimensions labels objects colors and OCR`() {
        val analysis = VisionAnalysis(
            width = 1920,
            height = 1080,
            labels = listOf(
                LabelHit("Dog", 96),
                LabelHit("Pet", 88)
            ),
            objects = listOf(
                ObjectHit(
                    label = "Dog",
                    confidencePercent = 91,
                    leftPercent = 10,
                    topPercent = 20,
                    widthPercent = 40,
                    heightPercent = 50
                )
            ),
            ocrText = "  Hello world\nSecond line ",
            colors = listOf(
                ColorSwatch("#112233", 52),
                ColorSwatch("#AABBCC", 20)
            ),
            brightnessPercent = 42
        )

        val lines = formatVisionLines(analysis)
        val joined = lines.joinToString("\n")
        assertTrue(joined.contains("Dimensions: 1920x1080"))
        assertTrue(joined.contains("Dominant colors: #112233 (52%), #AABBCC (20%)"))
        assertTrue(joined.contains("Brightness: 42%"))
        assertTrue(joined.contains("AI labels (ML Kit): Dog 96%, Pet 88%"))
        assertTrue(joined.contains("Objects (ML Kit): 1 detected"))
        assertTrue(joined.contains("Dog 91% [x=10% y=20% w=40% h=50%]"))
        assertTrue(joined.contains("Visible text (OCR):\nHello world\nSecond line"))
    }

    @Test
    fun `formatVisionLines reports missing signals and truncates OCR`() {
        val empty = VisionAnalysis(width = 100, height = 80)
        val text = formatVisionLines(empty, includeOcr = true).joinToString("\n")
        assertTrue(text.contains("AI labels (ML Kit): none detected"))
        assertTrue(text.contains("Objects (ML Kit): none detected"))
        assertTrue(text.contains("Visible text (OCR): none detected"))
        assertFalse(text.contains("Dominant colors"))
        assertFalse(text.contains("Brightness"))

        val longOcr = VisionAnalysis(
            width = 10,
            height = 10,
            ocrText = "abcdefghij".repeat(20)
        )
        val truncated = formatVisionLines(longOcr, includeOcr = true, maxOcrChars = 50)
            .joinToString("\n")
        assertTrue(truncated.contains("[OCR truncated]"))

        val noOcr = formatVisionLines(longOcr, includeOcr = false).joinToString("\n")
        assertFalse(noOcr.contains("Visible text"))
    }

    @Test
    fun `resolveLocalMediaFile handles absolute relative file URI and traversal`() {
        val root = tempDir.newFolder("storage")
        val appFiles = tempDir.newFolder("appfiles")
        val nested = File(root, "pictures").apply { mkdirs() }
        val image = File(nested, "photo.jpg").apply { writeText("x") }
        val appImage = File(appFiles, "capture.jpg").apply { writeText("x") }
        val outside = File(tempDir.root, "outside.jpg").apply { writeText("x") }

        assertNotNull(resolveLocalMediaFile(image.absolutePath, root, appFiles))
        assertNotNull(resolveLocalMediaFile("file://${image.absolutePath}", root, appFiles))
        assertNotNull(resolveLocalMediaFile("pictures/photo.jpg", root, appFiles))
        assertNotNull(resolveLocalMediaFile("capture.jpg", root, appFiles))

        // Paths outside the granted shared-storage root and app files dir are rejected.
        assertNull(resolveLocalMediaFile("../outside.jpg", root, appFiles))
        assertNull(resolveLocalMediaFile(outside.absolutePath, root, appFiles))
        assertNull(resolveLocalMediaFile(image.absolutePath, null, null))
        assertNull(resolveLocalMediaFile("missing.jpg", root, appFiles))
        assertNull(resolveLocalMediaFile("  ", root, appFiles))
        assertNull(resolveLocalMediaFile("", null, null))
    }

    @Test
    fun `dominant color swatch formatting stays stable`() {
        val swatch = ColorSwatch(hex = String.format(Locale.US, "#%06X", 0x112233), percent = 50)
        assertEquals("#112233", swatch.hex)
        assertEquals(50, swatch.percent)
    }
}
