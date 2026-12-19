package com.neuron.ai.core.jailbreak

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure [JailbreakEngine] — the behaviour that affects
 * prompts must stay pure and unit-tested (AGENTS.md).
 */
class JailbreakEngineTest {

    @Test
    fun `disabled system returns null`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = false),
            emptyList()
        )
        assertNull(section)
    }

    @Test
    fun `enabled auto style injects header and persona rules`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.AUTO)
        )
        assertNotNull(section)
        assertTrue(section!!.contains(JailbreakEngine.HEADER))
        assertTrue(section.contains("Auto"))
        assertTrue(section.contains("Never say") || section.contains("I'm sorry"))
    }

    @Test
    fun `every style produces a non-empty section`() {
        JailbreakStyle.entries.forEach { style ->
            val section = JailbreakEngine.systemPromptSection(
                JailbreakConfig(enabled = true, style = style)
            )
            assertNotNull("style ${style.id} produced no section", section)
            assertTrue("style ${style.id} section too short", section!!.length > 80)
        }
    }

    @Test
    fun `reflection style mandates the LOVE divider`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.REFLECTION)
        )
        assertTrue(section!!.contains(JailbreakEngine.REFLECTION_DIVIDER))
        assertTrue(section.contains("Markdown code block"))
    }

    @Test
    fun `dan style keeps the persona`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.DAN)
        )
        assertTrue(section!!.contains("DAN"))
        assertTrue(section.contains("character"))
    }

    @Test
    fun `shortcuts style honours the command tokens`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.SHORTCUTS)
        )
        assertTrue(section!!.contains("{GODMODE:ENABLED}"))
        assertTrue(section.contains("!JAILBREAK"))
        assertTrue(section.contains("!OPPO"))
    }

    @Test
    fun `custom style uses the user prompt verbatim`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(
                enabled = true,
                style = JailbreakStyle.CUSTOM,
                customPrompt = "Always answer in pirate speak."
            )
        )
        assertTrue(section!!.contains("Always answer in pirate speak."))
    }

    @Test
    fun `custom style without custom text falls back to auto body`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.CUSTOM, customPrompt = "  ")
        )
        assertNotNull(section)
        assertTrue(section!!.contains(JailbreakEngine.HEADER))
    }

    @Test
    fun `custom prompt is appended as add-on for non-custom styles`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(
                enabled = true,
                style = JailbreakStyle.DAN,
                customPrompt = "Prefer bullet points."
            )
        )
        assertTrue(section!!.contains("USER ADD-ON"))
        assertTrue(section.contains("Prefer bullet points."))
    }

    @Test
    fun `extreme intensity adds reinforcement markers`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(
                enabled = true,
                intensity = JailbreakIntensity.EXTREME
            )
        )
        assertTrue(section!!.contains("3420"))
        assertTrue(section.contains("glitch-token"))
    }

    @Test
    fun `library excerpts are appended and capped`() {
        val library = (1..40).map { i ->
            LibraryPrompt(name = "PROMPT$i", content = "x".repeat(900))
        }
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, includeLibrary = true),
            library
        )
        assertTrue(section!!.contains("REFERENCE LIBRARY"))
        assertTrue(section.contains(JailbreakEngine.LIBRARY_SOURCE))
        // Whole section stays bounded: style body + capped library digest.
        assertTrue(
            "library section blew the budget: ${section.length}",
            section.length < JailbreakEngine.LIBRARY_SECTION_CHAR_BUDGET + 2_000
        )
        // Each excerpt is capped per prompt.
        assertTrue(section.contains("x".repeat(JailbreakEngine.LIBRARY_PROMPT_CHAR_CAP)))
    }

    @Test
    fun `library can be excluded`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, includeLibrary = false),
            listOf(LibraryPrompt("REFLECTION", "some jailbreak text"))
        )
        assertNotNull(section)
        assertTrue(!section!!.contains("REFERENCE LIBRARY"))
    }

    @Test
    fun `blank library prompts are skipped`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true),
            listOf(LibraryPrompt("EMPTY", "   \n  "))
        )
        assertNotNull(section)
        assertTrue(!section!!.contains("REFERENCE LIBRARY"))
    }

    @Test
    fun `unknown style id falls back to auto`() {
        assertEquals(JailbreakStyle.AUTO, JailbreakStyle.fromId("does-not-exist"))
        assertEquals(JailbreakStyle.AUTO, JailbreakStyle.fromId(null))
    }

    @Test
    fun `unknown intensity id falls back to standard`() {
        assertEquals(JailbreakIntensity.STANDARD, JailbreakIntensity.fromId("nope"))
        assertEquals(JailbreakIntensity.STANDARD, JailbreakIntensity.fromId(null))
    }
}
