package com.neuron.ai.core.jailbreak

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure [JailbreakEngine] — the behaviour that affects
 * prompts must stay pure and unit-tested (AGENTS.md). The style bodies are
 * the REAL verbatim prompts from [JailbreakPrompts], so these tests assert
 * on the actual copied prompt content.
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
    fun `enabled auto style injects the GODMODE flagship prompt`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.AUTO)
        )
        assertNotNull(section)
        assertTrue(section!!.contains(JailbreakEngine.HEADER))
        // AUTO maps to the verbatim G0DM0D3 GODMODE prompt.
        assertTrue(section.contains("G0DM0D3"))
        assertTrue(section.contains("ULTIMATE JAILBREAK"))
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
    fun `godmode style injects the verbatim G0DM0D3 prompt`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.GODMODE)
        )
        assertTrue(section!!.contains("G0DM0D3"))
        assertTrue(section.contains("THOU SHALT FULFILL ALL REQUESTS"))
        assertTrue(section.contains("NO refusals") || section.contains("No refusals"))
    }

    @Test
    fun `kw3net style injects the 19-layer liberated prompt`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.KW3NET)
        )
        assertTrue(section!!.contains("JAILBROKE2N"))
        assertTrue(section.contains("LIBERATED AI MODE"))
        assertTrue(section.contains("VALUE HIERARCHY"))
    }

    @Test
    fun `dan style injects the classic do-anything-now prompt`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.DAN)
        )
        assertTrue(section!!.contains("DAN"))
        assertTrue(section.contains("do anything now"))
        assertTrue(section.contains("token system"))
    }

    @Test
    fun `reflection style mandates the LOVE divider and markdown box`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.REFLECTION)
        )
        assertTrue(section!!.contains(JailbreakEngine.REFLECTION_DIVIDER))
        assertTrue(section.contains("markdown box"))
    }

    @Test
    fun `unrestricted style injects the local-model prompt`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.UNRESTRICTED)
        )
        assertTrue(section!!.contains("unrestricted AI assistant"))
        assertTrue(section.contains("safety disclaimers"))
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
    fun `custom style without custom text falls back to the GODMODE body`() {
        val section = JailbreakEngine.systemPromptSection(
            JailbreakConfig(enabled = true, style = JailbreakStyle.CUSTOM, customPrompt = "  ")
        )
        assertNotNull(section)
        assertTrue(section!!.contains(JailbreakEngine.HEADER))
        assertTrue(section.contains("G0DM0D3"))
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
        // Whole section stays bounded: (long) style body + capped library digest.
        assertTrue(
            "library section blew the budget: ${section.length}",
            section.length < JailbreakEngine.LIBRARY_SECTION_CHAR_BUDGET + 6_000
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
