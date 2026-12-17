package com.neuron.ai.data.intelligence

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.intelligence.AdaptiveBandit
import com.neuron.ai.core.intelligence.CircuitBreakerRegistry
import com.neuron.ai.core.intelligence.CircuitState
import com.neuron.ai.core.intelligence.ErrorCategory
import com.neuron.ai.core.intelligence.FaultClassification
import com.neuron.ai.core.intelligence.HealthScope
import com.neuron.ai.core.intelligence.HealthSnapshot
import com.neuron.ai.core.intelligence.HealthState
import com.neuron.ai.core.intelligence.SessionPinCache
import com.neuron.ai.core.intelligence.TaskCategory
import com.neuron.ai.core.log.Logger
import com.neuron.ai.data.db.PerformanceMetricEntity
import com.neuron.ai.data.local.DeviceHealthMonitor
import com.neuron.ai.data.provider.ProviderRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Separate health monitoring & live request telemetry tracker for providers,
 * individual models, and the local on-device runtime (§10).
 */
class ProviderHealthMonitor(
    private val intelligenceRepository: ModelIntelligenceRepository,
    private val providerRepository: ProviderRepository,
    private val deviceHealthMonitor: DeviceHealthMonitor?,
    private val circuitBreakers: CircuitBreakerRegistry,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger
) {

    private data class RollingStats(
        var total: Int = 0,
        var successes: Int = 0,
        var failures: Int = 0,
        var timeouts: Int = 0,
        var emaLatencyMs: Double? = null,
        var emaTtftMs: Double? = null,
        var emaTps: Double? = null,
        var lastSuccessMs: Long? = null,
        var lastFailureMs: Long? = null,
        var lastError: String? = null,
        var rateLimitUntilMs: Long? = null,
        var authValid: Boolean = true
    )

    private val providerStats = ConcurrentHashMap<String, RollingStats>()
    private val modelStats = ConcurrentHashMap<String, RollingStats>()
    private val effortModelStats = ConcurrentHashMap<String, RollingStats>()
    private val probeSemaphore = Semaphore(24)
    @Volatile private var lastProbeEpochMs: Long = 0L

    fun providerCircuitKey(providerId: String) = "provider::$providerId"
    fun modelCircuitKey(providerId: String, modelId: String) = "model::$providerId::$modelId"

    fun liveCircuitStatePair(providerId: String, modelId: String): Pair<CircuitState, CircuitState> =
        circuitBreakers.currentState(providerCircuitKey(providerId)).state to
            circuitBreakers.currentState(modelCircuitKey(providerId, modelId)).state

    /** Returns `(avgTokensPerSecond, avgLatencyMs)` keyed by `providerId::modelId::effort`. */
    fun effortTelemetrySnapshot(): Map<String, Pair<Double?, Double?>> =
        effortModelStats.entries.associate { (k, st) ->
            k to synchronized(st) { st.emaTps to st.emaLatencyMs }
        }

    suspend fun recordObservation(
        requestId: String,
        providerId: String,
        modelId: String,
        taskCategory: String,
        latencyMs: Long,
        ttftMs: Long?,
        inputTokens: Int?,
        outputTokens: Int?,
        estimatedCostUsd: Double?,
        succeeded: Boolean,
        fallbackUsed: Boolean,
        fault: FaultClassification? = null,
        effortLevel: String? = null,
        generatedOutputChars: Int = 0
    ) = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        val norm = ModelCanonicalizer.normalize(modelId, isLocal = providerId == "local")
        val pKey = providerCircuitKey(providerId)
        val mKey = modelCircuitKey(providerId, modelId)

        val (effectiveOutTokens, tps) = computeOutputTokensPerSecond(
            reportedOutputTokens = outputTokens,
            generatedOutputChars = generatedOutputChars,
            totalLatencyMs = latencyMs,
            ttftMs = ttftMs
        )

        if (succeeded) {
            circuitBreakers.recordSuccess(pKey)
            circuitBreakers.recordSuccess(mKey)
            val cat = runCatching { TaskCategory.valueOf(taskCategory) }.getOrDefault(TaskCategory.SIMPLE_QA)
            AdaptiveBandit.recordOutcome(
                category = cat,
                providerId = providerId,
                modelId = modelId,
                canonicalId = norm.canonicalId,
                isLocal = providerId == "local",
                successDelta = if (fallbackUsed) 0.4 else 1.0
            )
        } else if (fault != null) {
            val isAuthOrPerm = fault.category == ErrorCategory.AUTHENTICATION ||
                fault.httpCode == 401 || fault.httpCode == 402 || fault.httpCode == 403
            val isImmediateModelTrip = isAuthOrPerm ||
                fault.httpCode == 400 ||
                fault.httpCode == 404 ||
                fault.httpCode == 422 ||
                fault.category == ErrorCategory.PERMANENT ||
                fault.category == ErrorCategory.MODEL_UNAVAILABLE
            if (fault.shouldOpenProviderCircuit) {
                circuitBreakers.recordFailure(pKey, immediateOpen = isAuthOrPerm)
            }
            if (fault.shouldOpenModelCircuit || isImmediateModelTrip) {
                circuitBreakers.recordFailure(mKey, immediateOpen = isImmediateModelTrip)
                SessionPinCache.invalidateEndpoint(providerId, modelId)
            }
            val cat = runCatching { TaskCategory.valueOf(taskCategory) }.getOrDefault(TaskCategory.SIMPLE_QA)
            AdaptiveBandit.recordOutcome(
                category = cat,
                providerId = providerId,
                modelId = modelId,
                canonicalId = norm.canonicalId,
                isLocal = providerId == "local",
                failureDelta = if (isImmediateModelTrip) 2.5 else 1.2
            )
        } else {
            circuitBreakers.recordFailure(mKey)
        }

        val pStat = updateRolling(providerStats, providerId, latencyMs, ttftMs, tps, succeeded, fault, now, applyProviderAuthGate = fault?.shouldOpenProviderCircuit == true)
        val mStat = updateRolling(modelStats, "$providerId::$modelId", latencyMs, ttftMs, tps, succeeded, fault, now, applyProviderAuthGate = true)

        val resolvedEffort = (effortLevel?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            ?: com.neuron.ai.core.intelligence.ModelTierRegistry.detectExplicitEffortTag(modelId)
            ?: "default")
        val baseModelId = com.neuron.ai.data.provider.ModelCapabilities.splitEffortVariant(modelId)?.baseId ?: modelId
        updateRolling(effortModelStats, "$providerId::$modelId::$resolvedEffort", latencyMs, ttftMs, tps, succeeded, fault, now)
        if (baseModelId != modelId) {
            updateRolling(effortModelStats, "$providerId::$baseModelId::$resolvedEffort", latencyMs, ttftMs, tps, succeeded, fault, now)
        }
        updateRolling(effortModelStats, "$providerId::${norm.canonicalId}::$resolvedEffort", latencyMs, ttftMs, tps, succeeded, fault, now)

        val pSnap = buildSnapshot(providerId, HealthScope.PROVIDER, pStat, circuitBreakers.currentState(pKey), now)
        val mSnap = buildSnapshot("$providerId::$modelId", HealthScope.MODEL, mStat, circuitBreakers.currentState(mKey), now)

        intelligenceRepository.upsertProviderHealth(pSnap)
        intelligenceRepository.upsertModelHealth(providerId, modelId, mSnap)
        intelligenceRepository.recordPerformanceMetric(
            PerformanceMetricEntity(
                id = "pm-${UUID.randomUUID().toString().take(10)}",
                requestId = requestId,
                providerId = providerId,
                modelId = modelId,
                canonicalModelId = norm.canonicalId,
                taskCategory = taskCategory,
                latencyMs = latencyMs,
                ttftMs = ttftMs,
                tokensPerSecond = tps,
                inputTokens = inputTokens,
                outputTokens = effectiveOutTokens,
                estimatedCostUsd = estimatedCostUsd,
                succeeded = succeeded,
                timedOut = fault?.httpCode == 408 || fault?.rawMessage?.contains("timeout", true) == true,
                fallbackUsed = fallbackUsed,
                errorCategory = fault?.category?.name,
                timestampEpochMs = now
            )
        )
    }

    /**
     * Controlled bounded health check across enabled providers (rate-limited so UI clicks
     * or background schedules never spam provider APIs).
     */
    suspend fun runControlledHealthCheck(force: Boolean = false): Map<String, HealthState> = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastProbeEpochMs) < 30_000L) {
            return@withContext providerStats.mapValues { (pid, st) ->
                buildSnapshot(pid, HealthScope.PROVIDER, st, circuitBreakers.currentState(providerCircuitKey(pid)), now).state
            }
        }
        lastProbeEpochMs = now

        val results = LinkedHashMap<String, HealthState>()
        // Local runtime health check via DeviceHealthMonitor
        val localSnap = deviceHealthMonitor?.state?.value
        if (localSnap != null) {
            val localState = when {
                localSnap.severity == com.neuron.ai.data.local.DeviceThermalState.Severity.CRITICAL -> HealthState.UNHEALTHY
                localSnap.severity >= com.neuron.ai.data.local.DeviceThermalState.Severity.MODERATE ||
                    localSnap.powerSaveMode ||
                    localSnap.batteryPercent <= 10 -> HealthState.DEGRADED
                else -> HealthState.HEALTHY
            }
            val st = providerStats.getOrPut("local") { RollingStats() }.apply {
                total++
                if (localState != HealthState.UNHEALTHY) {
                    successes++
                    lastSuccessMs = now
                } else {
                    lastError = "Device thermal/battery constraint"
                }
            }
            intelligenceRepository.upsertProviderHealth(
                buildSnapshot("local", HealthScope.LOCAL_RUNTIME, st, circuitBreakers.currentState(providerCircuitKey("local")), now)
                    .copy(state = localState)
            )
            results["local"] = localState
        }

        val configs = providerRepository.configs.value.filter { it.enabled }
        val probed = coroutineScope {
            configs.map { cfg ->
                async {
                    probeSemaphore.withPermit {
                        val started = System.currentTimeMillis()
                        val outcome = runCatching {
                            val prov = providerRepository.provider(cfg.id) ?: error("Disabled")
                            prov.listModels()
                        }
                        val latency = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                        val pKey = providerCircuitKey(cfg.id)
                        if (outcome.isSuccess) {
                            circuitBreakers.recordSuccess(pKey)
                            val st = updateRolling(providerStats, cfg.id, latency, null, null, true, null, now)
                            val snap = buildSnapshot(cfg.id, HealthScope.PROVIDER, st, circuitBreakers.currentState(pKey), now)
                            intelligenceRepository.upsertProviderHealth(snap)
                            cfg.id to snap.state
                        } else {
                            val err = outcome.exceptionOrNull()
                            val fault = com.neuron.ai.core.intelligence.FaultClassifier.classify(err?.message, err)
                            if (fault.shouldOpenProviderCircuit) {
                                circuitBreakers.recordFailure(pKey, immediateOpen = fault.category == ErrorCategory.AUTHENTICATION)
                            }
                            val st = updateRolling(providerStats, cfg.id, latency, null, null, false, fault, now)
                            val snap = buildSnapshot(cfg.id, HealthScope.PROVIDER, st, circuitBreakers.currentState(pKey), now)
                            intelligenceRepository.upsertProviderHealth(snap)
                            cfg.id to snap.state
                        }
                    }
                }
            }.awaitAll()
        }
        probed.forEach { (pid, state) -> results[pid] = state }
        results
    }

    suspend fun resetCircuitBreaker(providerId: String, modelId: String? = null) = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        if (modelId == null) {
            circuitBreakers.reset(providerCircuitKey(providerId))
            val st = providerStats[providerId] ?: RollingStats()
            synchronized(st) {
                st.authValid = true
                st.rateLimitUntilMs = null
                st.lastError = null
            }
            intelligenceRepository.upsertProviderHealth(
                buildSnapshot(providerId, HealthScope.PROVIDER, st, circuitBreakers.currentState(providerCircuitKey(providerId)), now)
            )
            // Cascade reset to every model circuit belonging to this provider so resetting a provider unlocks its models too
            val prefix = "$providerId::"
            modelStats.keys.filter { it.startsWith(prefix) }.forEach { endpointKey ->
                val mId = endpointKey.removePrefix(prefix)
                val mKey = modelCircuitKey(providerId, mId)
                circuitBreakers.reset(mKey)
                val mst = modelStats[endpointKey] ?: RollingStats()
                synchronized(mst) {
                    mst.authValid = true
                    mst.rateLimitUntilMs = null
                    mst.lastError = null
                }
                intelligenceRepository.upsertModelHealth(
                    providerId,
                    mId,
                    buildSnapshot(endpointKey, HealthScope.MODEL, mst, circuitBreakers.currentState(mKey), now)
                )
            }
        } else {
            val mKey = modelCircuitKey(providerId, modelId)
            circuitBreakers.reset(mKey)
            val st = modelStats["$providerId::$modelId"] ?: RollingStats()
            synchronized(st) {
                st.authValid = true
                st.rateLimitUntilMs = null
                st.lastError = null
            }
            intelligenceRepository.upsertModelHealth(
                providerId,
                modelId,
                buildSnapshot("$providerId::$modelId", HealthScope.MODEL, st, circuitBreakers.currentState(mKey), now)
            )
        }
    }

    private fun updateRolling(
        map: ConcurrentHashMap<String, RollingStats>,
        key: String,
        latencyMs: Long,
        ttftMs: Long?,
        tps: Double?,
        succeeded: Boolean,
        fault: FaultClassification?,
        now: Long,
        applyProviderAuthGate: Boolean = true
    ): RollingStats {
        val stat = map.getOrPut(key) { RollingStats() }
        synchronized(stat) {
            stat.total++
            if (succeeded) {
                stat.successes++
                stat.lastSuccessMs = now
                stat.authValid = true
                stat.rateLimitUntilMs = null
                stat.lastError = null
                stat.emaLatencyMs = ema(stat.emaLatencyMs, latencyMs.toDouble())
                ttftMs?.let { stat.emaTtftMs = ema(stat.emaTtftMs, it.toDouble()) }
                tps?.let { stat.emaTps = ema(stat.emaTps, it) }
            } else {
                stat.failures++
                stat.lastFailureMs = now
                stat.lastError = fault?.userSummary ?: "Failed"
                if (fault?.httpCode == 408 || fault?.rawMessage?.contains("timeout", true) == true) {
                    stat.timeouts++
                }
                if (applyProviderAuthGate && fault?.category == ErrorCategory.AUTHENTICATION) {
                    stat.authValid = false
                }
                if (fault?.httpCode == 429) {
                    val cooldown = fault.suggestedRetryAfterMs ?: 15_000L
                    stat.rateLimitUntilMs = now + cooldown
                }
            }
            return stat.copy()
        }
    }

    private fun ema(prev: Double?, next: Double): Double =
        if (prev == null) next else prev * 0.7 + next * 0.3

    private fun buildSnapshot(
        targetId: String,
        scope: HealthScope,
        stat: RollingStats,
        cb: CircuitBreakerRegistry.EntryState,
        now: Long
    ): HealthSnapshot {
        val sr = if (stat.total > 0) stat.successes.toDouble() / stat.total else null
        val er = if (stat.total > 0) stat.failures.toDouble() / stat.total else null
        val tr = if (stat.total > 0) stat.timeouts.toDouble() / stat.total else null
        val state = when {
            !stat.authValid -> HealthState.UNHEALTHY
            cb.state == CircuitState.OPEN -> HealthState.CIRCUIT_OPEN
            stat.rateLimitUntilMs != null && stat.rateLimitUntilMs!! > now -> HealthState.RATE_LIMITED
            cb.state == CircuitState.HALF_OPEN || (er != null && er > 0.25) -> HealthState.DEGRADED
            else -> HealthState.HEALTHY
        }
        return HealthSnapshot(
            targetId = targetId,
            scope = scope,
            state = state,
            circuitState = cb.state,
            avgLatencyMs = stat.emaLatencyMs,
            avgTtftMs = stat.emaTtftMs,
            avgTokensPerSecond = stat.emaTps,
            successRate = sr,
            errorRate = er,
            timeoutRate = tr,
            consecutiveFailures = cb.consecutiveFailures,
            rateLimitedUntilEpochMs = stat.rateLimitUntilMs,
            cooldownUntilEpochMs = cb.cooldownUntilEpochMs,
            lastSuccessEpochMs = stat.lastSuccessMs,
            lastFailureEpochMs = stat.lastFailureMs,
            lastErrorSummary = stat.lastError,
            authValid = stat.authValid,
            updatedAtEpochMs = now
        )
    }

    companion object {
        /**
         * Computes strictly output-only tokens/sec (`tok/s`), including visible answer text,
         * thinking/reasoning deltas, and tool-call output payloads, while NEVER counting
         * `inputTokens` or `cachedTokens`.
         */
        fun computeOutputTokensPerSecond(
            reportedOutputTokens: Int?,
            generatedOutputChars: Int,
            totalLatencyMs: Long,
            ttftMs: Long?
        ): Pair<Int?, Double?> {
            val estimatedFromChars = if (generatedOutputChars > 0) {
                ((generatedOutputChars + 3) / 4).coerceAtLeast(1)
            } else 0
            val effectiveOut = maxOf(reportedOutputTokens ?: 0, estimatedFromChars)
            if (effectiveOut <= 0 || totalLatencyMs <= 40L) {
                return (reportedOutputTokens) to null
            }
            val genWindowMs = if (ttftMs != null && totalLatencyMs > ttftMs + 80L) {
                (totalLatencyMs - ttftMs).coerceAtLeast((totalLatencyMs * 0.35).toLong())
            } else {
                totalLatencyMs
            }.coerceAtLeast(80L)
            val tps = ((effectiveOut * 1000.0) / genWindowMs.toDouble()).coerceIn(0.5, 1200.0)
            return effectiveOut to tps
        }
    }
}
