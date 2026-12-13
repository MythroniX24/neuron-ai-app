package com.neuron.ai.data.intelligence

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.CapabilityScore
import com.neuron.ai.core.intelligence.CircuitState
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.EvidenceFreshness
import com.neuron.ai.core.intelligence.EvidenceSource
import com.neuron.ai.core.intelligence.ExternalBenchmarkRecord
import com.neuron.ai.core.intelligence.HealthScope
import com.neuron.ai.core.intelligence.HealthSnapshot
import com.neuron.ai.core.intelligence.HealthState
import com.neuron.ai.core.intelligence.InternalBenchmarkResultRecord
import com.neuron.ai.core.intelligence.ModelEndpointInfo
import com.neuron.ai.core.intelligence.ModelIdentity
import com.neuron.ai.core.intelligence.PrivacyTier
import com.neuron.ai.core.intelligence.RoutingDecision
import com.neuron.ai.core.intelligence.RuntimeMetricsSummary
import com.neuron.ai.core.intelligence.TechnicalMetadata
import com.neuron.ai.data.db.BenchmarkResultEntity
import com.neuron.ai.data.db.BenchmarkRunEntity
import com.neuron.ai.data.db.CapabilityEvidenceEntity
import com.neuron.ai.data.db.ExternalBenchmarkEntity
import com.neuron.ai.data.db.IntelligenceDao
import com.neuron.ai.data.db.ModelCapabilityEntity
import com.neuron.ai.data.db.ModelEndpointEntity
import com.neuron.ai.data.db.ModelEntity
import com.neuron.ai.data.db.ModelHealthEntity
import com.neuron.ai.data.db.PerformanceMetricEntity
import com.neuron.ai.data.db.ProviderHealthEntity
import com.neuron.ai.data.db.RecoveryEventEntity
import com.neuron.ai.data.db.RequestExecutionStateEntity
import com.neuron.ai.data.db.RoutingDecisionEntity
import com.neuron.ai.data.db.RoutingFeedbackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Central Room-backed Model Intelligence Repository (§4, §12, §15).
 *
 * Maintains an always-ready in-memory StateFlow snapshot of all discovered models,
 * endpoints, capabilities, benchmarks, and live health so routing never stalls on disk I/O,
 * while persisting incremental updates cleanly into Room.
 */
class ModelIntelligenceRepository(
    private val dao: IntelligenceDao,
    private val dispatchers: DispatcherProvider,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val rebuildMutex = Mutex()

    private val _modelsSnapshot = MutableStateFlow<List<EnrichedModelRecord>>(emptyList())
    val modelsSnapshot: StateFlow<List<EnrichedModelRecord>> = _modelsSnapshot.asStateFlow()

    val benchmarkRuns = dao.observeBenchmarkRuns()
    val routingDecisions = dao.observeRoutingDecisions()
    val recoveryEvents = dao.observeRecoveryEvents()
    val providerHealth = dao.observeProviderHealth()
    val modelHealth = dao.observeModelHealth()

    init {
        scope.launch {
            rebuildSnapshotFromDb()
        }
    }

    suspend fun rebuildSnapshotFromDb() = withContext(dispatchers.io) {
        rebuildMutex.withLock {
            val models = dao.getAllModels().associateBy { it.canonicalId }
            val endpoints = dao.getAllEndpoints()
            val capRows = dao.getAllCapabilities().groupBy { it.canonicalModelId }
            val extRows = dao.getAllExternalBenchmarks().groupBy { it.canonicalModelId }
            val provHealth = dao.getAllProviderHealth().associateBy { it.providerId }
            val modHealth = dao.getAllModelHealth().associateBy { it.targetKey }
            val recentMetrics = dao.getRecentPerformanceMetrics()
            val feedback = dao.getRecentFeedback()

            val metricsByModel = recentMetrics.groupBy { it.canonicalModelId }
            val feedbackByModel = feedback.groupBy { it.canonicalModelId }

            val now = System.currentTimeMillis()
            val enriched = endpoints.mapNotNull { epEntity ->
                val modelEntity = models[epEntity.canonicalModelId] ?: return@mapNotNull null
                val identity = ModelIdentity(
                    canonicalId = modelEntity.canonicalId,
                    displayName = modelEntity.displayName,
                    family = modelEntity.family,
                    version = modelEntity.version,
                    aliases = runCatching { json.decodeFromString<List<String>>(modelEntity.aliasesJson) }.getOrDefault(emptyList()),
                    isLocal = modelEntity.isLocal,
                    isDeprecated = modelEntity.isDeprecated,
                    discoveredAtEpochMs = modelEntity.discoveredAtEpochMs,
                    updatedAtEpochMs = modelEntity.updatedAtEpochMs
                )
                val endpoint = ModelEndpointInfo(
                    id = epEntity.id,
                    canonicalModelId = epEntity.canonicalModelId,
                    providerId = epEntity.providerId,
                    providerName = epEntity.providerName,
                    providerKind = epEntity.providerKind,
                    baseUrl = epEntity.baseUrl,
                    remoteModelId = epEntity.remoteModelId,
                    enabled = epEntity.enabled,
                    isManual = epEntity.isManual,
                    isAvailable = epEntity.isAvailable,
                    privacyTier = runCatching { PrivacyTier.valueOf(epEntity.privacyTier) }.getOrDefault(PrivacyTier.CLOUD_STANDARD),
                    pricingInputPer1M = epEntity.pricingInputPer1M,
                    pricingOutputPer1M = epEntity.pricingOutputPer1M,
                    technical = runCatching { json.decodeFromString<TechnicalMetadata>(epEntity.technicalJson) }.getOrDefault(TechnicalMetadata()),
                    lastSyncedAtEpochMs = epEntity.lastSyncedAtEpochMs
                )

                val capMap = linkedMapOf<CapabilityCategory, CapabilityScore>()
                capRows[epEntity.canonicalModelId].orEmpty().forEach { ce ->
                    val cat = runCatching { CapabilityCategory.valueOf(ce.category) }.getOrNull() ?: return@forEach
                    capMap[cat] = CapabilityScore(
                        category = cat,
                        score = ce.score,
                        confidence = ce.confidence,
                        evidenceSource = runCatching { EvidenceSource.valueOf(ce.evidenceSource) }.getOrDefault(EvidenceSource.UNKNOWN),
                        benchmarkName = ce.benchmarkName,
                        benchmarkVersion = ce.benchmarkVersion,
                        evaluationDateEpochMs = ce.evaluationDateEpochMs,
                        sampleCount = ce.sampleCount,
                        isEvaluatorEstimated = ce.isEvaluatorEstimated
                    )
                }

                val exts = extRows[epEntity.canonicalModelId].orEmpty().mapNotNull { ee ->
                    val cat = runCatching { CapabilityCategory.valueOf(ee.category) }.getOrNull() ?: return@mapNotNull null
                    ExternalBenchmarkRecord(
                        id = ee.id,
                        canonicalModelId = ee.canonicalModelId,
                        externalModelRef = ee.externalModelRef,
                        sourceName = ee.sourceName,
                        benchmarkName = ee.benchmarkName,
                        category = cat,
                        rawScore = ee.rawScore,
                        rawScale = ee.rawScale,
                        normalizedScore = ee.normalizedScore,
                        benchmarkVersion = ee.benchmarkVersion,
                        fetchedAtEpochMs = ee.fetchedAtEpochMs,
                        publishedAtEpochMs = ee.publishedAtEpochMs,
                        isStale = ee.isStale,
                        hasConflict = ee.hasConflict
                    )
                }

                val modelMetrics = metricsByModel[epEntity.canonicalModelId].orEmpty()
                val modelFeedback = feedbackByModel[epEntity.canonicalModelId].orEmpty()
                val runtimeSummary = AdaptiveLearningEngine.summarizeRuntime(modelMetrics, modelFeedback, now)

                val phEntity = provHealth[epEntity.providerId]
                val phSnapshot = phEntity?.toSnapshot() ?: HealthSnapshot(epEntity.providerId, HealthScope.PROVIDER)

                val mhKey = "${epEntity.providerId}::${epEntity.remoteModelId}"
                val mhEntity = modHealth[mhKey]
                val mhSnapshot = mhEntity?.toSnapshot() ?: HealthSnapshot(mhKey, HealthScope.MODEL)

                val hasInternal = capMap.values.any { it.evidenceSource == EvidenceSource.INTERNAL_LAB_OBJECTIVE }
                val avgConf = if (capMap.isEmpty()) 0.0 else capMap.values.map { it.confidence }.average()
                val staleCats = capMap.values.filter {
                    it.evaluationDateEpochMs != null && (now - it.evaluationDateEpochMs > 90L * 86_400_000L)
                }.map { it.category }

                EnrichedModelRecord(
                    identity = identity,
                    endpoint = endpoint,
                    capabilityScores = capMap,
                    externalBenchmarks = exts,
                    runtimeMetrics = runtimeSummary,
                    providerHealth = phSnapshot,
                    modelHealth = mhSnapshot,
                    freshness = EvidenceFreshness(
                        hasVerifiedInternalBenchmarks = hasInternal,
                        hasExternalBenchmarks = exts.isNotEmpty(),
                        hasRuntimeTelemetry = modelMetrics.isNotEmpty(),
                        overallConfidence = avgConf,
                        staleCategories = staleCats,
                        lastUpdatedEpochMs = maxOf(identity.updatedAtEpochMs, mhSnapshot.updatedAtEpochMs)
                    )
                )
            }
            _modelsSnapshot.value = enriched
        }
    }

    suspend fun upsertDiscoveredCatalog(
        identities: List<ModelIdentity>,
        endpoints: List<ModelEndpointInfo>,
        syncedRemoteProviderIds: List<String>,
        syncTimestampEpochMs: Long
    ) = withContext(dispatchers.io) {
        val modelEntities = identities.distinctBy { it.canonicalId }.map { id ->
            ModelEntity(
                canonicalId = id.canonicalId,
                displayName = id.displayName,
                family = id.family,
                version = id.version,
                aliasesJson = json.encodeToString(id.aliases),
                isLocal = id.isLocal,
                isDeprecated = id.isDeprecated,
                discoveredAtEpochMs = id.discoveredAtEpochMs,
                updatedAtEpochMs = id.updatedAtEpochMs
            )
        }
        val endpointEntities = endpoints.map { ep ->
            ModelEndpointEntity(
                id = ep.id,
                canonicalModelId = ep.canonicalModelId,
                providerId = ep.providerId,
                providerName = ep.providerName,
                providerKind = ep.providerKind,
                baseUrl = ep.baseUrl,
                remoteModelId = ep.remoteModelId,
                enabled = ep.enabled,
                isManual = ep.isManual,
                isAvailable = ep.isAvailable,
                privacyTier = ep.privacyTier.name,
                pricingInputPer1M = ep.pricingInputPer1M,
                pricingOutputPer1M = ep.pricingOutputPer1M,
                technicalJson = json.encodeToString(ep.technical),
                lastSyncedAtEpochMs = ep.lastSyncedAtEpochMs
            )
        }
        if (modelEntities.isNotEmpty()) dao.upsertModels(modelEntities)
        if (endpointEntities.isNotEmpty()) dao.upsertEndpoints(endpointEntities)
        for (pid in syncedRemoteProviderIds) {
            dao.markStaleRemoteEndpointsUnavailable(pid, syncTimestampEpochMs)
        }
        rebuildSnapshotFromDb()
    }

    suspend fun ingestExternalBenchmarks(
        records: List<ExternalBenchmarkRecord>,
        metadataPatches: List<EndpointMetadataPatch>,
        nowEpochMs: Long
    ) = withContext(dispatchers.io) {
        if (records.isNotEmpty()) {
            val extEntities = records.map { rec ->
                ExternalBenchmarkEntity(
                    id = rec.id,
                    canonicalModelId = rec.canonicalModelId,
                    externalModelRef = rec.externalModelRef,
                    sourceName = rec.sourceName,
                    benchmarkName = rec.benchmarkName,
                    category = rec.category.name,
                    rawScore = rec.rawScore,
                    rawScale = rec.rawScale,
                    normalizedScore = rec.normalizedScore,
                    benchmarkVersion = rec.benchmarkVersion,
                    fetchedAtEpochMs = rec.fetchedAtEpochMs,
                    publishedAtEpochMs = rec.publishedAtEpochMs,
                    isStale = rec.isStale,
                    hasConflict = rec.hasConflict
                )
            }
            dao.upsertExternalBenchmarks(extEntities)

            // Update capability scores ONLY where internal objective lab results do NOT already exist
            val existingCaps = dao.getAllCapabilities().associateBy { it.id }
            val mergedCaps = mutableListOf<ModelCapabilityEntity>()
            val evidenceRows = mutableListOf<CapabilityEvidenceEntity>()

            records.groupBy { it.canonicalModelId to it.category }.forEach { (key, group) ->
                val capId = "${key.first}::${key.second.name}"
                val existing = existingCaps[capId]
                val hasInternalObjective = existing?.evidenceSource == EvidenceSource.INTERNAL_LAB_OBJECTIVE.name
                val bestExt = group.maxByOrNull { it.fetchedAtEpochMs } ?: return@forEach

                evidenceRows += CapabilityEvidenceEntity(
                    id = "ev-${UUID.randomUUID().toString().take(10)}",
                    canonicalModelId = key.first,
                    category = key.second.name,
                    evidenceSource = bestExt.sourceName,
                    benchmarkName = bestExt.benchmarkName,
                    rawScore = bestExt.rawScore,
                    normalizedScore = bestExt.normalizedScore,
                    confidence = if (bestExt.hasConflict || bestExt.isStale) 0.55 else 0.72,
                    benchmarkVersion = bestExt.benchmarkVersion,
                    isEvaluatorEstimated = false,
                    sampleCount = group.size,
                    recordedAtEpochMs = nowEpochMs
                )

                if (!hasInternalObjective) {
                    val avgScore = group.map { it.normalizedScore }.average()
                    mergedCaps += ModelCapabilityEntity(
                        id = capId,
                        canonicalModelId = key.first,
                        category = key.second.name,
                        score = avgScore,
                        confidence = if (bestExt.hasConflict) 0.55 else 0.72,
                        evidenceSource = bestExt.sourceName,
                        benchmarkName = bestExt.benchmarkName,
                        benchmarkVersion = bestExt.benchmarkVersion,
                        evaluationDateEpochMs = nowEpochMs,
                        sampleCount = group.size,
                        isEvaluatorEstimated = false,
                        updatedAtEpochMs = nowEpochMs
                    )
                }
            }
            if (evidenceRows.isNotEmpty()) dao.insertEvidence(evidenceRows)
            if (mergedCaps.isNotEmpty()) dao.upsertCapabilities(mergedCaps)
        }

        if (metadataPatches.isNotEmpty()) {
            val allEps = dao.getAllEndpoints()
            val patchesByModel = metadataPatches.associateBy { it.canonicalModelId }
            val updated = allEps.mapNotNull { ep ->
                val p = patchesByModel[ep.canonicalModelId] ?: return@mapNotNull null
                if (ep.providerId == "local") return@mapNotNull null // Local GGUF hardware caps are authoritative
                val tech = runCatching { json.decodeFromString<TechnicalMetadata>(ep.technicalJson) }.getOrDefault(TechnicalMetadata())
                val mergedContext = if (p.contextWindowTokens != null && (tech.contextWindowTokens == null || p.contextWindowTokens > tech.contextWindowTokens)) {
                    p.contextWindowTokens
                } else tech.contextWindowTokens
                val mergedVision = p.supportsVision ?: tech.supportsVision
                val mergedAudio = p.supportsAudio ?: tech.supportsAudio
                val mergedTools = p.supportsTools ?: tech.supportsTools
                val mergedReasoning = p.supportsReasoning ?: tech.supportsReasoning
                val mergedStructured = p.supportsStructuredOutput ?: tech.supportsStructuredOutput
                val mergedTech = tech.copy(
                    contextWindowTokens = mergedContext,
                    maxOutputTokens = p.maxOutputTokens ?: tech.maxOutputTokens,
                    supportsVision = mergedVision,
                    supportsAudio = mergedAudio,
                    supportsTools = mergedTools,
                    supportsFunctionCalling = mergedTools,
                    supportsReasoning = mergedReasoning,
                    supportsStructuredOutput = mergedStructured,
                    inputModalities = buildList {
                        add(com.neuron.ai.core.intelligence.Modality.TEXT)
                        if (mergedVision) add(com.neuron.ai.core.intelligence.Modality.IMAGE)
                        if (mergedAudio) add(com.neuron.ai.core.intelligence.Modality.AUDIO)
                    }
                )
                ep.copy(
                    pricingInputPer1M = ep.pricingInputPer1M ?: p.pricingInputPer1M,
                    pricingOutputPer1M = ep.pricingOutputPer1M ?: p.pricingOutputPer1M,
                    technicalJson = json.encodeToString(mergedTech)
                )
            }
            if (updated.isNotEmpty()) dao.upsertEndpoints(updated)
        }

        rebuildSnapshotFromDb()
    }

    suspend fun recordInternalBenchmarkResults(
        results: List<InternalBenchmarkResultRecord>
    ) = withContext(dispatchers.io) {
        if (results.isEmpty()) return@withContext
        results.forEach { res ->
            dao.insertBenchmarkResult(
                BenchmarkResultEntity(
                    id = res.id,
                    runId = res.runId,
                    canonicalModelId = res.canonicalModelId,
                    providerId = res.providerId,
                    remoteModelId = res.remoteModelId,
                    category = res.category.name,
                    testCaseId = res.testCaseId,
                    evaluationMethod = res.evaluationMethod.name,
                    isEvaluatorJudged = res.isEvaluatorJudged,
                    passed = res.passed,
                    normalizedScore = res.normalizedScore,
                    latencyMs = res.latencyMs,
                    inputTokens = res.inputTokens,
                    outputTokens = res.outputTokens,
                    estimatedCostUsd = res.estimatedCostUsd,
                    details = res.details,
                    timestampEpochMs = res.timestampEpochMs
                )
            )
        }

        // Aggregate per (canonicalModelId, category) separating objective vs evaluator-judged results
        val now = System.currentTimeMillis()
        val capEntities = mutableListOf<ModelCapabilityEntity>()
        val existing = dao.getAllCapabilities().associateBy { it.id }

        results.groupBy { it.canonicalModelId to it.category }.forEach { (key, group) ->
            val capId = "${key.first}::${key.second.name}"
            val objective = group.filter { !it.isEvaluatorJudged }
            val chosen = if (objective.isNotEmpty()) objective else group
            val isEvalOnly = objective.isEmpty()

            // Never let evaluator-only run overwrite a verified objective score
            if (isEvalOnly && existing[capId]?.evidenceSource == EvidenceSource.INTERNAL_LAB_OBJECTIVE.name) {
                return@forEach
            }

            val avg = chosen.map { it.normalizedScore }.average()
            val conf = (0.45 + (chosen.size.coerceAtMost(10) / 10.0) * 0.50) * (if (isEvalOnly) 0.80 else 1.0)
            capEntities += ModelCapabilityEntity(
                id = capId,
                canonicalModelId = key.first,
                category = key.second.name,
                score = avg,
                confidence = conf.coerceIn(0.0, 0.99),
                evidenceSource = if (isEvalOnly) EvidenceSource.INTERNAL_LAB_EVALUATOR.name else EvidenceSource.INTERNAL_LAB_OBJECTIVE.name,
                benchmarkName = "Neuron Benchmark Lab",
                benchmarkVersion = "lab-1.0",
                evaluationDateEpochMs = now,
                sampleCount = chosen.size,
                isEvaluatorEstimated = isEvalOnly,
                updatedAtEpochMs = now
            )
        }
        if (capEntities.isNotEmpty()) dao.upsertCapabilities(capEntities)
        rebuildSnapshotFromDb()
    }

    suspend fun upsertBenchmarkRun(entity: BenchmarkRunEntity) = withContext(dispatchers.io) {
        dao.upsertBenchmarkRun(entity)
    }

    suspend fun upsertProviderHealth(snapshot: HealthSnapshot) = withContext(dispatchers.io) {
        dao.upsertProviderHealth(
            ProviderHealthEntity(
                providerId = snapshot.targetId,
                state = snapshot.state.name,
                circuitState = snapshot.circuitState.name,
                avgLatencyMs = snapshot.avgLatencyMs,
                avgTtftMs = snapshot.avgTtftMs,
                avgTokensPerSecond = snapshot.avgTokensPerSecond,
                successRate = snapshot.successRate,
                errorRate = snapshot.errorRate,
                timeoutRate = snapshot.timeoutRate,
                consecutiveFailures = snapshot.consecutiveFailures,
                rateLimitedUntilEpochMs = snapshot.rateLimitedUntilEpochMs,
                cooldownUntilEpochMs = snapshot.cooldownUntilEpochMs,
                lastSuccessEpochMs = snapshot.lastSuccessEpochMs,
                lastFailureEpochMs = snapshot.lastFailureEpochMs,
                lastErrorSummary = snapshot.lastErrorSummary,
                authValid = snapshot.authValid,
                updatedAtEpochMs = snapshot.updatedAtEpochMs
            )
        )
        rebuildSnapshotFromDb()
    }

    suspend fun upsertModelHealth(providerId: String, modelId: String, snapshot: HealthSnapshot) = withContext(dispatchers.io) {
        dao.upsertModelHealth(
            ModelHealthEntity(
                targetKey = "$providerId::$modelId",
                providerId = providerId,
                modelId = modelId,
                state = snapshot.state.name,
                circuitState = snapshot.circuitState.name,
                avgLatencyMs = snapshot.avgLatencyMs,
                avgTtftMs = snapshot.avgTtftMs,
                avgTokensPerSecond = snapshot.avgTokensPerSecond,
                successRate = snapshot.successRate,
                errorRate = snapshot.errorRate,
                timeoutRate = snapshot.timeoutRate,
                consecutiveFailures = snapshot.consecutiveFailures,
                rateLimitedUntilEpochMs = snapshot.rateLimitedUntilEpochMs,
                cooldownUntilEpochMs = snapshot.cooldownUntilEpochMs,
                lastSuccessEpochMs = snapshot.lastSuccessEpochMs,
                lastFailureEpochMs = snapshot.lastFailureEpochMs,
                lastErrorSummary = snapshot.lastErrorSummary,
                updatedAtEpochMs = snapshot.updatedAtEpochMs
            )
        )
        rebuildSnapshotFromDb()
    }

    suspend fun setProviderEndpointsEnabled(providerId: String, enabled: Boolean) = withContext(dispatchers.io) {
        dao.setProviderEndpointsEnabled(providerId, enabled)
        rebuildSnapshotFromDb()
    }

    suspend fun recordPerformanceMetric(metric: PerformanceMetricEntity) = withContext(dispatchers.io) {
        dao.insertPerformanceMetric(metric)
    }

    suspend fun recordRoutingDecision(decision: RoutingDecision) = withContext(dispatchers.io) {
        dao.insertRoutingDecision(
            RoutingDecisionEntity(
                decisionId = decision.decisionId,
                conversationId = decision.conversationId,
                routingMode = decision.routingMode.name,
                taskCategory = decision.taskProfile.category.name,
                complexityLevel = decision.taskProfile.complexity.level,
                selectedProviderId = decision.selected?.providerId,
                selectedModelId = decision.selected?.modelId,
                topScore = decision.selected?.totalScore,
                summaryReason = decision.summaryReason,
                decisionJson = json.encodeToString(decision),
                orchestrationLatencyMs = decision.orchestrationLatencyMs,
                timestampEpochMs = decision.timestampEpochMs
            )
        )
    }

    suspend fun recordUserFeedback(
        decisionId: String,
        canonicalModelId: String,
        providerId: String,
        taskCategory: String,
        rating: Int,
        note: String? = null
    ) = withContext(dispatchers.io) {
        dao.insertRoutingFeedback(
            RoutingFeedbackEntity(
                id = "fb-${UUID.randomUUID().toString().take(10)}",
                decisionId = decisionId,
                canonicalModelId = canonicalModelId,
                providerId = providerId,
                taskCategory = taskCategory,
                rating = rating.coerceIn(-1, 1),
                note = note,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
        rebuildSnapshotFromDb()
    }

    suspend fun getExecutionState(requestId: String): RequestExecutionStateEntity? =
        dao.getExecutionState(requestId)

    suspend fun upsertExecutionState(state: RequestExecutionStateEntity) = withContext(dispatchers.io) {
        dao.upsertExecutionState(state)
    }

    suspend fun recordRecoveryEvent(event: RecoveryEventEntity) = withContext(dispatchers.io) {
        dao.insertRecoveryEvent(event)
    }

    suspend fun getRecentRoutingDecisions(): List<RoutingDecision> = withContext(dispatchers.io) {
        dao.getRecentRoutingDecisions().mapNotNull { row ->
            runCatching { json.decodeFromString<RoutingDecision>(row.decisionJson) }.getOrNull()
        }
    }

    suspend fun getRecentPerformanceMetrics(): List<PerformanceMetricEntity> = withContext(dispatchers.io) {
        dao.getRecentPerformanceMetrics()
    }

    suspend fun getRecentRecoveryEvents(): List<RecoveryEventEntity> = withContext(dispatchers.io) {
        dao.getRecentRecoveryEvents()
    }

    private fun ProviderHealthEntity.toSnapshot() = HealthSnapshot(
        targetId = providerId,
        scope = HealthScope.PROVIDER,
        state = runCatching { HealthState.valueOf(state) }.getOrDefault(HealthState.HEALTHY),
        circuitState = runCatching { CircuitState.valueOf(circuitState) }.getOrDefault(CircuitState.CLOSED),
        avgLatencyMs = avgLatencyMs,
        avgTtftMs = avgTtftMs,
        avgTokensPerSecond = avgTokensPerSecond,
        successRate = successRate,
        errorRate = errorRate,
        timeoutRate = timeoutRate,
        consecutiveFailures = consecutiveFailures,
        rateLimitedUntilEpochMs = rateLimitedUntilEpochMs,
        cooldownUntilEpochMs = cooldownUntilEpochMs,
        lastSuccessEpochMs = lastSuccessEpochMs,
        lastFailureEpochMs = lastFailureEpochMs,
        lastErrorSummary = lastErrorSummary,
        authValid = authValid,
        updatedAtEpochMs = updatedAtEpochMs
    )

    private fun ModelHealthEntity.toSnapshot() = HealthSnapshot(
        targetId = targetKey,
        scope = HealthScope.MODEL,
        state = runCatching { HealthState.valueOf(state) }.getOrDefault(HealthState.HEALTHY),
        circuitState = runCatching { CircuitState.valueOf(circuitState) }.getOrDefault(CircuitState.CLOSED),
        avgLatencyMs = avgLatencyMs,
        avgTtftMs = avgTtftMs,
        avgTokensPerSecond = avgTokensPerSecond,
        successRate = successRate,
        errorRate = errorRate,
        timeoutRate = timeoutRate,
        consecutiveFailures = consecutiveFailures,
        rateLimitedUntilEpochMs = rateLimitedUntilEpochMs,
        cooldownUntilEpochMs = cooldownUntilEpochMs,
        lastSuccessEpochMs = lastSuccessEpochMs,
        lastFailureEpochMs = lastFailureEpochMs,
        lastErrorSummary = lastErrorSummary,
        authValid = true,
        updatedAtEpochMs = updatedAtEpochMs
    )
}
