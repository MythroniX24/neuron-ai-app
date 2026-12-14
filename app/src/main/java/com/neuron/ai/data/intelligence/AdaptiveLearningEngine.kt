package com.neuron.ai.data.intelligence

import com.neuron.ai.core.intelligence.RouterBenchmarkReport
import com.neuron.ai.core.intelligence.RoutingDecision
import com.neuron.ai.core.intelligence.RuntimeMetricsSummary
import com.neuron.ai.data.db.PerformanceMetricEntity
import com.neuron.ai.data.db.RecoveryEventEntity
import com.neuron.ai.data.db.RoutingFeedbackEntity
import kotlin.math.exp

/**
 * Controlled self-learning statistical aggregator (§12) and router benchmark
 * evaluator (§14).
 *
 * Safeguards:
 * - Minimum sample threshold ([MIN_SAMPLES] = 5) before adjusting rankings
 * - Exponential recency decay (half-life = 7 days)
 * - Outlier clamping on latency metrics
 * - Never overwrites external or verified internal benchmark evidence
 */
object AdaptiveLearningEngine {

    const val MIN_SAMPLES = 5
    private const val HALF_LIFE_MS = 7.0 * 86_400_000.0

    fun summarizeRuntime(
        metrics: List<PerformanceMetricEntity>,
        feedback: List<RoutingFeedbackEntity>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): RuntimeMetricsSummary {
        if (metrics.isEmpty() && feedback.isEmpty()) {
            return RuntimeMetricsSummary()
        }

        val total = metrics.size
        val succeeded = metrics.count { it.succeeded }
        val failed = metrics.count { !it.succeeded }
        val timedOut = metrics.count { it.timedOut }
        val rateLimited = metrics.count { it.errorCategory == "TEMPORARY" && it.httpCodeFallback() == 429 }

        // Outlier-resistant latency summary (trim top/bottom 10% when N >= 6)
        val sortedLatencies = metrics.filter { it.latencyMs > 0L }.map { it.latencyMs.toDouble() }.sorted()
        val avgLat = if (sortedLatencies.isEmpty()) null else winsorizedMean(sortedLatencies)
        val p95Lat = if (sortedLatencies.isEmpty()) null else {
            val idx = ((sortedLatencies.size - 1) * 0.95).toInt().coerceIn(0, sortedLatencies.lastIndex)
            sortedLatencies[idx]
        }

        val ttfts = metrics.mapNotNull { it.ttftMs?.toDouble() }.filter { it > 0.0 }.sorted()
        val avgTtft = if (ttfts.isEmpty()) null else winsorizedMean(ttfts)

        val tpsList = metrics.mapNotNull { it.tokensPerSecond }.filter { it > 0.0 && it < 1500.0 }.sorted()
        val avgTps = if (tpsList.isEmpty()) null else winsorizedMean(tpsList)

        // Recency-weighted performance delta for adaptive ranking (only active >= MIN_SAMPLES)
        var weightSum = 0.0
        var rewardSum = 0.0
        for (m in metrics) {
            val age = (nowEpochMs - m.timestampEpochMs).coerceAtLeast(0L).toDouble()
            val w = exp(-0.693147 * age / HALF_LIFE_MS)
            val obs = if (m.succeeded && !m.fallbackUsed) 1.0 else if (m.succeeded) 0.35 else -1.0
            weightSum += w
            rewardSum += w * obs
        }
        for (fb in feedback) {
            val age = (nowEpochMs - fb.createdAtEpochMs).coerceAtLeast(0L).toDouble()
            val w = exp(-0.693147 * age / HALF_LIFE_MS) * 1.4
            weightSum += w
            rewardSum += w * fb.rating.toDouble()
        }

        val sampleCount = metrics.size + feedback.size
        val confidence = if (sampleCount == 0) 0.0 else (1.0 - exp(-sampleCount / 12.0)).coerceIn(0.0, 0.95)
        val offset = if (sampleCount >= MIN_SAMPLES && weightSum > 0.0) {
            ((rewardSum / weightSum) * 10.0).coerceIn(-12.0, 12.0)
        } else {
            0.0
        }

        return RuntimeMetricsSummary(
            totalRequests = total,
            successfulRequests = succeeded,
            failedRequests = failed,
            timeoutRequests = timedOut,
            rateLimitedRequests = rateLimited,
            avgLatencyMs = avgLat,
            p95LatencyMs = p95Lat,
            avgTtftMs = avgTtft,
            avgTokensPerSecond = avgTps,
            adaptiveQualityOffset = offset,
            adaptiveSampleCount = sampleCount,
            adaptiveConfidence = confidence,
            lastSuccessEpochMs = metrics.firstOrNull { it.succeeded }?.timestampEpochMs,
            lastFailureEpochMs = metrics.firstOrNull { !it.succeeded }?.timestampEpochMs
        )
    }

    private fun PerformanceMetricEntity.httpCodeFallback(): Int? =
        if (errorCategory == "RATE_LIMIT") 429 else null

    private fun winsorizedMean(sorted: List<Double>): Double {
        if (sorted.size < 6) return sorted.average()
        val trim = (sorted.size * 0.1).toInt().coerceAtLeast(1)
        val low = sorted[trim]
        val high = sorted[sorted.lastIndex - trim]
        return sorted.map { it.coerceIn(low, high) }.average()
    }
}

/**
 * Evaluates router effectiveness across logged decisions, metrics, shadow evaluations,
 * and recovery events (§14).
 */
object RouterEvaluator {

    fun evaluate(
        decisions: List<RoutingDecision>,
        metrics: List<PerformanceMetricEntity>,
        recoveryEvents: List<RecoveryEventEntity>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): RouterBenchmarkReport {
        if (decisions.isEmpty()) {
            return RouterBenchmarkReport(
                sampleCount = 0,
                routingAccuracyRate = 1.0,
                qualityRetentionRate = 1.0,
                avgRoutingLatencyMs = 0.0,
                estimatedCostSavingsPercent = 0.0,
                fallbackRate = 0.0,
                wrongRoutingRate = 0.0,
                avgRecoveryTimeMs = 0.0,
                avgCandidateRegret = 0.0,
                generatedAtEpochMs = nowEpochMs
            )
        }

        val validDecisions = decisions.filter { it.selected != null }
        val avgRoutingLatency = decisions.map { it.orchestrationLatencyMs.toDouble() }.average()

        // Quality retention vs shadow MAXIMUM_QUALITY baseline
        val retentions = validDecisions.mapNotNull { d ->
            val chosen = d.selected ?: return@mapNotNull null
            val maxQ = d.shadowEvaluations.firstOrNull { it.shadowMode.name == "MAXIMUM_QUALITY" }?.topScore
                ?: chosen.totalScore
            if (maxQ <= 0.0) 1.0 else (chosen.totalScore / maxQ).coerceIn(0.0, 1.0)
        }
        val qualityRetention = if (retentions.isEmpty()) 1.0 else retentions.average()
        val avgRegret = if (retentions.isEmpty()) 0.0 else retentions.map { (1.0 - it) * 100.0 }.average()

        val fallbackRate = if (metrics.isEmpty()) 0.0 else {
            metrics.count { it.fallbackUsed }.toDouble() / metrics.size
        }
        val wrongRoutingRate = if (metrics.isEmpty()) 0.0 else {
            metrics.count { !it.succeeded && !it.fallbackUsed }.toDouble() / metrics.size
        }
        val accuracy = (1.0 - wrongRoutingRate - fallbackRate * 0.5).coerceIn(0.0, 1.0)

        val avgRecoveryMs = if (recoveryEvents.isEmpty()) 0.0 else {
            recoveryEvents.map { it.recoveryDurationMs.toDouble() }.average()
        }

        // Approximate cost savings when ECONOMY/BALANCED picks lower-cost candidates
        val costScores = validDecisions.mapNotNull { it.selected?.costComponent }
        val savings = if (costScores.isEmpty()) 0.0 else {
            ((costScores.average() - 50.0).coerceAtLeast(0.0) * 0.8).coerceIn(0.0, 80.0)
        }

        return RouterBenchmarkReport(
            sampleCount = decisions.size,
            routingAccuracyRate = accuracy,
            qualityRetentionRate = qualityRetention,
            avgRoutingLatencyMs = avgRoutingLatency,
            estimatedCostSavingsPercent = savings,
            fallbackRate = fallbackRate,
            wrongRoutingRate = wrongRoutingRate,
            avgRecoveryTimeMs = avgRecoveryMs,
            avgCandidateRegret = avgRegret,
            generatedAtEpochMs = nowEpochMs
        )
    }
}
