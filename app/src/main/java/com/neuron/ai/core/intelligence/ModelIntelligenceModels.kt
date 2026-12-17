package com.neuron.ai.core.intelligence

import kotlinx.serialization.Serializable

/**
 * Capability dimensions tracked for every AI model across external benchmarks,
 * internal lab evaluations, and real runtime telemetry. Unknown capabilities remain
 * null/UNKNOWN rather than fabricated numbers.
 */
@Serializable
enum class CapabilityCategory(val displayName: String) {
    GENERAL_INTELLIGENCE("General Intelligence"),
    CODING("Coding"),
    DEBUGGING("Debugging"),
    MATHEMATICS("Mathematics"),
    LOGICAL_REASONING("Logical Reasoning"),
    SCIENTIFIC_REASONING("Scientific Reasoning"),
    CREATIVE_WRITING("Creative Writing"),
    INSTRUCTION_FOLLOWING("Instruction Following"),
    VISION("Vision"),
    AUDIO("Audio"),
    MULTILINGUAL("Multilingual"),
    LONG_CONTEXT("Long Context Retrieval"),
    TOOL_CALLING("Tool Calling"),
    FUNCTION_CALLING("Function Calling"),
    STRUCTURED_OUTPUT("Structured Output"),
    DATA_ANALYSIS("Data Analysis"),
    AGENTIC("Agentic Tasks")
}

/**
 * A & B: Canonical model identity & normalized family/version/alias info.
 */
@Serializable
data class ModelIdentity(
    val canonicalId: String,
    val displayName: String,
    val family: String,
    val version: String? = null,
    val aliases: List<String> = emptyList(),
    val isLocal: Boolean = false,
    val isDeprecated: Boolean = false,
    val discoveredAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L
)

/**
 * B: Provider-specific endpoint metadata for a discovered or manually registered model.
 */
@Serializable
data class ModelEndpointInfo(
    val id: String,
    val canonicalModelId: String,
    val providerId: String,
    val providerName: String,
    val providerKind: String,
    val baseUrl: String,
    val remoteModelId: String,
    val enabled: Boolean = true,
    val isManual: Boolean = false,
    val isAvailable: Boolean = true,
    val privacyTier: PrivacyTier = PrivacyTier.CLOUD_STANDARD,
    val pricingInputPer1M: Double? = null,
    val pricingOutputPer1M: Double? = null,
    val technical: TechnicalMetadata = TechnicalMetadata(),
    val lastSyncedAtEpochMs: Long = 0L
)

@Serializable
enum class PrivacyTier {
    LOCAL_DEVICE,
    PRIVATE_SELF_HOSTED,
    CLOUD_ZERO_RETENTION,
    CLOUD_STANDARD
}

/**
 * C: Objective technical capabilities (kept strictly separated from measured quality scores).
 */
@Serializable
data class TechnicalMetadata(
    val supportsStreaming: Boolean = true,
    val supportsTools: Boolean = false,
    val supportsFunctionCalling: Boolean = false,
    val supportsVision: Boolean = false,
    val supportsAudio: Boolean = false,
    val supportsStructuredOutput: Boolean = false,
    val supportsReasoning: Boolean = false,
    val supportedReasoningEfforts: List<String> = emptyList(),
    val contextWindowTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    val inputModalities: List<Modality> = listOf(Modality.TEXT),
    val outputModalities: List<Modality> = listOf(Modality.TEXT)
)

/**
 * D & E: Measured capability score with explicit provenance. Null [score] means UNKNOWN.
 */
@Serializable
data class CapabilityScore(
    val category: CapabilityCategory,
    /** Normalized 0.0..100.0 score ONLY when verified evidence exists; null = UNKNOWN. */
    val score: Double? = null,
    /** 0.0..1.0 confidence factoring sample count, recency, and objectivity. */
    val confidence: Double = 0.0,
    val evidenceSource: EvidenceSource = EvidenceSource.UNKNOWN,
    val benchmarkName: String? = null,
    val benchmarkVersion: String? = null,
    val evaluationDateEpochMs: Long? = null,
    val sampleCount: Int = 0,
    val isEvaluatorEstimated: Boolean = false
)

@Serializable
enum class EvidenceSource {
    UNKNOWN,
    INTERNAL_LAB_OBJECTIVE,
    INTERNAL_LAB_EVALUATOR,
    EXTERNAL_ARTIFICIAL_ANALYSIS,
    EXTERNAL_HUGGINGFACE,
    EXTERNAL_LIVEBENCH,
    EXTERNAL_LMARENA,
    EXTERNAL_OPENROUTER_METADATA,
    RUNTIME_OBSERVATION
}

/**
 * D: Raw external benchmark observation preserved separately from internal results.
 */
@Serializable
data class ExternalBenchmarkRecord(
    val id: String,
    val canonicalModelId: String,
    val externalModelRef: String,
    val sourceName: String,
    val benchmarkName: String,
    val category: CapabilityCategory,
    val rawScore: Double,
    val rawScale: String,
    val normalizedScore: Double,
    val benchmarkVersion: String = "v1",
    val fetchedAtEpochMs: Long = 0L,
    val publishedAtEpochMs: Long? = null,
    val isStale: Boolean = false,
    val hasConflict: Boolean = false
)

/**
 * E: Internal lab benchmark result for one task/run.
 */
@Serializable
data class InternalBenchmarkResultRecord(
    val id: String,
    val runId: String,
    val canonicalModelId: String,
    val providerId: String,
    val remoteModelId: String,
    val category: CapabilityCategory,
    val testCaseId: String,
    val evaluationMethod: EvaluationMethod,
    val isEvaluatorJudged: Boolean,
    val passed: Boolean,
    val normalizedScore: Double,
    val latencyMs: Long,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val estimatedCostUsd: Double? = null,
    val details: String? = null,
    val timestampEpochMs: Long = 0L
)

@Serializable
enum class EvaluationMethod {
    EXACT_MATCH,
    REGEX_OR_NUMERIC,
    JSON_SCHEMA_VALIDATION,
    CODE_VALIDATION,
    REFERENCE_BASED,
    INDEPENDENT_EVALUATOR_LLM,
    HUMAN_FEEDBACK
}

/**
 * F & G: Aggregated runtime performance & reliability statistics.
 */
@Serializable
data class RuntimeMetricsSummary(
    val totalRequests: Int = 0,
    val successfulRequests: Int = 0,
    val failedRequests: Int = 0,
    val timeoutRequests: Int = 0,
    val rateLimitedRequests: Int = 0,
    val avgLatencyMs: Double? = null,
    val p95LatencyMs: Double? = null,
    val avgTtftMs: Double? = null,
    val avgTokensPerSecond: Double? = null,
    val adaptiveQualityOffset: Double = 0.0,
    val adaptiveSampleCount: Int = 0,
    val adaptiveConfidence: Double = 0.0,
    val lastSuccessEpochMs: Long? = null,
    val lastFailureEpochMs: Long? = null
) {
    val successRate: Double?
        get() = if (totalRequests > 0) successfulRequests.toDouble() / totalRequests else null

    val errorRate: Double?
        get() = if (totalRequests > 0) failedRequests.toDouble() / totalRequests else null

    val timeoutRate: Double?
        get() = if (totalRequests > 0) timeoutRequests.toDouble() / totalRequests else null
}

/**
 * H: Freshness & completeness summary for a model's evidence profile.
 */
@Serializable
data class EvidenceFreshness(
    val hasVerifiedInternalBenchmarks: Boolean = false,
    val hasExternalBenchmarks: Boolean = false,
    val hasRuntimeTelemetry: Boolean = false,
    val overallConfidence: Double = 0.0,
    val staleCategories: List<CapabilityCategory> = emptyList(),
    val lastUpdatedEpochMs: Long = 0L
)

/**
 * Complete intelligence dossier for a routable `(providerId, modelId)` candidate.
 */
@Serializable
data class EnrichedModelRecord(
    val identity: ModelIdentity,
    val endpoint: ModelEndpointInfo,
    val capabilityScores: Map<CapabilityCategory, CapabilityScore> = emptyMap(),
    val externalBenchmarks: List<ExternalBenchmarkRecord> = emptyList(),
    val runtimeMetrics: RuntimeMetricsSummary = RuntimeMetricsSummary(),
    val providerHealth: HealthSnapshot = HealthSnapshot(targetId = endpoint.providerId, scope = HealthScope.PROVIDER),
    val modelHealth: HealthSnapshot = HealthSnapshot(
        targetId = "${endpoint.providerId}::${endpoint.remoteModelId}",
        scope = HealthScope.MODEL
    ),
    val freshness: EvidenceFreshness = EvidenceFreshness()
)

@Serializable
enum class HealthScope { PROVIDER, ENDPOINT, MODEL, LOCAL_RUNTIME }

@Serializable
enum class HealthState { HEALTHY, DEGRADED, UNHEALTHY, RATE_LIMITED, CIRCUIT_OPEN, DISABLED }

@Serializable
enum class CircuitState { CLOSED, OPEN, HALF_OPEN }

@Serializable
data class HealthSnapshot(
    val targetId: String,
    val scope: HealthScope,
    val state: HealthState = HealthState.HEALTHY,
    val circuitState: CircuitState = CircuitState.CLOSED,
    val avgLatencyMs: Double? = null,
    val avgTtftMs: Double? = null,
    val avgTokensPerSecond: Double? = null,
    val successRate: Double? = null,
    val errorRate: Double? = null,
    val timeoutRate: Double? = null,
    val consecutiveFailures: Int = 0,
    val rateLimitedUntilEpochMs: Long? = null,
    val cooldownUntilEpochMs: Long? = null,
    val lastSuccessEpochMs: Long? = null,
    val lastFailureEpochMs: Long? = null,
    val lastErrorSummary: String? = null,
    val authValid: Boolean = true,
    val updatedAtEpochMs: Long = 0L
)

@Serializable
enum class Modality { TEXT, IMAGE, AUDIO, CODE, DOCUMENT }

@Serializable
enum class TaskCategory(val primaryCapabilities: List<CapabilityCategory>) {
    SIMPLE_QA(listOf(CapabilityCategory.GENERAL_INTELLIGENCE, CapabilityCategory.INSTRUCTION_FOLLOWING)),
    CODING(listOf(CapabilityCategory.CODING, CapabilityCategory.INSTRUCTION_FOLLOWING)),
    DEBUGGING(listOf(CapabilityCategory.DEBUGGING, CapabilityCategory.CODING, CapabilityCategory.LOGICAL_REASONING)),
    CODEBASE_ANALYSIS(listOf(CapabilityCategory.CODING, CapabilityCategory.LONG_CONTEXT, CapabilityCategory.LOGICAL_REASONING)),
    MATHEMATICS(listOf(CapabilityCategory.MATHEMATICS, CapabilityCategory.LOGICAL_REASONING)),
    LOGICAL_REASONING(listOf(CapabilityCategory.LOGICAL_REASONING, CapabilityCategory.GENERAL_INTELLIGENCE)),
    SCIENTIFIC_ANALYSIS(listOf(CapabilityCategory.SCIENTIFIC_REASONING, CapabilityCategory.LOGICAL_REASONING)),
    CREATIVE_WRITING(listOf(CapabilityCategory.CREATIVE_WRITING, CapabilityCategory.INSTRUCTION_FOLLOWING)),
    DATA_ANALYSIS(listOf(CapabilityCategory.DATA_ANALYSIS, CapabilityCategory.MATHEMATICS)),
    MULTIMODAL_VISION(listOf(CapabilityCategory.VISION, CapabilityCategory.GENERAL_INTELLIGENCE)),
    AUDIO_PROCESSING(listOf(CapabilityCategory.AUDIO, CapabilityCategory.INSTRUCTION_FOLLOWING)),
    MULTILINGUAL(listOf(CapabilityCategory.MULTILINGUAL, CapabilityCategory.INSTRUCTION_FOLLOWING)),
    AGENTIC_WORKFLOW(listOf(CapabilityCategory.AGENTIC, CapabilityCategory.TOOL_CALLING, CapabilityCategory.FUNCTION_CALLING)),
    STRUCTURED_EXTRACTION(listOf(CapabilityCategory.STRUCTURED_OUTPUT, CapabilityCategory.INSTRUCTION_FOLLOWING)),
    LONG_CONTEXT_RETRIEVAL(listOf(CapabilityCategory.LONG_CONTEXT, CapabilityCategory.GENERAL_INTELLIGENCE))
}

@Serializable
enum class TaskComplexity(val level: Int, val label: String) {
    LEVEL_1_SIMPLE(1, "Simple"),
    LEVEL_2_MEDIUM(2, "Medium"),
    LEVEL_3_COMPLEX(3, "Complex"),
    LEVEL_4_EXPERT(4, "Expert")
}

@Serializable
enum class OutputFormat { PROSE, CODE, JSON, MARKDOWN_TABLE, HTML_APP, DIAGRAM }

@Serializable
enum class PrivacyRequirement { NORMAL, SENSITIVE, LOCAL_ONLY }

@Serializable
enum class PriorityMode { BALANCED, QUALITY, SPEED, COST }

/**
 * Structured output of [TaskAnalyzer] consumed by [ModelScoringEngine] and [ParallelOrchestrator].
 */
@Serializable
data class TaskProfile(
    val category: TaskCategory,
    val complexity: TaskComplexity,
    val requiredCapabilities: List<CapabilityCategory>,
    val reasoningRequired: Boolean,
    val inputModalities: Set<Modality>,
    val outputFormat: OutputFormat,
    val estimatedContextTokens: Int,
    val contextRequirement: String, // "low", "medium", "high"
    val toolCallingRequired: Boolean,
    val programmingLanguage: String? = null,
    val privacyRequirement: PrivacyRequirement = PrivacyRequirement.NORMAL,
    val costPreference: PriorityMode = PriorityMode.BALANCED,
    val latencyPriority: PriorityMode = PriorityMode.BALANCED,
    val isAmbiguous: Boolean = false,
    val supportsMultiModelDecomposition: Boolean = false,
    val analysisSource: String = "deterministic",
    val analysisTimeMs: Long = 0L,
    val contextSummaryUsed: String? = null,
    val semanticConfidence: Double? = null
)

@Serializable
enum class RoutingMode(val displayName: String, val description: String) {
    BALANCED("Balanced", "Balances capability quality, speed, reliability, and cost."),
    MAXIMUM_QUALITY("Maximum Quality", "Prioritizes highest benchmark quality and reasoning strength."),
    FASTEST("Fastest", "Prioritizes low latency, fast time-to-first-token, and throughput."),
    ECONOMY("Economy", "Minimizes API cost while meeting minimum capability constraints."),
    LOCAL_ONLY("Local Only", "Restricts routing exclusively to on-device GGUF models."),
    PRIVACY_FIRST("Privacy First", "Prefers on-device or private/zero-retention endpoints.")
}

@Serializable
data class ScoringWeights(
    val qualityWeight: Double = 0.34,
    val capabilityMatchWeight: Double = 0.18,
    val reasoningWeight: Double = 0.14,
    val reliabilityWeight: Double = 0.14,
    val latencyWeight: Double = 0.10,
    val costWeight: Double = 0.06,
    val confidenceWeight: Double = 0.04
)

@Serializable
data class RoutingPreferenceConfig(
    val mode: RoutingMode = RoutingMode.BALANCED,
    val customWeights: ScoringWeights? = null,
    val maxCostPer1MTokensUsd: Double? = null,
    val speculativeExecutionEnabled: Boolean = false,
    val multiModelOrchestrationEnabled: Boolean = true,
    val showTransparentStatus: Boolean = true,
    val llmAnalyzerEnabled: Boolean = false,
    val preferredProviderIds: Set<String> = emptySet(),
    val excludedModelKeys: Set<String> = emptySet(),
    val maxFallbackCandidates: Int = 6,
    val semanticRouterEnabled: Boolean = true,
    val semanticRouterModelId: SemanticRouterModelId = SemanticRouterModelId.MULTILINGUAL_E5_SMALL,
    val contextAwareRoutingEnabled: Boolean = true,
    val contextHistoryTurns: Int = 6,
    val semanticMemorySearchEnabled: Boolean = true,
    val effortControlByAuto: Boolean = true,
    val semanticMinConfidence: Double = 0.24,
    val semanticUnloadIdleMinutes: Int = 10
)

@Serializable
data class CandidateRejection(
    val providerId: String,
    val modelId: String,
    val reason: String
)

@Serializable
data class CandidateScoreBreakdown(
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val displayName: String,
    val isLocal: Boolean,
    val totalScore: Double,
    val qualityComponent: Double,
    val capabilityComponent: Double,
    val reasoningComponent: Double,
    val reliabilityComponent: Double,
    val latencyComponent: Double,
    val costComponent: Double,
    val confidenceComponent: Double,
    val knownEvidenceCount: Int,
    val totalRequestedCapabilities: Int,
    val explanationBullets: List<String>,
    val recommendedEffort: String? = null
)

@Serializable
data class ShadowDecisionRecord(
    val shadowMode: RoutingMode,
    val selectedProviderId: String?,
    val selectedModelId: String?,
    val topScore: Double?
)

@Serializable
data class RoutingDecision(
    val decisionId: String,
    val conversationId: String,
    val timestampEpochMs: Long,
    val routingMode: RoutingMode,
    val taskProfile: TaskProfile,
    val selected: CandidateScoreBreakdown?,
    val fallbackQueue: List<CandidateScoreBreakdown>,
    val rejected: List<CandidateRejection>,
    val summaryReason: String,
    val shadowEvaluations: List<ShadowDecisionRecord> = emptyList(),
    val orchestrationLatencyMs: Long = 0L
)

@Serializable
enum class ErrorCategory {
    TEMPORARY,
    PERMANENT,
    REQUEST_SPECIFIC,
    AUTHENTICATION,
    PROVIDER_OUTAGE,
    MODEL_UNAVAILABLE,
    NETWORK
}

@Serializable
data class FaultClassification(
    val httpCode: Int? = null,
    val category: ErrorCategory,
    val isRetryableSameModel: Boolean,
    val shouldFallbackToOtherCandidate: Boolean,
    val shouldOpenProviderCircuit: Boolean,
    val shouldOpenModelCircuit: Boolean,
    val suggestedRetryAfterMs: Long? = null,
    val userSummary: String,
    val rawMessage: String
)

@Serializable
data class SubtaskSpec(
    val id: String,
    val title: String,
    val prompt: String,
    val roleHint: String,
    val taskProfile: TaskProfile,
    val dependsOn: List<String> = emptyList()
)

@Serializable
data class MultiModelPlan(
    val planId: String,
    val originalPrompt: String,
    val subtasks: List<SubtaskSpec>,
    val synthesisPromptPrefix: String
)

@Serializable
data class RouterBenchmarkReport(
    val sampleCount: Int,
    val routingAccuracyRate: Double,
    val qualityRetentionRate: Double,
    val avgRoutingLatencyMs: Double,
    val estimatedCostSavingsPercent: Double,
    val fallbackRate: Double,
    val wrongRoutingRate: Double,
    val avgRecoveryTimeMs: Double,
    val avgCandidateRegret: Double,
    val generatedAtEpochMs: Long
)
