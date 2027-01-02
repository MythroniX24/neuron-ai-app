package com.neuron.ai.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.agent.Agent
import com.neuron.ai.core.agent.AgentEvent
import com.neuron.ai.core.agent.AgentGoal
import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.core.conversation.ConversationRepository
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.core.web.ImageQuery
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.data.provider.ProviderRepository
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.data.local.LocalModelRouter
import com.neuron.ai.data.local.LocalRouteDecision
import com.neuron.ai.data.local.LocalRouteRequest
import com.neuron.ai.core.task.Task
import com.neuron.ai.core.task.TaskManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One selectable (provider, model) pair for the top-bar model switcher. */
data class ModelOption(
    val providerId: String,
    val providerName: String,
    val modelId: String,
    /** Human-readable model name (local models); null for cloud models. */
    val displayName: String? = null,
    /** Provider-exposed reasoning/thinking effort levels; empty when unsupported. */
    val supportedReasoningEfforts: List<String> = emptyList(),
    /** Maps normalized effort level (`low`/`high`/...) to split provider model ID when applicable. */
    val variantIdsByEffort: Map<String, String> = emptyMap()
)

/** Streaming state of the current assistant turn. */
sealed class GenerationState {
    data object Idle : GenerationState()
    data class Streaming(val buffer: String) : GenerationState()
    data class Failed(
        val error: NeuronError,
        /** When the failure is a local-model load/runtime failure after backends are ready,
         *  set this so the UI can offer a one-tap jump to Settings → Debug console with the
         *  llama.cpp log already in view. Null for cloud/provider failures.
         */
        val openDiagnostics: Boolean = false
    ) : GenerationState()
}

/** One user-visible agent step rendered above the streaming text. */
data class AgentActivityUi(
    val stepId: String,
    val title: String,
    val state: AgentActivityState,
    val detail: String? = null
) {
    enum class AgentActivityState { RUNNING, DONE, FAILED }
}

/**
 * Unified live run state for BOTH agent systems: the new step timeline when
 * it exists, otherwise the legacy [AgentActivityUi] list mapped onto the same
 * record shape. The chat UI has one renderer and one state machine.
 */
data class AgentRunState(
    val steps: List<AgentStepRecord>,
    val elapsedMs: Long,
    val isRunning: Boolean
)

/**
 * Phase 1 chat engine. Streams assistant responses through the agent core so
 * tool calls happen transparently; the user can stop, retry, regenerate and
 * edit messages. All provider access goes through [ProviderRepository].
 */
class ChatViewModel(
    private val conversationId: String,
    private val conversations: ConversationRepository,
    private val providers: ProviderRepository,
    private val tasks: com.neuron.ai.data.task.DefaultTaskManager,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    private val agentFactory: (AIProvider, Model, Set<String>) -> Agent,
    private val defaultModelId: String?,
    private val toolIdsProvider: suspend () -> Set<String>,
    private val importAttachmentFn: suspend (android.net.Uri) -> com.neuron.ai.core.conversation.Attachment?,
    private val importCaptureFn: suspend (java.io.File) -> com.neuron.ai.core.conversation.Attachment?,
    private val workspaces: com.neuron.ai.data.workspace.WorkspaceManagerImpl,
    private val terminalManager: com.neuron.ai.data.terminal.TerminalManager,
    /** Milestone 3: this chat's browser session is closed with the ViewModel. */
    private val browserManager: com.neuron.ai.core.integration.BrowserManager,
    /** Milestone 3: priority context builder with memory injection (no-op by default in previews/tests). */
    private val contextEngine: com.neuron.ai.ui.chat.ChatContextEngine =
        com.neuron.ai.ui.chat.ChatContextEngine(),
    /** Phase-3 shadow: the new orchestrator pipeline; null in previews/tests. */
    private val orchestrator: com.neuron.ai.context.orchestrator.ContextOrchestrator? = null,
    /** Reads attachment bytes/text so the agent can analyse user files. */
    private val attachmentStore: com.neuron.ai.data.attachment.AttachmentStore? = null,
    /** Persists the last (provider, model) pick so it survives restarts. */
    private val settings: SettingsRepository? = null,
    /**
     * Local AI (on-device inference): GGUF model registry + engine loader.
     * Null in previews/tests — every local path degrades to cloud-only.
     */
    private val localModels: com.neuron.ai.data.local.LocalModelRepository? = null,
    /** On-device provider; null when local inference is unavailable. */
    internal val localAiProvider: com.neuron.ai.data.local.LocalAiProvider? = null,
    /** Resolves comparison-card images from a search phrase; null in previews/tests. */
    private val imageResolver: com.neuron.ai.core.web.EntityImageResolver? = null,
    /** Personal Intelligence skills store; null in previews/tests. */
    private val skillStore: com.neuron.ai.core.skills.SkillStore? = null,
    /** Optional app context & scope so tasks continue reliably when minimized and notify on completion. */
    private val appContext: android.content.Context? = null,
    private val applicationScope: kotlinx.coroutines.CoroutineScope? = null,
    /** Offline PDF/document & chat history RAG index; null in previews/tests. */
    private val ragRepository: com.neuron.ai.data.rag.RagRepository? = null,
    /** Storage root resolver for one-tap PDF exports; null in previews/tests. */
    private val deviceStorageRoot: () -> java.io.File? = { null },
    /** Parallel Model Intelligence & Auto Routing Engine; null in tests/previews. */
    private val parallelOrchestrator: com.neuron.ai.data.intelligence.ParallelOrchestrator? = null,
    /** Provider & model live health telemetry tracker; null in tests/previews. */
    private val healthMonitor: com.neuron.ai.data.intelligence.ProviderHealthMonitor? = null,
    /** Automatic background memory & decision extractor; null in tests/previews. */
    private val memoryExtractionEngine: com.neuron.ai.data.memory.MemoryExtractionEngine? = null,
    /** App-scoped live turn state registry so work survives Back navigation and reattaches cleanly. */
    private val turnRegistry: ChatTurnRegistry = ChatTurnRegistry(),
    private val toolSpecsProvider: suspend () -> List<com.neuron.ai.core.provider.ToolSpec> = { emptyList() },
    private val contextSnapshotSink: ((com.neuron.ai.context.model.ContextDebugSnapshot) -> Unit)? = null,
    private val onMemoryUpdated: (() -> Unit)? = null,
    private val checkpointManager: com.neuron.ai.data.workspace.WorkspaceCheckpointManager? = null,
    private val spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null,
    private val onTurnStartedSink: ((String, String) -> Unit)? = null,
    private val ensureConversationToolsReady: (suspend () -> Unit)? = null,
    private val projectRepository: com.neuron.ai.core.project.ProjectRepository? = null,
    private val secretsVault: com.neuron.ai.core.security.GlobalSecretsVault? = null
) : ViewModel() {

    private val turnState: ChatTurnState = turnRegistry.stateFor(conversationId)

    private val turnScope: kotlinx.coroutines.CoroutineScope
        get() = applicationScope ?: viewModelScope

    val messages: StateFlow<List<Message>> =
        conversations.messagesOf(conversationId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** True once [loadConversation] has read the backing conversation/messages. */
    private val _conversationHydrated = MutableStateFlow(false)
    val conversationHydrated: StateFlow<Boolean> = _conversationHydrated.asStateFlow()

    /** True when the conversation had no user/assistant messages at load time. */
    private val _conversationStartsEmpty = MutableStateFlow(false)
    val conversationStartsEmpty: StateFlow<Boolean> = _conversationStartsEmpty.asStateFlow()

    private val _generation = turnState.generation
    val generationState: StateFlow<GenerationState> = _generation.asStateFlow()

    private val _draftAttachments = MutableStateFlow<List<Attachment>>(emptyList())
    val draftAttachments: StateFlow<List<Attachment>> = _draftAttachments.asStateFlow()

    /** Message queued while a turn is streaming; auto-sent when it finishes. */
    private val _queuedMessage = turnState.queuedMessage
    val queuedMessage: StateFlow<String?> = _queuedMessage.asStateFlow()
    private var queuedPrompt: String?
        get() = turnState.queuedPrompt
        set(value) { turnState.queuedPrompt = value }
    private var queuedAttachments: List<Attachment>
        get() = turnState.queuedAttachments
        set(value) { turnState.queuedAttachments = value }

    fun cancelQueuedMessage() {
        queuedPrompt = null
        queuedAttachments = emptyList()
        _queuedMessage.value = null
    }

    /**
     * Mid-run User Steer (Cline `modelSteerController` pattern): stops the running stream,
     * preserves partial work cleanly, and immediately executes the queued steering prompt.
     */
    fun steerQueuedNow() {
        val nextPrompt = queuedPrompt ?: return
        val nextAttachments = queuedAttachments
        queuedPrompt = null
        queuedAttachments = emptyList()
        _queuedMessage.value = null
        com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordProviderRecovery(
            "STEER",
            nextPrompt.take(100)
        )
        stop()
        startTurn(nextPrompt, nextAttachments)
    }

    /** One-shot visible reason when an attachment import fails (never silent). */
    private val _attachmentNotice = MutableStateFlow<String?>(null)
    val attachmentNotice: StateFlow<String?> = _attachmentNotice.asStateFlow()

    fun clearAttachmentNotice() { _attachmentNotice.value = null }

    private val _activity = turnState.activity
    val activity: StateFlow<List<AgentActivityUi>> = _activity.asStateFlow()

    /**
     * Live activity timeline (Claude-style, USE_LIVE_TIMELINE): UI-safe step
     * records streamed from the agent loop — appears the moment a step
     * starts, updates in place when it finishes, and persists onto the
     * assistant message metadata when the turn ends.
     */
    private val _timeline = turnState.timeline
    val timeline: StateFlow<List<com.neuron.ai.core.conversation.AgentStepRecord>> = _timeline.asStateFlow()

    /** ID of the assistant message that just transitioned from live streaming to persisted. */
    private val _justFinishedMessageId = turnState.justFinishedMessageId
    val justFinishedMessageId: StateFlow<String?> = _justFinishedMessageId.asStateFlow()

    fun consumeJustFinishedMessage(messageId: String) {
        if (_justFinishedMessageId.value == messageId) {
            _justFinishedMessageId.value = null
        }
    }

    /** Preserves user expand/collapse state across the Live -> Persisted handoff. */
    private val _liveWorkExpanded = turnState.liveWorkExpanded
    val liveWorkExpanded: StateFlow<Boolean> = _liveWorkExpanded.asStateFlow()

    fun setLiveWorkExpanded(expanded: Boolean) {
        _liveWorkExpanded.value = expanded
    }

    /** Structured cards emitted by the ui.rich_items tool during this turn. */
    private val _liveRichRecommendations = turnState.liveRichRecommendations
    val liveRichRecommendations: StateFlow<List<com.neuron.ai.core.conversation.RichRecommendationSet>> =
        _liveRichRecommendations.asStateFlow()

    /**
     * Comparison sections emitted by ui.compare during this turn, each anchored
     * to the answer text written so far so a reply can interleave prose/cards.
     */
    private val _liveComparisonBlocks = turnState.liveComparisonBlocks
    val liveComparisonBlocks:
        StateFlow<List<com.neuron.ai.core.conversation.ComparisonPlacement>> =
        _liveComparisonBlocks.asStateFlow()

    /** Web sources emitted by search / browser tools during this turn (Perplexica search engine). */
    private val _liveWebSources = turnState.liveWebSources
    val liveWebSources: StateFlow<List<com.neuron.ai.core.conversation.WebSource>> =
        _liveWebSources.asStateFlow()

    /** Rich visual media galleries (photo collages / horizontal carousels) from ui.show_images. */
    private val _liveMediaGalleries = turnState.liveMediaGalleries
    val liveMediaGalleries: StateFlow<List<com.neuron.ai.core.conversation.MediaGallerySet>> =
        _liveMediaGalleries.asStateFlow()

    /** Interactive flashcard decks emitted during this turn. */
    private val _liveFlashcardDecks = turnState.liveFlashcardDecks
    val liveFlashcardDecks: StateFlow<List<com.neuron.ai.core.study.FlashcardDeckPayload>> =
        _liveFlashcardDecks.asStateFlow()

    /** Generated PDF/DOCX/XLSX/CSV files created by Document Studio during this turn. */
    private val _liveGeneratedDocuments = turnState.liveGeneratedDocuments
    val liveGeneratedDocuments: StateFlow<List<com.neuron.ai.core.doc.GeneratedDocumentInfo>> =
        _liveGeneratedDocuments.asStateFlow()

    /** Generated 3D Studio assets (.glb, .mp4, .obj, etc.) created during this turn. */
    private val _liveGenerated3dAssets = turnState.liveGenerated3dAssets
    val liveGenerated3dAssets: StateFlow<List<com.neuron.ai.core.studio3d.Studio3DAssetPayload>> =
        _liveGenerated3dAssets.asStateFlow()

    /** AI-controlled presented items (files, bundles, apps, cards, galleries) during this turn. */
    private val _livePresentedItems = turnState.livePresentedItems
    val livePresentedItems: StateFlow<List<com.neuron.ai.core.conversation.PresentedItemPlacement>> =
        _livePresentedItems.asStateFlow()

    /** Active Room draft assistant row id during streaming for crash-safe persistence. */
    val liveDraftMessageId: StateFlow<String?> = turnState.liveDraftMessageId.asStateFlow()

    /** Parallel subagent team progress cards during this turn. */
    private val _liveSwarmTeams = turnState.liveSwarmTeams
    val liveSwarmTeams: StateFlow<List<com.neuron.ai.core.agent.SwarmProgressPayload>> =
        _liveSwarmTeams.asStateFlow()

    /** All saved conversations for `@chat` referencing in the composer (#17). */
    val allConversations: StateFlow<List<Conversation>> =
        conversations.conversations.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _referencedConversations = MutableStateFlow<List<Conversation>>(emptyList())
    val referencedConversations: StateFlow<List<Conversation>> = _referencedConversations.asStateFlow()

    fun addReferencedConversation(conv: Conversation) {
        if (conv.id == conversationId) return
        if (_referencedConversations.value.none { it.id == conv.id }) {
            _referencedConversations.value = _referencedConversations.value + conv
        }
    }

    fun removeReferencedConversation(id: String) {
        _referencedConversations.value = _referencedConversations.value.filterNot { it.id == id }
    }

    /** Branches/forks this chat up to [upToMessageId] into a new conversation (#17). */
    fun forkFromMessage(upToMessageId: String, onForked: (String) -> Unit) {
        viewModelScope.launch(dispatchers.io) {
            val branch = conversations.forkConversation(conversationId, upToMessageId)
            if (branch != null) {
                kotlinx.coroutines.withContext(dispatchers.main) {
                    onForked(branch.id)
                }
            }
        }
    }

    /** Exports a single reply or the entire active conversation into a real PDF file (#4). */
    fun exportTextToPdf(
        title: String,
        bodyText: String,
        onResult: (com.neuron.ai.core.doc.GeneratedDocumentInfo?) -> Unit
    ) {
        val ctx = appContext ?: run { onResult(null); return }
        viewModelScope.launch(dispatchers.io) {
            val sections = bodyText.split(Regex("""\n{2,}"""))
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .chunked(8)
                .mapIndexed { idx, chunk ->
                    com.neuron.ai.core.doc.DocumentSection(
                        heading = if (idx == 0) title else "Continued (${idx + 1})",
                        paragraphs = chunk
                    )
                }
                .ifEmpty { listOf(com.neuron.ai.core.doc.DocumentSection(paragraphs = listOf(bodyText))) }
            val spec = com.neuron.ai.core.doc.DocumentSpec(
                title = title.ifBlank { "Neuron AI Export" },
                subtitle = "Exported from Neuron AI",
                format = com.neuron.ai.core.doc.DocumentFormat.PDF,
                sections = sections
            )
            val info = runCatching {
                com.neuron.ai.data.tool.DocumentStudioTools.exportSpecToFile(ctx, deviceStorageRoot(), spec)
            }.getOrNull()
            kotlinx.coroutines.withContext(dispatchers.main) { onResult(info) }
        }
    }

    /**
     * Resolved card images, keyed by the model's imageQuery phrase. Shared by
     * live and persisted messages, so history never shows placeholder art for
     * something already looked up and the network is hit at most once.
     */
    private val _comparisonImages = MutableStateFlow<Map<String, String>>(emptyMap())
    val comparisonImages: StateFlow<Map<String, String>> = _comparisonImages.asStateFlow()
    private val requestedImages = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Normalized phrases the resolver finished without a picture. The cards use
     * this to stop shimmering forever and show the neutral tile instead — a
     * permanent shimmer was the "image is not rendering" the user saw.
     */
    private val _missingImages = MutableStateFlow<Set<String>>(emptySet())
    val missingImages: StateFlow<Set<String>> = _missingImages.asStateFlow()

    /**
     * Resolves all missing image phrases concurrently in parallel (sub-second fan-out)
     * so collages, carousels, and comparison cards pop in together instead of stalling serially.
     */
    fun requestComparisonImages(queries: List<String>) {
        val resolver = imageResolver ?: return
        val missing = queries
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .filter { _comparisonImages.value[it].isNullOrBlank() }
            .filter { requestedImages.add(it.lowercase()) }
            .distinct()
        if (missing.isEmpty()) return
        viewModelScope.launch(dispatchers.io) {
            val resolvedBatches = coroutineScope {
                missing.map { query ->
                    async { query to runCatching { resolver.resolveMany(query, count = 4) }.getOrDefault(emptyList()) }
                }.awaitAll()
            }
            val usedCanonical = _comparisonImages.value.values
                .mapTo(HashSet()) { ImageQuery.canonicalUrlKey(it) }
            val foundMap = mutableMapOf<String, String>()
            val missedKeys = mutableSetOf<String>()
            resolvedBatches.forEach { (query, hits) ->
                val fresh = hits.firstOrNull { hit ->
                    val k = ImageQuery.canonicalUrlKey(hit.url)
                    k.isNotBlank() && usedCanonical.add(k)
                } ?: hits.firstOrNull()
                if (fresh != null && fresh.url.isNotBlank()) {
                    foundMap[query] = fresh.url
                } else {
                    missedKeys += ImageQuery.key(query)
                }
            }
            if (foundMap.isNotEmpty()) {
                _comparisonImages.value = _comparisonImages.value + foundMap
            }
            if (missedKeys.isNotEmpty()) {
                _missingImages.value = _missingImages.value + missedKeys
            }
        }
    }

    /** AI-chosen readability for the reply currently streaming. */
    private val _liveReplySpacing = turnState.liveReplySpacing
    val liveReplySpacing: StateFlow<ReplySpacingProfile> = _liveReplySpacing.asStateFlow()

    /** Active interactive question card with numbered options and custom input. */
    private val _activeQuestionCard = turnState.activeQuestionCard
    val activeQuestionCard: StateFlow<com.neuron.ai.core.conversation.QuestionCardPayload?> =
        _activeQuestionCard.asStateFlow()

    /** Active agent operating mode inside this chat (`PLAN` vs `ACT`). */
    private val _agentMode = turnState.agentMode
    val agentMode: StateFlow<com.neuron.ai.core.agent.AgentMode> = _agentMode.asStateFlow()

    private val _checkpointFileCount = turnState.checkpointFileCount
    val checkpointFileCount: StateFlow<Int> = _checkpointFileCount.asStateFlow()

    private val _checkpointStatusMessage = turnState.checkpointStatusMessage
    val checkpointStatusMessage: StateFlow<String?> = _checkpointStatusMessage.asStateFlow()

    fun setAgentMode(mode: com.neuron.ai.core.agent.AgentMode) {
        _agentMode.value = mode
        com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordAgentMode(mode)
    }

    fun toggleAgentMode() {
        val next = if (_agentMode.value == com.neuron.ai.core.agent.AgentMode.PLAN) {
            com.neuron.ai.core.agent.AgentMode.ACT
        } else {
            com.neuron.ai.core.agent.AgentMode.PLAN
        }
        setAgentMode(next)
    }

    fun undoLatestCheckpoint() {
        val mgr = checkpointManager ?: return
        viewModelScope.launch(dispatchers.io) {
            val restored = mgr.restoreLatest(conversationId)
            if (restored != null && restored.totalAffected > 0) {
                _checkpointFileCount.value = mgr.latestCheckpoint(conversationId)?.capturedFiles?.size ?: 0
                _checkpointStatusMessage.value =
                    "Restored ${restored.restoredFiles.size} file(s), removed ${restored.deletedNewFiles.size} new file(s)."
            } else {
                _checkpointStatusMessage.value = "No workspace changes available to undo."
            }
        }
    }

    fun dismissCheckpointStatus() {
        _checkpointStatusMessage.value = null
    }

    fun dismissQuestionCard() {
        _activeQuestionCard.value = null
    }

    fun submitQuestionAnswer(answer: String) {
        val currentCard = _activeQuestionCard.value
        _activeQuestionCard.value = null
        if (currentCard?.title?.contains("Plan Ready", ignoreCase = true) == true) {
            if (answer.startsWith("Approve", ignoreCase = true)) {
                setAgentMode(com.neuron.ai.core.agent.AgentMode.ACT)
                com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordPlanToActHandoff("question_card_approve")
                send("Approved. Execute the saved plan step by step in ACT mode now.")
                return
            } else if (answer.startsWith("Revise", ignoreCase = true)) {
                setAgentMode(com.neuron.ai.core.agent.AgentMode.PLAN)
                send("Please revise the plan before moving to ACT mode.")
                return
            }
        }
        send(answer)
    }


    /** Wall-clock time of the ACTIVE turn; the timer label reads this. */
    private val _turnElapsedMs = turnState.turnElapsedMs
    val turnElapsedMs: StateFlow<Long> = _turnElapsedMs.asStateFlow()
    private var elapsedJob: Job?
        get() = turnState.elapsedJob
        set(value) { turnState.elapsedJob = value }

    /**
     * One state for the live agent run. Old activity rows and new timeline
     * records both become [AgentStepRecord]s, so the unified chat renderer
     * never needs to know which agent implementation produced them.
     */
    private val _isStreamingState = _generation
        .map { it is GenerationState.Streaming }
        .distinctUntilChanged()

    val liveAgentRun: StateFlow<AgentRunState?> = combine(
        _isStreamingState,
        _timeline,
        _activity,
        _turnElapsedMs
    ) { streaming, timeline, activity, elapsed ->
        if (!streaming) {
            null
        } else {
            AgentRunState(
                steps = if (timeline.isNotEmpty()) timeline else activity.map { it.asStepRecord() },
                elapsedMs = elapsed,
                isRunning = true
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _conversation = MutableStateFlow<Conversation?>(null)
    val conversation: StateFlow<Conversation?> = _conversation.asStateFlow()

    private val _defaultSelection = MutableStateFlow<Pair<String, String>?>(AUTO_PROVIDER_ID to AUTO_MODEL_ID)
    val defaultSelection: StateFlow<Pair<String, String>?> = _defaultSelection.asStateFlow()

    val routingPreference: StateFlow<com.neuron.ai.core.intelligence.RoutingPreferenceConfig> =
        (settings?.routingPreference
            ?: kotlinx.coroutines.flow.flowOf(com.neuron.ai.core.intelligence.RoutingPreferenceConfig()))
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                com.neuron.ai.core.intelligence.RoutingPreferenceConfig()
            )

    private val _activeAutoModelDisplay = turnState.activeAutoModelDisplay
    val activeAutoModelDisplay: StateFlow<String?> = _activeAutoModelDisplay.asStateFlow()

    private val _lastRoutingDecision = turnState.lastRoutingDecision
    val lastRoutingDecision: StateFlow<com.neuron.ai.core.intelligence.RoutingDecision?> = _lastRoutingDecision.asStateFlow()

    fun setRoutingMode(mode: com.neuron.ai.core.intelligence.RoutingMode) {
        viewModelScope.launch(dispatchers.io) {
            val current = settings?.routingPreference?.first()
                ?: com.neuron.ai.core.intelligence.RoutingPreferenceConfig()
            settings?.setRoutingPreference(current.copy(mode = mode))
        }
    }

    val selectedReasoningEffort: StateFlow<String?> =
        (settings?.reasoningEffort ?: kotlinx.coroutines.flow.flowOf(null))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setReasoningEffort(effort: String?) {
        viewModelScope.launch(dispatchers.io) {
            settings?.setReasoningEffort(effort)
        }
    }

    /**
     * Set once the backing conversation for a brand-new chat is actually
     * created (on first send / first capability change). The screen uses it
     * to swap the navigation entry to the real conversation — same UI, no
     * second screen.
     */
    private val _createdConversationId = MutableStateFlow<String?>(null)
    val createdConversationId: StateFlow<String?> = _createdConversationId.asStateFlow()

    /** All (provider, model) pairs offered by enabled providers. */
    val modelOptions: StateFlow<List<ModelOption>> = providers.configs
        .map { configs ->
            configs.filter { it.enabled }.flatMap { config ->
                val ids = config.modelIds.ifEmpty { listOfNotNull(config.defaultModelId) }
                ids.map { ModelOption(config.id, config.displayName, it) }
            }
        }
        .distinctUntilChanged()
        .flowOn(dispatchers.default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var job: Job?
        get() = turnState.job
        set(value) { turnState.job = value }
    /**
     * Monotonic turn id. A stopped turn may still be unwinding inside the
     * blocking JNI call; this keeps its late cancellation/finish from
     * overwriting the state of a turn the user has already started.
     */
    private var turnEpoch: Long
        get() = turnState.turnEpoch
        set(value) { turnState.turnEpoch = value }
    private var lastUserPrompt: String?
        get() = turnState.lastUserPrompt
        set(value) { turnState.lastUserPrompt = value }
    private var lastUserAttachments: List<Attachment>
        get() = turnState.lastUserAttachments
        set(value) { turnState.lastUserAttachments = value }

    /** Shared live reply buffer and lock so Stop can snapshot exactly what streamed so far. */
    private var assistantBuffer: StringBuilder
        get() = turnState.replyBuffer
        set(value) { turnState.replyBuffer = value }
    private val streamLock: Any
        get() = turnState.streamLock
    private var liveFinishedSteps: List<AgentStepRecord>
        get() = turnState.liveFinishedSteps
        set(value) { turnState.liveFinishedSteps = value }
    private var activeTurnPersisted: Boolean
        get() = turnState.activeTurnPersisted
        set(value) { turnState.activeTurnPersisted = value }
    private var activeTurnStartedAtMs: Long
        get() = turnState.activeTurnStartedAtMs
        set(value) { turnState.activeTurnStartedAtMs = value }
    private var activeProviderId: String?
        get() = turnState.activeProviderId
        set(value) { turnState.activeProviderId = value }
    private var activeModelId: String?
        get() = turnState.activeModelId
        set(value) { turnState.activeModelId = value }
    private var activeRoutingDecisionId: String?
        get() = turnState.activeRoutingDecisionId
        set(value) { turnState.activeRoutingDecisionId = value }
    private var activeRoutingTaskCategory: String?
        get() = turnState.activeRoutingTaskCategory
        set(value) { turnState.activeRoutingTaskCategory = value }
    private var activeCanonicalModelId: String?
        get() = turnState.activeCanonicalModelId
        set(value) { turnState.activeCanonicalModelId = value }
    private var pendingStopPersistence: Job?
        get() = turnState.pendingStopPersistence
        set(value) { turnState.pendingStopPersistence = value }

    // ---- Local AI (on-device) -------------------------------------------------

    /** Live load lifecycle for the header loading state ("Loading <model>…"). */
    val localLoadState: StateFlow<com.neuron.ai.data.local.LocalLoadState> =
        localModels?.loadState
            ?: MutableStateFlow(com.neuron.ai.data.local.LocalLoadState.Idle)

    /**
     * Switcher options: enabled cloud providers + TICKED local models —
     * downloading alone never makes a model selectable. Re-emits whenever
     * either side changes, so Settings ticks reflect immediately.
     */
    val mergedModelOptions: StateFlow<List<ModelOption>> =
        combine(
            providers.configs,
            localModels?.models
                ?: MutableStateFlow(emptyList<com.neuron.ai.data.local.LocalModelRecord>()),
            parallelOrchestrator?.modelsSnapshot
                ?: MutableStateFlow(emptyList<com.neuron.ai.core.intelligence.EnrichedModelRecord>())
        ) { configs, locals, enrichedSnapshot ->
            val snapshotByKey = enrichedSnapshot.associateBy {
                "${it.endpoint.providerId}::${it.endpoint.remoteModelId}"
            }
            val cloud = configs.filter { it.enabled }.flatMap { config ->
                val ids = config.modelIds.ifEmpty { listOfNotNull(config.defaultModelId) }
                val explicitEffortsById = ids.associateWith { mid ->
                    val rec = snapshotByKey["${config.id}::$mid"]
                    if (rec != null) {
                        rec.endpoint.technical.supportedReasoningEfforts
                    } else {
                        com.neuron.ai.data.provider.ModelCapabilities.estimateSupportedEffortsForModel(
                            providerKind = config.kind,
                            baseUrl = config.baseUrl,
                            modelId = mid
                        )
                    }
                }
                val collapsed = com.neuron.ai.data.provider.ModelCapabilities.collapseEffortVariants(
                    rawModelIds = ids,
                    explicitEffortsById = explicitEffortsById,
                    preferredDefaultId = config.defaultModelId,
                    providerKind = config.kind,
                    baseUrl = config.baseUrl
                )
                collapsed.map { entry ->
                    ModelOption(
                        providerId = config.id,
                        providerName = config.displayName,
                        modelId = entry.primaryModelId,
                        supportedReasoningEfforts = entry.supportedEfforts,
                        variantIdsByEffort = entry.variantIdByEffort
                    )
                }
            }
            val local = locals.filter { it.enabledForChat }.map {
                ModelOption(
                    providerId = LOCAL_PROVIDER_ID,
                    providerName = "On-device",
                    modelId = it.id,
                    displayName = it.displayName,
                    supportedReasoningEfforts = emptyList()
                )
            }
            cloud + local
        }
        .distinctUntilChanged()
        .flowOn(dispatchers.default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // Local AI: unticking the ACTIVE model in Settings must never leave a
        // chat pointed at a disabled model — fall back to the default cloud
        // selection the moment that happens.
        localModels?.models?.let { flow ->
            viewModelScope.launch(dispatchers.io) {
                flow.collect { records ->
                    val conv = _conversation.value ?: return@collect
                    if (conv.providerId == LOCAL_PROVIDER_ID) {
                        val stillEnabled = records.any {
                            it.id == conv.modelId && it.enabledForChat
                        }
                        if (!stillEnabled) {
                            val last = settings?.lastModelSelection?.first()
                            if (last != null && providers.config(last.first)?.enabled == true) {
                                conversations.setConversationModel(
                                    conversationId, last.first, last.second
                                )
                                _conversation.value =
                                    conversations.getConversation(conversationId)
                            }
                        }
                    }
                }
            }
        }

        // Restore active question card if the last message was an assistant question that wasn't answered yet.
        viewModelScope.launch(dispatchers.io) {
            messages.collect { msgList ->
                if (_activeQuestionCard.value == null && _generation.value is GenerationState.Idle) {
                    val lastMsg = msgList.lastOrNull()
                    if (lastMsg != null && lastMsg.role == Message.Role.ASSISTANT && lastMsg.metadata?.questionCard != null) {
                        _activeQuestionCard.value = lastMsg.metadata.questionCard
                    }
                }
            }
        }
    }

    /** Task-system mirror of the current agent turn (Milestone 1). */
    private var currentTaskId: String?
        get() = turnState.currentTaskId
        set(value) { turnState.currentTaskId = value }

    private val _activeProject = MutableStateFlow<com.neuron.ai.core.project.Project?>(null)
    val activeProject: StateFlow<com.neuron.ai.core.project.Project?> = _activeProject.asStateFlow()

    fun loadConversation() {
        viewModelScope.launch(dispatchers.io) {
            launch { runCatching { ensureConversationToolsReady?.invoke() } }
            val loaded = runCatching { conversations.getConversation(conversationId) }.getOrNull()
            _conversation.value = loaded
            _activeProject.value = loaded?.projectId?.let { pid ->
                runCatching { projectRepository?.getProject(pid) }.getOrNull()
            }
            launch { runCatching { prewarmPythonForWorkspace(loaded?.workspaceId) } }
            // A brand-new chat has no backing conversation yet — it is created
            // lazily on first send (see [ensureConversation]), never eagerly.
            if (loaded != null) {
                if (loaded.workspaceId == com.neuron.ai.data.workspace.WorkspaceManagerImpl.APP_WORKSPACE_ID) {
                    (workspaces as? com.neuron.ai.data.workspace.WorkspaceManagerImpl)?.ensureAppWorkspace()
                }
                autoRespondIfPending()
            } else {
                (workspaces as? com.neuron.ai.data.workspace.WorkspaceManagerImpl)?.ensureAppWorkspace()
                _defaultSelection.value = AUTO_PROVIDER_ID to AUTO_MODEL_ID
            }
            val hasExistingMessages = runCatching {
                conversations.messagesOf(conversationId).first().any {
                    it.role == Message.Role.USER || it.role == Message.Role.ASSISTANT
                }
            }.getOrDefault(false)
            _conversationStartsEmpty.value = !hasExistingMessages
            _conversationHydrated.value = true
        }
    }

    /**
     * Creates the backing conversation for a new chat using THIS screen's id,
     * so the message flow, tool environment and terminal session — all bound
     * to the same key — stay valid without any re-wiring.
     */
    private suspend fun ensureConversation() {
        if (_conversation.value != null) return
        val selProvider = AUTO_PROVIDER_ID
        val selModel = AUTO_MODEL_ID
        (workspaces as? com.neuron.ai.data.workspace.WorkspaceManagerImpl)?.ensureAppWorkspace()
        val created = conversations.createConversation(
            title = "New chat",
            id = conversationId,
            providerId = selProvider,
            modelId = selModel
        )
        _conversation.value = created
        _createdConversationId.value = created.id
    }

    /**
     * A chat opened from Home carries the user's first message already
     * persisted. If the last message is still an unanswered USER message and
     * nothing is streaming, kick off the response automatically — the home
     * composer must feel like a real send, not a message that vanished.
     */
    private suspend fun autoRespondIfPending() {
        if (_generation.value !is GenerationState.Idle || job?.isActive == true) return
        val last = conversations.messagesOf(conversationId).first().lastOrNull() ?: return
        if (last.role != Message.Role.USER) return
        lastUserPrompt = last.content
        lastUserAttachments = last.attachments
        _generation.value = GenerationState.Streaming("")
        job = turnScope.launch(dispatchers.io) {
            awaitPendingStopPersistence()
            val task = tasks.create(
                title = last.content.take(60).ifBlank { "Agent turn" },
                conversationId = conversationId
            )
            currentTaskId = task.id
            com.neuron.ai.data.agent.AgentRunService.beginRun(appContext, conversationId, last.content.take(60))
            try {
                runAgentTurn(last.content, task.id, attachments = last.attachments)
            } finally {
                com.neuron.ai.data.agent.AgentRunService.endRun(appContext)
            }
            drainQueuedTurn()
        }
    }

    // ---- Workspace & terminal capability (Milestone 2) ---------------------------

    /** Workspaces for the + → Workspace picker. */
    val workspaceList = workspaces.workspaces

    /** Terminal capability state of THIS conversation. */
    val terminalEnabled: StateFlow<Boolean> = _conversation
        .map { it?.terminalEnabled ?: false }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * Browser capability state of THIS conversation. Defaults ON so the sheet
     * never flashes OFF while the conversation is still loading, and so new
     * chats really start with web access enabled.
     */
    val browserEnabled: StateFlow<Boolean> = _conversation
        .map { it?.browserEnabled ?: true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Creates a workspace, binds it to this chat and returns its id. */
    fun createWorkspace(name: String, onCreated: (String) -> Unit) {
        viewModelScope.launch(dispatchers.io) {
            ensureConversation()
            val ws = workspaces.create(name)
            conversations.setConversationWorkspace(conversationId, ws.id)
            _conversation.value = conversations.getConversation(conversationId)
            onCreated(ws.id)
        }
    }

    /** Binds an existing workspace to this chat. */
    fun attachWorkspace(workspaceId: String) {
        viewModelScope.launch(dispatchers.io) {
            ensureConversation()
            workspaces.open(workspaceId)
            conversations.setConversationWorkspace(conversationId, workspaceId)
            _conversation.value = conversations.getConversation(conversationId)
            launch { runCatching { prewarmPythonForWorkspace(workspaceId) } }
        }
    }

    private suspend fun prewarmPythonForWorkspace(workspaceId: String?) {
        val ctx = appContext ?: return
        val ws = workspaceId?.let { runCatching { workspaces.get(it) }.getOrNull() }
        val root = ws?.rootPath?.let { java.io.File(it) }?.takeIf { it.isDirectory }
            ?: com.neuron.ai.data.terminal.LinuxEnvironment.getWorkspaceDir(ctx)
        com.neuron.ai.data.terminal.WarmRuntimeExecutor.warmUpPythonWorker(
            context = ctx,
            workingDir = root,
            allowExternalStorageMount = deviceStorageRoot() != null
        )
    }

    /** Detaches the workspace from this chat (workspace itself is kept). */
    fun detachWorkspace() {
        viewModelScope.launch(dispatchers.io) {
            ensureConversation()
            conversations.setConversationWorkspace(conversationId, null)
            _conversation.value = conversations.getConversation(conversationId)
        }
    }

    /** Per-conversation Terminal toggle (+ → Terminal). */
    fun setTerminalEnabled(enabled: Boolean) {
        viewModelScope.launch(dispatchers.io) {
            ensureConversation()
            conversations.setConversationTerminal(conversationId, enabled)
            _conversation.value = conversations.getConversation(conversationId)
        }
    }

    /** Per-conversation Browser toggle (+ → Browser) — Milestone 3. */
    fun setBrowserEnabled(enabled: Boolean) {
        viewModelScope.launch(dispatchers.io) {
            ensureConversation()
            conversations.setConversationBrowser(conversationId, enabled)
            _conversation.value = conversations.getConversation(conversationId)
        }
    }

    /** Terminal session for the panel; bound to this conversation. */
    suspend fun terminalSession(): com.neuron.ai.data.terminal.TerminalSession {
        val wsId: String? = _conversation.value?.workspaceId
        val root: java.io.File? = if (wsId != null) {
            val path: String? = workspaces.get(wsId)?.rootPath
            path?.let { java.io.File(it) }
        } else {
            null
        }
        return terminalManager.sessionFor(conversationId, wsId, root)
    }

    /** Live interactive browser session bound to this conversation. */
    suspend fun browserSession(): com.neuron.ai.core.integration.BrowserSession =
        browserManager.sessionFor(conversationId)

    // ---- Model selection ------------------------------------------------------------

    /**
     * Effective provider/model: conversation override, else app default.
     * A "local" providerId resolves through the local model registry —
     * unticked/unknown local ids FALL BACK to the default cloud model so a
     * chat never points at a disabled model.
     */
    fun resolveSelection(): Pair<Any, String>? {
        val conv = _conversation.value
        val modelId = conv?.modelId
        if (conv?.providerId == AUTO_PROVIDER_ID) {
            return AUTO_PROVIDER_ID to AUTO_MODEL_ID
        }
        if (conv?.providerId == LOCAL_PROVIDER_ID) {
            val local = localModels?.models?.value?.firstOrNull {
                it.id == modelId && it.enabledForChat
            }
            if (local != null) return "local" to local.id
            // Fall through to the cloud default below.
        }
        if (conv?.providerId == null || conv.providerId == AUTO_PROVIDER_ID) {
            return AUTO_PROVIDER_ID to AUTO_MODEL_ID
        }
        val config = providers.config(conv?.providerId) ?: providers.enabledConfig()
            ?: return null
        val resolved = modelId
            ?: config.defaultModelId
            ?: defaultModelId
            ?: config.modelIds.firstOrNull()
            ?: return null
        return config to resolved
    }

    /**
     * Builds the multi-turn context for the model via the Milestone-3 context
     * engine: prioritized sources under a character budget — recent history
     * kept whole, TOOL rows COMPRESSED (not dropped), relevant memory
     * injected as a SYSTEM block, oldest content trimmed first.
     */
        private suspend fun buildHistory(reservedSystemSuffixChars: Int = 0): List<ChatMessage> {
        // Model-aware budget: the selected model's estimated context window
        // drives how much history/context is assembled (Phase-1 orchestration).
        val selection = resolveSelection()
        val window = selection?.let { (providerId, modelId) ->
            when (providerId) {
                LOCAL_PROVIDER_ID -> localModels?.models?.value?.firstOrNull { it.id == modelId }
                    ?.contextLength?.toInt()
                AUTO_PROVIDER_ID -> _lastRoutingDecision.value?.selected?.modelId?.let {
                    com.neuron.ai.data.provider.ModelCapabilities.estimateContextWindow(it)
                } ?: 64_000
                else -> com.neuron.ai.data.provider.ModelCapabilities.estimateContextWindow(modelId)
            }
        }
        val isLocalSelection = selection?.first == LOCAL_PROVIDER_ID
        val toolSpecsTokens = runCatching {
            com.neuron.ai.context.budget.ContextTokenEstimator.estimateToolSpecsTokens(toolSpecsProvider())
        }.getOrDefault(0)
        // Base ToolUsingAgent prompt (~2,400 tok) + measured tool specs + user suffix overhead.
        val measuredSystemOverhead = 2_400 + toolSpecsTokens + (reservedSystemSuffixChars / 4)
        val engine = if (window != null) contextEngine.withWindow(window) else contextEngine
        val legacy = engine.build(conversations.messagesOf(conversationId).first())

        val shadow = orchestrator?.let { pipeline ->
            runCatching {
                pipeline.buildContext(
                    query = lastUserPrompt ?: "",
                    conversationId = conversationId,
                    currentUserId = messages.value
                        .lastOrNull { it.role == Message.Role.USER }?.id,
                    workspaceId = _conversation.value?.workspaceId,
                    taskId = currentTaskId,
                    contextWindowTokens = window ?: 8_000,
                    // The current request travels via the agent goal, not the
                    // history — parity with the legacy engine's output.
                    excludeCurrentRequest = true,
                    reservedSystemAndToolTokens = measuredSystemOverhead,
                    isLocalModel = isLocalSelection,
                    recentWindowTexts = messages.value.takeLast(4).map { it.content }
                )
            }.getOrNull()
        }
        if (shadow != null) {
            shadow.debugSnapshot?.let { snap ->
                val resolvedProvId = when (val first = selection?.first) {
                    is com.neuron.ai.core.provider.ProviderConfig -> first.id
                    is String -> first
                    else -> null
                }
                val calibrated = snap.copy(
                    calibrationFactor = com.neuron.ai.context.budget.ContextTokenEstimator
                        .calibrationFactorFor(resolvedProvId, selection?.second)
                )
                contextSnapshotSink?.invoke(calibrated)
            }
            val report = com.neuron.ai.context.orchestrator.ContextOrchestrator
                .builtFrom(legacy, shadow)
            logger.d("ContextShadow", report.getValue("legacy"))
            logger.d("ContextShadow", report.getValue("orchestrator"))
            if (shadow.operations.isNotEmpty() && USE_LIVE_TIMELINE) {
                val baseTs = System.currentTimeMillis()
                val contextSteps = shadow.operations.mapIndexed { idx, op ->
                    val stepType = when (op.type) {
                        com.neuron.ai.context.orchestrator.ContextOrchestrator.ContextOpType.COMPACTION ->
                            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_CONTEXT_COMPACTION
                        com.neuron.ai.context.orchestrator.ContextOrchestrator.ContextOpType.MEMORY_RECALL ->
                            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_MEMORY
                        com.neuron.ai.context.orchestrator.ContextOrchestrator.ContextOpType.CONVERSATION_SEARCH ->
                            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_CONVERSATION_SEARCH
                        com.neuron.ai.context.orchestrator.ContextOrchestrator.ContextOpType.HISTORICAL_RETRIEVAL ->
                            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_HISTORICAL_RETRIEVAL
                        com.neuron.ai.context.orchestrator.ContextOrchestrator.ContextOpType.CONTEXT_RECONSTRUCTION ->
                            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_CONTEXT_RECONSTRUCTION
                    }
                    com.neuron.ai.core.conversation.AgentStepRecord(
                        stepId = "ctx-${op.type.name.lowercase()}-$baseTs-$idx",
                        type = stepType,
                        label = op.title,
                        detail = op.detail,
                        actionDetail = op.summaryMeta,
                        status = if (op.succeeded) {
                            com.neuron.ai.core.conversation.AgentStepRecord.STATUS_DONE
                        } else {
                            com.neuron.ai.core.conversation.AgentStepRecord.STATUS_FAILED
                        },
                        startedAtEpochMs = baseTs - op.durationMs,
                        finishedAtEpochMs = baseTs
                    )
                }
                _timeline.value = _timeline.value + contextSteps
            }
        }
        if (USE_ORCHESTRATOR_CONTEXT && shadow != null) return shadow.messages
        return legacy
    }

    fun setModel(providerId: String, modelId: String) {
        viewModelScope.launch(dispatchers.io) {
            ensureConversation()
            conversations.setConversationModel(conversationId, providerId, modelId)
            _conversation.value = conversations.getConversation(conversationId)
            // Remember globally: survives restarts and pre-fills new chats.
            settings?.setLastModelSelection(providerId, modelId)

            // Local switch: trigger the load sequence NOW so the header shows
            // "Loading <model>…" immediately (repository re-emits state; the
            // previous local model is unloaded first inside ensureLoaded).
            if (providerId == LOCAL_PROVIDER_ID) {
                localModels?.ensureLoaded(modelId)
            }
        }
    }

    // ---- Draft attachments ------------------------------------------------------------

    fun addDraftAttachment(attachment: Attachment) {
        _draftAttachments.value = _draftAttachments.value + attachment
    }

    fun removeDraftAttachment(attachmentId: String) {
        _draftAttachments.value = _draftAttachments.value.filterNot { it.id == attachmentId }
    }

    /** Imports a picked document into private storage and adds it to the draft. */
    fun importAttachment(uri: android.net.Uri) {
        viewModelScope.launch(dispatchers.io) {
            val attachment = importAttachmentFn(uri)
            if (attachment != null) {
                _draftAttachments.value = _draftAttachments.value + attachment
                _attachmentNotice.value = null
            } else {
                logger.w("Chat", "Attachment import failed")
                _attachmentNotice.value =
                    "Could not import this file. If it is a cloud-only item, download it locally first."
            }
        }
    }

    /**
     * Imports a camera capture that has been written to [captureFile].
     * The temporary capture file is consumed (moved) into attachment storage.
     */
    fun importCameraCapture(captureFile: java.io.File) {
        viewModelScope.launch(dispatchers.io) {
            val attachment = importCaptureFn(captureFile)
            if (attachment != null) {
                _draftAttachments.value = _draftAttachments.value + attachment
                _attachmentNotice.value = null
            } else {
                logger.w("Chat", "Camera capture import failed")
                _attachmentNotice.value = "Could not save the camera capture. Try again."
            }
        }
    }

    // ---- Sending / streaming -------------------------------------------------------------

    fun send(text: String) {
        val prompt = text.trim()
        val attachments = _draftAttachments.value
        _activeQuestionCard.value = null
        if (prompt.isEmpty() && attachments.isEmpty()) return
        if (_generation.value is GenerationState.Streaming) {
            // Never drop what the user typed mid-turn — queue it; it is sent
            // automatically when the running turn finishes.
            queuedPrompt = prompt
            queuedAttachments = attachments
            _queuedMessage.value = prompt.ifBlank { "${attachments.size} attachment(s)" }
            _draftAttachments.value = emptyList()
            return
        }
        startTurn(prompt, attachments)
    }

    private fun startTurn(prompt: String, attachments: List<Attachment>) {
        lastUserAttachments = attachments
        _generation.value = GenerationState.Streaming("")
        val refs = _referencedConversations.value
        _referencedConversations.value = emptyList()

        job = turnScope.launch(dispatchers.io) {
            awaitPendingStopPersistence()
            val refContext = if (refs.isNotEmpty()) {
                buildString {
                    append("\n\n=== REFERENCED PAST CHATS (@chat) ===\n")
                    refs.take(3).forEach { ref ->
                        val refMsgs = conversations.messagesOf(ref.id).first()
                            .filter { it.role == Message.Role.USER || it.role == Message.Role.ASSISTANT }
                            .takeLast(8)
                        append("[Chat: ${ref.title}]\n")
                        refMsgs.forEach { m ->
                            append("${m.role.name}: ${m.content.take(500)}\n")
                        }
                        append("\n")
                    }
                }
            } else ""
            // Text-like attachments are flattened into the prompt as 【FILE】
            // blocks so any model (vision or not) can actually read the file
            // content. Bounded: ≤3 files, ≤4k chars each.
            val effectivePrompt = prompt + flattenTextAttachments(attachments) + refContext
            lastUserPrompt = effectivePrompt

            ensureConversation()
            conversations.appendMessage(
                conversationId,
                Message.Role.USER,
                prompt,
                attachments = attachments
            )
            _draftAttachments.value = emptyList()
            val namingSeed = prompt.trim().ifBlank {
                attachments.joinToString(", ") { it.displayName }
            }
            if (initialUserPromptForNaming == null && namingSeed.isNotBlank()) {
                initialUserPromptForNaming = namingSeed
            }
            val currentSelection = resolveSelection()
            // Pre-turn AI naming fires immediately for cloud & Auto models using the fastest healthy model;
            // local GGUF models wait until turn completion so they never contend with generation.
            if (namingSeed.isNotBlank() && !aiNamedCurrentChat &&
                currentSelection?.first != LOCAL_PROVIDER_ID
            ) {
                turnScope.launch(dispatchers.io) {
                    maybeAutoTitle(namingSeed)
                }
            }
            val task = tasks.create(
                title = prompt.take(60).ifBlank { "Agent turn" },
                conversationId = conversationId
            )
            currentTaskId = task.id
            com.neuron.ai.data.agent.AgentRunService.beginRun(appContext, conversationId, prompt.take(60))
            try {
                runAgentTurn(effectivePrompt, task.id, attachments = attachments)
            } finally {
                com.neuron.ai.data.agent.AgentRunService.endRun(appContext)
            }
            drainQueuedTurn()
        }
    }

    /** Sends a turn queued during streaming, if any (no-op otherwise). */
    private fun drainQueuedTurn() {
        if (_generation.value is GenerationState.Streaming) return
        val next = queuedPrompt ?: return
        if (_generation.value is GenerationState.Failed) return
        queuedPrompt = null
        val nextAttachments = queuedAttachments
        queuedAttachments = emptyList()
        _queuedMessage.value = null
        startTurn(next, nextAttachments)
    }

    /**
     * Flattens text-like attachments into the prompt as fenced 【FILE】 blocks
     * so the model can read their content. Bounded: ≤3 files, ≤4k chars each;
     * read failures degrade to a note instead of failing the whole turn.
     */
    private suspend fun flattenTextAttachments(attachments: List<Attachment>): String {
        val store = attachmentStore ?: return ""
        val readableFiles = attachments.filter {
            it.isText || it.kind == Attachment.Kind.PDF
        }.take(3)
        if (readableFiles.isEmpty()) return ""
        val builder = StringBuilder()
        readableFiles.forEach { att ->
            val fullText = runCatching { store.extractText(att, maxBytes = 250_000) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
            val rag = ragRepository
            if (fullText != null && rag != null &&
                (att.kind == Attachment.Kind.PDF || fullText.length > 4_000)
            ) {
                runCatching {
                    rag.indexText(
                        title = att.displayName,
                        text = fullText,
                        sourcePath = "attachment://${att.id}",
                        sourceType = if (att.kind == Attachment.Kind.PDF) "pdf" else "document",
                        mimeType = att.mimeType
                    )
                }
            }
            val preview = fullText?.let {
                if (it.length > 4_000) it.take(4_000) + "\n… [Full document indexed in Knowledge Base; use rag.search to read any section]"
                else it
            } ?: "[could not read file content]"
            builder.append("\n\n【FILE: ").append(att.displayName).append("】\n")
                .append(preview)
                .append("\n【END FILE ").append(att.displayName).append("】")
        }
        return builder.toString()
    }

    private var aiNamedCurrentChat: Boolean
        get() = turnState.aiNamedCurrentChat
        set(value) { turnState.aiNamedCurrentChat = value }
    private var initialUserPromptForNaming: String?
        get() = turnState.initialUserPromptForNaming
        set(value) { turnState.initialUserPromptForNaming = value }

    /**
     * Names the chat with an AI-generated 2-5 word title from the first
     * conversation turn. For cloud models this fires immediately and retries
     * after the first turn (with assistant context) if needed; for local models
     * it runs after the turn so it never contends with generation.
     */
    /**
     * Names the chat with an AI-generated 2-3 word topic title from the first
     * conversation turn. Never falls back to copying the first 3 words of the user prompt.
     */
    private suspend fun maybeAutoTitle(
        prompt: String,
        assistantSummary: String? = null,
        explicitProvider: com.neuron.ai.core.provider.AIProvider? = null,
        explicitModelId: String? = null
    ) {
        if (aiNamedCurrentChat || prompt.isBlank()) return
        val conversation = _conversation.value ?: conversations.getConversation(conversationId) ?: return
        val isUntitled = conversation.title == "New chat" || conversation.title.isBlank()
        if (!isUntitled) return

        val selection = resolveSelection()
        var aiTitle = if (explicitProvider != null && !explicitModelId.isNullOrBlank()) {
            AiNaming.generate(prompt, explicitProvider, explicitModelId, assistantSummary)
        } else null

        if (aiTitle.isNullOrBlank()) {
            aiTitle = when {
                selection != null && selection.first == LOCAL_PROVIDER_ID && localAiProvider != null -> {
                    AiNaming.generate(prompt, localAiProvider, selection.second, assistantSummary)
                        ?: parallelOrchestrator?.pickFastSummaryModel()?.let { (fastProv, fastModel) ->
                            AiNaming.generate(prompt, fastProv, fastModel, assistantSummary)
                        }
                }
                selection != null && selection.first == AUTO_PROVIDER_ID -> {
                    val fastPair = parallelOrchestrator?.pickFastSummaryModel(
                        preferredProviderId = turnState.activeProviderId
                    )
                    if (fastPair != null) {
                        AiNaming.generate(prompt, fastPair.first, fastPair.second, assistantSummary)
                    } else {
                        val cfg = providers.enabledConfig()
                        val provider = cfg?.let { providers.provider(it.id) }
                        val mid = cfg?.defaultModelId ?: cfg?.modelIds?.firstOrNull()
                        if (provider != null && !mid.isNullOrBlank()) {
                            AiNaming.generate(prompt, provider, mid, assistantSummary)
                        } else null
                    }
                }
                selection != null && selection.first is ProviderConfig -> {
                    val config = selection.first as ProviderConfig
                    val provider = providers.provider(config.id)
                    val direct = if (provider != null) {
                        AiNaming.generate(prompt, provider, selection.second, assistantSummary)
                    } else null
                    direct ?: parallelOrchestrator?.pickFastSummaryModel()?.let { (fastProv, fastModel) ->
                        AiNaming.generate(prompt, fastProv, fastModel, assistantSummary)
                    }
                }
                else -> parallelOrchestrator?.pickFastSummaryModel()?.let { (fastProv, fastModel) ->
                    AiNaming.generate(prompt, fastProv, fastModel, assistantSummary)
                }
            }
        }

        if (!aiTitle.isNullOrBlank()) {
            aiNamedCurrentChat = true
            runCatching { conversations.renameConversation(conversationId, aiTitle) }
                .onSuccess {
                    _conversation.value = (_conversation.value ?: conversation).copy(title = aiTitle)
                }
        }
    }

    fun stop() {
        // Make Stop feel instant and make the composer usable again. The
        // native decode loop is blocking, so cancelling the Kotlin Job alone
        // left the UI in Streaming and the next send went to the queue.
        val wasStreaming = _generation.value is GenerationState.Streaming
        val wasActive = wasStreaming || job?.isActive == true
        // Only cancel the mirrored task while its turn is actually streaming;
        // stopping a post-completion bookkeeping coroutine must not overwrite
        // a task that already reached DONE/FAILED.
        val taskToCancel = if (wasStreaming) currentTaskId else null
        val startedAt = activeTurnStartedAtMs

        // Invalidate the turn epoch FIRST: from this point on the cancelled
        // turn's late events / finalizer can never mutate UI state, persist a
        // duplicate, or touch the next turn.
        turnEpoch += 1
        job?.cancel()
        job = null
        com.neuron.ai.data.local.LocalEngineLoader.cancelGeneration()
        cancelQueuedMessage()
        if (startedAt > 0L) stopElapsedClock(startedAt)

        // Snapshot partial work synchronously BEFORE clearing live state so
        // everything produced up to Stop is preserved (text, steps, cards,
        // media, documents, question card).
        val snapshot = if (wasActive && !activeTurnPersisted) captureStopSnapshot() else null
        activeTurnPersisted = true

        // Persist on an independent NonCancellable job; the next turn joins
        // pendingStopPersistence so message ordering is preserved.
        enqueueStopPersistence(
            snapshot = snapshot?.takeIf { it.hasPersistableWork },
            taskId = taskToCancel
        )
        clearActiveTurnMetadata()

        _generation.value = GenerationState.Idle
        _activity.value = emptyList()
        _timeline.value = emptyList()
        _liveRichRecommendations.value = emptyList()
        _liveComparisonBlocks.value = emptyList()
        _liveWebSources.value = emptyList()
        _liveMediaGalleries.value = emptyList()
        _liveFlashcardDecks.value = emptyList()
        _liveGeneratedDocuments.value = emptyList()
        _liveGenerated3dAssets.value = emptyList()
        _livePresentedItems.value = emptyList()
        _liveSwarmTeams.value = emptyList()
        _liveReplySpacing.value = ReplySpacingProfile()
        _activeQuestionCard.value = null
        synchronized(streamLock) { assistantBuffer = StringBuilder() }
    }

    /** Resolves what the active turn had produced at the moment Stop was pressed. */
    private fun captureStopSnapshot(): StopWorkSnapshot {
        val now = System.currentTimeMillis()
        val started = activeTurnStartedAtMs.takeIf { it > 0L } ?: now
        val reply = synchronized(streamLock) { assistantBuffer.toString() }
        val liveSteps = persistableSteps()
        val steps = markRunningStepsFailed(
            steps = liveSteps.ifEmpty { liveFinishedSteps },
            nowMs = now
        )
        return StopWorkSnapshot(
            replyText = reply,
            steps = steps,
            richRecommendations = _liveRichRecommendations.value,
            comparisonBlocks = _liveComparisonBlocks.value,
            webSources = _liveWebSources.value,
            mediaGalleries = _liveMediaGalleries.value,
            flashcardDecks = _liveFlashcardDecks.value,
            generatedDocuments = _liveGeneratedDocuments.value,
            generated3dAssets = _liveGenerated3dAssets.value,
            presentedItems = _livePresentedItems.value,
            swarmTeams = _liveSwarmTeams.value,
            questionCard = _activeQuestionCard.value,
            spacing = _liveReplySpacing.value,
            providerId = activeProviderId,
            modelId = activeModelId,
            generationMs = (now - started).coerceAtLeast(0L),
            routingDecisionId = activeRoutingDecisionId,
            routingTaskCategory = activeRoutingTaskCategory,
            canonicalModelId = activeCanonicalModelId,
            draftMessageId = turnState.liveDraftMessageId.value,
            isInterrupted = true
        )
    }

    /**
     * Persists a stopped turn's partial work and marks its task CANCELLED.
     * Runs in the app-lifetime scope inside NonCancellable so the stopped
     * turn's own cancellation can never drop it.
     */
    private fun enqueueStopPersistence(snapshot: StopWorkSnapshot?, taskId: String?) {
        if (snapshot == null && taskId == null) return
        val persistJob = turnScope.launch(dispatchers.io) {
            withContext(kotlinx.coroutines.NonCancellable) {
                taskId?.let { id ->
                    runCatching {
                        tasks.updateStatus(id, com.neuron.ai.core.task.Task.Status.CANCELLED)
                    }
                }
                if (snapshot != null && snapshot.hasPersistableWork) {
                    runCatching {
                        turnState.draftPersistMutex.withLock {
                            val draftId = turnState.liveDraftMessageId.value ?: snapshot.draftMessageId
                            val meta = snapshot.toMetadata()
                            if (draftId != null) {
                                conversations.updateLiveDraftMessage(
                                    messageId = draftId,
                                    content = snapshot.replyText,
                                    metadata = meta
                                )
                                if (turnState.liveDraftMessageId.value == draftId) {
                                    turnState.liveDraftMessageId.value = null
                                }
                            } else {
                                conversations.appendMessage(
                                    conversationId,
                                    Message.Role.ASSISTANT,
                                    snapshot.replyText,
                                    metadata = meta
                                )
                            }
                        }
                    }.onFailure { err ->
                        logger.w("Chat", "Failed to persist stopped turn partial work", err)
                    }
                }
            }
        }
        pendingStopPersistence = persistJob
    }

    private fun clearActiveTurnMetadata() {
        turnState.emergencyCrashFlush = null
        activeTurnPersisted = true
        activeTurnStartedAtMs = 0L
        activeProviderId = null
        activeModelId = null
        activeRoutingDecisionId = null
        activeRoutingTaskCategory = null
        activeCanonicalModelId = null
        liveFinishedSteps = emptyList()
    }

    /** New turns wait until a stopped turn's partial message is persisted. */
    private suspend fun awaitPendingStopPersistence() {
        val pending = pendingStopPersistence ?: return
        pending.join()
        if (pendingStopPersistence === pending) {
            pendingStopPersistence = null
        }
    }

    /** Builds a concise attachment-id manifest so tools can analyze user media. */
    private fun attachmentManifest(attachments: List<Attachment>): String? {
        if (attachments.isEmpty()) return null
        val lines = attachments.mapNotNull { att ->
            val isImage = att.isImage || att.mimeType.startsWith("image/", ignoreCase = true)
            val ext = att.displayName.substringAfterLast('.', "").lowercase()
            val isVideo = att.mimeType.startsWith("video/", ignoreCase = true) ||
                ext in setOf("mp4", "webm", "mkv", "mov", "m4v", "3gp")
            when {
                isImage -> "- Image \"${att.displayName}\" (${att.mimeType.ifBlank { "image" }}, " +
                    "${att.sizeBytes.coerceAtLeast(0L)} bytes): attachmentId=${att.id} — " +
                    "call image.analyze with {\"attachmentId\":\"${att.id}\"}"
                isVideo -> "- Video \"${att.displayName}\" (${att.mimeType.ifBlank { "video" }}, " +
                    "${att.sizeBytes.coerceAtLeast(0L)} bytes): attachmentId=${att.id} — " +
                    "call video.analyze with {\"attachmentId\":\"${att.id}\"}"
                else -> null
            }
        }
        if (lines.isEmpty()) return null
        return "ATTACHMENT IDS (media tools):\n" + lines.joinToString("\n")
    }

    fun retry() {
        val prompt = lastUserPrompt ?: return
        if (_generation.value is GenerationState.Streaming) return

        cancelQueuedMessage()
        // The user message is already persisted; only re-run the answer.
        job = turnScope.launch(dispatchers.io) {
            awaitPendingStopPersistence()
            com.neuron.ai.data.agent.AgentRunService.beginRun(appContext, conversationId, prompt.take(60))
            try {
                runAgentTurn(prompt, currentTaskId, attachments = lastUserAttachments ?: emptyList())
            } finally {
                com.neuron.ai.data.agent.AgentRunService.endRun(appContext)
            }
        }
    }

    fun regenerate() {
        if (_generation.value is GenerationState.Streaming) return
        _generation.value = GenerationState.Streaming("")
        job = turnScope.launch(dispatchers.io) {
            awaitPendingStopPersistence()
            val lastUser = messages.value.lastOrNull { it.role == Message.Role.USER } ?: run {
                _generation.value = GenerationState.Idle
                return@launch
            }
            // Remove the trailing assistant answer before re-running.
            messages.value.reversed().takeWhile {
                it.role == Message.Role.ASSISTANT
            }.forEach { conversations.deleteMessage(it.id) }

            lastUserAttachments = lastUser.attachments
            // Re-flatten text files — the persisted row keeps only the raw prompt.
            val effective = lastUser.content + flattenTextAttachments(lastUser.attachments)
            lastUserPrompt = effective
            com.neuron.ai.data.agent.AgentRunService.beginRun(appContext, conversationId, lastUser.content.take(60))
            try {
                runAgentTurn(effective, currentTaskId, attachments = lastUser.attachments)
            } finally {
                com.neuron.ai.data.agent.AgentRunService.endRun(appContext)
            }
            drainQueuedTurn()
        }
    }

    /**
     * Regenerates from a specific ASSISTANT message: deletes it and every
     * later row, then re-runs the turn against the previous user message.
     */
    fun retryFrom(messageId: String) {
        if (_generation.value is GenerationState.Streaming) return
        _generation.value = GenerationState.Streaming("")
        job = turnScope.launch(dispatchers.io) {
            awaitPendingStopPersistence()
            val all = conversations.messagesOf(conversationId).first()
            val index = all.indexOfFirst { it.id == messageId }
            if (index <= 0) {
                _generation.value = GenerationState.Idle
                return@launch
            }
            val target = all[index]
            if (target.role != Message.Role.ASSISTANT) {
                _generation.value = GenerationState.Idle
                return@launch
            }

            // Drop the answer itself and everything after it.
            all.drop(index).forEach { conversations.deleteMessage(it.id) }

            val userMessage = all.subList(0, index).lastOrNull { it.role == Message.Role.USER }
                ?: run {
                    _generation.value = GenerationState.Idle
                    return@launch
                }
            lastUserAttachments = userMessage.attachments
            val effective = userMessage.content + flattenTextAttachments(userMessage.attachments)
            lastUserPrompt = effective
            com.neuron.ai.data.agent.AgentRunService.beginRun(appContext, conversationId, userMessage.content.take(60))
            try {
                runAgentTurn(effective, currentTaskId, attachments = userMessage.attachments)
            } finally {
                com.neuron.ai.data.agent.AgentRunService.endRun(appContext)
            }
            drainQueuedTurn()
        }
    }

    /**
     * Submits explicit user feedback (+1 helpful / -1 poor) on an assistant reply, persisting the
     * rating onto [MessageMetadata] and updating [ParallelOrchestrator] self-learning estimates.
     */
    fun submitMessageFeedback(messageId: String, rating: Int) {
        viewModelScope.launch(dispatchers.io) {
            val all = conversations.messagesOf(conversationId).first()
            val msg = all.firstOrNull { it.id == messageId } ?: return@launch
            if (msg.role != Message.Role.ASSISTANT) return@launch
            val meta = msg.metadata ?: MessageMetadata()
            val toggled = if (meta.userFeedbackRating == rating) 0 else rating.coerceIn(-1, 1)
            val updatedMeta = meta.copy(userFeedbackRating = toggled)
            conversations.updateMessage(msg.id, msg.content, updatedMeta)

            val provId = meta.providerId
            val modelId = meta.modelId
            if (!provId.isNullOrBlank() && !modelId.isNullOrBlank()) {
                val canonical = meta.canonicalModelId
                    ?: com.neuron.ai.data.intelligence.ModelCanonicalizer.normalize(modelId).canonicalId
                parallelOrchestrator?.recordUserFeedback(
                    decisionId = meta.routingDecisionId ?: "manual-${msg.id}",
                    canonicalModelId = canonical,
                    providerId = provId,
                    taskCategory = meta.routingTaskCategory ?: "GENERAL_CHAT",
                    rating = toggled,
                    note = if (toggled == 0) "Cleared feedback" else null
                )
            }
        }
    }

    /**
     * Regenerates an assistant reply using the highest-quality healthy alternative model
     * (excluding the model that produced the disliked response).
     */
    fun retryWithStrongerModel(messageId: String) {
        if (_generation.value is GenerationState.Streaming) return
        val orch = parallelOrchestrator ?: run {
            retryFrom(messageId)
            return
        }
        _generation.value = GenerationState.Streaming("")
        job = turnScope.launch(dispatchers.io) {
            awaitPendingStopPersistence()
            val all = conversations.messagesOf(conversationId).first()
            val index = all.indexOfFirst { it.id == messageId }
            if (index <= 0) {
                _generation.value = GenerationState.Idle
                return@launch
            }
            val target = all[index]
            if (target.role != Message.Role.ASSISTANT) {
                _generation.value = GenerationState.Idle
                return@launch
            }
            val prevMeta = target.metadata
            all.drop(index).forEach { conversations.deleteMessage(it.id) }

            val userMessage = all.subList(0, index).lastOrNull { it.role == Message.Role.USER } ?: run {
                _generation.value = GenerationState.Idle
                return@launch
            }
            lastUserAttachments = userMessage.attachments
            val effective = userMessage.content + flattenTextAttachments(userMessage.attachments)
            lastUserPrompt = effective
            com.neuron.ai.data.agent.AgentRunService.beginRun(appContext, conversationId, userMessage.content.take(60))
            try {
                val decision = orch.pickStrongerModelForRetry(
                    conversationId = conversationId,
                    prompt = effective,
                    excludedProviderId = prevMeta?.providerId,
                    excludedModelId = prevMeta?.modelId,
                    attachments = userMessage.attachments,
                    history = buildHistory(),
                    toolsAvailable = turnWantsTools()
                )
                _lastRoutingDecision.value = decision
                val chosen = decision.selected
                if (chosen == null) {
                    runAgentTurn(effective, currentTaskId, attachments = userMessage.attachments)
                    return@launch
                }
                _activeAutoModelDisplay.value = chosen.displayName
                val (autoProvider, routedModel) = orch.createAutoProvider(
                    conversationId = conversationId,
                    initialDecision = decision,
                    onRoutingProgress = { st -> st.activeModelDisplay?.let { _activeAutoModelDisplay.value = it } }
                )
                val now = System.currentTimeMillis()
                val routeStep = AgentStepRecord(
                    stepId = decision.decisionId,
                    type = AgentStepRecord.TYPE_ROUTING,
                    label = "Retrying stronger → ${chosen.displayName}",
                    detail = decision.summaryReason,
                    status = AgentStepRecord.STATUS_DONE,
                    startedAtEpochMs = now,
                    finishedAtEpochMs = now
                )
                runAgentTurnWith(
                    provider = autoProvider,
                    modelId = chosen.modelId,
                    configId = chosen.providerId,
                    visionEnabled = routedModel.supportsVision,
                    toolsEnabled = routedModel.supportsTools,
                    prompt = effective,
                    taskId = currentTaskId,
                    attachments = userMessage.attachments,
                    routeStep = routeStep,
                    contextWindowTokens = routedModel.contextWindowTokens,
                    openDiagnosticsOnFailure = chosen.isLocal,
                    routingDecisionId = decision.decisionId,
                    routingTaskCategory = decision.taskProfile.category.name,
                    canonicalModelId = com.neuron.ai.data.intelligence.ModelCanonicalizer.normalize(chosen.modelId, chosen.isLocal).canonicalId,
                    explicitAutoEffort = chosen.recommendedEffort
                )
            } finally {
                com.neuron.ai.data.agent.AgentRunService.endRun(appContext)
            }
            drainQueuedTurn()
        }
    }

    fun editAndResend(messageId: String, newContent: String) {
        if (_generation.value is GenerationState.Streaming) return
        _generation.value = GenerationState.Streaming("")
        job = turnScope.launch(dispatchers.io) {
            awaitPendingStopPersistence()
            val original = messages.value.firstOrNull { it.id == messageId }
            conversations.deleteMessagesFrom(conversationId, messageId)
            conversations.appendMessage(
                conversationId,
                Message.Role.USER,
                newContent,
                attachments = original?.attachments ?: emptyList()
            )
            val originalAttachments = original?.attachments ?: emptyList()
            lastUserAttachments = originalAttachments
            val effective = newContent + flattenTextAttachments(originalAttachments)
            lastUserPrompt = effective
            com.neuron.ai.data.agent.AgentRunService.beginRun(appContext, conversationId, newContent.take(60))
            try {
                runAgentTurn(effective, currentTaskId, attachments = originalAttachments)
            } finally {
                com.neuron.ai.data.agent.AgentRunService.endRun(appContext)
            }
            drainQueuedTurn()
        }
    }

    fun clearError() {
        if (_generation.value is GenerationState.Failed) {
            _generation.value = GenerationState.Idle
            _activity.value = emptyList()
        }
    }

    // ---- Core turn ------------------------------------------------------------------------

    /** Runs one agent turn; the user message must already be persisted.
     *  [taskId] mirrors this turn onto the task system when provided. */
    private suspend fun runAgentTurn(
        prompt: String,
        taskId: String?,
        attachments: List<Attachment> = emptyList()
    ) {
        ensureConversationToolsReady?.invoke()
        val selection = resolveSelection()
        if (selection == null) {
            taskId?.let { tid ->
                tasks.updateStatus(tid, Task.Status.FAILED)
                tasks.reportError(tid, "No model selected")
            }
            _generation.value = GenerationState.Failed(
                NeuronError.Provider(
                    "No model selected. Tap the model name in the top bar to pick one, " +
                        "or edit your provider and use \"Load models\"."
                )
            )
            return
        }
        // Virtual Auto Model Orchestrator: parallel analysis -> capability match -> ranked execution & recovery
        if (selection.first == AUTO_PROVIDER_ID) {
            val orch = parallelOrchestrator
            if (orch != null) {
                val showStatus = (settings?.routingPreference?.first()?.showTransparentStatus) ?: true
                val routeTimelineSteps = mutableListOf<AgentStepRecord>()
                val decision = orch.planRoute(
                    conversationId = conversationId,
                    prompt = prompt,
                    attachments = attachments,
                    history = buildHistory(),
                    toolsAvailable = turnWantsTools(),
                    onStatus = { st ->
                        if (showStatus) {
                            val now = System.currentTimeMillis()
                            routeTimelineSteps += AgentStepRecord(
                                stepId = "auto-${st.phase.hashCode()}-$now",
                                type = AgentStepRecord.TYPE_ROUTING,
                                label = st.phase,
                                detail = st.detail,
                                status = AgentStepRecord.STATUS_DONE,
                                startedAtEpochMs = now,
                                finishedAtEpochMs = now
                            )
                            if (USE_LIVE_TIMELINE) {
                                _timeline.value = routeTimelineSteps.toList()
                            }
                        }
                    }
                )
                _lastRoutingDecision.value = decision
                val chosen = decision.selected
                if (chosen == null) {
                    val reason = decision.summaryReason
                    taskId?.let { tid ->
                        tasks.updateStatus(tid, Task.Status.FAILED)
                        tasks.reportError(tid, reason)
                    }
                    _generation.value = GenerationState.Failed(NeuronError.Provider(reason))
                    return
                }
                _activeAutoModelDisplay.value = chosen.displayName

                val (autoProvider, routedModel) = orch.createAutoProvider(
                    conversationId = conversationId,
                    initialDecision = decision,
                    onRoutingProgress = { st ->
                        st.activeModelDisplay?.let { _activeAutoModelDisplay.value = it }
                        if (showStatus && USE_LIVE_TIMELINE) {
                            val now = System.currentTimeMillis()
                            _timeline.value = _timeline.value + AgentStepRecord(
                                stepId = "auto-prog-${now}-${st.phase.hashCode()}",
                                type = AgentStepRecord.TYPE_ROUTING,
                                label = st.phase,
                                detail = st.detail,
                                status = AgentStepRecord.STATUS_DONE,
                                startedAtEpochMs = now,
                                finishedAtEpochMs = now
                            )
                        }
                    }
                )
                val summaryRouteStep = if (USE_LIVE_TIMELINE && showStatus) {
                    val now = System.currentTimeMillis()
                    AgentStepRecord(
                        stepId = decision.decisionId,
                        type = AgentStepRecord.TYPE_ROUTING,
                        label = "Auto selected ${chosen.displayName}",
                        detail = decision.summaryReason,
                        status = AgentStepRecord.STATUS_DONE,
                        startedAtEpochMs = now,
                        finishedAtEpochMs = now
                    )
                } else null

                // Only strip tools on true trivial greetings/simple factual trivia (never creative, coding, or 3D build prompts)
                val simpleDirectChat = com.neuron.ai.core.intelligence.TaskAnalyzer.isFastGreetingBypass(prompt, attachments, emptyList()) || (
                    !decision.taskProfile.toolCallingRequired &&
                        !decision.taskProfile.reasoningRequired &&
                        com.neuron.ai.core.intelligence.CapabilityCategory.CODING !in decision.taskProfile.requiredCapabilities &&
                        decision.taskProfile.complexity == com.neuron.ai.core.intelligence.TaskComplexity.LEVEL_1_SIMPLE &&
                        decision.taskProfile.outputFormat == com.neuron.ai.core.intelligence.OutputFormat.PROSE &&
                        prompt.length < 96
                    )
                val effectiveAutoTools = !simpleDirectChat && routedModel.supportsTools

                runAgentTurnWith(
                    provider = autoProvider,
                    modelId = chosen.modelId,
                    configId = chosen.providerId,
                    visionEnabled = routedModel.supportsVision,
                    toolsEnabled = effectiveAutoTools,
                    prompt = prompt,
                    taskId = taskId,
                    attachments = attachments,
                    routeStep = summaryRouteStep,
                    contextWindowTokens = routedModel.contextWindowTokens,
                    openDiagnosticsOnFailure = chosen.isLocal,
                    routingDecisionId = decision.decisionId,
                    routingTaskCategory = decision.taskProfile.category.name,
                    canonicalModelId = com.neuron.ai.data.intelligence.ModelCanonicalizer.normalize(chosen.modelId, chosen.isLocal).canonicalId,
                    explicitAutoEffort = chosen.recommendedEffort
                )
                return
            } else {
                // Safe fallback if orchestrator unavailable
                val cfg = providers.enabledConfig() ?: return
                val mid = cfg.defaultModelId ?: cfg.modelIds.firstOrNull() ?: return
                val prov = providers.provider(cfg.id) ?: return
                runAgentTurnWith(
                    provider = prov,
                    modelId = mid,
                    configId = cfg.id,
                    visionEnabled = cfg.visionEnabled,
                    toolsEnabled = cfg.toolsEnabled,
                    prompt = prompt,
                    taskId = taskId,
                    attachments = attachments
                )
                return
            }
        }

        // Local AI: route through the SAME agent loop with the on-device
        // provider — no parallel inference path, no special-cased runtime.
        if (selection.first == LOCAL_PROVIDER_ID) {
            val localProvider = localAiProvider
            if (localProvider == null) {
                _generation.value = GenerationState.Failed(
                    NeuronError.Provider("Local models are unavailable on this device.")
                )
                return
            }
            // Milestone 6: CAPABILITY-AWARE ROUTING. The selected GGUF's own
            // metadata (chat template, architecture, declared context) decides
            // what this turn may use; anything it cannot serve is refused or
            // degraded VISIBLY instead of silently.
            // Milestone 9: the user's per-model rules get the first say about
            // WHICH local model runs this kind of turn.
            val turnKind = when {
                lastUserAttachments.any { it.isImage } ->
                    com.neuron.ai.data.local.LocalTurnKind.VISION
                turnWantsTools() -> com.neuron.ai.data.local.LocalTurnKind.TOOLS
                else -> com.neuron.ai.data.local.LocalTurnKind.TEXT
            }
            val routedId = localModels?.pickRoutedModel(turnKind)?.id ?: selection.second
            val record = localModels?.models?.value?.firstOrNull { it.id == routedId }
            val route = record?.let { model ->
                LocalModelRouter.decide(
                    model,
                    LocalRouteRequest(
                        hasImageAttachments = lastUserAttachments.any { it.isImage },
                        wantsTools = turnWantsTools()
                    ),
                    // Milestone 9: images only route on-device when a real
                    // mmproj projector sits beside the GGUF.
                    hasProjector = localModels?.hasVisionProjector(model) == true
                )
            }
            if (route is LocalRouteDecision.Refuse) {
                taskId?.let { tid ->
                    tasks.updateStatus(tid, Task.Status.FAILED)
                    tasks.reportError(tid, route.reason)
                }
                _generation.value = GenerationState.Failed(NeuronError.Provider(route.reason))
                return
            }
            val routed = route as? LocalRouteDecision.Route
            val capabilities = routed?.capabilities
            val routeStep = if (USE_LIVE_TIMELINE && routed != null) {
                buildRouteStep(routed.capabilities, routed.degraded)
            } else {
                null
            }
            runAgentTurnWith(
                provider = localProvider,
                modelId = routedId,
                configId = LOCAL_PROVIDER_ID,
                // Capability-honest: whatever the GGUF declares, nothing more.
                visionEnabled = capabilities?.supportsVision ?: false,
                toolsEnabled = capabilities?.supportsTools ?: false,
                prompt = prompt,
                taskId = taskId,
                attachments = attachments,
                routeStep = routeStep,
                contextWindowTokens = capabilities?.contextWindowTokens,
                // When the local engine could not load/run on this device AFTER
                // backends were ready, the error banner offers a one-tap jump to
                // Settings → Debug console where the llama.cpp log is visible.
                openDiagnosticsOnFailure = true
            )
            return
        }

        @Suppress("UNCHECKED_CAST")
        val config = selection.first as ProviderConfig
        val rawSelectedModelId = selection.second
        val storedEffortNow = settings?.reasoningEffort?.first()
        val matchingCollapsed = mergedModelOptions.value.firstOrNull { opt ->
            opt.providerId == config.id &&
                (opt.modelId == rawSelectedModelId || opt.variantIdsByEffort.values.any { it == rawSelectedModelId })
        }
        val availableManualEfforts = matchingCollapsed?.supportedReasoningEfforts.orEmpty()
        val manualProfile = com.neuron.ai.core.intelligence.TaskAnalyzer.analyze(
            prompt = prompt,
            attachments = attachments,
            toolsAvailable = config.toolsEnabled
        )
        val autoTargetEffort = when {
            _agentMode.value == com.neuron.ai.core.agent.AgentMode.PLAN ||
                manualProfile.complexity >= com.neuron.ai.core.intelligence.TaskComplexity.LEVEL_2_MEDIUM ||
                manualProfile.reasoningRequired ||
                manualProfile.category != com.neuron.ai.core.intelligence.TaskCategory.SIMPLE_QA -> "high"
            else -> "medium"
        }
        val desiredManualEffort = resolveValidEffort(storedEffortNow ?: autoTargetEffort, availableManualEfforts)
        val (modelId, resolvedManualEffort) = com.neuron.ai.data.provider.ModelCapabilities.resolveExecutionModelAndEffort(
            selectedModelId = matchingCollapsed?.modelId ?: rawSelectedModelId,
            requestedEffort = desiredManualEffort,
            variantIdByEffort = matchingCollapsed?.variantIdsByEffort.orEmpty(),
            availableProviderModelIds = config.modelIds
        )

        val provider = providers.provider(config.id) ?: run {
            taskId?.let { tid ->
                tasks.updateStatus(tid, Task.Status.FAILED)
                tasks.reportError(tid, "Provider disabled")
            }
            _generation.value = GenerationState.Failed(
                NeuronError.Provider("Provider \"${config.displayName}\" is disabled.")
            )
            return
        }

        runAgentTurnWith(
            provider = provider,
            modelId = modelId,
            configId = config.id,
            visionEnabled = config.visionEnabled,
            toolsEnabled = config.toolsEnabled,
            prompt = prompt,
            taskId = taskId,
            attachments = attachments,
            explicitAutoEffort = resolvedManualEffort
        )
    }

    /**
     * Shared turn body for cloud AND local providers — one agent loop, one
     * tool execution path, one context pipeline. The provider instance is
     * the ONLY difference; there is no parallel local inference path.
     *
     * When [openDiagnosticsOnFailure] is true and the turn fails because the
     * local engine could not load or run on this device AFTER backends were
     * ready, the resulting error banner offers a one-tap jump to Settings →
     * Debug console where the llama.cpp log is visible.
     */
    private suspend fun runAgentTurnWith(
        provider: AIProvider,
        modelId: String,
        configId: String,
        visionEnabled: Boolean,
        toolsEnabled: Boolean,
        prompt: String,
        taskId: String?,
        attachments: List<Attachment>,
        routeStep: AgentStepRecord? = null,
        /** True context window when the provider DECLARES one (on-device GGUF). */
        contextWindowTokens: Int? = null,
        /** Local-only: when true, surface the Debug console from the error banner. */
        openDiagnosticsOnFailure: Boolean = false,
        routingDecisionId: String? = null,
        routingTaskCategory: String? = null,
        canonicalModelId: String? = null,
        explicitAutoEffort: String? = null
    ) {
        val epoch = ++turnEpoch
        // Capability-honest Model for this turn: declared flags + a declared
        // window when the provider has one (cloud estimates from the id,
        // on-device from the GGUF metadata — never a guess).
        val capabilityModel = Model(
            id = modelId,
            displayName = modelId,
            supportsVision = com.neuron.ai.data.provider.ModelCapabilities.estimateVision(modelId, visionEnabled),
            supportsTools = com.neuron.ai.data.provider.ModelCapabilities.estimateTools(modelId, toolsEnabled),
            contextWindowTokens = contextWindowTokens
                ?: com.neuron.ai.data.provider.ModelCapabilities.estimateContextWindow(modelId)
        )
        // Milestone 3 multimodal gate: reject inputs the model cannot accept
        // BEFORE hitting the provider — never send unsupported input blindly.
        val capabilityError = com.neuron.ai.data.provider.ModelCapabilities.validateInput(
            model = capabilityModel,
            attachments = lastUserAttachments
        )
        if (capabilityError != null) {
            taskId?.let { tid ->
                tasks.updateStatus(tid, Task.Status.FAILED)
                tasks.reportError(tid, capabilityError)
            }
            _generation.value = GenerationState.Failed(NeuronError.Provider(capabilityError))
            return
        }

        // Mirror the turn onto the task system.
        taskId?.let { tasks.updateStatus(it, Task.Status.RUNNING) }

        // The user's message is already in the conversation history.
        _activity.value = emptyList()
        _timeline.value = emptyList()
        _liveWorkExpanded.value = true
        _justFinishedMessageId.value = null
        _liveRichRecommendations.value = emptyList()
        _liveComparisonBlocks.value = emptyList()
        _liveWebSources.value = emptyList()
        _liveMediaGalleries.value = emptyList()
        _liveFlashcardDecks.value = emptyList()
        _liveGeneratedDocuments.value = emptyList()
        _liveGenerated3dAssets.value = emptyList()
        _livePresentedItems.value = emptyList()
        _liveSwarmTeams.value = emptyList()
        _liveReplySpacing.value = ReplySpacingProfile()
        // The routing resolution is the FIRST timeline row: which model runs,
        // with what capabilities, and what was degraded (incl. live thermal
        // throttle). It persists with the answer, so the transcript explains
        // itself later.
        routeStep?.let { step ->
            if (USE_LIVE_TIMELINE) _timeline.value = listOf(step)
        }
        _generation.value = GenerationState.Streaming("")

        val started = System.currentTimeMillis()
        startElapsedClock(started)
        synchronized(streamLock) { assistantBuffer = StringBuilder() }
        liveFinishedSteps = emptyList()
        activeTurnPersisted = false
        activeTurnStartedAtMs = started
        activeProviderId = configId
        activeModelId = modelId
        activeRoutingDecisionId = routingDecisionId
        activeRoutingTaskCategory = routingTaskCategory
        activeCanonicalModelId = canonicalModelId
            ?: com.neuron.ai.data.intelligence.ModelCanonicalizer.normalize(modelId).canonicalId
        turnState.liveDraftMessageId.value = null
        var lastToolPersistedAtMs = 0L
        var lastTextCheckpointAtMs = 0L
        var lastTextCheckpointChars = 0

        suspend fun persistTurnRow(
            replyText: String,
            steps: List<AgentStepRecord>,
            markInterrupted: Boolean,
            finalizeRunningSteps: Boolean,
            rich: List<com.neuron.ai.core.conversation.RichRecommendationSet> = _liveRichRecommendations.value,
            comparisons: List<com.neuron.ai.core.conversation.ComparisonPlacement> = _liveComparisonBlocks.value,
            webSources: List<com.neuron.ai.core.conversation.WebSource> = _liveWebSources.value,
            mediaGalleries: List<com.neuron.ai.core.conversation.MediaGallerySet> = _liveMediaGalleries.value,
            flashcardDecks: List<com.neuron.ai.core.study.FlashcardDeckPayload> = _liveFlashcardDecks.value,
            generatedDocuments: List<com.neuron.ai.core.doc.GeneratedDocumentInfo> = _liveGeneratedDocuments.value,
            generated3dAssets: List<com.neuron.ai.core.studio3d.Studio3DAssetPayload> = _liveGenerated3dAssets.value,
            presentedItems: List<com.neuron.ai.core.conversation.PresentedItemPlacement> = _livePresentedItems.value,
            swarmTeams: List<com.neuron.ai.core.agent.SwarmProgressPayload> = _liveSwarmTeams.value,
            questionCard: com.neuron.ai.core.conversation.QuestionCardPayload? = _activeQuestionCard.value,
            spacing: ReplySpacingProfile = _liveReplySpacing.value,
            inputTokens: Int? = null,
            outputTokens: Int? = null,
            cachedTokens: Int? = null,
            requireSameEpoch: Boolean = true
        ): String? = withContext(kotlinx.coroutines.NonCancellable) {
            turnState.draftPersistMutex.withLock {
                if (requireSameEpoch && epoch != turnEpoch) return@withLock null
                val rawSteps = if (finalizeRunningSteps) markRunningStepsFailed(steps) else steps
                val boundedSteps = com.neuron.ai.core.agent.AgentStepMapper.boundPersistedSteps(rawSteps)
                val existingId = turnState.liveDraftMessageId.value
                val hasContent = existingId != null ||
                    replyText.isNotBlank() ||
                    boundedSteps.isNotEmpty() ||
                    rich.isNotEmpty() ||
                    comparisons.isNotEmpty() ||
                    webSources.isNotEmpty() ||
                    mediaGalleries.isNotEmpty() ||
                    flashcardDecks.isNotEmpty() ||
                    generatedDocuments.isNotEmpty() ||
                    generated3dAssets.isNotEmpty() ||
                    presentedItems.isNotEmpty() ||
                    swarmTeams.isNotEmpty() ||
                    questionCard != null
                if (!hasContent) return@withLock null

                val now = System.currentTimeMillis()
                val minTs = maxOf(now, lastToolPersistedAtMs + 1L)
                val meta = MessageMetadata(
                    providerId = configId,
                    modelId = modelId,
                    generationMs = (now - started).coerceAtLeast(0L),
                    agentSteps = boundedSteps,
                    richRecommendations = rich,
                    comparisonBlocks = comparisons,
                    webSources = webSources,
                    questionCard = questionCard,
                    mediaGalleries = mediaGalleries,
                    flashcardDecks = flashcardDecks,
                    generatedDocuments = generatedDocuments,
                    generated3dAssets = generated3dAssets,
                    presentedItems = presentedItems,
                    swarmTeams = swarmTeams,
                    inputTokens = inputTokens,
                    outputTokens = outputTokens,
                    cachedTokens = cachedTokens,
                    paragraphSpacing = spacing.paragraph.name,
                    listSpacing = spacing.list.name,
                    blockGapSpacing = spacing.gap.name,
                    routingDecisionId = routingDecisionId,
                    routingTaskCategory = routingTaskCategory,
                    canonicalModelId = canonicalModelId
                        ?: com.neuron.ai.data.intelligence.ModelCanonicalizer.normalize(modelId).canonicalId,
                    isInterrupted = markInterrupted
                )
                if (existingId != null) {
                    conversations.updateLiveDraftMessage(
                        messageId = existingId,
                        content = replyText,
                        metadata = meta,
                        minTimestampMs = minTs,
                        touchConversation = !markInterrupted || finalizeRunningSteps
                    )
                    existingId
                } else {
                    val created = conversations.appendMessage(
                        conversationId,
                        Message.Role.ASSISTANT,
                        replyText,
                        metadata = meta
                    )
                    turnState.liveDraftMessageId.value = created.id
                    created.id
                }
            }
        }

        turnState.emergencyCrashFlush = {
            if (epoch == turnEpoch && !activeTurnPersisted) {
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(1_200L) {
                        withContext(dispatchers.io + kotlinx.coroutines.NonCancellable) {
                            val partial = synchronized(streamLock) { assistantBuffer.toString() }
                            persistTurnRow(
                                replyText = partial,
                                steps = persistableSteps(),
                                markInterrupted = true,
                                finalizeRunningSteps = true,
                                requireSameEpoch = true
                            )
                        }
                    }
                }
            }
        }
        var revealedStreamChars = 0
        var streamRevealJob: Job? = null

        fun startSmoothRevealIfNeeded() {
            if (streamRevealJob?.isActive == true) return
            streamRevealJob = turnScope.launch {
                while (epoch == turnEpoch) {
                    val snapshot = synchronized(streamLock) {
                        val targetLen = assistantBuffer.length
                        if (revealedStreamChars >= targetLen) {
                            null
                        } else {
                            val nextLen = com.neuron.ai.core.agent.SmoothTextStreamPacer
                                .nextRevealCount(revealedStreamChars, targetLen, assistantBuffer)
                            revealedStreamChars = nextLen
                            assistantBuffer.substring(0, nextLen)
                        }
                    } ?: break
                    _generation.value = GenerationState.Streaming(snapshot)
                    kotlinx.coroutines.delay(42L)
                }
            }
        }

        var streamError: NeuronError? = null
        // The live timeline is cleared when Finished arrives (so the live card
        // disappears immediately). Snapshot it FIRST: the persisted assistant
        // message must still carry the Thought/tool rows.
        var finishedSteps: List<AgentStepRecord> = emptyList()
        var finishedRich =
            emptyList<com.neuron.ai.core.conversation.RichRecommendationSet>()
        var finishedComparisons =
            emptyList<com.neuron.ai.core.conversation.ComparisonPlacement>()
        var finishedWebSources =
            emptyList<com.neuron.ai.core.conversation.WebSource>()
        var finishedMediaGalleries =
            emptyList<com.neuron.ai.core.conversation.MediaGallerySet>()
        var finishedFlashcardDecks =
            emptyList<com.neuron.ai.core.study.FlashcardDeckPayload>()
        var finishedDocuments =
            emptyList<com.neuron.ai.core.doc.GeneratedDocumentInfo>()
        var finished3dAssets =
            emptyList<com.neuron.ai.core.studio3d.Studio3DAssetPayload>()
        var finishedPresentedItems =
            emptyList<com.neuron.ai.core.conversation.PresentedItemPlacement>()
        var finishedSwarmTeams =
            emptyList<com.neuron.ai.core.agent.SwarmProgressPayload>()
        var finishedInputTokens: Int? = null
        var finishedOutputTokens: Int? = null
        var finishedCachedTokens: Int? = null
        var finishedGeneratedOutputChars = 0
        var finishedQuestionCard: com.neuron.ai.core.conversation.QuestionCardPayload? = null
        var finishedSpacing = ReplySpacingProfile()

        val effectiveToolPolicy = if (capabilityModel.supportsTools) {
            com.neuron.ai.core.agent.ToolPolicy.Only(toolIdsProvider())
        } else {
            com.neuron.ai.core.agent.ToolPolicy.Only(emptySet())
        }

        val agent = agentFactory(
            provider,
            capabilityModel,
            if (capabilityModel.supportsTools) toolIdsProvider() else emptySet()
        )

        val customInstructionsEnabled = settings?.customInstructionsEnabled?.first() ?: true
        val customInstructions = if (customInstructionsEnabled) {
            settings?.customInstructions?.first()?.takeIf { it.isNotBlank() }
        } else null

        val enabledSkills = skillStore?.skills?.value?.filter { it.enabled }.orEmpty()
        val autoRecommend = settings?.autoRecommendSkills?.first() ?: true
        val recentUserTurns = messages.value.filter { it.role == Message.Role.USER }.takeLast(3).map { it.content }
        val skillRecommendations = if (autoRecommend && enabledSkills.isNotEmpty()) {
            com.neuron.ai.core.skills.SkillRecommender.recommend(
                query = prompt,
                recentUserTurns = recentUserTurns,
                skills = enabledSkills
            )
        } else {
            emptyList()
        }
        val skillsPromptSection = com.neuron.ai.core.skills.SkillRecommender.formatPromptSection(
            recommendations = skillRecommendations,
            allEnabledSkills = enabledSkills,
            autoRecommendEnabled = autoRecommend
        )

        val shellInfo = terminalManager.activeShellInfo()
        val linuxRuntimePrompt = when (shellInfo.mode) {
            com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.INBUILT_PROOT_ALPINE ->
                "ACTIVE LINUX ENVIRONMENT (ALWAYS USE `terminal.run` OR `python.run` FOR LINUX/CLI/PYTHON TASKS):\n" +
                    "- Alpine Linux 3.20 is installed and active via PRoot (`${shellInfo.path}`).\n" +
                    "- Package manager `apk`, `sh`/`bash`, `python3`/`python.run`, `git`, and Unix CLI tools run directly."
            com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.NATIVE_TERMUX,
            com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX,
            com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP ->
                "ACTIVE LINUX ENVIRONMENT (ALWAYS USE `terminal.run` OR `python.run` FOR LINUX/CLI/PYTHON TASKS):\n" +
                    "- Native Termux Linux is installed and active (`${shellInfo.path}`).\n" +
                    "- Package managers `pkg`/`apt`, `bash`, `python3`/`python.run`, `git`, coreutils, and CLI tools run directly."
            com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.INBUILT_BUSYBOX ->
                "ACTIVE SHELL RUNTIME:\n- Built-in Android Bionic BusyBox (`${shellInfo.path}`) is active inside `terminal.run`."
            com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.SYSTEM_FALLBACK -> null
        }

        val activeProject = _conversation.value?.projectId?.let { pid ->
            runCatching { projectRepository?.getProject(pid) }.getOrNull()
        }?.also { _activeProject.value = it }

        val projectPromptSection = activeProject?.let { proj ->
            buildString {
                appendLine("ACTIVE PROJECT: ${proj.name}")
                if (proj.description.isNotBlank()) appendLine("Project Summary: ${proj.description}")
                if (proj.knowledgePrompt.isNotBlank()) {
                    appendLine("\nPROJECT KNOWLEDGE & INSTRUCTIONS (FOLLOW WITHIN THIS PROJECT):")
                    appendLine(proj.knowledgePrompt.trim())
                }
                if (proj.knowledgeFiles.isNotEmpty()) {
                    appendLine("\nPROJECT KNOWLEDGE FILES (${proj.knowledgeFiles.size}):")
                    var remaining = 10_000
                    for (kf in proj.knowledgeFiles) {
                        if (remaining <= 0) break
                        val body = runCatching { java.io.File(kf.localPath).readText() }.getOrNull()?.trim()
                        appendLine("--- ${kf.name} ---")
                        if (!body.isNullOrBlank()) {
                            val slice = body.take(minOf(4_000, remaining))
                            appendLine(slice)
                            remaining -= slice.length
                        } else if (kf.preview.isNotBlank()) {
                            appendLine(kf.preview)
                        }
                    }
                }
                val scopedSecrets = secretsVault?.listProjectSecrets(proj.id).orEmpty()
                if (scopedSecrets.isNotEmpty()) {
                    appendLine("\nPROJECT-SCOPED SECRETS (blind names only — use {{SECRET:NAME}} in scoped tools):")
                    scopedSecrets.forEach { s ->
                        appendLine("- ${s.name}${if (s.description.isNotBlank()) " — ${s.description}" else ""}")
                    }
                }
            }.trim()
        }

        val combinedSuffix = listOfNotNull(
            linuxRuntimePrompt,
            attachmentManifest(attachments),
            projectPromptSection,
            customInstructions?.let { "USER CUSTOM INSTRUCTIONS (ALWAYS FOLLOW STRICTLY):\n${it.trim()}" },
            skillsPromptSection
        ).joinToString("\n\n").takeIf { it.isNotBlank() }

        val supportedEfforts = parallelOrchestrator?.modelsSnapshot?.value?.firstOrNull {
            it.endpoint.providerId == configId && it.endpoint.remoteModelId == modelId
        }?.endpoint?.technical?.supportedReasoningEfforts
            ?: mergedModelOptions.value.firstOrNull {
                it.providerId == configId &&
                    (it.modelId == modelId || it.variantIdsByEffort.values.any { v -> v == modelId })
            }?.supportedReasoningEfforts.orEmpty()
        val storedEffort = settings?.reasoningEffort?.first()
        val currentMode = _agentMode.value
        val turnTaskProfile = com.neuron.ai.core.intelligence.TaskAnalyzer.analyze(
            prompt = prompt,
            attachments = attachments,
            toolsAvailable = toolsEnabled
        )
        val shouldDeepThink = currentMode == com.neuron.ai.core.agent.AgentMode.PLAN ||
            turnTaskProfile.complexity >= com.neuron.ai.core.intelligence.TaskComplexity.LEVEL_2_MEDIUM ||
            turnTaskProfile.reasoningRequired ||
            turnTaskProfile.category != com.neuron.ai.core.intelligence.TaskCategory.SIMPLE_QA
        val baseEffort = explicitAutoEffort ?: resolveValidEffort(
            requested = storedEffort ?: if (shouldDeepThink) "high" else "medium",
            supported = supportedEfforts
        )
        // Automatically escalate thinking to High when in PLAN or when the task demands deep creation/coding/reasoning
        val resolvedEffort = if (currentMode == com.neuron.ai.core.agent.AgentMode.PLAN || (storedEffort == null && shouldDeepThink)) {
            resolveValidEffort("high", supportedEfforts) ?: baseEffort
        } else {
            baseEffort
        }
        onTurnStartedSink?.invoke(conversationId, "turn-$started")

        val recentUnlockedToolIds = messages.value
            .asReversed()
            .filter { it.role == Message.Role.ASSISTANT }
            .take(6)
            .flatMap { it.metadata?.agentSteps.orEmpty() }
            .mapNotNull { it.toolId?.takeIf { tid -> tid.isNotBlank() && tid != com.neuron.ai.core.agent.ToolDiscoveryEngine.TOOL_SEARCH_ID } }
            .distinct()
            .take(12)
            .toSet()

        try {
            agent.run(
                AgentGoal(
                    instruction = prompt,
                    conversationId = conversationId,
                    attachments = attachments,
                    history = buildHistory(reservedSystemSuffixChars = combinedSuffix?.length ?: 0),
                    systemPromptSuffix = combinedSuffix,
                    toolPolicy = effectiveToolPolicy,
                    reasoningEffort = resolvedEffort,
                    mode = currentMode,
                    preUnlockedToolIds = recentUnlockedToolIds
                )
            ).collect { event ->
                    if (epoch != turnEpoch) return@collect
                    var shouldCheckpoint = false
                    when (event) {
                        is AgentEvent.ActivityStarted -> {
                            if (USE_LIVE_TIMELINE) {
                                val record = com.neuron.ai.core.agent.AgentStepMapper
                                    .toRecord(event.activity)
                                _timeline.value = _timeline.value
                                    .filterNot { it.stepId == record.stepId } + record
                            }
                            _activity.value = _activity.value + AgentActivityUi(
                                stepId = event.activity.stepId,
                                title = event.activity.title,
                                state = AgentActivityUi.AgentActivityState.RUNNING,
                                detail = event.activity.detail
                            )
                            shouldCheckpoint = !event.activity.stepId.startsWith("think-")
                        }

                        is AgentEvent.ActivityUpdated -> {
                            if (USE_LIVE_TIMELINE) {
                                val record = com.neuron.ai.core.agent.AgentStepMapper
                                    .toRecord(event.activity)
                                _timeline.value = _timeline.value
                                    .filterNot { it.stepId == record.stepId } + record
                            }
                            taskId?.let { tid ->
                                tasks.reportActivity(
                                    tid,
                                    (if (event.activity.state == com.neuron.ai.core.agent.AgentActivity.State.FAILED) "✗ " else "✓ ") +
                                        event.activity.title
                                )
                                if (event.activity.state == com.neuron.ai.core.agent.AgentActivity.State.DONE) {
                                    val current = _activity.value.size
                                    tasks.reportProgress(tid, current, null)
                                }
                            }
                            _activity.value = _activity.value.map { item ->
                                if (item.stepId == event.activity.stepId) {
                                    item.copy(
                                        state = when (event.activity.state) {
                                            com.neuron.ai.core.agent.AgentActivity.State.DONE ->
                                                AgentActivityUi.AgentActivityState.DONE
                                            com.neuron.ai.core.agent.AgentActivity.State.FAILED ->
                                                AgentActivityUi.AgentActivityState.FAILED
                                            else -> AgentActivityUi.AgentActivityState.RUNNING
                                        },
                                        detail = event.activity.detail
                                    )
                                } else {
                                    item
                                }
                            }
                            // Completed tool steps become visible TOOL-role messages.
                            val isToolStep = !event.activity.stepId.startsWith("think-")
                            val finished =
                                event.activity.state == com.neuron.ai.core.agent.AgentActivity.State.DONE ||
                                    event.activity.state == com.neuron.ai.core.agent.AgentActivity.State.FAILED
                            if (isToolStep && finished && event.activity.detail != null) {
                                val savedToolMsg = conversations.appendMessage(
                                    conversationId,
                                    Message.Role.TOOL,
                                    event.activity.detail.take(8_000),
                                    metadata = MessageMetadata(
                                        toolCallId = event.activity.stepId,
                                        toolName = event.activity.toolId ?: event.activity.title,
                                        toolArgsJson = event.activity.toolArgsJson?.take(1_500)
                                    )
                                )
                                lastToolPersistedAtMs = maxOf(lastToolPersistedAtMs, savedToolMsg.createdAtEpochMs)
                            }
                            shouldCheckpoint = finished || isToolStep
                        }

                        is AgentEvent.RichContent -> {
                            // One set per tool call; replace an earlier identical
                            // set so a retried call cannot render twice.
                            _liveRichRecommendations.value =
                                (_liveRichRecommendations.value.filterNot {
                                    it.title == event.content.title
                                } + event.content)
                            shouldCheckpoint = true
                        }

                        is AgentEvent.ComparisonBlocks -> {
                            // Anchored where the tool was called: text already
                            // streamed stays above the cards, later text below.
                            val anchor = assistantBuffer.length
                            _liveComparisonBlocks.value = _liveComparisonBlocks.value +
                                event.blocks.map {
                                    com.neuron.ai.core.conversation.ComparisonPlacement(
                                        anchor = anchor,
                                        block = it
                                    )
                                }
                            requestComparisonImages(
                                event.blocks.flatMap {
                                    com.neuron.ai.core.conversation.ComparisonLayout
                                        .imageQueries(it)
                                }
                            )
                            shouldCheckpoint = true
                        }

                        is AgentEvent.QuestionCard -> {
                            _activeQuestionCard.value = event.payload
                            shouldCheckpoint = true
                        }

                        is AgentEvent.WebSources -> {
                            val current = _liveWebSources.value
                            val existingUrls = current.map { it.url }.toSet()
                            val newItems = event.sources.filterNot { it.url in existingUrls }
                            if (newItems.isNotEmpty()) {
                                _liveWebSources.value = current + newItems
                                shouldCheckpoint = true
                            }
                        }

                        is AgentEvent.MediaGallery -> {
                            _liveMediaGalleries.value = _liveMediaGalleries.value + event.gallery
                            val missingQueries = event.gallery.items
                                .filter { it.imageUrl.isNullOrBlank() && it.effectiveQuery.isNotBlank() }
                                .map { it.effectiveQuery }
                            if (missingQueries.isNotEmpty()) {
                                requestComparisonImages(missingQueries)
                            }
                            shouldCheckpoint = true
                        }

                        is AgentEvent.FlashcardDeck -> {
                            _liveFlashcardDecks.value = _liveFlashcardDecks.value + event.payload
                            shouldCheckpoint = true
                        }

                        is AgentEvent.DocumentGenerated -> {
                            _liveGeneratedDocuments.value = _liveGeneratedDocuments.value + event.doc
                            shouldCheckpoint = true
                        }

                        is AgentEvent.Studio3DAssetGenerated -> {
                            _liveGenerated3dAssets.value = _liveGenerated3dAssets.value.filterNot {
                                it.assetId == event.asset.assetId ||
                                    (event.asset.filePath.isNotBlank() && it.filePath == event.asset.filePath) ||
                                    (it.kind == event.asset.kind && it.title.equals(event.asset.title, ignoreCase = true))
                            } + event.asset
                            shouldCheckpoint = true
                        }

                        is AgentEvent.ItemPresented -> {
                            val anchor = synchronized(streamLock) { assistantBuffer.length }
                            val placement = com.neuron.ai.core.conversation.PresentedItemPlacement(
                                slotId = event.slotId,
                                anchor = anchor,
                                position = event.position,
                                payload = event.payload
                            )
                            _livePresentedItems.value = _livePresentedItems.value.filterNot {
                                it.slotId == event.slotId
                            } + placement
                            val neededImgQueries = when (val p = event.payload) {
                                is com.neuron.ai.core.conversation.PresentedPayload.Comparison -> p.blocks.flatMap {
                                    com.neuron.ai.core.conversation.ComparisonLayout.imageQueries(it)
                                }
                                is com.neuron.ai.core.conversation.PresentedPayload.Gallery -> p.gallery.items
                                    .filter { it.imageUrl.isNullOrBlank() && it.effectiveQuery.isNotBlank() }
                                    .map { it.effectiveQuery }
                                is com.neuron.ai.core.conversation.PresentedPayload.RichCards -> p.content.items
                                    .filter { it.imageUrl.isNullOrBlank() }
                                    .mapNotNull { it.title.takeIf { t -> t.isNotBlank() } }
                                else -> emptyList()
                            }
                            if (neededImgQueries.isNotEmpty()) requestComparisonImages(neededImgQueries)
                            shouldCheckpoint = true
                        }

                        is AgentEvent.SwarmUpdated -> {
                            val current = _liveSwarmTeams.value
                            val idx = current.indexOfFirst { it.teamId == event.payload.teamId }
                            _liveSwarmTeams.value = if (idx >= 0) {
                                current.toMutableList().apply { set(idx, event.payload) }
                            } else {
                                current + event.payload
                            }
                            shouldCheckpoint = true
                        }

                        is AgentEvent.TokenUsage -> {
                            finishedInputTokens = event.inputTokens
                            finishedOutputTokens = event.outputTokens
                            finishedCachedTokens = event.cachedTokens
                            if (event.generatedOutputChars > 0) {
                                finishedGeneratedOutputChars = event.generatedOutputChars
                            }
                        }

                        is AgentEvent.ReplySpacing -> {
                            // Spacing is the AI's decision, per reply and per
                            // block kind; the user never tunes it.
                            _liveReplySpacing.value = ReplySpacingProfile.fromNames(
                                paragraph = event.paragraph,
                                list = event.list,
                                gap = event.gap
                            )
                        }

                        is AgentEvent.TextDelta -> {
                            val bufferLen = synchronized(streamLock) {
                                assistantBuffer.append(event.text)
                                assistantBuffer.length
                            }
                            startSmoothRevealIfNeeded()
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastTextCheckpointAtMs >= 2_500L &&
                                (bufferLen - lastTextCheckpointChars) >= 120
                            ) {
                                lastTextCheckpointAtMs = nowMs
                                lastTextCheckpointChars = bufferLen
                                turnScope.launch(dispatchers.io) {
                                    runCatching {
                                        val partial = synchronized(streamLock) { assistantBuffer.toString() }
                                        persistTurnRow(
                                            replyText = partial,
                                            steps = persistableSteps(),
                                            markInterrupted = true,
                                            finalizeRunningSteps = false
                                        )
                                    }
                                }
                            }
                        }

                        is AgentEvent.IntermediateMessage -> {
                            streamRevealJob?.cancel()
                            streamRevealJob = null
                            // Mid-work conversational reply: stays inside THIS turn's
                            // collapsible timeline between parent-root work phases,
                            // never in the final answer bubble.
                            val thought = event.text.trim()
                            if (USE_LIVE_TIMELINE && thought.isNotBlank()) {
                                val now = System.currentTimeMillis()
                                _timeline.value = _timeline.value +
                                    com.neuron.ai.core.conversation.AgentStepRecord(
                                        stepId = "mid-reply-${now}-${thought.hashCode()}",
                                        type = com.neuron.ai.core.conversation.AgentStepRecord.TYPE_INTERMEDIATE,
                                        label = "Progress",
                                        detail = thought,
                                        status = com.neuron.ai.core.conversation.AgentStepRecord.STATUS_DONE,
                                        startedAtEpochMs = now,
                                        finishedAtEpochMs = now
                                    )
                            }
                            // The streaming bubble must not carry intermediate narration
                            // forward: only the final answer goes there.
                            synchronized(streamLock) {
                                assistantBuffer = StringBuilder()
                                revealedStreamChars = 0
                            }
                            _generation.value = GenerationState.Streaming("")
                            shouldCheckpoint = true
                        }

                        is AgentEvent.TextBuffer -> {
                            // Agent repaired the stream (e.g. a tool call was
                            // recovered from plain-text markup) — show the
                            // cleaned buffer, never the raw markup.
                            streamRevealJob?.cancel()
                            streamRevealJob = null
                            synchronized(streamLock) {
                                assistantBuffer = StringBuilder(event.text)
                                revealedStreamChars = event.text.length
                            }
                            _generation.value = GenerationState.Streaming(event.text)
                            shouldCheckpoint = true
                        }

                        is AgentEvent.Finished -> {
                            streamRevealJob?.cancel()
                            streamRevealJob = null
                            // Fallback for models that output recommendation cards directly in markdown:
                            // a fenced recommendation JSON block is removed from the visible answer and rendered as cards instead.
                            var summary = com.neuron.ai.data.agent.TextToolCallParser.stripToolMarkup(event.summary)
                                .replace(
                                    Regex("""(?is)(?:```(?:json)?\s*\n?)?\{\s*"@call"\s*:\s*"ui\.reply_spacing"[^}]*(?:\{[^}]*\}[^}]*)?\}\s*(?:```)?"""),
                                    ""
                                )
                                .trim()
                            com.neuron.ai.core.conversation.RichItemsParser
                                .extractFenced(summary)
                                ?.let { (set, visible) ->
                                    if (_liveRichRecommendations.value.isEmpty()) {
                                        _liveRichRecommendations.value = listOf(set)
                                    }
                                    summary = visible
                                }

                            // Same fallback for comparisons: a fenced block is pulled out of the visible text
                            // and rendered as native sections at its original position.
                            com.neuron.ai.core.conversation.ComparisonBlocksParser
                                .extractFenced(summary)
                                ?.let { fenced ->
                                    if (_liveComparisonBlocks.value.isEmpty()) {
                                        _liveComparisonBlocks.value = fenced.placements
                                        requestComparisonImages(
                                            fenced.placements.flatMap { placement ->
                                                com.neuron.ai.core.conversation.ComparisonLayout
                                                    .imageQueries(placement.block)
                                            }
                                        )
                                    }
                                    summary = fenced.text
                                }

                            // Fallback for interactive question blocks in text:
                            // ALWAYS strip fenced question blocks from visible summary so raw JSON never leaks into the chat bubble!
                            com.neuron.ai.core.conversation.QuestionCardParser
                                .extractFenced(summary)
                                ?.let { (card, visible) ->
                                    if (_activeQuestionCard.value == null) {
                                        _activeQuestionCard.value = card
                                    }
                                    summary = visible
                                } ?: run {
                                    if (_activeQuestionCard.value == null) {
                                        com.neuron.ai.core.conversation.QuestionCardParser
                                            .extractFromProse(summary)
                                            ?.let { (card, visible) ->
                                                _activeQuestionCard.value = card
                                                summary = visible
                                            }
                                    }
                                }
                            // When fenced blocks (recommendations, comparisons, question cards) were extracted,
                            // summary is legitimately shorter than assistantBuffer. Update assistantBuffer
                            // to the clean visible summary so raw JSON blocks never leak into the saved message!
                            synchronized(streamLock) {
                                assistantBuffer = StringBuilder(summary)
                                revealedStreamChars = summary.length
                            }
                            finishedRich = _liveRichRecommendations.value
                            finishedComparisons = _liveComparisonBlocks.value
                            finishedWebSources = _liveWebSources.value
                            finishedMediaGalleries = _liveMediaGalleries.value
                            finishedFlashcardDecks = _liveFlashcardDecks.value
                            finishedDocuments = _liveGeneratedDocuments.value
                            finished3dAssets = _liveGenerated3dAssets.value
                            finishedPresentedItems = _livePresentedItems.value
                            finishedSwarmTeams = _liveSwarmTeams.value
                            finishedQuestionCard = _activeQuestionCard.value
                            finishedSpacing = _liveReplySpacing.value
                            // Keep live rich recommendations and comparison blocks active while streaming
                            // finishes so the UI doesn't momentarily flash raw code or empty cards.
                            _generation.value = GenerationState.Streaming(summary)
                            // Snapshot before clearing — the assistant message
                            // metadata is written after collection completes.
                            finishedSteps = persistableSteps()
                            liveFinishedSteps = finishedSteps
                            // The answer has arrived: hide the live progress
                            // cards NOW. The (filtered) steps already persist
                            // on the assistant message metadata and render
                            // attached to it — leaving the live card visible
                            // rendered a stuck "Understanding request /
                            // Running tool" card AND a duplicate after the
                            // response ended.
                            _activity.value = emptyList()
                            _timeline.value = emptyList()
                        }

                        is AgentEvent.Failed -> {
                            streamRevealJob?.cancel()
                            streamRevealJob = null
                            streamError = NeuronError.Provider(event.message)
                        }

                        // Permission pauses mirror onto the task system so the
                        // Tasks screen shows the true state.
                        is AgentEvent.PermissionRequested -> {
                            taskId?.let { tasks.updateStatus(it, Task.Status.WAITING_FOR_PERMISSION) }
                        }
                        is AgentEvent.PermissionResolved -> {
                            taskId?.let { tasks.updateStatus(it, Task.Status.RUNNING) }
                        }
                    }
                    if (shouldCheckpoint) {
                        val partial = synchronized(streamLock) { assistantBuffer.toString() }
                        persistTurnRow(
                            replyText = partial,
                            steps = persistableSteps(),
                            markInterrupted = true,
                            finalizeRunningSteps = false
                        )
                    }
                }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            turnState.emergencyCrashFlush = null
            streamRevealJob?.cancel()
            streamRevealJob = null
            // User stopped generation; persist partial text + CANCELLED task
            // inside NonCancellable — the scope is already cancelled here.
            // If a NEW turn has already started, this late unwind must not
            // append a second copy or touch the new turn's UI state.
            if (epoch == turnEpoch) {
                stopElapsedClock(started)
                val partialReply = synchronized(streamLock) { assistantBuffer.toString() }
                val liveSnapshotSteps = persistableSteps()
                val richSnap = _liveRichRecommendations.value
                val compSnap = _liveComparisonBlocks.value
                val webSnap = _liveWebSources.value
                val mediaSnap = _liveMediaGalleries.value
                val flashSnap = _liveFlashcardDecks.value
                val docsSnap = _liveGeneratedDocuments.value
                val s3dSnap = _liveGenerated3dAssets.value
                val presSnap = _livePresentedItems.value
                val swarmSnap = _liveSwarmTeams.value
                val questionSnap = finishedQuestionCard ?: _activeQuestionCard.value
                val spacingSnap = _liveReplySpacing.value
                val cancelledSteps = markRunningStepsFailed(
                    steps = finishedSteps.ifEmpty { liveSnapshotSteps.ifEmpty { cancelStepsSnapshot() } }
                )
                withContext(kotlinx.coroutines.NonCancellable) {
                    taskId?.let { tasks.updateStatus(it, Task.Status.CANCELLED) }
                    if (turnState.liveDraftMessageId.value != null ||
                        partialReply.isNotEmpty() ||
                        cancelledSteps.isNotEmpty() ||
                        richSnap.isNotEmpty() ||
                        compSnap.isNotEmpty() ||
                        webSnap.isNotEmpty() ||
                        mediaSnap.isNotEmpty() ||
                        flashSnap.isNotEmpty() ||
                        docsSnap.isNotEmpty() ||
                        s3dSnap.isNotEmpty() ||
                        presSnap.isNotEmpty() ||
                        swarmSnap.isNotEmpty() ||
                        questionSnap != null
                    ) {
                        persistTurnRow(
                            replyText = partialReply,
                            steps = cancelledSteps,
                            markInterrupted = true,
                            finalizeRunningSteps = true,
                            rich = richSnap.ifEmpty { finishedRich },
                            comparisons = compSnap.ifEmpty { finishedComparisons },
                            webSources = webSnap,
                            mediaGalleries = mediaSnap,
                            flashcardDecks = flashSnap,
                            generatedDocuments = docsSnap,
                            generated3dAssets = s3dSnap,
                            presentedItems = presSnap,
                            swarmTeams = swarmSnap,
                            questionCard = questionSnap,
                            spacing = spacingSnap
                        )
                    }
                    turnState.liveDraftMessageId.value = null
                }
                clearActiveTurnMetadata()
                _generation.value = GenerationState.Idle
                _activity.value = emptyList()
                _timeline.value = emptyList()
                _liveRichRecommendations.value = emptyList()
                _liveComparisonBlocks.value = emptyList()
                _liveWebSources.value = emptyList()
                _liveMediaGalleries.value = emptyList()
                _liveFlashcardDecks.value = emptyList()
                _liveGeneratedDocuments.value = emptyList()
                _liveGenerated3dAssets.value = emptyList()
                _livePresentedItems.value = emptyList()
                _liveSwarmTeams.value = emptyList()
                _liveReplySpacing.value = ReplySpacingProfile()
                _activeQuestionCard.value = null
                synchronized(streamLock) { assistantBuffer = StringBuilder() }
            }
            throw cancelled
        }

        turnState.emergencyCrashFlush = null
        // A stopped turn that finished late must not finalize over the new one.
        streamRevealJob?.cancel()
        streamRevealJob = null
        if (epoch != turnEpoch) return

        stopElapsedClock(started)
        val elapsed = System.currentTimeMillis() - started

        val failure = streamError
        if (failure != null) {
            val partialReply = synchronized(streamLock) { assistantBuffer.toString() }
            val preErrorSteps = markRunningStepsFailed(finishedSteps.ifEmpty { persistableSteps() })
            val hasPartialWork = turnState.liveDraftMessageId.value != null ||
                partialReply.isNotBlank() ||
                preErrorSteps.isNotEmpty() ||
                _liveRichRecommendations.value.isNotEmpty() ||
                _liveComparisonBlocks.value.isNotEmpty() ||
                _liveWebSources.value.isNotEmpty() ||
                _liveMediaGalleries.value.isNotEmpty() ||
                _liveFlashcardDecks.value.isNotEmpty() ||
                _liveGeneratedDocuments.value.isNotEmpty() ||
                _liveGenerated3dAssets.value.isNotEmpty() ||
                _livePresentedItems.value.isNotEmpty() ||
                _liveSwarmTeams.value.isNotEmpty() ||
                _activeQuestionCard.value != null
            if (hasPartialWork) {
                runCatching {
                    persistTurnRow(
                        replyText = partialReply,
                        steps = preErrorSteps,
                        markInterrupted = true,
                        finalizeRunningSteps = true,
                        inputTokens = finishedInputTokens,
                        outputTokens = finishedOutputTokens,
                        cachedTokens = finishedCachedTokens
                    )
                }
            }
            turnState.liveDraftMessageId.value = null
            taskId?.let { tid ->
                tasks.updateStatus(tid, Task.Status.FAILED)
                tasks.reportError(tid, failure.message)
            }
            _generation.value = GenerationState.Failed(
                failure,
                openDiagnostics = openDiagnosticsOnFailure
            )
            activeTurnPersisted = true
        } else if (assistantBuffer.isNotBlank() || finishedRich.isNotEmpty() ||
            finishedComparisons.isNotEmpty() || finishedMediaGalleries.isNotEmpty() ||
            finishedFlashcardDecks.isNotEmpty() || finishedDocuments.isNotEmpty() ||
            finished3dAssets.isNotEmpty() || finishedPresentedItems.isNotEmpty() || finishedSwarmTeams.isNotEmpty() || finishedQuestionCard != null ||
            _activeQuestionCard.value != null
        ) {
            val memEngine = memoryExtractionEngine
            val finalSteps = if (memEngine != null && assistantBuffer.isNotBlank()) {
                val extractStart = System.currentTimeMillis()
                val extracted = kotlinx.coroutines.withTimeoutOrNull(450L) {
                    runCatching {
                        memEngine.extractAndPersist(
                            userPrompt = prompt,
                            assistantReply = assistantBuffer.toString(),
                            conversationId = conversationId,
                            workspaceId = _conversation.value?.workspaceId
                        )
                    }.getOrDefault(emptyList())
                }.orEmpty()
                val baseSteps = finishedSteps.ifEmpty { persistableSteps() }
                if (extracted.isNotEmpty()) {
                    onMemoryUpdated?.invoke()
                    val summaryText = extracted.joinToString("\n") { rec ->
                        val prevNote = rec.previousValue?.let { " (replaced '$it')" } ?: ""
                        "• [${rec.action.name}] ${rec.key}: ${rec.value}$prevNote"
                    }
                    baseSteps + com.neuron.ai.core.conversation.AgentStepRecord(
                        stepId = "mem-extract-$extractStart",
                        type = com.neuron.ai.core.conversation.AgentStepRecord.TYPE_MEMORY,
                        label = "Memory Extraction / Update",
                        detail = summaryText,
                        actionDetail = "${extracted.size} fact(s)",
                        status = com.neuron.ai.core.conversation.AgentStepRecord.STATUS_DONE,
                        startedAtEpochMs = extractStart,
                        finishedAtEpochMs = System.currentTimeMillis()
                    )
                } else baseSteps
            } else {
                finishedSteps.ifEmpty { persistableSteps() }
            }
            taskId?.let { tid ->
                tasks.updateStatus(tid, Task.Status.DONE)
            }
            val savedId = persistTurnRow(
                replyText = assistantBuffer.toString(),
                steps = finalSteps,
                markInterrupted = false,
                finalizeRunningSteps = false,
                rich = finishedRich,
                comparisons = finishedComparisons,
                webSources = finishedWebSources.ifEmpty { _liveWebSources.value },
                mediaGalleries = finishedMediaGalleries,
                flashcardDecks = finishedFlashcardDecks,
                generatedDocuments = finishedDocuments,
                generated3dAssets = finished3dAssets,
                presentedItems = finishedPresentedItems,
                swarmTeams = finishedSwarmTeams,
                questionCard = finishedQuestionCard ?: _activeQuestionCard.value,
                spacing = finishedSpacing,
                inputTokens = finishedInputTokens,
                outputTokens = finishedOutputTokens,
                cachedTokens = finishedCachedTokens
            )
            turnState.liveDraftMessageId.value = null
            activeTurnPersisted = true
            if (savedId != null && finalSteps.any { !com.neuron.ai.core.agent.AgentTimelinePlanner.isHiddenStep(it) }) {
                _justFinishedMessageId.value = savedId
            }
        } else {
            val preEmptySteps = markRunningStepsFailed(finishedSteps.ifEmpty { persistableSteps() })
            if (turnState.liveDraftMessageId.value != null || preEmptySteps.isNotEmpty()) {
                runCatching {
                    persistTurnRow(
                        replyText = "",
                        steps = preEmptySteps,
                        markInterrupted = true,
                        finalizeRunningSteps = true
                    )
                }
            }
            turnState.liveDraftMessageId.value = null
            taskId?.let { tid ->
                tasks.updateStatus(tid, Task.Status.FAILED)
                tasks.reportError(tid, "The model returned an empty response.")
            }
            _generation.value = GenerationState.Failed(
                NeuronError.Provider("The model returned an empty response."),
                openDiagnostics = openDiagnosticsOnFailure
            )
            activeTurnPersisted = true
        }

        _activity.value = emptyList()
        spilloverStore?.onTurnCompleted(conversationId)
        _checkpointFileCount.value = checkpointManager?.latestCheckpoint(conversationId)?.capturedFiles?.size ?: 0
        _liveRichRecommendations.value = emptyList()
        _liveComparisonBlocks.value = emptyList()
        _liveWebSources.value = emptyList()
        _liveMediaGalleries.value = emptyList()
        _liveFlashcardDecks.value = emptyList()
        _liveGeneratedDocuments.value = emptyList()
        _liveGenerated3dAssets.value = emptyList()
        _livePresentedItems.value = emptyList()
        _liveSwarmTeams.value = emptyList()
        _liveReplySpacing.value = finishedSpacing
        // Keep the finished timeline visible until the next turn begins.
        if (_generation.value is GenerationState.Streaming) {
            _generation.value = GenerationState.Idle
        }

        // Feed non-Auto manual turns into ProviderHealthMonitor for continuous telemetry
        if (_conversation.value?.providerId != AUTO_PROVIDER_ID) {
            val hm = healthMonitor
            if (hm != null) {
                val err = streamError
                turnScope.launch(dispatchers.io) {
                    runCatching {
                        hm.recordObservation(
                            requestId = taskId ?: "manual-${started}",
                            providerId = configId,
                            modelId = modelId,
                            taskCategory = "MANUAL",
                            latencyMs = elapsed.coerceAtLeast(1L),
                            ttftMs = null,
                            inputTokens = finishedInputTokens,
                            outputTokens = finishedOutputTokens,
                            estimatedCostUsd = null,
                            succeeded = err == null && assistantBuffer.isNotBlank(),
                            fallbackUsed = false,
                            fault = err?.let { com.neuron.ai.core.intelligence.FaultClassifier.classify(it.message, it.cause) },
                            effortLevel = resolvedEffort,
                            generatedOutputChars = maxOf(finishedGeneratedOutputChars, assistantBuffer.length)
                        )
                    }
                }
            }
        }

        // If pre-turn AI naming was deferred (local model) or hit a rate limit,
        // run AI naming now using the actual routed provider & response context.
        if (!aiNamedCurrentChat) {
            val namingSeed = initialUserPromptForNaming ?: lastUserPrompt?.trim().orEmpty()
            val replySnippet = assistantBuffer.toString().takeIf { streamError == null && it.isNotBlank() }
            if (namingSeed.isNotBlank()) {
                turnScope.launch(dispatchers.io) {
                    maybeAutoTitle(
                        prompt = namingSeed,
                        assistantSummary = replySnippet,
                        explicitProvider = provider.takeIf { configId != LOCAL_PROVIDER_ID },
                        explicitModelId = modelId
                    )
                }
            }
        }

        // Post a task-specific AI notification according to user notification settings
        // (minimized-only vs always, on completion/error, custom style rules).
        if (appContext != null) {
            val summaryReply = assistantBuffer.toString().takeIf { it.isNotBlank() }
            val summaryErr = streamError?.userMessage ?: streamError?.message
            val notifyProvider = provider.takeIf { configId != LOCAL_PROVIDER_ID }
            turnScope.launch(dispatchers.io) {
                com.neuron.ai.data.agent.AgentRunService.notifyTaskCompleted(
                    context = appContext,
                    conversationId = conversationId,
                    userPrompt = prompt,
                    assistantReply = summaryReply,
                    errorMessage = summaryErr,
                    provider = notifyProvider,
                    modelId = modelId,
                    settingsRepository = settings,
                    fastCandidateProvider = {
                        parallelOrchestrator?.pickFastSummaryModel(
                            preferredProviderId = configId.takeIf { it != LOCAL_PROVIDER_ID }
                        )
                    }
                )
            }
        }

        // Drain a message queued while this turn was streaming — but never
        // auto-send over an unacknowledged failure.
        if (_generation.value !is GenerationState.Failed) {
            val next = queuedPrompt
            if (next != null) {
                queuedPrompt = null
                val nextAttachments = queuedAttachments
                queuedAttachments = emptyList()
                _queuedMessage.value = null
                startTurn(next, nextAttachments)
            }
        }
    }

    /**
     * ViewModel cleared (chat closed / process finishing): stop a live agent
     * turn so no generation continues for a chat nobody is viewing, and mark
     * the mirrored task CANCELLED — the UI must never claim activity after
     * its owner is gone.
     */
    /**
     * Leave any ongoing agent turn, live browser session, and elapsed timer intact in
     * [ChatTurnRegistry] / `backgroundAgentScope` when the user navigates Back or switches
     * away, so completion notifications and chat reopening resume seamlessly with zero loss.
     */
    override fun onCleared() {
        super.onCleared()
    }

    /**
     * Milestone 6: does THIS turn actually want tools? Only when the chat has
     * a capability bound to it (Terminal / Browser / Workspace) — a plain chat
     * never needs them, so we do not degrade the model for nothing.
     */
    private fun turnWantsTools(): Boolean {
        val conv = _conversation.value ?: return false
        return conv.terminalEnabled || conv.browserEnabled || conv.workspaceId != null
    }

    /**
     * The routing row: which model runs this turn, with which capabilities,
     * and everything that got degraded on the way (missing tools, capped
     * context, or the live thermal/battery throttle from milestone 7).
     */
    private fun buildRouteStep(
        capabilities: com.neuron.ai.data.local.LocalModelCapabilities,
        degraded: List<String>
    ): AgentStepRecord {
        val now = System.currentTimeMillis()
        return AgentStepRecord(
            stepId = "route-local",
            type = AgentStepRecord.TYPE_ROUTING,
            label = LocalModelRouter.timelineLabel(capabilities),
            detail = LocalModelRouter.timelineDetail(
                capabilities = capabilities,
                degraded = degraded,
                throttleNote = localModels?.throttleNotice()
            ),
            toolId = null,
            status = AgentStepRecord.STATUS_DONE,
            startedAtEpochMs = now,
            finishedAtEpochMs = now
        )
    }

    /**
     * Keep thinking cards alongside tool calls (like Read/Edit/GitHub cards)
     * while collapsing redundant duplicate generic thinking rows in UI grouping.
     */
    private fun persistableSteps(): List<com.neuron.ai.core.conversation.AgentStepRecord> {
        if (!USE_LIVE_TIMELINE) return emptyList()
        return _timeline.value.filterNot { com.neuron.ai.core.agent.AgentTimelinePlanner.isHiddenStep(it) }
    }

    /**
     * Cancel/failure path: freeze the timeline snapshot and mark any step
     * still RUNNING as failed so the persisted timeline reflects reality —
     * cancelled work must not render as completed work.
     */
    private fun cancelStepsSnapshot(): List<com.neuron.ai.core.conversation.AgentStepRecord> {
        if (!USE_LIVE_TIMELINE) return emptyList()
        return persistableSteps().map { step ->
            if (step.status == com.neuron.ai.core.conversation.AgentStepRecord.STATUS_RUNNING) {
                step.copy(
                    status = com.neuron.ai.core.conversation.AgentStepRecord.STATUS_FAILED,
                    finishedAtEpochMs = step.finishedAtEpochMs
                        ?: System.currentTimeMillis()
                )
            } else {
                step
            }
        }
    }

    // ---- Unified run timer -------------------------------------------------

    private fun startElapsedClock(startedAt: Long) {
        elapsedJob?.cancel()
        _turnElapsedMs.value = 0L
        elapsedJob = turnScope.launch {
            while (true) {
                _turnElapsedMs.value = System.currentTimeMillis() - startedAt
                kotlinx.coroutines.delay(1_000)
            }
        }
    }

    private fun stopElapsedClock(startedAt: Long) {
        elapsedJob?.cancel()
        elapsedJob = null
        _turnElapsedMs.value = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
    }

    /** Legacy activity → unified step, so old and new runs share one renderer. */
    private fun AgentActivityUi.asStepRecord(): AgentStepRecord {
        val genericThinking = title.startsWith("Understanding") ||
            title.startsWith("Continuing") ||
            title.startsWith("Thinking")
        return AgentStepRecord(
            stepId = stepId,
            type = if (genericThinking) {
                AgentStepRecord.TYPE_THINKING
            } else {
                AgentStepRecord.TYPE_TOOL_CALL
            },
            label = title,
            detail = detail,
            toolId = null,
            status = when (state) {
                AgentActivityUi.AgentActivityState.RUNNING -> AgentStepRecord.STATUS_RUNNING
                AgentActivityUi.AgentActivityState.DONE -> AgentStepRecord.STATUS_DONE
                AgentActivityUi.AgentActivityState.FAILED -> AgentStepRecord.STATUS_FAILED
            },
            startedAtEpochMs = 0L
        )
    }

    companion object {
        /** providerId under which ALL local models surface in the selector. */
        const val LOCAL_PROVIDER_ID = "local"

        /** virtual providerId/modelId for the Parallel Model Intelligence Auto router. */
        const val AUTO_PROVIDER_ID = com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_PROVIDER_ID
        const val AUTO_MODEL_ID = com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_MODEL_ID

        /**
         * Phase-3 shadow rollout switch (CONTEXT_ARCHITECTURE.md §14.3):
         * false = orchestrator runs in shadow only (logged, never returned);
         * flip to true after the logged comparison verifies the new pipeline.
         */
        private const val USE_ORCHESTRATOR_CONTEXT = true

        /**
         * Live agent activity timeline (Claude-style) — flag-gated rollout:
         * flip after real multi-step runs (search + terminal + coding) verify
         * the UI stays lightweight and the summaries stay accurate.
         */
        private const val USE_LIVE_TIMELINE = true

        /** Loop-machinery labels hidden from the PERSISTED timeline. */
        private val GENERIC_THINKING_LABELS = listOf(
            "Understanding request", "Continuing", "Thinking"
        )

        /**
         * Extracts web sources from message metadata, or falls back to parsing
         * tool steps and text markers for backwards compatibility with earlier turns.
         */
        fun extractSourcesFromMetadata(
            metadata: com.neuron.ai.core.conversation.MessageMetadata?
        ): List<com.neuron.ai.core.conversation.WebSource> {
            if (metadata == null) return emptyList()
            if (metadata.webSources.isNotEmpty()) return metadata.webSources

            val sources = mutableListOf<com.neuron.ai.core.conversation.WebSource>()
            val seen = mutableSetOf<String>()
            for (step in metadata.agentSteps) {
                if (step.toolId == "web.search" || step.toolId == "web.read" ||
                    step.type == com.neuron.ai.core.conversation.AgentStepRecord.TYPE_WEB_SEARCH
                ) {
                    val parsed = com.neuron.ai.data.tool.WebTools.extractWebSources(step.detail.orEmpty())
                    for (s in parsed) {
                        if (seen.add(s.url)) sources.add(s)
                    }
                }
            }
            return sources
        }

        internal fun resolveValidEffort(requested: String?, supported: List<String>): String? {
            if (supported.isEmpty()) return null
            val normalized = requested?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (normalized != null && normalized in supported) return normalized
            if (normalized == "minimal" && "low" in supported) return "low"
            if ((normalized == "max" || normalized == "xhigh") && "high" in supported) return "high"
            return when {
                "medium" in supported -> "medium"
                "low" in supported -> "low"
                else -> supported.first()
            }
        }
    }
}
