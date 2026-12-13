package com.neuron.ai.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey val canonicalId: String,
    val displayName: String,
    val family: String,
    val version: String?,
    val aliasesJson: String,
    val isLocal: Boolean,
    val isDeprecated: Boolean,
    val discoveredAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "model_endpoints",
    indices = [Index("canonicalModelId"), Index("providerId")]
)
data class ModelEndpointEntity(
    @PrimaryKey val id: String,
    val canonicalModelId: String,
    val providerId: String,
    val providerName: String,
    val providerKind: String,
    val baseUrl: String,
    val remoteModelId: String,
    val enabled: Boolean,
    val isManual: Boolean,
    val isAvailable: Boolean,
    val privacyTier: String,
    val pricingInputPer1M: Double?,
    val pricingOutputPer1M: Double?,
    val technicalJson: String,
    val lastSyncedAtEpochMs: Long
)

@Entity(
    tableName = "model_capabilities",
    indices = [Index("canonicalModelId")]
)
data class ModelCapabilityEntity(
    @PrimaryKey val id: String,
    val canonicalModelId: String,
    val category: String,
    val score: Double?,
    val confidence: Double,
    val evidenceSource: String,
    val benchmarkName: String?,
    val benchmarkVersion: String?,
    val evaluationDateEpochMs: Long?,
    val sampleCount: Int,
    val isEvaluatorEstimated: Boolean,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "capability_evidence",
    indices = [Index("canonicalModelId"), Index("category")]
)
data class CapabilityEvidenceEntity(
    @PrimaryKey val id: String,
    val canonicalModelId: String,
    val category: String,
    val evidenceSource: String,
    val benchmarkName: String,
    val rawScore: Double,
    val normalizedScore: Double,
    val confidence: Double,
    val benchmarkVersion: String,
    val isEvaluatorEstimated: Boolean,
    val sampleCount: Int,
    val recordedAtEpochMs: Long
)

@Entity(
    tableName = "external_benchmarks",
    indices = [Index("canonicalModelId"), Index("sourceName")]
)
data class ExternalBenchmarkEntity(
    @PrimaryKey val id: String,
    val canonicalModelId: String,
    val externalModelRef: String,
    val sourceName: String,
    val benchmarkName: String,
    val category: String,
    val rawScore: Double,
    val rawScale: String,
    val normalizedScore: Double,
    val benchmarkVersion: String,
    val fetchedAtEpochMs: Long,
    val publishedAtEpochMs: Long?,
    val isStale: Boolean,
    val hasConflict: Boolean
)

@Entity(tableName = "benchmark_runs")
data class BenchmarkRunEntity(
    @PrimaryKey val id: String,
    val title: String,
    val categoriesJson: String,
    val status: String,
    val totalCases: Int,
    val completedCases: Int,
    val passedCases: Int,
    val totalCostUsd: Double,
    val budgetLimitUsd: Double?,
    val concurrencyLimit: Int,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long?,
    val errorSummary: String?
)

@Entity(
    tableName = "benchmark_results",
    indices = [Index("runId"), Index("canonicalModelId")]
)
data class BenchmarkResultEntity(
    @PrimaryKey val id: String,
    val runId: String,
    val canonicalModelId: String,
    val providerId: String,
    val remoteModelId: String,
    val category: String,
    val testCaseId: String,
    val evaluationMethod: String,
    val isEvaluatorJudged: Boolean,
    val passed: Boolean,
    val normalizedScore: Double,
    val latencyMs: Long,
    val inputTokens: Int?,
    val outputTokens: Int?,
    val estimatedCostUsd: Double?,
    val details: String?,
    val timestampEpochMs: Long
)

@Entity(tableName = "provider_health")
data class ProviderHealthEntity(
    @PrimaryKey val providerId: String,
    val state: String,
    val circuitState: String,
    val avgLatencyMs: Double?,
    val avgTtftMs: Double?,
    val avgTokensPerSecond: Double?,
    val successRate: Double?,
    val errorRate: Double?,
    val timeoutRate: Double?,
    val consecutiveFailures: Int,
    val rateLimitedUntilEpochMs: Long?,
    val cooldownUntilEpochMs: Long?,
    val lastSuccessEpochMs: Long?,
    val lastFailureEpochMs: Long?,
    val lastErrorSummary: String?,
    val authValid: Boolean,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "model_health",
    indices = [Index("providerId")]
)
data class ModelHealthEntity(
    @PrimaryKey val targetKey: String,
    val providerId: String,
    val modelId: String,
    val state: String,
    val circuitState: String,
    val avgLatencyMs: Double?,
    val avgTtftMs: Double?,
    val avgTokensPerSecond: Double?,
    val successRate: Double?,
    val errorRate: Double?,
    val timeoutRate: Double?,
    val consecutiveFailures: Int,
    val rateLimitedUntilEpochMs: Long?,
    val cooldownUntilEpochMs: Long?,
    val lastSuccessEpochMs: Long?,
    val lastFailureEpochMs: Long?,
    val lastErrorSummary: String?,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "performance_metrics",
    indices = [Index("canonicalModelId"), Index("timestampEpochMs")]
)
data class PerformanceMetricEntity(
    @PrimaryKey val id: String,
    val requestId: String,
    val providerId: String,
    val modelId: String,
    val canonicalModelId: String,
    val taskCategory: String,
    val latencyMs: Long,
    val ttftMs: Long?,
    val tokensPerSecond: Double?,
    val inputTokens: Int?,
    val outputTokens: Int?,
    val estimatedCostUsd: Double?,
    val succeeded: Boolean,
    val timedOut: Boolean,
    val fallbackUsed: Boolean,
    val errorCategory: String?,
    val timestampEpochMs: Long
)

@Entity(
    tableName = "routing_decisions",
    indices = [Index("conversationId"), Index("timestampEpochMs")]
)
data class RoutingDecisionEntity(
    @PrimaryKey val decisionId: String,
    val conversationId: String,
    val routingMode: String,
    val taskCategory: String,
    val complexityLevel: Int,
    val selectedProviderId: String?,
    val selectedModelId: String?,
    val topScore: Double?,
    val summaryReason: String,
    val decisionJson: String,
    val orchestrationLatencyMs: Long,
    val timestampEpochMs: Long
)

@Entity(
    tableName = "routing_feedback",
    indices = [Index("decisionId"), Index("canonicalModelId")]
)
data class RoutingFeedbackEntity(
    @PrimaryKey val id: String,
    val decisionId: String,
    val canonicalModelId: String,
    val providerId: String,
    val taskCategory: String,
    val rating: Int,
    val note: String?,
    val createdAtEpochMs: Long
)

@Entity(tableName = "routing_policies")
data class RoutingPolicyEntity(
    @PrimaryKey val id: String,
    val name: String,
    val mode: String,
    val configJson: String,
    val isActive: Boolean,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "request_execution_states",
    indices = [Index("conversationId"), Index("startedAtEpochMs")]
)
data class RequestExecutionStateEntity(
    @PrimaryKey val requestId: String,
    val conversationId: String,
    val currentProviderId: String?,
    val currentModelId: String?,
    val executionState: String,
    val retryCount: Int,
    val fallbackCount: Int,
    val partialResponseChars: Int,
    val providerMayHaveProcessed: Boolean,
    val fallbackHistoryJson: String,
    val startedAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "recovery_events",
    indices = [Index("requestId"), Index("timestampEpochMs")]
)
data class RecoveryEventEntity(
    @PrimaryKey val id: String,
    val requestId: String,
    val fromProviderId: String,
    val fromModelId: String,
    val toProviderId: String?,
    val toModelId: String?,
    val errorCategory: String,
    val httpCode: Int?,
    val actionTaken: String,
    val recoveryDurationMs: Long,
    val succeeded: Boolean,
    val detail: String,
    val timestampEpochMs: Long
)
