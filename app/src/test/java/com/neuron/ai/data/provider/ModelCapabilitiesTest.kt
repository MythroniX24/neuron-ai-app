package com.neuron.ai.data.provider

import com.neuron.ai.core.conversation.Attachment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Milestone 3 multimodal capability routing tests. */
class ModelCapabilitiesTest {

    private fun image(id: String = "att-1") = Attachment(
        id = id, displayName = "photo.jpg", mimeType = "image/jpeg",
        sizeBytes = 100, localPath = "attachments/$id.jpg", kind = Attachment.Kind.IMAGE
    )

    @Test
    fun `vision patterns match mainstream vision models`() {
        assertTrue(ModelCapabilities.estimateVision("gpt-4o", visionEnabled = false))
        assertTrue(ModelCapabilities.estimateVision("gemini-2.0-flash", visionEnabled = false))
        assertTrue(ModelCapabilities.estimateVision("claude-3-5-sonnet", visionEnabled = false))
        assertTrue(!ModelCapabilities.estimateVision("llama-3.1-8b-instruct", visionEnabled = false))
    }

    @Test
    fun `provider vision flag overrides estimation`() {
        assertTrue(ModelCapabilities.estimateVision("llama-3.1-8b-instruct", visionEnabled = true))
    }

    @Test
    fun `image with non-vision model is rejected with guidance`() {
        val model = ModelCapabilities.estimate("llama-3.1-8b-instruct", false, false)
        val error = ModelCapabilities.validateInput(model, listOf(image()))
        assertNotNull(error)
        assertTrue(error!!.contains("does not support images"))
        assertTrue(error.contains("llama-3.1-8b-instruct"))
    }

    @Test
    fun `image with vision model passes`() {
        val model = ModelCapabilities.estimate("gpt-4o", false, false)
        assertNull(ModelCapabilities.validateInput(model, listOf(image())))
    }

    @Test
    fun `text-only sends always pass`() {
        val model = ModelCapabilities.estimate("llama-3.1-8b-instruct", false, false)
        assertNull(ModelCapabilities.validateInput(model, emptyList()))
    }

    @Test
    fun `estimate builds capability-aware model`() {
        val model = ModelCapabilities.estimate("gpt-4o", false, false)
        assertEquals("gpt-4o", model.id)
        assertTrue(model.supportsVision)
    }

    @Test
    fun `extractSupportedEffortsFromJson surfaces efforts only when provider exposes them`() {
        val json = Json { ignoreUnknownKeys = true }

        // Explicit provider array wins
        val explicitObj = json.parseToJsonElement(
            """{"id":"omni-custom","supported_reasoning_levels":["minimal","low","medium","high","xhigh"]}"""
        ).jsonObject
        assertEquals(
            listOf("minimal", "low", "medium", "high", "xhigh"),
            ModelCapabilities.extractSupportedEffortsFromJson(explicitObj, "omni-custom")
        )

        // OpenRouter supported_parameters with reasoning
        val openRouterWithReasoning = json.parseToJsonElement(
            """{"id":"anthropic/claude-sonnet-4","supported_parameters":["tools","reasoning"]}"""
        ).jsonObject
        assertEquals(
            listOf("low", "medium", "high"),
            ModelCapabilities.extractSupportedEffortsFromJson(
                openRouterWithReasoning,
                "anthropic/claude-sonnet-4",
                hasExplicitParamSchema = true,
                supportedParams = setOf("tools", "reasoning")
            )
        )

        // OpenRouter supported_parameters without reasoning -> hidden (empty)
        val openRouterNoReasoning = json.parseToJsonElement(
            """{"id":"openai/gpt-4o","supported_parameters":["tools","temperature"]}"""
        ).jsonObject
        assertEquals(
            emptyList<String>(),
            ModelCapabilities.extractSupportedEffortsFromJson(
                openRouterNoReasoning,
                "openai/gpt-4o",
                hasExplicitParamSchema = true,
                supportedParams = setOf("tools", "temperature")
            )
        )

        // Direct OpenAI non-reasoning model -> hidden (empty)
        assertEquals(
            emptyList<String>(),
            ModelCapabilities.extractSupportedEffortsFromJson(null, "gpt-4o", baseUrl = "https://api.openai.com/v1")
        )
        // Direct OpenAI o3 -> supported
        assertEquals(
            listOf("low", "medium", "high"),
            ModelCapabilities.extractSupportedEffortsFromJson(null, "o3", baseUrl = "https://api.openai.com/v1")
        )
        // Antigravity Gemini 3 Flash -> off/minimal/low/medium/high
        assertEquals(
            listOf("off", "minimal", "low", "medium", "high"),
            ModelCapabilities.extractSupportedEffortsFromJson(null, "gemini-3-flash", isAntigravity = true)
        )
    }
}
