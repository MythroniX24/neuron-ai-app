package com.neuron.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface IntelligenceDao {

    // ---- Models & Endpoints ----
    @Query("SELECT * FROM models ORDER BY displayName ASC")
    fun observeModels(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models")
    suspend fun getAllModels(): List<ModelEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModels(items: List<ModelEntity>)

    @Query("SELECT * FROM model_endpoints")
    fun observeEndpoints(): Flow<List<ModelEndpointEntity>>

    @Query("SELECT * FROM model_endpoints")
    suspend fun getAllEndpoints(): List<ModelEndpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEndpoints(items: List<ModelEndpointEntity>)

    @Query("UPDATE model_endpoints SET enabled = :enabled WHERE providerId = :providerId")
    suspend fun setProviderEndpointsEnabled(providerId: String, enabled: Boolean)

    @Query("UPDATE model_endpoints SET isAvailable = 0 WHERE providerId = :providerId AND isManual = 0 AND lastSyncedAtEpochMs < :syncTimestamp")
    suspend fun markStaleRemoteEndpointsUnavailable(providerId: String, syncTimestamp: Long)

    // ---- Capabilities & Evidence ----
    @Query("SELECT * FROM model_capabilities")
    fun observeCapabilities(): Flow<List<ModelCapabilityEntity>>

    @Query("SELECT * FROM model_capabilities")
    suspend fun getAllCapabilities(): List<ModelCapabilityEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCapabilities(items: List<ModelCapabilityEntity>)

    @Query("SELECT * FROM capability_evidence WHERE canonicalModelId = :canonicalModelId ORDER BY recordedAtEpochMs DESC")
    suspend fun getEvidenceForModel(canonicalModelId: String): List<CapabilityEvidenceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvidence(items: List<CapabilityEvidenceEntity>)

    // ---- External Benchmarks ----
    @Query("SELECT * FROM external_benchmarks ORDER BY fetchedAtEpochMs DESC")
    fun observeExternalBenchmarks(): Flow<List<ExternalBenchmarkEntity>>

    @Query("SELECT * FROM external_benchmarks")
    suspend fun getAllExternalBenchmarks(): List<ExternalBenchmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExternalBenchmarks(items: List<ExternalBenchmarkEntity>)

    // ---- Benchmark Lab ----
    @Query("SELECT * FROM benchmark_runs ORDER BY startedAtEpochMs DESC LIMIT 50")
    fun observeBenchmarkRuns(): Flow<List<BenchmarkRunEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBenchmarkRun(run: BenchmarkRunEntity)

    @Query("SELECT * FROM benchmark_results WHERE runId = :runId ORDER BY timestampEpochMs ASC")
    fun observeBenchmarkResults(runId: String): Flow<List<BenchmarkResultEntity>>

    @Query("SELECT * FROM benchmark_results ORDER BY timestampEpochMs DESC LIMIT 500")
    suspend fun getRecentBenchmarkResults(): List<BenchmarkResultEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBenchmarkResult(result: BenchmarkResultEntity)

    // ---- Health ----
    @Query("SELECT * FROM provider_health ORDER BY providerId ASC")
    fun observeProviderHealth(): Flow<List<ProviderHealthEntity>>

    @Query("SELECT * FROM provider_health")
    suspend fun getAllProviderHealth(): List<ProviderHealthEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProviderHealth(entity: ProviderHealthEntity)

    @Query("SELECT * FROM model_health ORDER BY targetKey ASC")
    fun observeModelHealth(): Flow<List<ModelHealthEntity>>

    @Query("SELECT * FROM model_health")
    suspend fun getAllModelHealth(): List<ModelHealthEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModelHealth(entity: ModelHealthEntity)

    // ---- Telemetry & Learning ----
    @Query("SELECT * FROM performance_metrics ORDER BY timestampEpochMs DESC LIMIT 500")
    suspend fun getRecentPerformanceMetrics(): List<PerformanceMetricEntity>

    @Query("SELECT * FROM performance_metrics WHERE canonicalModelId = :canonicalModelId ORDER BY timestampEpochMs DESC LIMIT 100")
    suspend fun getMetricsForModel(canonicalModelId: String): List<PerformanceMetricEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPerformanceMetric(metric: PerformanceMetricEntity)

    @Query("DELETE FROM performance_metrics WHERE timestampEpochMs < :cutoffEpochMs")
    suspend fun pruneOldMetrics(cutoffEpochMs: Long)

    // ---- Routing Decisions, Feedback & Policies ----
    @Query("SELECT * FROM routing_decisions ORDER BY timestampEpochMs DESC LIMIT 100")
    fun observeRoutingDecisions(): Flow<List<RoutingDecisionEntity>>

    @Query("SELECT * FROM routing_decisions ORDER BY timestampEpochMs DESC LIMIT 200")
    suspend fun getRecentRoutingDecisions(): List<RoutingDecisionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoutingDecision(decision: RoutingDecisionEntity)

    @Query("SELECT * FROM routing_feedback ORDER BY createdAtEpochMs DESC LIMIT 200")
    suspend fun getRecentFeedback(): List<RoutingFeedbackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoutingFeedback(feedback: RoutingFeedbackEntity)

    @Query("SELECT * FROM routing_policies")
    fun observeRoutingPolicies(): Flow<List<RoutingPolicyEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoutingPolicy(policy: RoutingPolicyEntity)

    // ---- Request Execution States & Recovery Logs ----
    @Query("SELECT * FROM request_execution_states WHERE requestId = :requestId LIMIT 1")
    suspend fun getExecutionState(requestId: String): RequestExecutionStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExecutionState(state: RequestExecutionStateEntity)

    @Query("SELECT * FROM recovery_events ORDER BY timestampEpochMs DESC LIMIT 120")
    fun observeRecoveryEvents(): Flow<List<RecoveryEventEntity>>

    @Query("SELECT * FROM recovery_events ORDER BY timestampEpochMs DESC LIMIT 200")
    suspend fun getRecentRecoveryEvents(): List<RecoveryEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecoveryEvent(event: RecoveryEventEntity)
}
