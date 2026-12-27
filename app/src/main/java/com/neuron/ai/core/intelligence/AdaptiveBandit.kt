package com.neuron.ai.core.intelligence

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * LiteLLM Auto Router v2 inspired Beta(alpha, beta) Thompson Sampling bandit
 * + O(1) conversational signal detection & mid-task stall detection.
 *
 * Zero network calls, deterministic/bounded state (SAMPLE_CAP = 200.0),
 * pure Kotlin math running in microseconds.
 */
object AdaptiveBandit {

    const val COLD_START_MASS = 10.0
    const val SAMPLE_CAP = 200.0
    private const val MAX_CELLS = 512
    private const val STRENGTH_BONUS = 0.12

    data class BanditCell(
        val alpha: Double,
        val beta: Double
    ) {
        val mean: Double
            get() {
                val total = alpha + beta
                return if (total > 0.0) (alpha / total).coerceIn(0.0, 1.0) else 0.5
            }

        val sampleCount: Double
            get() = (alpha + beta - COLD_START_MASS).coerceAtLeast(0.0)
    }

    private val cells = ConcurrentHashMap<String, BanditCell>()

    private fun key(category: TaskCategory, providerId: String, modelId: String): String =
        "${category.name}::$providerId::$modelId"

    fun cellFor(
        category: TaskCategory,
        providerId: String,
        modelId: String,
        canonicalId: String = modelId,
        isLocal: Boolean = false
    ): BanditCell {
        val k = key(category, providerId, modelId)
        cells[k]?.let { return it }
        if (cells.size >= MAX_CELLS) evictColdestQuarter()
        return cells.computeIfAbsent(k) {
            initialCell(category, modelId, canonicalId, isLocal)
        }
    }

    fun initialCell(
        category: TaskCategory,
        modelId: String,
        canonicalId: String = modelId,
        isLocal: Boolean = false
    ): BanditCell {
        val tierProfile = ModelTierRegistry.resolve(modelId, canonicalId, isLocal)
        val hasCategoryStrength = category.primaryCapabilities.any { it in tierProfile.strengths }
        val priorMean = (tierProfile.tier.baseBanditPrior + if (hasCategoryStrength) STRENGTH_BONUS else 0.0)
            .coerceIn(0.15, 0.94)
        return BanditCell(
            alpha = priorMean * COLD_START_MASS,
            beta = (1.0 - priorMean) * COLD_START_MASS
        )
    }

    /**
     * Thompson sample from Beta(alpha, beta) using Marsaglia & Tsang's Gamma sampler.
     * Falls back cleanly to posterior mean if a parameter is non-positive.
     */
    fun sampleQuality(cell: BanditCell, rng: Random = Random.Default): Double {
        if (cell.alpha <= 0.0 || cell.beta <= 0.0) return cell.mean
        val g1 = sampleGamma(cell.alpha, rng)
        val g2 = sampleGamma(cell.beta, rng)
        val sum = g1 + g2
        return if (sum <= 1e-9) cell.mean else (g1 / sum).coerceIn(0.0, 1.0)
    }

    /**
     * Deterministic UCB-blended score used when ranking candidates consistently
     * (or exploring under-sampled healthy models without random thrashing).
     */
    fun posteriorWithExploration(cell: BanditCell, rng: Random = Random.Default, explorationWeight: Double = 0.35): Double {
        val sample = sampleQuality(cell, rng)
        return (cell.mean * (1.0 - explorationWeight) + sample * explorationWeight).coerceIn(0.0, 1.0)
    }

    fun recordOutcome(
        category: TaskCategory,
        providerId: String,
        modelId: String,
        canonicalId: String = modelId,
        isLocal: Boolean = false,
        successDelta: Double = 0.0,
        failureDelta: Double = 0.0
    ) {
        if (successDelta <= 0.0 && failureDelta <= 0.0) return
        val k = key(category, providerId, modelId)
        if (!cells.containsKey(k) && cells.size >= MAX_CELLS) {
            evictColdestQuarter()
        }
        cells.compute(k) { _, existing ->
            val cur = existing ?: initialCell(category, modelId, canonicalId, isLocal)
            val nextAlpha = cur.alpha + successDelta.coerceAtLeast(0.0)
            val nextBeta = cur.beta + failureDelta.coerceAtLeast(0.0)
            if (nextAlpha + nextBeta > SAMPLE_CAP) {
                // Soft decay rescale when exceeding cap so recent feedback always adapts cleanly
                val scale = (SAMPLE_CAP - 2.0) / (nextAlpha + nextBeta)
                BanditCell(
                    alpha = (nextAlpha * scale).coerceAtLeast(1.0),
                    beta = (nextBeta * scale).coerceAtLeast(1.0)
                )
            } else {
                BanditCell(alpha = nextAlpha, beta = nextBeta)
            }
        }
    }

    fun clearForTests() {
        cells.clear()
    }

    private fun evictColdestQuarter() {
        val victims = cells.entries
            .sortedBy { it.value.sampleCount }
            .take((MAX_CELLS / 4).coerceAtLeast(1))
            .map { it.key }
        victims.forEach { cells.remove(it) }
    }

    private fun sampleGamma(shape: Double, rng: Random): Double {
        if (shape < 1.0) {
            val u = rng.nextDouble().coerceAtLeast(1e-9)
            val safeShape = shape.coerceAtLeast(0.05)
            return sampleGamma(safeShape + 1.0, rng) * Math.pow(u, 1.0 / safeShape)
        }
        val d = shape - 1.0 / 3.0
        val c = 1.0 / sqrt(9.0 * d)
        repeat(128) {
            val x = nextGaussian(rng)
            val v = (1.0 + c * x)
            if (v <= 0.0) return@repeat
            val v3 = v * v * v
            val u = rng.nextDouble().coerceAtLeast(1e-12)
            if (u < 1.0 - 0.0331 * (x * x) * (x * x)) return d * v3
            if (ln(u) < 0.5 * x * x + d * (1.0 - v3 + ln(v3))) return d * v3
        }
        return shape
    }

    private fun nextGaussian(rng: Random): Double {
        val u1 = rng.nextDouble().coerceAtLeast(1e-12)
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * kotlin.math.cos(2.0 * Math.PI * u2)
    }
}

/**
 * LiteLLM O(1) conversational feedback signals & mid-task tool stall detector.
 */
object TurnSignalDetector {

    data class TurnSignals(
        val satisfaction: Boolean = false,
        val disengagement: Boolean = false,
        val misalignment: Boolean = false,
        val stalledToolLoop: Boolean = false
    )

    private val SATISFACTION_REGEX = Regex(
        """(?i)\b(that worked|fixed it|solved it|works now|perfect|great|awesome|thanks|thank you|thx|badhiya|shukriya|sahi hai|kaam ho gaya|mast)\b"""
    )

    private val DISENGAGEMENT_REGEX = Regex(
        """(?i)\b(forget it|never mind|give up|isn't working|not working|stop|chhod do|band kar|rehne do|bekar|kaam nahi kar raha|galat hai)\b"""
    )

    private val TOKEN_REGEX = Regex("""[a-zA-Z0-9]+""")

    fun detectUserSignals(previousUserMessage: String?, currentUserMessage: String): TurnSignals {
        val cur = currentUserMessage.trim()
        if (cur.isEmpty()) return TurnSignals()
        val sat = SATISFACTION_REGEX.containsMatchIn(cur)
        val dis = DISENGAGEMENT_REGEX.containsMatchIn(cur)
        val mis = if (!previousUserMessage.isNullOrBlank() && !sat) {
            val j = jaccard(tokenize(previousUserMessage), tokenize(cur))
            j > 0.0 && j < 0.45 && cur.length in 10..200
        } else false
        return TurnSignals(
            satisfaction = sat,
            disengagement = dis,
            misalignment = mis
        )
    }

    /**
     * Detects repeated identical tool calls in recent assistant history (LiteLLM stall_detector).
     */
    fun detectStalledToolLoop(
        recentAssistantToolSignatures: List<String>,
        window: Int = 6,
        repeatThreshold: Int = 3
    ): Boolean {
        if (recentAssistantToolSignatures.size < repeatThreshold) return false
        val slice = recentAssistantToolSignatures.takeLast(window)
        val newest = slice.last()
        return slice.count { it == newest } >= repeatThreshold
    }

    private fun tokenize(text: String): Set<String> =
        TOKEN_REGEX.findAll(text.lowercase()).map { it.value }.toHashSet()

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val union = (a.size + b.size)
        val intersection = a.count { it in b }
        val denom = (union - intersection).coerceAtLeast(1)
        return intersection.toDouble() / denom.toDouble()
    }
}
