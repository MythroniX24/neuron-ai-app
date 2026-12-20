package com.neuron.ai.ui.chat

/**
 * Pure state gate for the first-open hero canvas.
 *
 * Keeping this out of a `derivedStateOf` lambda that captures a plain message
 * list is important: the old lambda kept the very first (empty) list forever,
 * so the hero popped back in after the first turn finished and pushed the chat
 * layout/margins around.
 */
internal fun shouldShowChatHero(
    hydrated: Boolean,
    startsEmpty: Boolean,
    hasStartedTurn: Boolean,
    visibleMessageCount: Int,
    isGenerationIdle: Boolean,
    isStreaming: Boolean,
    hasFailed: Boolean,
    justFinishedMessageId: String?
): Boolean =
    hydrated &&
        startsEmpty &&
        !hasStartedTurn &&
        visibleMessageCount == 0 &&
        !isStreaming &&
        isGenerationIdle &&
        !hasFailed &&
        justFinishedMessageId == null

/**
 * A live/streaming slot should be visible while the agent is working, failed,
 * or has just accepted the very first prompt but has not persisted a message
 * yet. Prevents a one-frame blank layout between hero dismissal and message
 * insertion.
 */
internal fun shouldShowLiveTurnSlot(
    visibleMessageCount: Int,
    hasStartedTurn: Boolean,
    isStreaming: Boolean,
    hasFailed: Boolean
): Boolean = isStreaming || hasFailed || (hasStartedTurn && visibleMessageCount == 0)
