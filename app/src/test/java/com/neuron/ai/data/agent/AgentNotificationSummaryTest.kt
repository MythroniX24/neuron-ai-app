package com.neuron.ai.data.agent

import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentNotificationSummaryTest {

    @Test
    fun usesAiGeneratedTitleAndBodyWhenValid() = runBlocking {
        val provider = FakeSummaryProvider(
            reply = """
                TITLE: Build Script Fixed
                BODY: Updated build.gradle.kts and verified dependency versions cleanly.
            """.trimIndent()
        )
        val (title, body) = AgentNotificationSummary.build(
            userPrompt = "Fix the Gradle build script",
            assistantReply = "I fixed the Gradle config.",
            errorMessage = null,
            provider = provider,
            modelId = "gpt-4o-mini"
        )
        assertEquals("Build Script Fixed", title)
        assertEquals("Updated build.gradle.kts and verified dependency versions cleanly.", body)
    }

    @Test
    fun fallsBackCleanlyWhenOfflineOrProviderThrows() = runBlocking {
        val failingProvider = FakeSummaryProvider(throwError = true)
        val (title, body) = AgentNotificationSummary.build(
            userPrompt = "Summarize the research paper",
            assistantReply = "# Research Summary\nTransformer efficiency improved 2x with sparse routing.",
            errorMessage = null,
            provider = failingProvider,
            modelId = "gpt-4o-mini"
        )
        assertEquals("Task completed", title)
        assertTrue(body.contains("Research Summary"))

        val (errTitle, errBody) = AgentNotificationSummary.build(
            userPrompt = "Deploy app",
            assistantReply = null,
            errorMessage = "Network timeout",
            provider = null,
            modelId = null
        )
        assertEquals("Task needs attention", errTitle)
        assertTrue(errBody.contains("Network timeout"))
    }

    private class FakeSummaryProvider(
        private val reply: String = "",
        private val throwError: Boolean = false
    ) : AIProvider {
        override val id: String = "fake"
        override val displayName: String = "Fake"
        override suspend fun listModels(): List<Model> = emptyList()
        override suspend fun complete(request: CompletionRequest): Completion {
            if (throwError) error("network down")
            return Completion(
                message = ChatMessage(role = ChatMessage.Role.ASSISTANT, content = reply),
                modelId = request.model.id
            )
        }
        override fun stream(request: CompletionRequest): Flow<StreamEvent> = emptyFlow()
    }
}
