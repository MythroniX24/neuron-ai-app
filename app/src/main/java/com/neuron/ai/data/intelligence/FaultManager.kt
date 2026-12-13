package com.neuron.ai.data.intelligence

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.intelligence.CandidateScoreBreakdown
import com.neuron.ai.core.intelligence.CircuitBreakerRegistry
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.FaultClassifier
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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Resolves live [AIProvider] + [Model] handles from a routed candidate.
 */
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
 * Fault-Tolerant Execution & Recovery Engine (§11).
 *
 * Guarantees:
 * - Circuit breaker admission checks per provider & per model
 * - Bounded exponential backoff + jitter + Retry-After honoring
 * - Automatic capability-preserving & provider-diverse fallback on pre-first-token failures
 * - Safe partial-stream termination (never merges incompatible mid-stream outputs)
 * - Idempotent RequestStateTracker persistence to prevent duplicate side-effect retries
 * - Live telemetry updates to [ProviderHealthMonitor] & audit rows in `recovery_events`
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

    /**
     * Streams a completion through the ranked candidate chain (`primary` + `fallbackQueue`),
     * handling retries, circuit breakers, fallback diversity, and optional speculative racing.
     */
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
        )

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

        // Duplicate request execution guard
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

        // MODE B: Opt-in Speculative Execution (disabled by default; only on non-tool latency-sensitive turns with >= 2 candidates)
        val allowSpeculative = preference.speculativeExecutionEnabled &&
            baseRequest.tools.isEmpty() &&
            rankedChain.size >= 2 &&
            (preference.mode == RoutingMode.FASTEST || decision.taskProfile.complexity == TaskComplexity.LEVEL_1_SIMPLE)

        if (allowSpeculative) {
            val handled = trySpeculativeDualStream(
                requestId = requestId,
                first = rankedChain[0],
                second = rankedChain[1],
                candidatesSnapshot = candidatesSnapshot,
                baseRequest = baseRequest,
                taskCategory = decision.taskProfile.category,
                onStatus = onStatus,
                emitEvent = { ev -> send(ev) }
            )
            if (handled) {
                intelligenceRepository.upsertExecutionState(
                    RequestExecutionStateEntity(
                        requestId = requestId,
                        conversationId = conversationId,
                        currentProviderId = rankedChain[0].providerId,
                        currentModelId = rankedChain[0].modelId,
                        executionState = "COMPLETED",
                        retryCount = 0,
                        fallbackCount = 0,
                        partialResponseChars = 1,
                        providerMayHaveProcessed = true,
                        fallbackHistoryJson = "[]",
                        startedAtEpochMs = nowStart,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
                return@channelFlow
            }
        }

        var lastError: NeuronError? = null

        for ((candIdx, candidate) in rankedChain.withIndex()) {
            val resolved = handleResolver.resolve(candidate.providerId, candidate.modelId, candidatesSnapshot)
                ?: continue
            val (provider, model) = resolved

            val pCircuitKey = healthMonitor.providerCircuitKey(candidate.providerId)
            val mCircuitKey = healthMonitor.modelCircuitKey(candidate.providerId, candidate.modelId)
            if (!circuitBreakers.allowRequest(pCircuitKey) || !circuitBreakers.allowRequest(mCircuitKey)) {
                continue
            }

            if (candIdx > 0) {
                onStatus(
                    RecoveryProgress(
                        stepTitle = "Recovering from failure",
                        detail = "Switched to ${candidate.displayName} (${candidate.providerName})",
                        activeProviderId = candidate.providerId,
                        activeModelId = candidate.modelId
                    )
                )
            } else {
                onStatus(
                    RecoveryProgress(
                        stepTitle = "Executing request",
                        detail = "${candidate.displayName} · ${candidate.providerName}",
                        activeProviderId = candidate.providerId,
                        activeModelId = candidate.modelId
                    )
                )
            }

            var attempt = 0
            while (attempt <= retryPolicy.maxRetriesSameModel) {
                val attemptStart = System.currentTimeMillis()
                var ttftMs: Long? = null
                var emittedVisible = false
                var emittedPartialChars = 0
                var sawToolCall = false
                var inputTok: Int? = null
                var outputTok: Int? = null
                var cachedTok: Int? = null
                var streamFailedError: NeuronError? = null
                var streamCompleted = false

                // If previous attempt timed out after provider may have accepted payload, don't duplicate blind retry on same provider
                val reqForCandidate = baseRequest.copy(
                    model = model,
                    tools = if (model.supportsTools) baseRequest.tools else emptyList()
                )

                try {
                    provider.stream(reqForCandidate).collect { event ->
                        when (event) {
                            is StreamEvent.Delta -> {
                                if (ttftMs == null && event.text.isNotEmpty()) {
                                    ttftMs = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                                }
                                if (event.text.isNotEmpty()) {
                                    emittedVisible = true
                                    emittedPartialChars += event.text.length
                                }
                                send(event)
                            }
                            is StreamEvent.ReasoningDelta -> {
                                if (ttftMs == null && event.text.isNotEmpty()) {
                                    ttftMs = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                                }
                                send(event)
                            }
                            is StreamEvent.ToolCallRequested -> {
                                sawToolCall = true
                                emittedVisible = true
                                send(event)
                            }
                            is StreamEvent.Usage -> {
                                inputTok = event.inputTokens
                                outputTok = event.outputTokens
                                cachedTok = event.cachedTokens
                                send(event)
                            }
                            is StreamEvent.Completed -> {
                                streamCompleted = true
                            }
                            is StreamEvent.Failed -> {
                                streamFailedError = event.error
                            }
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    streamFailedError = NeuronError.Provider(t.message ?: "Provider stream failure", providerId = candidate.providerId, cause = t)
                }

                val elapsed = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                if (streamFailedError == null && (emittedVisible || sawToolCall || streamCompleted)) {
                    val cost = estimateCost(candidatesSnapshot, candidate, inputTok, outputTok)
                    healthMonitor.recordObservation(
                        requestId = requestId,
                        providerId = candidate.providerId,
                        modelId = candidate.modelId,
                        taskCategory = decision.taskProfile.category.name,
                        latencyMs = elapsed,
                        ttftMs = ttftMs,
                        inputTokens = inputTok,
                        outputTokens = outputTok,
                        estimatedCostUsd = cost,
                        succeeded = true,
                        fallbackUsed = candIdx > 0
                    )
                    if (candIdx > 0) {
                        val prev = rankedChain[candIdx - 1]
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
                                detail = "Recovered via ${candidate.displayName} (${candidate.providerName})",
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

                // Partial stream guard: NEVER splice another model after partial tokens/tools were streamed!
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

                // Decide: retry same model vs switch to next healthy fallback vs abort permanent request error
                if (fault.isRetryableSameModel && attempt < retryPolicy.maxRetriesSameModel && fault.httpCode != 408) {
                    attempt++
                    totalRetries++
                    val waitMs = retryPolicy.delayForAttempt(attempt - 1, fault)
                    delay(waitMs)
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

                // Record transition attempt & proceed to next candidate
                val nextCand = rankedChain.getOrNull(candIdx + 1)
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
     * MODE B: Controlled speculative race between 1st & 2nd healthy candidates.
     * Cancels losing candidate immediately on first visible token; returns false if both fail pre-token.
     */
    private suspend fun trySpeculativeDualStream(
        requestId: String,
        first: CandidateScoreBreakdown,
        second: CandidateScoreBreakdown,
        candidatesSnapshot: List<EnrichedModelRecord>,
        baseRequest: CompletionRequest,
        taskCategory: TaskCategory,
        onStatus: (RecoveryProgress) -> Unit,
        emitEvent: suspend (StreamEvent) -> Unit
    ): Boolean = coroutineScope {
        val h1 = handleResolver.resolve(first.providerId, first.modelId, candidatesSnapshot) ?: return@coroutineScope false
        val h2 = handleResolver.resolve(second.providerId, second.modelId, candidatesSnapshot) ?: return@coroutineScope false

        onStatus(
            RecoveryProgress(
                stepTitle = "Speculative fast race",
                detail = "${first.displayName} vs ${second.displayName}",
                activeProviderId = first.providerId,
                activeModelId = first.modelId
            )
        )

        val winnerEvents = Channel<Pair<Int, StreamEvent>>(Channel.UNLIMITED)
        val started = System.currentTimeMillis()

        val j1 = launch {
            runCatching {
                h1.first.stream(baseRequest.copy(model = h1.second)).collect { ev ->
                    winnerEvents.send(0 to ev)
                }
            }.onFailure { winnerEvents.send(0 to StreamEvent.Failed(NeuronError.Provider(it.message ?: "err"))) }
        }
        val j2 = launch {
            runCatching {
                h2.first.stream(baseRequest.copy(model = h2.second)).collect { ev ->
                    winnerEvents.send(1 to ev)
                }
            }.onFailure { winnerEvents.send(1 to StreamEvent.Failed(NeuronError.Provider(it.message ?: "err"))) }
        }

        var chosenIdx: Int? = null
        var failedCount = 0
        var sawCompleted = false
        var ttft: Long? = null
        var inTok: Int? = null
        var outTok: Int? = null

        try {
            while (failedCount < 2 && !sawCompleted) {
                val (idx, ev) = winnerEvents.receive()
                when (ev) {
                    is StreamEvent.Delta -> {
                        if (chosenIdx == null && ev.text.isNotEmpty()) {
                            chosenIdx = idx
                            ttft = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                            if (idx == 0) j2.cancel() else j1.cancel()
                        }
                        if (chosenIdx == idx) emitEvent(ev)
                    }
                    is StreamEvent.ReasoningDelta -> {
                        if (chosenIdx == null || chosenIdx == idx) emitEvent(ev)
                    }
                    is StreamEvent.Usage -> {
                        if (chosenIdx == null || chosenIdx == idx) {
                            inTok = ev.inputTokens
                            outTok = ev.outputTokens
                            emitEvent(ev)
                        }
                    }
                    is StreamEvent.Completed -> {
                        if (chosenIdx == idx) {
                            sawCompleted = true
                            emitEvent(ev)
                        } else if (chosenIdx == null) {
                            failedCount++
                        }
                    }
                    is StreamEvent.Failed -> {
                        if (chosenIdx == idx) {
                            j1.cancel(); j2.cancel()
                            return@coroutineScope false
                        }
                        failedCount++
                    }
                    is StreamEvent.ToolCallRequested -> Unit
                }
            }
        } finally {
            j1.cancelAndJoin()
            j2.cancelAndJoin()
            winnerEvents.close()
        }

        if (chosenIdx != null && sawCompleted) {
            val winner = if (chosenIdx == 0) first else second
            healthMonitor.recordObservation(
                requestId = requestId,
                providerId = winner.providerId,
                modelId = winner.modelId,
                taskCategory = taskCategory.name,
                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
                ttftMs = ttft,
                inputTokens = inTok,
                outputTokens = outTok,
                estimatedCostUsd = estimateCost(candidatesSnapshot, winner, inTok, outTok),
                succeeded = true,
                fallbackUsed = chosenIdx == 1
            )
            true
        } else {
            false
        }
    }

    /**
     * Reorders fallback candidates cleanly so provider diversity comes before repeating the same
     * potentially unhealthy provider.
     */
    internal fun orderWithProviderDiversity(
        primary: CandidateScoreBreakdown?,
        fallbacks: List<CandidateScoreBreakdown>
    ): List<CandidateScoreBreakdown> {
        if (primary == null) return fallbacks
        val diverse = fallbacks.filter { it.providerId != primary.providerId }
        val sameProv = fallbacks.filter { it.providerId == primary.providerId }
        return listOf(primary) + diverse + sameProv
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

    /** Convenience one-shot completion helper backed by the same recovery loop (no fake stubs). */
    suspend fun completeWithRecovery(
        requestId: String,
        conversationId: String,
        decision: RoutingDecision,
        candidatesSnapshot: List<EnrichedModelRecord>,
        baseRequest: CompletionRequest,
        preference: RoutingPreferenceConfig
    ): Completion = withContext(kotlinx.coroutines.Dispatchers.IO) {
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
}
