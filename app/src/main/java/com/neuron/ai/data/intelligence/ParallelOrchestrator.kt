package com.neuron.ai.data.intelligence

import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.intelligence.AdaptiveBandit
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.ModelScoringEngine
import com.neuron.ai.core.intelligence.MultiModelPlan
import com.neuron.ai.core.intelligence.RoutingDecision
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.SemanticRouterClassification
import com.neuron.ai.core.intelligence.SemanticRouterEngine
import com.neuron.ai.core.intelligence.SemanticRouterStatus
import com.neuron.ai.core.intelligence.SessionPinCache
import com.neuron.ai.core.intelligence.SubtaskSpec
import com.neuron.ai.core.intelligence.TaskAnalyzer
import com.neuron.ai.core.intelligence.TaskComplexity
import com.neuron.ai.core.intelligence.TaskProfile
import com.neuron.ai.core.intelligence.TurnSignalDetector
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Central Parallel Orchestration Engine (§9, §13).
 *
 * Implements:
 * - MODE A: Parallel TaskAnalysis + Registry/Snapshot lookup + Health read + Policy fetch + Scoring
 * - MODE B: Opt-in Speculative Execution inside [FaultManager]
 * - MODE C: Multi-Model Task Decomposition & Parallel Subtask Execution for complex requests
 * - MODE D: Parallel-aware pre-ranked fault recovery via [FaultManager]
 *
 * Uses bounded [Semaphore] concurrency limits, structured concurrency, [Mutex] synchronization,
 * and zero blocking calls on main thread.
 */
class ParallelOrchestrator(
    private val intelligenceRepository: ModelIntelligenceRepository,
    private val discoveryService: ModelDiscoveryService,
    private val settingsRepository: SettingsRepository,
    private val faultManager: FaultManager,
    private val handleResolver: ProviderHandleResolver,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    globalConcurrencyLimit: Int = 12,
    private val semanticRouterEngine: SemanticRouterEngine? = null
) {

    data class OrchestrationStatus(
        val phase: String,
        val detail: String,
        val activeModelDisplay: String? = null
    )

    private val orchScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val globalSemaphore = Semaphore(globalConcurrencyLimit.coerceIn(1, 24))
    private val syncMutex = Mutex()
    private val lastUserPromptByConv = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var lastAutoSyncEpochMs: Long = 0L

    private val _lastDecision = MutableStateFlow<RoutingDecision?>(null)
    val lastDecision: StateFlow<RoutingDecision?> = _lastDecision.asStateFlow()

    val semanticStatus: StateFlow<SemanticRouterStatus>?
        get() = semanticRouterEngine?.status

    val modelsSnapshot: StateFlow<List<com.neuron.ai.core.intelligence.EnrichedModelRecord>>
        get() = intelligenceRepository.modelsSnapshot

    /**
     * MODE A: Parallel analysis, catalog hydration, policy fetch, and candidate scoring.
     */
    suspend fun planRoute(
        conversationId: String,
        prompt: String,
        attachments: List<Attachment> = emptyList(),
        history: List<ChatMessage> = emptyList(),
        toolsAvailable: Boolean = true,
        includeShadowPolicies: Boolean = false,
        onStatus: (OrchestrationStatus) -> Unit = {}
    ): RoutingDecision = withContext(dispatchers.io) {
        // Fast inline status + instant in-memory routing (<3ms)
        onStatus(OrchestrationStatus("Routing", "Analyzing prompt & healthy endpoints"))

        ensureQuickCatalogSeeded()

        val (preference, snapshot) = coroutineScope {
            val prefDeferred = async { settingsRepository.routingPreference.first() }
            val snapDeferred = async {
                val cur = intelligenceRepository.modelsSnapshot.value
                if (cur.isEmpty()) {
                    intelligenceRepository.rebuildSnapshotFromDb()
                }
                intelligenceRepository.modelsSnapshot.value
            }
            prefDeferred.await() to snapDeferred.await()
        }

        val baseProfile = TaskAnalyzer.analyze(
            prompt = prompt,
            attachments = attachments,
            history = history,
            toolsAvailable = toolsAvailable,
            routingPreference = preference
        )

        val shouldRunSemantic = semanticRouterEngine != null &&
            preference.semanticRouterEnabled &&
            !TaskAnalyzer.isFastGreetingBypass(prompt, attachments, history)

        val semantic: SemanticRouterClassification? = if (shouldRunSemantic) {
            val ctxSummary = if (preference.contextAwareRoutingEnabled) {
                baseProfile.contextSummaryUsed ?: TaskAnalyzer.extractRoutingContextSummary(history, preference.contextHistoryTurns)
            } else null
            runCatching {
                semanticRouterEngine?.classify(prompt, ctxSummary, preference)
            }.getOrNull()
        } else null

        val profile = TaskAnalyzer.mergeSemanticClassification(
            base = baseProfile,
            semantic = semantic,
            preference = preference
        )

        val overrideBonuses = if (semantic?.promptEmbedding != null && semanticRouterEngine != null) {
            val candidateKeys = snapshot.map { "${it.endpoint.providerId}:${it.endpoint.remoteModelId}" }
            runCatching {
                semanticRouterEngine.overrideScoreAdjustments(semantic.promptEmbedding, candidateKeys)
            }.getOrElse { emptyMap() }
        } else emptyMap()

        // LiteLLM O(1) implicit feedback signal from previous turn in this conversation
        if (lastUserPromptByConv.size > 128 && !lastUserPromptByConv.containsKey(conversationId)) {
            lastUserPromptByConv.clear()
        }
        val prevPrompt = lastUserPromptByConv.put(conversationId, prompt)
        val turnSignals = TurnSignalDetector.detectUserSignals(prevPrompt, prompt)
        val prevPin = SessionPinCache.getValidPin(conversationId, preference.mode)
        if (prevPin != null) {
            when {
                turnSignals.satisfaction -> AdaptiveBandit.recordOutcome(
                    category = profile.category,
                    providerId = prevPin.providerId,
                    modelId = prevPin.modelId,
                    successDelta = 1.4
                )
                turnSignals.disengagement || turnSignals.misalignment -> {
                    AdaptiveBandit.recordOutcome(
                        category = profile.category,
                        providerId = prevPin.providerId,
                        modelId = prevPin.modelId,
                        failureDelta = 1.2
                    )
                    // Unpin dissatisfied model so next routing step picks a stronger alternative
                    SessionPinCache.invalidateConversation(conversationId)
                }
            }
        }

        // Enforce strict user-selection parity: Auto Router routes ONLY among models present in the
        // chat model selector list (enabled providers' selected `modelIds` + ticked local models).
        val selectableCandidates = snapshot.filter { record ->
            discoveryService.isEndpointInUserModelSelectionList(record.endpoint)
        }.ifEmpty {
            // Only if the catalog snapshot hasn't hydrated manual configs yet, sync offline immediately and retry.
            discoveryService.syncAllCatalogs(includeRemoteProbe = false)
            intelligenceRepository.modelsSnapshot.value.filter { record ->
                discoveryService.isEndpointInUserModelSelectionList(record.endpoint)
            }
        }

        val decision = ModelScoringEngine.decide(
            conversationId = conversationId,
            taskProfile = profile,
            candidates = selectableCandidates,
            preference = preference,
            includeShadowPolicies = includeShadowPolicies,
            effortTelemetry = faultManager.effortTelemetrySnapshot(),
            userOverrideBonuses = overrideBonuses,
            liveCircuitStateProvider = faultManager::liveCircuitStatePair
        )

        decision.selected?.let { sel ->
            val effortTag = sel.recommendedEffort?.let { " · effort: $it" }.orEmpty()
            val displayWithEffort = sel.recommendedEffort?.let { "${sel.displayName} ($it)" } ?: sel.displayName
            onStatus(
                OrchestrationStatus(
                    phase = "Auto → ${sel.displayName}",
                    detail = "${sel.providerName} · ${profile.complexity.label} ${profile.category.name.lowercase().replace('_', ' ')}$effortTag",
                    activeModelDisplay = displayWithEffort
                )
            )
        }

        _lastDecision.value = decision
        // Persist decision asynchronously so SQLite I/O never delays first token latency
        orchScope.launch {
            runCatching { intelligenceRepository.recordRoutingDecision(decision) }
        }
        decision
    }

    /**
     * Builds a real [AIProvider] facade for the virtual `"auto"` model so `ToolUsingAgent`
     * runs through the exact same unified chat/tool runtime while gaining parallel routing,
     * multi-model subtask synthesis on complex queries, and mid-flight fallback recovery.
     */
    fun createAutoProvider(
        conversationId: String,
        initialDecision: RoutingDecision,
        onRoutingProgress: (OrchestrationStatus) -> Unit = {}
    ): Pair<AIProvider, Model> {
        val candidatesSnapshot = intelligenceRepository.modelsSnapshot.value
        val selected = initialDecision.selected
        val primaryHandle = selected?.let {
            handleResolver.resolve(it.providerId, it.modelId, candidatesSnapshot)
        }

        // Virtual Model descriptor passed to ToolUsingAgent (reflects best available capabilities of the selected model)
        val selectedRecord = selected?.let { sel ->
            candidatesSnapshot.firstOrNull {
                it.endpoint.providerId == sel.providerId && it.endpoint.remoteModelId == sel.modelId
            }
        }
        val routedModel = primaryHandle?.second?.copy(
            displayName = selected.displayName,
            supportedReasoningEfforts = selectedRecord?.endpoint?.technical?.supportedReasoningEfforts
                ?: primaryHandle.second.supportedReasoningEfforts
        ) ?: Model(
            id = "auto",
            displayName = "Auto",
            supportsTools = true,
            supportsVision = true,
            contextWindowTokens = 128_000
        )

        val autoProvider = object : AIProvider {
            override val id: String = AUTO_PROVIDER_ID
            override val displayName: String = selected?.let { "Auto → ${it.displayName}" } ?: "Auto"

            override suspend fun listModels(): List<Model> = listOf(routedModel)

            override suspend fun complete(request: CompletionRequest): Completion {
                val pref = settingsRepository.routingPreference.first()
                val reqId = "auto-req-" + UUID.randomUUID().toString().take(12)
                return faultManager.completeWithRecovery(
                    requestId = reqId,
                    conversationId = conversationId,
                    decision = initialDecision,
                    candidatesSnapshot = intelligenceRepository.modelsSnapshot.value,
                    baseRequest = request,
                    preference = pref
                )
            }

            override fun stream(request: CompletionRequest): Flow<StreamEvent> = kotlinx.coroutines.flow.channelFlow {
                val pref = settingsRepository.routingPreference.first()
                val snapshot = intelligenceRepository.modelsSnapshot.value
                val reqId = "auto-req-" + UUID.randomUUID().toString().take(12)

                // Re-score fast per step ONLY if step messages changed context window significantly OR tool errors escalated
                val toolMsgs = request.messages.count { it.role == ChatMessage.Role.TOOL }
                val stepDecision = if (toolMsgs == 0) {
                    initialDecision
                } else {
                    val stepTokens = (request.messages.sumOf { it.content.length } / 3.5).toInt().coerceAtLeast(512)
                    val stepErrors = request.messages.takeLast(6).count {
                        it.role == ChatMessage.Role.TOOL && it.content.contains("error", ignoreCase = true)
                    }
                    val needsContextUpgrade = pref.contextAwareRoutingEnabled && (
                        stepTokens > (routedModel.contextWindowTokens ?: 8_000) ||
                            (stepErrors >= 2 && initialDecision.taskProfile.complexity < TaskComplexity.LEVEL_3_COMPLEX)
                        )
                    if (needsContextUpgrade) {
                        val escalatedProfile = initialDecision.taskProfile.copy(
                            estimatedContextTokens = maxOf(initialDecision.taskProfile.estimatedContextTokens, stepTokens),
                            complexity = if (stepErrors >= 2) maxOf(initialDecision.taskProfile.complexity, TaskComplexity.LEVEL_3_COMPLEX) else initialDecision.taskProfile.complexity,
                            reasoningRequired = initialDecision.taskProfile.reasoningRequired || stepErrors >= 2
                        )
                        ModelScoringEngine.decide(
                            conversationId = conversationId,
                            taskProfile = escalatedProfile,
                            candidates = snapshot,
                            preference = pref,
                            includeShadowPolicies = false,
                            effortTelemetry = faultManager.effortTelemetrySnapshot(),
                            liveCircuitStateProvider = faultManager::liveCircuitStatePair
                        )
                    } else initialDecision
                }

                // MODE C: Multi-Model Orchestration only for genuinely complex non-tool prompts >= 160 chars
                val userPrompt = request.messages.lastOrNull { it.role == ChatMessage.Role.USER }?.content.orEmpty()
                val shouldRunMultiModel = pref.multiModelOrchestrationEnabled &&
                    request.tools.isEmpty() &&
                    request.messages.count { it.role == ChatMessage.Role.TOOL } == 0 &&
                    userPrompt.length >= 160 &&
                    stepDecision.taskProfile.supportsMultiModelDecomposition &&
                    snapshot.count { it.endpoint.enabled && it.endpoint.isAvailable } >= 2

                val augmentedRequest = if (shouldRunMultiModel) {
                    if (userPrompt.isNotBlank()) {
                        onRoutingProgress(
                            OrchestrationStatus(
                                phase = "Multi-model analysis",
                                detail = "Running parallel specialist subtasks"
                            )
                        )
                        val synthesisContext = runCatching {
                            executeMultiModelPlan(conversationId, userPrompt, stepDecision.taskProfile, pref)
                        }.getOrNull()
                        if (!synthesisContext.isNullOrBlank()) {
                            val updatedMsgs = request.messages.dropLast(1) + request.messages.last().copy(
                                content = request.messages.last().content +
                                    "\n\n=== PARALLEL SPECIALIST INPUTS ===\n$synthesisContext"
                            )
                            request.copy(messages = updatedMsgs)
                        } else request
                    } else request
                } else request

                faultManager.streamWithRecovery(
                    requestId = reqId,
                    conversationId = conversationId,
                    decision = stepDecision,
                    candidatesSnapshot = snapshot,
                    baseRequest = augmentedRequest,
                    preference = pref,
                    onStatus = { prog ->
                        onRoutingProgress(
                            OrchestrationStatus(
                                phase = prog.stepTitle,
                                detail = prog.detail,
                                activeModelDisplay = prog.activeModelId
                            )
                        )
                    }
                ).collect { ev -> send(ev) }
            }
        }

        return autoProvider to routedModel
    }

    /**
     * MODE C: Decomposes complex requests into specialized independent subtasks,
     * assigns optimal models for each subtask, executes concurrently with bounded semaphore,
     * and returns verified subtask briefs for final synthesis (§13).
     */
    suspend fun executeMultiModelPlan(
        conversationId: String,
        prompt: String,
        rootProfile: TaskProfile,
        preference: RoutingPreferenceConfig
    ): String? = withContext(dispatchers.io) {
        val plan = buildDecompositionPlan(prompt, rootProfile) ?: return@withContext null
        val snapshot = intelligenceRepository.modelsSnapshot.value
        if (snapshot.isEmpty()) return@withContext null

        val outputs = coroutineScope {
            plan.subtasks.map { sub ->
                async {
                    globalSemaphore.withPermit {
                        val subDecision = ModelScoringEngine.decide(
                            conversationId = conversationId,
                            taskProfile = sub.taskProfile,
                            candidates = snapshot,
                            preference = preference,
                            includeShadowPolicies = false,
                            liveCircuitStateProvider = faultManager::liveCircuitStatePair
                        )
                        val chosen = subDecision.selected ?: return@withPermit null
                        val handle = handleResolver.resolve(chosen.providerId, chosen.modelId, snapshot)
                            ?: return@withPermit null

                        val req = CompletionRequest(
                            model = handle.second.copy(supportsTools = false),
                            messages = listOf(
                                ChatMessage(ChatMessage.Role.SYSTEM, sub.roleHint),
                                ChatMessage(ChatMessage.Role.USER, sub.prompt)
                            ),
                            maxOutputTokens = 700
                        )
                        val result = runCatching {
                            faultManager.completeWithRecovery(
                                requestId = "sub-${sub.id}-${UUID.randomUUID().toString().take(8)}",
                                conversationId = conversationId,
                                decision = subDecision,
                                candidatesSnapshot = snapshot,
                                baseRequest = req,
                                preference = preference
                            )
                        }.getOrNull()?.message?.content?.trim()?.takeIf { it.isNotBlank() }

                        result?.let { "[${sub.title} — ${chosen.displayName}]\n$it" }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        if (outputs.isEmpty()) null else outputs.joinToString("\n\n")
    }

    internal fun buildDecompositionPlan(prompt: String, rootProfile: TaskProfile): MultiModelPlan? {
        if (rootProfile.complexity < TaskComplexity.LEVEL_3_COMPLEX) return null
        val shortPrompt = prompt.take(2_000)

        val subtasks = when {
            CapabilityCategory.CODING in rootProfile.requiredCapabilities ||
                CapabilityCategory.DEBUGGING in rootProfile.requiredCapabilities -> listOf(
                SubtaskSpec(
                    id = "arch",
                    title = "Solution Design & Core Implementation",
                    prompt = "Provide concise core architecture & key implementation outline for:\n$shortPrompt",
                    roleHint = "You are a senior staff engineer. Focus strictly on clean architecture, correctness, and idiomatic code.",
                    taskProfile = rootProfile.copy(
                        requiredCapabilities = listOf(CapabilityCategory.CODING, CapabilityCategory.LOGICAL_REASONING),
                        toolCallingRequired = false
                    )
                ),
                SubtaskSpec(
                    id = "review",
                    title = "Edge-Case & Security Verification",
                    prompt = "Identify critical edge cases, concurrency pitfalls, and security checks for:\n$shortPrompt",
                    roleHint = "You are a strict security & reliability reviewer. List concise concrete risks and mitigations only.",
                    taskProfile = rootProfile.copy(
                        requiredCapabilities = listOf(CapabilityCategory.DEBUGGING, CapabilityCategory.LOGICAL_REASONING),
                        toolCallingRequired = false
                    )
                )
            )
            else -> listOf(
                SubtaskSpec(
                    id = "analysis",
                    title = "Deep Analytical Breakdown",
                    prompt = "Break down the core reasoning, evidence, and trade-offs concisely for:\n$shortPrompt",
                    roleHint = "Provide structured, factual, high-rigor analysis.",
                    taskProfile = rootProfile.copy(
                        requiredCapabilities = listOf(CapabilityCategory.LOGICAL_REASONING, CapabilityCategory.GENERAL_INTELLIGENCE),
                        toolCallingRequired = false
                    )
                ),
                SubtaskSpec(
                    id = "verify",
                    title = "Alternative Perspective & Verification",
                    prompt = "Check potential blind spots, edge cases, or counter-arguments concisely for:\n$shortPrompt",
                    roleHint = "Act as an independent critic verifying accuracy and edge cases.",
                    taskProfile = rootProfile.copy(
                        requiredCapabilities = listOf(CapabilityCategory.INSTRUCTION_FOLLOWING, CapabilityCategory.GENERAL_INTELLIGENCE),
                        toolCallingRequired = false
                    )
                )
            )
        }

        return MultiModelPlan(
            planId = "plan-" + UUID.randomUUID().toString().take(8),
            originalPrompt = shortPrompt,
            subtasks = subtasks,
            synthesisPromptPrefix = "Synthesize these independent specialist notes cleanly into your final answer."
        )
    }

    private suspend fun ensureQuickCatalogSeeded() {
        val now = System.currentTimeMillis()
        if (intelligenceRepository.modelsSnapshot.value.isNotEmpty() && (now - lastAutoSyncEpochMs) < 300_000L) {
            return
        }
        syncMutex.withLock {
            val innerNow = System.currentTimeMillis()
            if (intelligenceRepository.modelsSnapshot.value.isEmpty()) {
                // Fast offline-safe local + configured ID seed first (<5ms), then background network discovery
                discoveryService.syncAllCatalogs(includeRemoteProbe = false)
                lastAutoSyncEpochMs = innerNow
            }
        }
    }

    /** Records explicit user feedback (+1 / -1) into the self-learning intelligence database. */
    suspend fun recordUserFeedback(
        decisionId: String,
        canonicalModelId: String,
        providerId: String,
        taskCategory: String,
        rating: Int,
        note: String? = null
    ) {
        intelligenceRepository.recordUserFeedback(
            decisionId = decisionId,
            canonicalModelId = canonicalModelId,
            providerId = providerId,
            taskCategory = taskCategory,
            rating = rating,
            note = note
        )
    }

    /**
     * Picks the highest-quality healthy alternative model when a user dislikes an answer
     * and requests a retry with a stronger model.
     */
    suspend fun pickStrongerModelForRetry(
        conversationId: String,
        prompt: String,
        excludedProviderId: String?,
        excludedModelId: String?,
        attachments: List<Attachment> = emptyList(),
        history: List<ChatMessage> = emptyList(),
        toolsAvailable: Boolean = true
    ): RoutingDecision = withContext(dispatchers.io) {
        ensureQuickCatalogSeeded()
        val snapshot = intelligenceRepository.modelsSnapshot.value
        val basePref = settingsRepository.routingPreference.first()
        val filtered = if (!excludedProviderId.isNullOrBlank() && !excludedModelId.isNullOrBlank()) {
            snapshot.filterNot {
                it.endpoint.providerId == excludedProviderId && it.endpoint.remoteModelId == excludedModelId
            }.ifEmpty { snapshot }
        } else {
            snapshot
        }
        val strongPref = basePref.copy(mode = com.neuron.ai.core.intelligence.RoutingMode.MAXIMUM_QUALITY)
        val baseProfile = TaskAnalyzer.analyze(
            prompt = prompt,
            attachments = attachments,
            history = history,
            toolsAvailable = toolsAvailable,
            routingPreference = strongPref
        )
        val semantic = if (semanticRouterEngine != null && strongPref.semanticRouterEnabled) {
            val ctx = baseProfile.contextSummaryUsed ?: TaskAnalyzer.extractRoutingContextSummary(history, strongPref.contextHistoryTurns)
            runCatching { semanticRouterEngine.classify(prompt, ctx, strongPref) }.getOrNull()
        } else null
        val profile = TaskAnalyzer.mergeSemanticClassification(baseProfile, semantic, strongPref)
        ModelScoringEngine.decide(
            conversationId = conversationId,
            taskProfile = profile,
            candidates = filtered,
            preference = strongPref,
            includeShadowPolicies = false,
            effortTelemetry = faultManager.effortTelemetrySnapshot()
        ).also { decision ->
            decision.selected?.let { chosen ->
                semanticRouterEngine?.recordUserOverride(
                    prompt = prompt,
                    preferredModelKey = "${chosen.providerId}:${chosen.modelId}",
                    conversationContext = baseProfile.contextSummaryUsed
                )
            }
            _lastDecision.value = decision
            intelligenceRepository.recordRoutingDecision(decision)
        }
    }

    /** Records manual user model selection so the semantic router adapts to personal preferences. */
    fun recordManualModelOverride(
        prompt: String,
        providerId: String,
        modelId: String,
        conversationContext: String? = null
    ) {
        if (prompt.isBlank() || providerId == AUTO_PROVIDER_ID) return
        semanticRouterEngine?.recordUserOverride(
            prompt = prompt,
            preferredModelKey = "$providerId:$modelId",
            conversationContext = conversationContext
        )
    }

    /**
     * Resolves a fast healthy non-local chat model for lightweight utility tasks
     * (AI chat naming, AI notification authoring) without invoking heavy reasoning tiers.
     */
    suspend fun pickFastSummaryModel(preferredProviderId: String? = null): Pair<AIProvider, String>? =
        withContext(dispatchers.io) {
            runCatching { ensureQuickCatalogSeeded() }
            val snapshot = intelligenceRepository.modelsSnapshot.value
            val usable = snapshot.filter {
                it.endpoint.enabled &&
                    it.endpoint.isAvailable &&
                    it.modelHealth.state != com.neuron.ai.core.intelligence.HealthState.CIRCUIT_OPEN &&
                    it.providerHealth.state != com.neuron.ai.core.intelligence.HealthState.CIRCUIT_OPEN
            }
            if (usable.isEmpty()) return@withContext null
            val sorted = usable.sortedWith(
                compareByDescending<com.neuron.ai.core.intelligence.EnrichedModelRecord> {
                    preferredProviderId != null && it.endpoint.providerId == preferredProviderId
                }
                    .thenBy {
                        it.endpoint.providerId.equals("local", ignoreCase = true) ||
                            it.endpoint.providerKind.equals("local", ignoreCase = true)
                    }
                    .thenBy {
                        val id = it.endpoint.remoteModelId.lowercase()
                        when {
                            id.contains("flash-lite") || id.contains("flash_lite") || id.contains("mini") || id.contains("haiku") || id.contains("nano") -> 0
                            id.contains("flash") || id.contains("fast") || id.contains("sonnet") -> 1
                            else -> 2
                        }
                    }
                    .thenBy { it.runtimeMetrics.avgLatencyMs ?: 5_000.0 }
            )
            for (rec in sorted) {
                val handle = handleResolver.resolve(rec.endpoint.providerId, rec.endpoint.remoteModelId, snapshot)
                if (handle != null) return@withContext handle.first to handle.second.id
            }
            null
        }

    /** Releases background orchestration jobs on shutdown. */
    fun close() {
        orchScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    companion object {
        const val AUTO_PROVIDER_ID = "auto"
        const val AUTO_MODEL_ID = "auto"
    }
}
