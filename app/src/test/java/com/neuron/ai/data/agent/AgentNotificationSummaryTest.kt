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
import org.junit.Assert.assertNull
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
        )!!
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
        )!!
        assertEquals("Ready in Neuron AI", title)
        assertTrue(body.contains("Summarize the research paper"))
        assertTrue(!body.contains("# Research Summary"))

        val (errTitle, errBody) = AgentNotificationSummary.build(
            userPrompt = "Deploy app",
            assistantReply = null,
            errorMessage = "Network timeout",
            provider = null,
            modelId = null
        )!!
        assertEquals("Task needs attention", errTitle)
        assertTrue(errBody.contains("Network timeout"))
    }

    @Test
    fun customRulesInjectedAndSkipRespected() = runBlocking {
        val skipProvider = FakeSummaryProvider(reply = "SKIP")
        val skipped = AgentNotificationSummary.build(
            userPrompt = "hi",
            assistantReply = "Hello!",
            errorMessage = null,
            provider = skipProvider,
            modelId = "gpt-4o-mini",
            customStylePrompt = "Only notify for coding tasks, skip casual greetings."
        )
        assertNull(skipped)
        assertTrue(
            skipProvider.lastPrompt.contains("Only notify for coding tasks, skip casual greetings.")
        )
    }

    @Test
    fun stripsThinkBlocksAndFallsBackToHealthyBackupProvider() = runBlocking {
        val failingPrimary = FakeSummaryProvider(throwError = true)
        val backupProvider = FakeSummaryProvider(
            reply = "<think>drafting summary</think>\nTITLE: Backup Model Done\nBODY: Finished testing and packaged the output."
        )
        val (title, body) = AgentNotificationSummary.build(
            userPrompt = "Run unit tests",
            assistantReply = "All tests passed cleanly.",
            errorMessage = null,
            provider = failingPrimary,
            modelId = "broken-model",
            backupCandidateProvider = { backupProvider to "fast-backup-model" }
        )!!
        assertEquals("Backup Model Done", title)
        assertEquals("Finished testing and packaged the output.", body)
    }

    private class FakeSummaryProvider(
        private val reply: String = "",
        private val throwError: Boolean = false
    ) : AIProvider {
        override val id: String = "fake"
        override val displayName: String = "Fake"
        var lastPrompt: String = ""
        override suspend fun listModels(): List<Model> = emptyList()
        override suspend fun complete(request: CompletionRequest): Completion {
            lastPrompt = request.messages.lastOrNull()?.content.orEmpty()
            if (throwError) error("network down")
            return Completion(
                message = ChatMessage(role = ChatMessage.Role.ASSISTANT, content = reply),
                modelId = request.model.id
            )
        }
        override fun stream(request: CompletionRequest): Flow<StreamEvent> = emptyFlow()
    }
}
