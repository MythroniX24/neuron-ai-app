package com.neuron.ai.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLayoutStateTest {

    private fun hero(
        hydrated: Boolean = true,
        startsEmpty: Boolean = true,
        hasStartedTurn: Boolean = false,
        visibleMessageCount: Int = 0,
        isGenerationIdle: Boolean = true,
        isStreaming: Boolean = false,
        hasFailed: Boolean = false,
        justFinishedMessageId: String? = null
    ): Boolean = shouldShowChatHero(
        hydrated = hydrated,
        startsEmpty = startsEmpty,
        hasStartedTurn = hasStartedTurn,
        visibleMessageCount = visibleMessageCount,
        isGenerationIdle = isGenerationIdle,
        isStreaming = isStreaming,
        hasFailed = hasFailed,
        justFinishedMessageId = justFinishedMessageId
    )

    @Test
    fun heroShowsForHydratedBlankNewChat() {
        assertTrue(hero())
    }

    @Test
    fun heroWaitsForConversationHydration() {
        assertFalse(hero(hydrated = false))
    }

    @Test
    fun heroNeverShowsForExistingChatWithMessages() {
        assertFalse(hero(startsEmpty = false, visibleMessageCount = 4))
    }

    @Test
    fun heroHidesImmediatelyWhenFirstTurnStartsEvenBeforeStatePropagates() {
        assertFalse(hero(hasStartedTurn = true))
    }

    @Test
    fun heroNeverReappearsAfterTurnFinishesOnFirstChat() {
        // Even if the message count argument were stale/empty, startsEmpty +
        // hasStartedTurn keep the hero dismissed for the rest of this chat.
        assertFalse(
            hero(
                hasStartedTurn = true,
                visibleMessageCount = 0,
                isGenerationIdle = true,
                justFinishedMessageId = null
            )
        )
        assertFalse(hero(visibleMessageCount = 2, hasStartedTurn = true))
    }

    @Test
    fun heroHidesDuringStreamingFailureAndFinishHandoff() {
        assertFalse(hero(isGenerationIdle = false, isStreaming = true))
        assertFalse(hero(hasFailed = true))
        assertFalse(hero(justFinishedMessageId = "assistant-1"))
    }

    @Test
    fun liveSlotShowsWhileStreamingFailedOrBeforeFirstPersistedMessage() {
        assertTrue(shouldShowLiveTurnSlot(0, hasStartedTurn = false, isStreaming = true, hasFailed = false))
        assertTrue(shouldShowLiveTurnSlot(2, hasStartedTurn = true, isStreaming = true, hasFailed = false))
        assertTrue(shouldShowLiveTurnSlot(2, hasStartedTurn = true, isStreaming = false, hasFailed = true))
        assertTrue(shouldShowLiveTurnSlot(0, hasStartedTurn = true, isStreaming = false, hasFailed = false))
        assertFalse(shouldShowLiveTurnSlot(3, hasStartedTurn = true, isStreaming = false, hasFailed = false))
        assertFalse(shouldShowLiveTurnSlot(0, hasStartedTurn = false, isStreaming = false, hasFailed = false))
    }
}
