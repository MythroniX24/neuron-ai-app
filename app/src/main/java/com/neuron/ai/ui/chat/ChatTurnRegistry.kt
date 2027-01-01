package com.neuron.ai.ui.chat

import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.conversation.ComparisonPlacement
import com.neuron.ai.core.conversation.MediaGallerySet
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.conversation.PresentedItemPlacement
import com.neuron.ai.core.conversation.QuestionCardPayload
import com.neuron.ai.core.conversation.RichRecommendationSet
import com.neuron.ai.core.conversation.WebSource
import com.neuron.ai.core.doc.GeneratedDocumentInfo
import com.neuron.ai.core.agent.SwarmProgressPayload
import com.neuron.ai.core.studio3d.Studio3DAssetPayload
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.core.study.FlashcardDeckPayload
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
    val liveGenerated3dAssets =
        MutableStateFlow<List<Studio3DAssetPayload>>(emptyList())
    val livePresentedItems =
        MutableStateFlow<List<PresentedItemPlacement>>(emptyList())
    val liveSwarmTeams =
        MutableStateFlow<List<com.neuron.ai.core.agent.SwarmProgressPayload>>(emptyList())
    val liveReplySpacing = MutableStateFlow(ReplySpacingProfile())
    val activeQuestionCard =
        MutableStateFlow<com.neuron.ai.core.conversation.QuestionCardPayload?>(null)
    val agentMode = MutableStateFlow(com.neuron.ai.core.agent.AgentMode.ACT)
    val checkpointFileCount = MutableStateFlow(0)
    val checkpointStatusMessage = MutableStateFlow<String?>(null)

    val turnElapsedMs = MutableStateFlow(0L)
    @Volatile var elapsedJob: Job? = null

    val activeAutoModelDisplay = MutableStateFlow<String?>(null)
    val lastRoutingDecision =
        MutableStateFlow<com.neuron.ai.core.intelligence.RoutingDecision?>(null)

    /** Shared partial-reply buffer so Stop can snapshot exactly what streamed so far. */
    var replyBuffer: StringBuilder = StringBuilder()
    val streamLock: Any = Any()
    @Volatile var liveFinishedSteps: List<AgentStepRecord> = emptyList()
    @Volatile var activeTurnPersisted: Boolean = false
    @Volatile var activeTurnStartedAtMs: Long = 0L
    @Volatile var activeProviderId: String? = null
    @Volatile var activeModelId: String? = null
    @Volatile var activeRoutingDecisionId: String? = null
    @Volatile var activeRoutingTaskCategory: String? = null
    @Volatile var activeCanonicalModelId: String? = null
    /** Live Room draft assistant row id while a turn is actively streaming, for crash-safe persistence. */
    val liveDraftMessageId = MutableStateFlow<String?>(null)
    val draftPersistMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile var emergencyCrashFlush: (() -> Unit)? = null

    /** Persistence job for a stopped turn; the next turn joins it to preserve message order. */
    @Volatile var pendingStopPersistence: Job? = null

    @Volatile var job: Job? = null
    @Volatile var turnEpoch: Long = 0L
    @Volatile var lastUserPrompt: String? = null
    @Volatile var lastUserAttachments: List<Attachment> = emptyList()
    @Volatile var currentTaskId: String? = null
    @Volatile var aiNamedCurrentChat: Boolean = false
    @Volatile var initialUserPromptForNaming: String? = null
    /** Preserved viewport scroll index & offset across navigation leave/reopen. */
    @Volatile var savedScrollIndex: Int = -1
    @Volatile var savedScrollOffset: Int = 0
    @Volatile var savedScrolledUp: Boolean = false
}

/**
 * Marks any still-RUNNING step as FAILED with a finish timestamp — used when
 * Stop freezes partial work so cancelled steps never render as completed.
 * Pure so it is unit tested.
 */
fun markRunningStepsFailed(
    steps: List<AgentStepRecord>,
    nowMs: Long = System.currentTimeMillis()
): List<AgentStepRecord> = steps.map { step ->
    if (step.status == AgentStepRecord.STATUS_RUNNING) {
        step.copy(
            status = AgentStepRecord.STATUS_FAILED,
            finishedAtEpochMs = step.finishedAtEpochMs ?: nowMs
        )
    } else {
        step
    }
}

/**
 * Immutable snapshot of a live turn's partial work, captured synchronously
 * before Stop clears live UI state. Persisted as an assistant message so the
 * user keeps everything produced up to the moment they pressed Stop.
 */
data class StopWorkSnapshot(
    val replyText: String = "",
    val steps: List<AgentStepRecord> = emptyList(),
    val richRecommendations: List<RichRecommendationSet> = emptyList(),
    val comparisonBlocks: List<ComparisonPlacement> = emptyList(),
    val webSources: List<WebSource> = emptyList(),
    val mediaGalleries: List<MediaGallerySet> = emptyList(),
    val flashcardDecks: List<FlashcardDeckPayload> = emptyList(),
    val generatedDocuments: List<GeneratedDocumentInfo> = emptyList(),
    val generated3dAssets: List<Studio3DAssetPayload> = emptyList(),
    val presentedItems: List<PresentedItemPlacement> = emptyList(),
    val swarmTeams: List<SwarmProgressPayload> = emptyList(),
    val questionCard: QuestionCardPayload? = null,
    val spacing: ReplySpacingProfile = ReplySpacingProfile(),
    val providerId: String? = null,
    val modelId: String? = null,
    val generationMs: Long = 0L,
    val routingDecisionId: String? = null,
    val routingTaskCategory: String? = null,
    val canonicalModelId: String? = null,
    val draftMessageId: String? = null,
    val isInterrupted: Boolean = false
) {
    val hasPersistableWork: Boolean
        get() = replyText.isNotBlank() ||
            steps.isNotEmpty() ||
            richRecommendations.isNotEmpty() ||
            comparisonBlocks.isNotEmpty() ||
            webSources.isNotEmpty() ||
            mediaGalleries.isNotEmpty() ||
            flashcardDecks.isNotEmpty() ||
            generatedDocuments.isNotEmpty() ||
            generated3dAssets.isNotEmpty() ||
            presentedItems.isNotEmpty() ||
            swarmTeams.isNotEmpty() ||
            questionCard != null

    fun toMetadata(): MessageMetadata {
        val canonical = canonicalModelId
            ?: modelId?.let {
                com.neuron.ai.data.intelligence.ModelCanonicalizer.normalize(it).canonicalId
            }
        return MessageMetadata(
            providerId = providerId,
            modelId = modelId,
            generationMs = generationMs,
            agentSteps = com.neuron.ai.core.agent.AgentStepMapper.boundPersistedSteps(steps),
            richRecommendations = richRecommendations,
            comparisonBlocks = comparisonBlocks,
            webSources = webSources,
            mediaGalleries = mediaGalleries,
            flashcardDecks = flashcardDecks,
            generatedDocuments = generatedDocuments,
            generated3dAssets = generated3dAssets,
            presentedItems = presentedItems,
            swarmTeams = swarmTeams,
            questionCard = questionCard,
            paragraphSpacing = spacing.paragraph.name,
            listSpacing = spacing.list.name,
            blockGapSpacing = spacing.gap.name,
            routingDecisionId = routingDecisionId,
            routingTaskCategory = routingTaskCategory,
            canonicalModelId = canonical,
            isInterrupted = isInterrupted
        )
    }
}

/**
 * App-scoped registry mapping `conversationId -> ChatTurnState`.
 * Ensures a user pressing Back or leaving the chat screen while an agent turn executes
 * can reopen the chat (or tap the completion notification) and find every step, streamed text,
 * and final persisted message intact.
 */
class ChatTurnRegistry {
    private val states = ConcurrentHashMap<String, ChatTurnState>()

    fun stateFor(conversationId: String): ChatTurnState {
        if (states.size > MAX_CACHED_STATES) {
            val iter = states.entries.iterator()
            while (iter.hasNext() && states.size > MAX_CACHED_STATES) {
                val entry = iter.next()
                val st = entry.value
                if (entry.key != conversationId &&
                    st.generation.value !is GenerationState.Streaming &&
                    st.job?.isActive != true
                ) {
                    iter.remove()
                }
            }
        }
        return states.computeIfAbsent(conversationId) { ChatTurnState() }
    }

    fun activeConversationIds(): Set<String> =
        states.entries
            .filter { it.value.generation.value is GenerationState.Streaming || it.value.job?.isActive == true }
            .map { it.key }
            .toSet()

    fun flushAllActiveOnCrash() {
        states.values.forEach { st ->
            runCatching { st.emergencyCrashFlush?.invoke() }
        }
    }

    fun clear(conversationId: String) {
        states.remove(conversationId)?.let { st ->
            st.elapsedJob?.cancel()
            st.job?.cancel()
        }
    }

    private companion object {
        const val MAX_CACHED_STATES = 32
    }
}
