package com.neuron.ai.data.intelligence

import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.intelligence.AdaptiveBandit
import com.neuron.ai.core.intelligence.CandidateScoreBreakdown
import com.neuron.ai.core.intelligence.CircuitBreakerRegistry
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.FaultClassifier
import com.neuron.ai.core.intelligence.HeuristicResponseVerifier
import com.neuron.ai.core.intelligence.OutputFormat
import com.neuron.ai.core.intelligence.RetryPolicyConfig
import com.neuron.ai.core.intelligence.RoutingDecision
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.TaskCategory
import com.neuron.ai.core.intelligence.TaskComplexity
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.data.db.RecoveryEventEntity
import com.neuron.ai.data.db.RequestExecutionStateEntity
import com.neuron.ai.data.local.LocalAiProvider
import com.neuron.ai.data.provider.ModelCapabilities
import com.neuron.ai.data.provider.ProviderRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** Resolves live [AIProvider] + [Model] handles from a routed candidate. */
fun interface ProviderHandleResolver {
    fun resolve(providerId: String, modelId: String, candidates: List<EnrichedModelRecord>): Pair<AIProvider, Model>?
}

class DefaultProviderHandleResolver(
    private val providerRepository: ProviderRepository,
    private val localAiProvider: LocalAiProvider?
) : ProviderHandleResolver {
    override fun resolve(
        providerId: String,
        modelId: String,
        candidates: List<EnrichedModelRecord>
    ): Pair<AIProvider, Model>? {
        val meta = candidates.firstOrNull {
            it.endpoint.providerId == providerId && it.endpoint.remoteModelId == modelId
        }?.endpoint
        if (providerId == "local") {
            val lp = localAiProvider ?: return null
            val model = Model(
                id = modelId,
                displayName = meta?.remoteModelId ?: modelId,
                supportsTools = meta?.technical?.supportsTools ?: false,
                supportsVision = meta?.technical?.supportsVision ?: false,
                contextWindowTokens = meta?.technical?.contextWindowTokens ?: 4096
            )
            return lp to model
        }
        val cfg = providerRepository.config(providerId) ?: return null
        if (!cfg.enabled) return null
        val prov = providerRepository.provider(providerId) ?: return null
        val model = Model(
            id = modelId,
            displayName = meta?.remoteModelId ?: modelId,
            supportsTools = meta?.technical?.supportsTools ?: ModelCapabilities.estimateTools(modelId, cfg.toolsEnabled),
            supportsVision = meta?.technical?.supportsVision ?: ModelCapabilities.estimateVision(modelId, cfg.visionEnabled),
            contextWindowTokens = meta?.technical?.contextWindowTokens ?: ModelCapabilities.estimateContextWindow(modelId)
        )
        return prov to model
    }
}

/**
 * Low-Latency Fault-Tolerant Execution & Hedged Parallel Recovery Engine (§11).
 *
 * Key guarantees:
 * - Pre-first-token timeout watchdog (`9s`) so hung provider sockets NEVER stall 60-300s
 * - Parallel hedged backup launch (`1.8s` delay when primary is silent and diverse fallback exists)
 *   or eager 0ms parallel race when [RoutingPreferenceConfig.speculativeExecutionEnabled] is true
 * - Zero-delay failover when diverse healthy fallback candidates exist
 * - Partial-stream non-corruption guard + `requestId` idempotency tracking
 */
class FaultManager(
    private val handleResolver: ProviderHandleResolver,
    private val healthMonitor: ProviderHealthMonitor,
    private val intelligenceRepository: ModelIntelligenceRepository,
    private val circuitBreakers: CircuitBreakerRegistry,
    private val retryPolicy: RetryPolicyConfig = RetryPolicyConfig(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    data class RecoveryProgress(
        val stepTitle: String,
        val detail: String,
        val activeProviderId: String,
        val activeModelId: String
    )

    fun streamWithRecovery(
        requestId: String,
        conversationId: String,
        decision: RoutingDecision,
        candidatesSnapshot: List<EnrichedModelRecord>,
        baseRequest: CompletionRequest,
        preference: RoutingPreferenceConfig,
        onStatus: (RecoveryProgress) -> Unit = {}
    ): Flow<StreamEvent> = channelFlow {
        val rankedChain = orderWithProviderDiversity(
            primary = decision.selected,
            fallbacks = decision.fallbackQueue
        ).filter { cand ->
            val pKey = healthMonitor.providerCircuitKey(cand.providerId)
            val mKey = healthMonitor.modelCircuitKey(cand.providerId, cand.modelId)
            circuitBreakers.allowRequest(pKey) && circuitBreakers.allowRequest(mKey)
        }

        if (rankedChain.isEmpty()) {
            send(
                StreamEvent.Failed(
                    NeuronError.Provider(
                        "No healthy model eligible for Auto routing. ${decision.summaryReason}"
                    )
                )
            )
            return@channelFlow
        }

        val existingExec = intelligenceRepository.getExecutionState(requestId)
        if (existingExec != null && existingExec.executionState == "COMPLETED") {
            send(StreamEvent.Failed(NeuronError.Provider("Duplicate execution prevented for completed request $requestId.")))
            return@channelFlow
        }

        val nowStart = System.currentTimeMillis()
        val fallbackHistory = mutableListOf<String>()
        var totalRetries = 0

        intelligenceRepository.upsertExecutionState(
            RequestExecutionStateEntity(
                requestId = requestId,
                conversationId = conversationId,
                currentProviderId = rankedChain.first().providerId,
                currentModelId = rankedChain.first().modelId,
                executionState = "RUNNING",
                retryCount = 0,
                fallbackCount = 0,
                partialResponseChars = 0,
                providerMayHaveProcessed = false,
                fallbackHistoryJson = "[]",
                startedAtEpochMs = nowStart,
                updatedAtEpochMs = nowStart
            )
        )

        var lastError: NeuronError? = null

        val hasExecutedTools = baseRequest.messages.any { it.role == ChatMessage.Role.TOOL }
        val diverseBackup = rankedChain.drop(1).firstOrNull { it.providerId != rankedChain.first().providerId }
        val canRaceParallel = !hasExecutedTools && diverseBackup != null && rankedChain.size >= 2

        val hedgeDelayMs: Long? = when {
            !canRaceParallel -> null
            preference.speculativeExecutionEnabled -> when {
                preference.mode == RoutingMode.FASTEST ||
                    decision.taskProfile.complexity == TaskComplexity.LEVEL_1_SIMPLE -> 0L
                else -> 250L
            }
            else -> when {
                preference.mode == RoutingMode.FASTEST ||
                    decision.taskProfile.complexity == TaskComplexity.LEVEL_1_SIMPLE -> 1_200L
                decision.taskProfile.complexity == TaskComplexity.LEVEL_2_MEDIUM -> 2_400L
                else -> 3_600L
            }
        }

        if (hedgeDelayMs != null && diverseBackup != null) {
            val terminalHandled = tryDualParallelStream(
                requestId = requestId,
                conversationId = conversationId,
                first = rankedChain[0],
                second = diverseBackup,
                hedgeDelayMs = hedgeDelayMs,
                candidatesSnapshot = candidatesSnapshot,
                baseRequest = baseRequest,
                taskCategory = decision.taskProfile.category,
                onStatus = onStatus,
                emitEvent = { ev -> send(ev) },
                onDualError = { err -> lastError = err }
            )
            if (terminalHandled) {
                return@channelFlow
            }
        }

        // Diverse multi-provider sequential recovery over up to 6 candidates if dual parallel did not terminate
        val remainingChain = if (hedgeDelayMs != null && diverseBackup != null) {
            val triedIds = setOf(
                rankedChain[0].providerId + "::" + rankedChain[0].modelId,
                "${diverseBackup.providerId}::${diverseBackup.modelId}"
            )
            rankedChain.filterNot { "${it.providerId}::${it.modelId}" in triedIds }.take(6)
        } else {
            rankedChain.take(6)
        }

        for ((candIdx, candidate) in remainingChain.withIndex()) {
            val resolved = handleResolver.resolve(candidate.providerId, candidate.modelId, candidatesSnapshot)
                ?: continue
            val (provider, model) = resolved

            onStatus(
                RecoveryProgress(
                    stepTitle = if (candIdx > 0 || hedgeDelayMs != null) "Recovering" else "Running",
                    detail = "${candidate.displayName} (${candidate.providerName})",
                    activeProviderId = candidate.providerId,
                    activeModelId = candidate.modelId
                )
            )

            val hasMoreCandidates = candIdx < remainingChain.lastIndex
            var attempt = 0
            while (attempt <= retryPolicy.maxRetriesSameModel) {
                val attemptStart = System.currentTimeMillis()
                var ttftMs: Long? = null
                var emittedVisible = false
                var emittedPartialChars = 0
                var generatedOutputChars = 0
                var sawToolCall = false
                val responseSnippet = StringBuilder(384)
                var inputTok: Int? = null
                var outputTok: Int? = null
                var streamFailedError: NeuronError? = null
                var streamCompleted = false

                val effectiveEffort = candidate.recommendedEffort ?: baseRequest.reasoningEffort
                val reqForCandidate = baseRequest.copy(
                    model = model,
                    tools = if (model.supportsTools) baseRequest.tools else emptyList(),
                    reasoningEffort = effectiveEffort
                )

                val firstTokenTimeoutMs = if (candidate.isLocal) 45_000L else FIRST_TOKEN_TIMEOUT_MS
                try {
                    coroutineScope {
                        val streamJob = launch {
                            provider.stream(reqForCandidate).collect { event ->
                                when (event) {
                                    is StreamEvent.Delta -> {
                                        if (ttftMs == null && event.text.isNotEmpty()) {
                                            ttftMs = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                                        }
                                        if (event.text.isNotEmpty()) {
                                            emittedVisible = true
                                            emittedPartialChars += event.text.length
                                            generatedOutputChars += event.text.length
                                            if (responseSnippet.length < 384) {
                                                responseSnippet.append(event.text.take(384 - responseSnippet.length))
                                            }
                                        }
                                        send(event)
                                    }
                                    is StreamEvent.ReasoningDelta -> {
                                        if (ttftMs == null && event.text.isNotEmpty()) {
                                            ttftMs = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                                        }
                                        if (event.text.isNotEmpty()) {
                                            emittedVisible = true
                                            generatedOutputChars += event.text.length
                                        }
                                        send(event)
                                    }
                                    is StreamEvent.ToolCallPreparing -> {
                                        if (ttftMs == null) {
                                            ttftMs = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                                        }
                                        sawToolCall = true
                                        emittedVisible = true
                                        send(event)
                                    }
                                    is StreamEvent.ToolCallRequested -> {
                                        if (ttftMs == null) {
                                            ttftMs = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                                        }
                                        sawToolCall = true
                                        emittedVisible = true
                                        generatedOutputChars += event.toolId.length + event.argumentsJson.length + 12
                                        send(event)
                                    }
                                    is StreamEvent.Usage -> {
                                        event.inputTokens?.let { inputTok = maxOf(inputTok ?: 0, it) }
                                        event.outputTokens?.let { outputTok = maxOf(outputTok ?: 0, it) }
                                        send(event)
                                    }
                                    is StreamEvent.Completed -> streamCompleted = true
                                    is StreamEvent.Failed -> streamFailedError = event.error
                                }
                            }
                        }
                        val watchdog = launch {
                            delay(firstTokenTimeoutMs)
                            if (ttftMs == null && !emittedVisible && !sawToolCall && streamJob.isActive) {
                                streamFailedError = NeuronError.Provider(
                                    "First token timed out after ${firstTokenTimeoutMs}ms (${candidate.displayName})",
                                    providerId = candidate.providerId
                                )
                                streamJob.cancel()
                            }
                        }
                        streamJob.join()
                        watchdog.cancel()
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    streamFailedError = NeuronError.Provider(
                        t.message ?: "Provider stream failure",
                        providerId = candidate.providerId,
                        cause = t
                    )
                }

                val elapsed = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                if (streamFailedError == null && (emittedVisible || sawToolCall || streamCompleted)) {
                    val userPromptSnippet = baseRequest.messages.lastOrNull { it.role == ChatMessage.Role.USER }?.content.orEmpty()
                    val sanity = HeuristicResponseVerifier.verify(
                        prompt = userPromptSnippet,
                        responseText = responseSnippet.toString(),
                        expectJson = decision.taskProfile.outputFormat == OutputFormat.JSON,
                        hasToolCalls = sawToolCall
                    )
                    if (!sanity.accepted) {
                        AdaptiveBandit.recordOutcome(
                            category = decision.taskProfile.category,
                            providerId = candidate.providerId,
                            modelId = candidate.modelId,
                            isLocal = candidate.isLocal,
                            failureDelta = 1.4
                        )
                    }
                    healthMonitor.recordObservation(
                        requestId = requestId,
                        providerId = candidate.providerId,
                        modelId = candidate.modelId,
                        taskCategory = decision.taskProfile.category.name,
                        latencyMs = elapsed,
                        ttftMs = ttftMs,
                        inputTokens = inputTok,
                        outputTokens = outputTok,
                        estimatedCostUsd = estimateCost(candidatesSnapshot, candidate, inputTok, outputTok),
                        succeeded = true,
                        fallbackUsed = candIdx > 0 || hedgeDelayMs != null,
                        effortLevel = effectiveEffort,
                        generatedOutputChars = generatedOutputChars
                    )
                    if (candIdx > 0) {
                        val prev = remainingChain[candIdx - 1]
                        intelligenceRepository.recordRecoveryEvent(
                            RecoveryEventEntity(
                                id = "rec-${UUID.randomUUID().toString().take(10)}",
                                requestId = requestId,
                                fromProviderId = prev.providerId,
                                fromModelId = prev.modelId,
                                toProviderId = candidate.providerId,
                                toModelId = candidate.modelId,
                                errorCategory = lastError?.let { FaultClassifier.classify(it.message).category.name } ?: "TEMPORARY",
                                httpCode = lastError?.let { FaultClassifier.classify(it.message).httpCode },
                                actionTaken = "FALLBACK_SUCCEEDED",
                                recoveryDurationMs = System.currentTimeMillis() - nowStart,
                                succeeded = true,
                                detail = "Switched to ${candidate.displayName}",
                                timestampEpochMs = System.currentTimeMillis()
                            )
                        )
                    }
                    intelligenceRepository.upsertExecutionState(
                        RequestExecutionStateEntity(
                            requestId = requestId,
                            conversationId = conversationId,
                            currentProviderId = candidate.providerId,
                            currentModelId = candidate.modelId,
                            executionState = "COMPLETED",
                            retryCount = totalRetries,
                            fallbackCount = candIdx,
                            partialResponseChars = emittedPartialChars,
                            providerMayHaveProcessed = true,
                            fallbackHistoryJson = json.encodeToString(fallbackHistory),
                            startedAtEpochMs = nowStart,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                    send(StreamEvent.Completed)
                    return@channelFlow
                }

                val err = streamFailedError ?: NeuronError.Provider("Model returned empty stream", providerId = candidate.providerId)
                lastError = err
                val fault = FaultClassifier.classify(err.message, err.cause)

                healthMonitor.recordObservation(
                    requestId = requestId,
                    providerId = candidate.providerId,
                    modelId = candidate.modelId,
                    taskCategory = decision.taskProfile.category.name,
                    latencyMs = elapsed,
                    ttftMs = ttftMs,
                    inputTokens = inputTok,
                    outputTokens = outputTok,
                    estimatedCostUsd = null,
                    succeeded = false,
                    fallbackUsed = candIdx > 0,
                    fault = fault
                )

                if (emittedVisible || sawToolCall) {
                    intelligenceRepository.upsertExecutionState(
                        RequestExecutionStateEntity(
                            requestId = requestId,
                            conversationId = conversationId,
                            currentProviderId = candidate.providerId,
                            currentModelId = candidate.modelId,
                            executionState = "PARTIAL_FAILED",
                            retryCount = totalRetries,
                            fallbackCount = candIdx,
                            partialResponseChars = emittedPartialChars,
                            providerMayHaveProcessed = true,
                            fallbackHistoryJson = json.encodeToString(fallbackHistory),
                            startedAtEpochMs = nowStart,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                    send(
                        StreamEvent.Failed(
                            NeuronError.Provider(
                                "Stream interrupted after partial output from ${candidate.displayName}: ${err.message}",
                                providerId = candidate.providerId
                            )
                        )
                    )
                    return@channelFlow
                }

                // Zero-delay failover: if another healthy candidate is queued, switch immediately instead of sleeping
                if (!hasMoreCandidates && fault.isRetryableSameModel && attempt < retryPolicy.maxRetriesSameModel && fault.httpCode != 408) {
                    attempt++
                    totalRetries++
                    delay(retryPolicy.delayForAttempt(attempt - 1, fault))
                    continue
                }

                fallbackHistory += "${candidate.providerId}::${candidate.modelId} (${fault.category.name})"
                if (!fault.shouldFallbackToOtherCandidate) {
                    intelligenceRepository.recordRecoveryEvent(
                        RecoveryEventEntity(
                            id = "rec-${UUID.randomUUID().toString().take(10)}",
                            requestId = requestId,
                            fromProviderId = candidate.providerId,
                            fromModelId = candidate.modelId,
                            toProviderId = null,
                            toModelId = null,
                            errorCategory = fault.category.name,
                            httpCode = fault.httpCode,
                            actionTaken = "ABORT_NON_RETRYABLE",
                            recoveryDurationMs = System.currentTimeMillis() - nowStart,
                            succeeded = false,
                            detail = fault.userSummary,
                            timestampEpochMs = System.currentTimeMillis()
                        )
                    )
                    send(StreamEvent.Failed(err))
                    return@channelFlow
                }

                val nextCand = remainingChain.getOrNull(candIdx + 1)
                intelligenceRepository.recordRecoveryEvent(
                    RecoveryEventEntity(
                        id = "rec-${UUID.randomUUID().toString().take(10)}",
                        requestId = requestId,
                        fromProviderId = candidate.providerId,
                        fromModelId = candidate.modelId,
                        toProviderId = nextCand?.providerId,
                        toModelId = nextCand?.modelId,
                        errorCategory = fault.category.name,
                        httpCode = fault.httpCode,
                        actionTaken = if (nextCand != null) "SWITCH_FALLBACK" else "ALL_CANDIDATES_EXHAUSTED",
                        recoveryDurationMs = System.currentTimeMillis() - nowStart,
                        succeeded = false,
                        detail = fault.userSummary,
                        timestampEpochMs = System.currentTimeMillis()
                    )
                )
                break
            }
        }

        intelligenceRepository.upsertExecutionState(
            RequestExecutionStateEntity(
                requestId = requestId,
                conversationId = conversationId,
                currentProviderId = rankedChain.last().providerId,
                currentModelId = rankedChain.last().modelId,
                executionState = "FAILED",
                retryCount = totalRetries,
                fallbackCount = fallbackHistory.size,
                partialResponseChars = 0,
                providerMayHaveProcessed = false,
                fallbackHistoryJson = json.encodeToString(fallbackHistory),
                startedAtEpochMs = nowStart,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
        send(StreamEvent.Failed(lastError ?: NeuronError.Provider("All healthy candidates failed.")))
    }

    /**
     * Hedged Parallel / Speculative Dual Stream:
     * Starts candidate #1 at t=0, and launches candidate #2 (different provider) after [hedgeDelayMs]
     * if candidate #1 hasn't produced its first token yet (or at t=0 when speculative).
     * Cancels losing stream immediately on first token, and enforces [FIRST_TOKEN_TIMEOUT_MS] timeout.
     */
    private suspend fun tryDualParallelStream(
        requestId: String,
        conversationId: String,
        first: CandidateScoreBreakdown,
        second: CandidateScoreBreakdown,
        hedgeDelayMs: Long,
        candidatesSnapshot: List<EnrichedModelRecord>,
        baseRequest: CompletionRequest,
        taskCategory: TaskCategory,
        onStatus: (RecoveryProgress) -> Unit,
        emitEvent: suspend (StreamEvent) -> Unit,
        onDualError: (NeuronError) -> Unit = {}
    ): Boolean = coroutineScope {
        val h1 = handleResolver.resolve(first.providerId, first.modelId, candidatesSnapshot) ?: return@coroutineScope false
        val h2 = handleResolver.resolve(second.providerId, second.modelId, candidatesSnapshot) ?: return@coroutineScope false

        onStatus(
            RecoveryProgress(
                stepTitle = if (hedgeDelayMs == 0L) "Parallel race" else "Executing",
                detail = "${first.displayName} (backup: ${second.displayName})",
                activeProviderId = first.providerId,
                activeModelId = first.modelId
            )
        )

        val winnerEvents = Channel<Pair<Int, StreamEvent>>(Channel.UNLIMITED)
        val firstFailedEarly = CompletableDeferred<Unit>()
        val started = System.currentTimeMillis()
        var firstErrorRecorded: String? = null
        var firstErrorHttpCode: Int? = null
        var firstErrorCategory: String = "TEMPORARY"

        suspend fun runStream(idx: Int, cand: CandidateScoreBreakdown, handle: Pair<AIProvider, Model>, initialDelay: Long) {
            if (initialDelay > 0L) {
                withTimeoutOrNull(initialDelay) { firstFailedEarly.await() }
            }
            val req = baseRequest.copy(
                model = handle.second,
                tools = if (handle.second.supportsTools) baseRequest.tools else emptyList(),
                reasoningEffort = cand.recommendedEffort ?: baseRequest.reasoningEffort
            )
            var producedToken = false
            var terminatedWithEvent = false
            runCatching {
                handle.first.stream(req).collect { ev ->
                    if (ev is StreamEvent.Delta && ev.text.isNotEmpty()) producedToken = true
                    if (ev is StreamEvent.ReasoningDelta && ev.text.isNotEmpty()) producedToken = true
                    if (ev is StreamEvent.ToolCallPreparing) producedToken = true
                    if (ev is StreamEvent.ToolCallRequested) producedToken = true
                    if (ev is StreamEvent.Completed || ev is StreamEvent.Failed) terminatedWithEvent = true
                    if (idx == 0 && ev is StreamEvent.Failed && !producedToken) {
                        firstFailedEarly.complete(Unit)
                    }
                    winnerEvents.send(idx to ev)
                }
            }.onFailure { err ->
                if (err !is CancellationException) {
                    terminatedWithEvent = true
                    if (idx == 0 && !producedToken) firstFailedEarly.complete(Unit)
                    winnerEvents.send(idx to StreamEvent.Failed(NeuronError.Provider(err.message ?: "stream failed")))
                }
            }
            if (!terminatedWithEvent && !producedToken) {
                if (idx == 0) firstFailedEarly.complete(Unit)
                winnerEvents.send(idx to StreamEvent.Failed(NeuronError.Provider("Empty stream closed without output")))
            } else if (idx == 0 && !producedToken) {
                firstFailedEarly.complete(Unit)
            }
        }

        val j1 = launch { runStream(0, first, h1, 0L) }
        val j2 = launch { runStream(1, second, h2, hedgeDelayMs) }

        var chosenIdx: Int? = null
        var partialChars = 0
        var totalGeneratedChars = 0
        var partialFailureError: Pair<CandidateScoreBreakdown, NeuronError>? = null
        var failedCount = 0
        var sawCompleted = false
        var ttft: Long? = null
        var inTok: Int? = null
        var outTok: Int? = null
        val bufferedPreWinner = mutableListOf<Pair<Int, StreamEvent>>()

        val watchdog = launch {
            delay(FIRST_TOKEN_TIMEOUT_MS + hedgeDelayMs)
            if (chosenIdx == null) {
                winnerEvents.send(-1 to StreamEvent.Failed(NeuronError.Provider("Parallel candidates timed out")))
            }
        }

        try {
            while (failedCount < 2 && !sawCompleted) {
                val (idx, ev) = winnerEvents.receive()
                if (idx == -1) {
                    // Timeout watchdog fired before any candidate produced a token
                    val timeoutErr = (ev as? StreamEvent.Failed)?.error
                        ?: NeuronError.Provider("Parallel candidates timed out")
                    onDualError(timeoutErr)
                    val fault = FaultClassifier.classify(timeoutErr.message, timeoutErr.cause)
                    healthMonitor.recordObservation(
                        requestId = requestId,
                        providerId = first.providerId,
                        modelId = first.modelId,
                        taskCategory = taskCategory.name,
                        latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
                        ttftMs = null,
                        inputTokens = null,
                        outputTokens = null,
                        estimatedCostUsd = null,
                        succeeded = false,
                        fallbackUsed = false,
                        fault = fault
                    )
                    return@coroutineScope false
                }
                when (ev) {
                    is StreamEvent.Delta -> {
                        if (chosenIdx == null && ev.text.isNotEmpty()) {
                            chosenIdx = idx
                            ttft = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                            if (idx == 0) j2.cancel() else j1.cancel()
                            bufferedPreWinner.filter { it.first == idx }.forEach { buffered ->
                                when (val bev = buffered.second) {
                                    is StreamEvent.Delta -> {
                                        partialChars += bev.text.length
                                        totalGeneratedChars += bev.text.length
                                    }
                                    is StreamEvent.ReasoningDelta -> totalGeneratedChars += bev.text.length
                                    is StreamEvent.ToolCallRequested ->
                                        totalGeneratedChars += bev.toolId.length + bev.argumentsJson.length + 12
                                    else -> Unit
                                }
                                emitEvent(buffered.second)
                            }
                            bufferedPreWinner.clear()
                        }
                        if (chosenIdx == idx) {
                            partialChars += ev.text.length
                            totalGeneratedChars += ev.text.length
                            emitEvent(ev)
                        }
                    }
                    is StreamEvent.ReasoningDelta -> {
                        if (chosenIdx == null && ev.text.isNotEmpty()) {
                            chosenIdx = idx
                            ttft = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                            if (idx == 0) j2.cancel() else j1.cancel()
                            bufferedPreWinner.filter { it.first == idx }.forEach { buffered ->
                                when (val bev = buffered.second) {
                                    is StreamEvent.Delta -> {
                                        partialChars += bev.text.length
                                        totalGeneratedChars += bev.text.length
                                    }
                                    is StreamEvent.ReasoningDelta -> totalGeneratedChars += bev.text.length
                                    is StreamEvent.ToolCallRequested ->
                                        totalGeneratedChars += bev.toolId.length + bev.argumentsJson.length + 12
                                    else -> Unit
                                }
                                emitEvent(buffered.second)
                            }
                            bufferedPreWinner.clear()
                        }
                        if (chosenIdx == idx) {
                            totalGeneratedChars += ev.text.length
                            emitEvent(ev)
                        }
                    }
                    is StreamEvent.ToolCallPreparing -> {
                        if (chosenIdx == null) {
                            chosenIdx = idx
                            ttft = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                            if (idx == 0) j2.cancel() else j1.cancel()
                            bufferedPreWinner.filter { it.first == idx }.forEach { buffered ->
                                when (val bev = buffered.second) {
                                    is StreamEvent.Delta -> {
                                        partialChars += bev.text.length
                                        totalGeneratedChars += bev.text.length
                                    }
                                    is StreamEvent.ReasoningDelta -> totalGeneratedChars += bev.text.length
                                    is StreamEvent.ToolCallRequested ->
                                        totalGeneratedChars += bev.toolId.length + bev.argumentsJson.length + 12
                                    else -> Unit
                                }
                                emitEvent(buffered.second)
                            }
                            bufferedPreWinner.clear()
                        }
                        if (chosenIdx == idx) {
                            emitEvent(ev)
                        }
                    }
                    is StreamEvent.ToolCallRequested -> {
                        if (chosenIdx == null) {
                            chosenIdx = idx
                            ttft = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                            if (idx == 0) j2.cancel() else j1.cancel()
                            bufferedPreWinner.filter { it.first == idx }.forEach { buffered ->
                                when (val bev = buffered.second) {
                                    is StreamEvent.Delta -> {
                                        partialChars += bev.text.length
                                        totalGeneratedChars += bev.text.length
                                    }
                                    is StreamEvent.ReasoningDelta -> totalGeneratedChars += bev.text.length
                                    is StreamEvent.ToolCallRequested ->
                                        totalGeneratedChars += bev.toolId.length + bev.argumentsJson.length + 12
                                    else -> Unit
                                }
                                emitEvent(buffered.second)
                            }
                            bufferedPreWinner.clear()
                        }
                        if (chosenIdx == idx) {
                            totalGeneratedChars += ev.toolId.length + ev.argumentsJson.length + 12
                            emitEvent(ev)
                        }
                    }
                    is StreamEvent.Usage -> {
                        if (chosenIdx == idx) {
                            ev.inputTokens?.let { inTok = maxOf(inTok ?: 0, it) }
                            ev.outputTokens?.let { outTok = maxOf(outTok ?: 0, it) }
                            emitEvent(ev)
                        } else if (chosenIdx == null) {
                            bufferedPreWinner += (idx to ev)
                        }
                    }
                    is StreamEvent.Completed -> {
                        if (chosenIdx == idx) {
                            sawCompleted = true
                            emitEvent(ev)
                        } else if (chosenIdx == null) {
                            // Stream completed with zero visible tokens
                            val cand = if (idx == 0) first else second
                            healthMonitor.recordObservation(
                                requestId = requestId,
                                providerId = cand.providerId,
                                modelId = cand.modelId,
                                taskCategory = taskCategory.name,
                                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
                                ttftMs = null,
                                inputTokens = null,
                                outputTokens = null,
                                estimatedCostUsd = null,
                                succeeded = false,
                                fallbackUsed = idx == 1,
                                fault = FaultClassifier.classify("Empty stream returned")
                            )
                            failedCount++
                        }
                    }
                    is StreamEvent.Failed -> {
                        val cand = if (idx == 0) first else second
                        onDualError(ev.error)
                        val fault = FaultClassifier.classify(ev.error.message, ev.error.cause)
                        if (idx == 0) {
                            firstErrorRecorded = fault.userSummary
                            firstErrorHttpCode = fault.httpCode
                            firstErrorCategory = fault.category.name
                        }
                        healthMonitor.recordObservation(
                            requestId = requestId,
                            providerId = cand.providerId,
                            modelId = cand.modelId,
                            taskCategory = taskCategory.name,
                            latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
                            ttftMs = null,
                            inputTokens = null,
                            outputTokens = null,
                            estimatedCostUsd = null,
                            succeeded = false,
                            fallbackUsed = idx == 1,
                            fault = fault
                        )
                        if (chosenIdx == idx) {
                            partialFailureError = cand to ev.error
                            break
                        }
                        failedCount++
                    }
                }
            }
        } finally {
            watchdog.cancel()
            j1.cancelAndJoin()
            j2.cancelAndJoin()
            winnerEvents.close()
        }

        val partialFail = partialFailureError
        if (partialFail != null) {
            val (failedCand, err) = partialFail
            val nowDone = System.currentTimeMillis()
            intelligenceRepository.upsertExecutionState(
                RequestExecutionStateEntity(
                    requestId = requestId,
                    conversationId = conversationId,
                    currentProviderId = failedCand.providerId,
                    currentModelId = failedCand.modelId,
                    executionState = "PARTIAL_FAILED",
                    retryCount = 0,
                    fallbackCount = if (chosenIdx == 1) 1 else 0,
                    partialResponseChars = partialChars.coerceAtLeast(1),
                    providerMayHaveProcessed = true,
                    fallbackHistoryJson = "[]",
                    startedAtEpochMs = started,
                    updatedAtEpochMs = nowDone
                )
            )
            emitEvent(
                StreamEvent.Failed(
                    NeuronError.Provider(
                        "Stream interrupted after partial output from ${failedCand.displayName}: ${err.message}",
                        providerId = failedCand.providerId
                    )
                )
            )
            return@coroutineScope true
        }

        if (chosenIdx != null && sawCompleted) {
            val winner = if (chosenIdx == 0) first else second
            val nowDone = System.currentTimeMillis()
            if (chosenIdx == 1) {
                intelligenceRepository.recordRecoveryEvent(
                    RecoveryEventEntity(
                        id = "rec-${UUID.randomUUID().toString().take(10)}",
                        requestId = requestId,
                        fromProviderId = first.providerId,
                        fromModelId = first.modelId,
                        toProviderId = second.providerId,
                        toModelId = second.modelId,
                        errorCategory = firstErrorCategory,
                        httpCode = firstErrorHttpCode,
                        actionTaken = "FALLBACK_SUCCEEDED",
                        recoveryDurationMs = (nowDone - started).coerceAtLeast(1L),
                        succeeded = true,
                        detail = firstErrorRecorded?.let { "Parallel backup rescued after: $it" }
                            ?: "Hedged parallel switch to ${second.displayName}",
                        timestampEpochMs = nowDone
                    )
                )
            }
            intelligenceRepository.upsertExecutionState(
                RequestExecutionStateEntity(
                    requestId = requestId,
                    conversationId = conversationId,
                    currentProviderId = winner.providerId,
                    currentModelId = winner.modelId,
                    executionState = "COMPLETED",
                    retryCount = 0,
                    fallbackCount = if (chosenIdx == 1) 1 else 0,
                    partialResponseChars = partialChars,
                    providerMayHaveProcessed = true,
                    fallbackHistoryJson = "[]",
                    startedAtEpochMs = started,
                    updatedAtEpochMs = nowDone
                )
            )
            healthMonitor.recordObservation(
                requestId = requestId,
                providerId = winner.providerId,
                modelId = winner.modelId,
                taskCategory = taskCategory.name,
                latencyMs = (nowDone - started).coerceAtLeast(1L),
                ttftMs = ttft,
                inputTokens = inTok,
                outputTokens = outTok,
                estimatedCostUsd = estimateCost(candidatesSnapshot, winner, inTok, outTok),
                succeeded = true,
                fallbackUsed = chosenIdx == 1,
                effortLevel = winner.recommendedEffort ?: baseRequest.reasoningEffort,
                generatedOutputChars = totalGeneratedChars
            )
            true
        } else {
            firstErrorRecorded?.let { onDualError(NeuronError.Provider(it)) }
            false
        }
    }

    internal fun orderWithProviderDiversity(
        primary: CandidateScoreBreakdown?,
        fallbacks: List<CandidateScoreBreakdown>
    ): List<CandidateScoreBreakdown> {
        if (primary == null) return fallbacks
        val result = mutableListOf(primary)
        val remaining = fallbacks.toMutableList()
        val lastProviders = mutableSetOf(primary.providerId)
        while (remaining.isNotEmpty()) {
            val nextDiverseIdx = remaining.indexOfFirst { it.providerId !in lastProviders }
            val chosen = if (nextDiverseIdx >= 0) {
                remaining.removeAt(nextDiverseIdx).also { lastProviders += it.providerId }
            } else {
                // All distinct providers already appeared once: reset rotation
                lastProviders.clear()
                remaining.removeAt(0).also { lastProviders += it.providerId }
            }
            result += chosen
        }
        return result
    }

    private fun estimateCost(
        snapshot: List<EnrichedModelRecord>,
        cand: CandidateScoreBreakdown,
        inTok: Int?,
        outTok: Int?
    ): Double? {
        if (cand.isLocal) return 0.0
        val ep = snapshot.firstOrNull {
            it.endpoint.providerId == cand.providerId && it.endpoint.remoteModelId == cand.modelId
        }?.endpoint ?: return null
        val pi = ep.pricingInputPer1M ?: return null
        val po = ep.pricingOutputPer1M ?: pi
        val i = (inTok ?: 0) / 1_000_000.0
        val o = (outTok ?: 0) / 1_000_000.0
        return i * pi + o * po
    }

    suspend fun completeWithRecovery(
        requestId: String,
        conversationId: String,
        decision: RoutingDecision,
        candidatesSnapshot: List<EnrichedModelRecord>,
        baseRequest: CompletionRequest,
        preference: RoutingPreferenceConfig
    ): Completion = withContext(Dispatchers.IO) {
        val text = StringBuilder()
        var inTok: Int? = null
        var outTok: Int? = null
        var err: NeuronError? = null
        streamWithRecovery(
            requestId = requestId,
            conversationId = conversationId,
            decision = decision,
            candidatesSnapshot = candidatesSnapshot,
            baseRequest = baseRequest,
            preference = preference
        ).collect { ev ->
            when (ev) {
                is StreamEvent.Delta -> text.append(ev.text)
                is StreamEvent.Usage -> {
                    inTok = ev.inputTokens ?: inTok
                    outTok = ev.outputTokens ?: outTok
                }
                is StreamEvent.Failed -> err = ev.error
                else -> Unit
            }
        }
        if (err != null && text.isEmpty()) {
            throw com.neuron.ai.data.provider.ProviderException(err!!)
        }
        Completion(
            message = ChatMessage(ChatMessage.Role.ASSISTANT, text.toString()),
            modelId = decision.selected?.modelId ?: baseRequest.model.id,
            inputTokens = inTok,
            outputTokens = outTok
        )
    }

    fun effortTelemetrySnapshot(): Map<String, Pair<Double?, Double?>> =
        healthMonitor.effortTelemetrySnapshot()

    fun liveCircuitStatePair(providerId: String, modelId: String) =
        healthMonitor.liveCircuitStatePair(providerId, modelId)

    fun openCircuitsSummary(): List<String> =
        circuitBreakers.snapshotAll()
            .filter { it.value.state != com.neuron.ai.core.intelligence.CircuitState.CLOSED }
            .map { (k, v) -> "$k=${v.state.name}(fail=${v.consecutiveFailures})" }

    companion object {
        private const val HEDGED_BACKUP_DELAY_MS = 4_500L
        private const val FIRST_TOKEN_TIMEOUT_MS = 8_500L
    }
}
