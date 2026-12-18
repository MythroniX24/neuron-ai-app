package com.neuron.ai.ui.chat

import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.settings.ReplySpacingProfile
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Holds live in-progress agent turn flows and cancellation handles for a single conversation.
 * Lives inside [ChatTurnRegistry] on [com.neuron.ai.di.AppContainer] so long-running turns
 * survive Back navigation, configuration changes, and screen pops cleanly.
 */
class ChatTurnState {
    val generation = MutableStateFlow<GenerationState>(GenerationState.Idle)
    val queuedMessage = MutableStateFlow<String?>(null)
    @Volatile var queuedPrompt: String? = null
    @Volatile var queuedAttachments: List<Attachment> = emptyList()

    val activity = MutableStateFlow<List<AgentActivityUi>>(emptyList())
    val timeline = MutableStateFlow<List<AgentStepRecord>>(emptyList())
    val justFinishedMessageId = MutableStateFlow<String?>(null)
    val liveWorkExpanded = MutableStateFlow(true)

    val liveRichRecommendations =
        MutableStateFlow<List<com.neuron.ai.core.conversation.RichRecommendationSet>>(emptyList())
    val liveComparisonBlocks =
        MutableStateFlow<List<com.neuron.ai.core.conversation.ComparisonPlacement>>(emptyList())
    val liveWebSources =
        MutableStateFlow<List<com.neuron.ai.core.conversation.WebSource>>(emptyList())
    val liveMediaGalleries =
        MutableStateFlow<List<com.neuron.ai.core.conversation.MediaGallerySet>>(emptyList())
    val liveFlashcardDecks =
        MutableStateFlow<List<com.neuron.ai.core.study.FlashcardDeckPayload>>(emptyList())
    val liveGeneratedDocuments =
        MutableStateFlow<List<com.neuron.ai.core.doc.GeneratedDocumentInfo>>(emptyList())
    val liveSwarmTeams =
        MutableStateFlow<List<com.neuron.ai.core.agent.SwarmProgressPayload>>(emptyList())
    val liveReplySpacing = MutableStateFlow(ReplySpacingProfile())
    val activeQuestionCard =
        MutableStateFlow<com.neuron.ai.core.conversation.QuestionCardPayload?>(null)

    val turnElapsedMs = MutableStateFlow(0L)
    @Volatile var elapsedJob: Job? = null

    val activeAutoModelDisplay = MutableStateFlow<String?>(null)
    val lastRoutingDecision =
        MutableStateFlow<com.neuron.ai.core.intelligence.RoutingDecision?>(null)

    @Volatile var job: Job? = null
    @Volatile var turnEpoch: Long = 0L
    @Volatile var lastUserPrompt: String? = null
    @Volatile var lastUserAttachments: List<Attachment> = emptyList()
    @Volatile var currentTaskId: String? = null
    @Volatile var aiNamedCurrentChat: Boolean = false
    @Volatile var initialUserPromptForNaming: String? = null
}

/**
 * App-scoped registry mapping `conversationId -> ChatTurnState`.
 * Ensures a user pressing Back or leaving the chat screen while an agent turn executes
 * can reopen the chat (or tap the completion notification) and find every step, streamed text,
 * and final persisted message intact.
 */
class ChatTurnRegistry {
    private val states = ConcurrentHashMap<String, ChatTurnState>()

    fun stateFor(conversationId: String): ChatTurnState =
        states.computeIfAbsent(conversationId) { ChatTurnState() }

    fun activeConversationIds(): Set<String> =
        states.entries
            .filter { it.value.generation.value is GenerationState.Streaming || it.value.job?.isActive == true }
            .map { it.key }
            .toSet()

    fun clear(conversationId: String) {
        states.remove(conversationId)
    }
}
