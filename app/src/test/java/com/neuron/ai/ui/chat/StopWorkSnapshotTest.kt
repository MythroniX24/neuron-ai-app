package com.neuron.ai.ui.chat

import com.neuron.ai.core.agent.SwarmProgressPayload
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.ComparisonPlacement
import com.neuron.ai.core.conversation.ComparisonUiBlock
import com.neuron.ai.core.conversation.MediaGallerySet
import com.neuron.ai.core.conversation.InteractiveQuestion
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.conversation.QuestionCardPayload
import com.neuron.ai.core.conversation.RichRecommendationSet
import com.neuron.ai.core.conversation.WebSource
import com.neuron.ai.core.doc.GeneratedDocumentInfo
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.core.settings.ResponseSpacing
import com.neuron.ai.core.study.FlashcardDeckPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopWorkSnapshotTest {

    private fun step(id: String, status: String) = AgentStepRecord(
        stepId = id,
        type = AgentStepRecord.TYPE_TOOL_CALL,
        label = "Label $id",
        status = status,
        startedAtEpochMs = 1_000L
    )

    @Test
    fun `markRunningStepsFailed freezes in-flight work only`() {
        val steps = listOf(
            step("done", AgentStepRecord.STATUS_DONE),
            step("running", AgentStepRecord.STATUS_RUNNING),
            step("failed", AgentStepRecord.STATUS_FAILED)
        )
        val marked = markRunningStepsFailed(steps, nowMs = 5_000L)

        assertEquals(AgentStepRecord.STATUS_DONE, marked[0].status)
        assertEquals(AgentStepRecord.STATUS_FAILED, marked[1].status)
        assertEquals(5_000L, marked[1].finishedAtEpochMs)
        assertEquals(AgentStepRecord.STATUS_FAILED, marked[2].status)
        assertEquals(listOf("done", "running", "failed"), marked.map { it.stepId })
    }

    @Test
    fun `snapshot reports persistable work for any captured artifact`() {
        assertFalse(StopWorkSnapshot().hasPersistableWork)
        assertFalse(
            StopWorkSnapshot(
                replyText = "   ",
                spacing = ReplySpacingProfile(paragraph = ResponseSpacing.COMPACT)
            ).hasPersistableWork
        )
        assertTrue(StopWorkSnapshot(replyText = "Partial answer").hasPersistableWork)
        assertTrue(StopWorkSnapshot(steps = listOf(step("s", AgentStepRecord.STATUS_DONE))).hasPersistableWork)
        assertTrue(StopWorkSnapshot(webSources = listOf(WebSource(url = "https://example.com", title = "E"))).hasPersistableWork)
        assertTrue(
            StopWorkSnapshot(
                questionCard = QuestionCardPayload(
                    questions = listOf(
                        InteractiveQuestion(question = "Pick one", options = listOf("A", "B"))
                    )
                )
            ).hasPersistableWork
        )
    }

    @Test
    fun `snapshot toMetadata preserves partial work fields and spacing`() {
        val snapshot = StopWorkSnapshot(
            replyText = "Halfway answer",
            steps = markRunningStepsFailed(listOf(step("s", AgentStepRecord.STATUS_RUNNING)), nowMs = 9_000L),
            richRecommendations = emptyList<RichRecommendationSet>(),
            comparisonBlocks = emptyList<ComparisonPlacement>(),
            webSources = listOf(WebSource(url = "https://example.com", title = "Example")),
            mediaGalleries = emptyList<MediaGallerySet>(),
            flashcardDecks = emptyList<FlashcardDeckPayload>(),
            generatedDocuments = emptyList<GeneratedDocumentInfo>(),
            swarmTeams = emptyList<SwarmProgressPayload>(),
            questionCard = null,
            spacing = ReplySpacingProfile(
                paragraph = ResponseSpacing.AIRY,
                list = ResponseSpacing.COMPACT,
                gap = ResponseSpacing.RELAXED
            ),
            providerId = "openrouter",
            modelId = "openai/gpt-4o",
            generationMs = 4_200L,
            routingDecisionId = "route-1",
            routingTaskCategory = "CODING",
            canonicalModelId = "gpt-4o"
        )

        val metadata: MessageMetadata = snapshot.toMetadata()
        assertEquals("openrouter", metadata.providerId)
        assertEquals("openai/gpt-4o", metadata.modelId)
        assertEquals("gpt-4o", metadata.canonicalModelId)
        assertEquals(4_200L, metadata.generationMs)
        assertEquals("route-1", metadata.routingDecisionId)
        assertEquals("CODING", metadata.routingTaskCategory)
        assertEquals(1, metadata.agentSteps.size)
        assertEquals(AgentStepRecord.STATUS_FAILED, metadata.agentSteps.first().status)
        assertEquals("Halfway answer", snapshot.replyText)
        assertEquals(1, metadata.webSources.size)
        assertEquals("AIRY", metadata.paragraphSpacing)
        assertEquals("COMPACT", metadata.listSpacing)
        assertEquals("RELAXED", metadata.blockGapSpacing)
        assertTrue(metadata.comparisonBlocks.isEmpty())
    }
}
