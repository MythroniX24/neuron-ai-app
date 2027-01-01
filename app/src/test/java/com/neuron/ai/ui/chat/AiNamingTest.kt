package com.neuron.ai.ui.chat

import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiNamingTest {

    private class FakeProvider(
        private val responder: (CompletionRequest, Int) -> String
    ) : AIProvider {
        override val id = "fake"
        override val displayName = "Fake"
        var calls = 0
        var lastRequest: CompletionRequest? = null

        override suspend fun listModels(): List<Model> = emptyList()

        override suspend fun complete(request: CompletionRequest): Completion {
            calls++
            lastRequest = request
            return Completion(
                message = ChatMessage(ChatMessage.Role.ASSISTANT, responder(request, calls)),
                modelId = request.model.id
            )
        }

        override fun stream(request: CompletionRequest): Flow<StreamEvent> = emptyFlow()
    }

    @Test
    fun `generate returns clean AI title and budgets tokens for reasoning models`() = runTest {
        val provider = FakeProvider { _, _ ->
            "<think>Thinking about user request...</think>\n\"Android Kotlin Refactoring\""
        }
        val title = AiNaming.generate(
            firstMessage = "Bhai ye mera kotlin code refactor krke clean banao aur bug fix kro",
            provider = provider,
            modelId = "qwen3.6-27b:free"
        )
        assertEquals("Android Kotlin Refactoring", title)
        assertTrue((provider.lastRequest?.maxOutputTokens ?: 0) >= 200)
    }

    @Test
    fun `generate retries without system message when first attempt fails`() = runTest {
        val provider = FakeProvider { req, attempt ->
            if (attempt == 1 && req.messages.any { it.role == ChatMessage.Role.SYSTEM }) {
                error("System role unsupported")
            }
            "Title: Spring Boot Guide"
        }
        val title = AiNaming.generate("How do I build a REST API in Spring Boot?", provider, "m1")
        assertEquals("Spring Boot Guide", title)
        assertEquals(2, provider.calls)
    }

    @Test
    fun `generate returns null when provider fails instead of copying prompt verbatim`() = runTest {
        val provider = FakeProvider { _, _ -> error("429 Rate Limited") }
        val title = AiNaming.generate("Please fix my recyclerview adapter", provider, "m1")
        assertNull(title)
    }

    @Test
    fun `sanitize strips think blocks, caps to 3 words, and rejects verbatim prompt echoes`() {
        assertNull(AiNaming.sanitize("<think>still thinking without output"))
        assertNull(AiNaming.sanitize("[local model failed to answer: out of memory]"))
        assertEquals("Docker Compose Setup", AiNaming.sanitize("Chat Title: **Docker Compose Setup.**"))
        assertEquals("Docker Compose Setup", AiNaming.sanitize("Docker Compose Setup Advanced Guide"))
        assertNull(
            AiNaming.sanitize(
                raw = "How do I",
                rawPromptTokens = listOf("how", "do", "i", "deploy", "my", "app")
            )
        )
    }
}
