package com.neuron.ai.core.intelligence

import java.util.Locale
import java.util.UUID
import kotlin.math.ln

/**
 * Configurable hard-filter + weighted multi-factor candidate ranking engine (§8)
 * with shadow policy comparison (§14).
 *
 * Unknown capabilities remain UNKNOWN (`CapabilityScore.score == null`) — never fabricated.
 */
object ModelScoringEngine {

    fun weightsFor(
        mode: RoutingMode,
        override: ScoringWeights? = null,
        complexity: TaskComplexity? = null
    ): ScoringWeights {
        if (override != null) return override
        return when (mode) {
            RoutingMode.BALANCED -> when (complexity) {
                TaskComplexity.LEVEL_1_SIMPLE -> ScoringWeights(
                    qualityWeight = 0.20,
                    capabilityMatchWeight = 0.06,
                    reasoningWeight = 0.02,
                    reliabilityWeight = 0.18,
                    latencyWeight = 0.30,
                    costWeight = 0.22,
                    confidenceWeight = 0.02
                )
                TaskComplexity.LEVEL_3_COMPLEX,
                TaskComplexity.LEVEL_4_EXPERT -> ScoringWeights(
                    qualityWeight = 0.42,
                    capabilityMatchWeight = 0.18,
                    reasoningWeight = 0.20,
                    reliabilityWeight = 0.12,
                    latencyWeight = 0.03,
                    costWeight = 0.01,
                    confidenceWeight = 0.04
                )
                else -> ScoringWeights(
                    qualityWeight = 0.34,
                    capabilityMatchWeight = 0.18,
                    reasoningWeight = 0.14,
                    reliabilityWeight = 0.14,
                    latencyWeight = 0.10,
                    costWeight = 0.06,
                    confidenceWeight = 0.04
                )
            }
            RoutingMode.MAXIMUM_QUALITY -> ScoringWeights(
                qualityWeight = 0.44,
                capabilityMatchWeight = 0.22,
                reasoningWeight = 0.18,
                reliabilityWeight = 0.08,
                latencyWeight = 0.02,
                costWeight = 0.00,
                confidenceWeight = 0.06
            )
            RoutingMode.FASTEST -> ScoringWeights(
                qualityWeight = 0.18,
                capabilityMatchWeight = 0.12,
                reasoningWeight = 0.06,
                reliabilityWeight = 0.22,
                latencyWeight = 0.36,
                costWeight = 0.04,
                confidenceWeight = 0.02
            )
            RoutingMode.ECONOMY -> ScoringWeights(
                qualityWeight = 0.20,
                capabilityMatchWeight = 0.14,
                reasoningWeight = 0.08,
                reliabilityWeight = 0.14,
                latencyWeight = 0.10,
                costWeight = 0.32,
                confidenceWeight = 0.02
            )
            RoutingMode.LOCAL_ONLY -> ScoringWeights(
                qualityWeight = 0.32,
                capabilityMatchWeight = 0.20,
                reasoningWeight = 0.12,
                reliabilityWeight = 0.16,
                latencyWeight = 0.14,
                costWeight = 0.02,
                confidenceWeight = 0.04
            )
            RoutingMode.PRIVACY_FIRST -> ScoringWeights(
                qualityWeight = 0.26,
                capabilityMatchWeight = 0.16,
                reasoningWeight = 0.12,
                reliabilityWeight = 0.16,
                latencyWeight = 0.10,
                costWeight = 0.16,
                confidenceWeight = 0.04
            )
        }
    }

    /**
     * Evaluates eligibility, ranks all healthy candidates, computes human-readable
     * routing explanations, and optionally runs shadow policy comparison.
     */
    fun decide(
        conversationId: String,
        taskProfile: TaskProfile,
        candidates: List<EnrichedModelRecord>,
        preference: RoutingPreferenceConfig = RoutingPreferenceConfig(),
        nowEpochMs: Long = System.currentTimeMillis(),
        includeShadowPolicies: Boolean = true,
        effortTelemetry: Map<String, Pair<Double?, Double?>> = emptyMap(),
        userOverrideBonuses: Map<String, Double> = emptyMap(),
        liveCircuitStateProvider: ((providerId: String, modelId: String) -> Pair<CircuitState, CircuitState>)? = null
    ): RoutingDecision {
        val startedNs = System.nanoTime()
        val rejected = mutableListOf<CandidateRejection>()
        val eligible = mutableListOf<EnrichedModelRecord>()

        for (candidate in candidates) {
            val rejection = checkEligibility(
                candidate = candidate,
                profile = taskProfile,
                preference = preference,
                nowEpochMs = nowEpochMs,
                liveCircuitStateProvider = liveCircuitStateProvider
            )
            if (rejection != null) {
                rejected += CandidateRejection(
                    providerId = candidate.endpoint.providerId,
                    modelId = candidate.endpoint.remoteModelId,
                    reason = rejection
                )
            } else {
                eligible += candidate
            }
        }

        val ranked = rankEligible(
            conversationId = conversationId,
            eligible = eligible,
            profile = taskProfile,
            preference = preference,
            mode = preference.mode,
            customWeights = preference.customWeights,
            nowEpochMs = nowEpochMs,
            effortTelemetry = effortTelemetry,
            userOverrideBonuses = userOverrideBonuses
        )
        val primary = ranked.firstOrNull()
        if (primary != null && preference.mode != RoutingMode.FASTEST && taskProfile.complexity >= TaskComplexity.LEVEL_2_MEDIUM) {
            val tierProfile = ModelTierRegistry.resolve(primary.modelId, isLocal = primary.isLocal)
            SessionPinCache.upgradeOrKeep(
                conversationId = conversationId,
                routingMode = preference.mode,
                providerId = primary.providerId,
                modelId = primary.modelId,
                tierRank = tierProfile.tier.rank,
                nowEpochMs = nowEpochMs
            )
        }
        val maxFb = preference.maxFallbackCandidates.coerceAtLeast(0)
        val rest = ranked.drop(1)
        val seenProviders = mutableSetOf<String>()
        primary?.let { seenProviders += it.providerId }
        val diverseFirst = mutableListOf<CandidateScoreBreakdown>()
        val sameProviderTail = mutableListOf<CandidateScoreBreakdown>()
        for (cand in rest) {
            if (seenProviders.add(cand.providerId)) diverseFirst += cand
            else sameProviderTail += cand
        }
        val fallbacks = (diverseFirst + sameProviderTail).take(maxFb)

        val shadowEvaluations = if (includeShadowPolicies) {
            listOf(
                RoutingMode.MAXIMUM_QUALITY,
                RoutingMode.FASTEST,
                RoutingMode.ECONOMY
            ).filter { it != preference.mode }.map { shadowMode ->
                val shadowRanked = rankEligible(
                    conversationId = conversationId,
                    eligible = eligible,
                    profile = taskProfile,
                    preference = preference,
                    mode = shadowMode,
                    customWeights = null,
                    nowEpochMs = nowEpochMs,
                    effortTelemetry = effortTelemetry
                )
                val best = shadowRanked.firstOrNull()
                ShadowDecisionRecord(
                    shadowMode = shadowMode,
                    selectedProviderId = best?.providerId,
                    selectedModelId = best?.modelId,
                    topScore = best?.totalScore
                )
            }
        } else emptyList()

        val summaryReason = if (primary != null) {
            buildSummaryExplanation(primary, taskProfile, preference.mode)
        } else {
            val firstReason = rejected.firstOrNull()?.reason ?: "No enabled models discovered."
            "No eligible model found (${rejected.size} rejected; example: $firstReason)."
        }

        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        return RoutingDecision(
            decisionId = "route-" + UUID.randomUUID().toString().take(12),
            conversationId = conversationId,
            timestampEpochMs = nowEpochMs,
            routingMode = preference.mode,
            taskProfile = taskProfile,
            selected = primary,
            fallbackQueue = fallbacks,
            rejected = rejected,
            summaryReason = summaryReason,
            shadowEvaluations = shadowEvaluations,
            orchestrationLatencyMs = elapsedMs + taskProfile.analysisTimeMs
        )
    }

    /**
     * Step 1: Hard eligibility filters. Returns null when eligible, or an explicit reason when rejected.
     */
    fun checkEligibility(
        candidate: EnrichedModelRecord,
        profile: TaskProfile,
        preference: RoutingPreferenceConfig,
        nowEpochMs: Long,
        liveCircuitStateProvider: ((providerId: String, modelId: String) -> Pair<CircuitState, CircuitState>)? = null
    ): String? {
        val id = candidate.identity
        val ep = candidate.endpoint
        val ph = candidate.providerHealth
        val mh = candidate.modelHealth

        if (id.isDeprecated) return "Model marked deprecated"
        if (!ep.enabled || !ep.isAvailable) return "Endpoint disabled or unavailable"
        if (Modality.TEXT in profile.inputModalities && isNonChatMediaModel(ep.remoteModelId, id.displayName)) {
            return "Specialized non-chat media/embedding model"
        }
        if (isMetaAutoRouterAlias(ep.remoteModelId) && !preference.preferredProviderIds.contains(ep.providerId)) {
            return "Meta auto-router alias bypassed in favor of direct endpoints"
        }

        val candidateKey = "${ep.providerId}::${ep.remoteModelId}"
        if (candidateKey in preference.excludedModelKeys || ep.remoteModelId in preference.excludedModelKeys) {
            return "Excluded by user preference"
        }

        if (preference.mode == RoutingMode.LOCAL_ONLY || profile.privacyRequirement == PrivacyRequirement.LOCAL_ONLY) {
            if (!id.isLocal && ep.privacyTier != PrivacyTier.LOCAL_DEVICE) {
                return "Local-only constraint active"
            }
        }

        if (!ph.authValid) return "Provider authentication invalid"
        if (ph.state == HealthState.DISABLED || mh.state == HealthState.DISABLED) return "Health-disabled"

        val liveStates = liveCircuitStateProvider?.invoke(ep.providerId, ep.remoteModelId)
        val provOpen = liveStates?.first == CircuitState.OPEN ||
            (ph.circuitState == CircuitState.OPEN &&
                (ph.cooldownUntilEpochMs == null || ph.cooldownUntilEpochMs > nowEpochMs))
        if (provOpen) return "Provider circuit breaker OPEN"

        val modelOpen = liveStates?.second == CircuitState.OPEN ||
            (mh.circuitState == CircuitState.OPEN &&
                (mh.cooldownUntilEpochMs == null || mh.cooldownUntilEpochMs > nowEpochMs))
        if (modelOpen) return "Model circuit breaker OPEN"

        if (ph.rateLimitedUntilEpochMs != null && ph.rateLimitedUntilEpochMs > nowEpochMs) {
            return "Provider currently rate-limited"
        }
        if (mh.rateLimitedUntilEpochMs != null && mh.rateLimitedUntilEpochMs > nowEpochMs) {
            return "Model currently rate-limited"
        }

        if (Modality.IMAGE in profile.inputModalities && !ep.technical.supportsVision) {
            return "Vision input required but unsupported"
        }
        if (Modality.AUDIO in profile.inputModalities && !ep.technical.supportsAudio) {
            return "Audio input required but unsupported"
        }
        if (profile.toolCallingRequired && !ep.technical.supportsTools && !ep.technical.supportsFunctionCalling) {
            return "Tool calling required but unsupported"
        }
        val ctxWindow = ep.technical.contextWindowTokens
        if (ctxWindow != null && ctxWindow < profile.estimatedContextTokens) {
            return "Context window (${ctxWindow}) < required (${profile.estimatedContextTokens})"
        }

        val maxBudget = preference.maxCostPer1MTokensUsd
        if (maxBudget != null && !id.isLocal) {
            val blended = blendedPricePer1M(ep)
            if (blended != null && blended > maxBudget) {
                return "Cost $${String.format(Locale.US, "%.2f", blended)}/1M exceeds budget $${String.format(Locale.US, "%.2f", maxBudget)}"
            }
        }

        return null
    }

    private fun rankEligible(
        conversationId: String,
        eligible: List<EnrichedModelRecord>,
        profile: TaskProfile,
        preference: RoutingPreferenceConfig,
        mode: RoutingMode,
        customWeights: ScoringWeights?,
        nowEpochMs: Long,
        effortTelemetry: Map<String, Pair<Double?, Double?>> = emptyMap(),
        userOverrideBonuses: Map<String, Double> = emptyMap()
    ): List<CandidateScoreBreakdown> {
        val w = weightsFor(mode, customWeights, profile.complexity)
        val totalWeight = (w.qualityWeight + w.capabilityMatchWeight + w.reasoningWeight +
            w.reliabilityWeight + w.latencyWeight + w.costWeight + w.confidenceWeight).coerceAtLeast(1e-6)

        val activePin = if (mode != RoutingMode.FASTEST && profile.complexity >= TaskComplexity.LEVEL_2_MEDIUM) {
            SessionPinCache.getValidPin(conversationId, mode, nowEpochMs)
        } else null
        val requiredTierMinRank = when (profile.complexity) {
            TaskComplexity.LEVEL_4_EXPERT -> 3
            TaskComplexity.LEVEL_3_COMPLEX -> 2
            else -> 1
        }
        val hasVerifiedNonFreePublicProvider = eligible.any { !isUnverifiedPublicFreeHost(it.endpoint.baseUrl, it.endpoint.providerId) }

        return eligible.map { rec ->
            scoreCandidate(
                rec = rec,
                profile = profile,
                preference = preference,
                mode = mode,
                w = w,
                totalWeight = totalWeight,
                nowEpochMs = nowEpochMs,
                activePin = activePin,
                requiredTierMinRank = requiredTierMinRank,
                deprioritizeUnverifiedPublicFree = hasVerifiedNonFreePublicProvider,
                effortTelemetry = effortTelemetry,
                userOverrideBonuses = userOverrideBonuses
            )
        }.sortedWith(
            compareByDescending<CandidateScoreBreakdown> { it.totalScore }
                .thenByDescending { it.reliabilityComponent }
                .thenByDescending { it.knownEvidenceCount }
        )
    }

    private val NON_CHAT_MEDIA_MODEL_REGEX = Regex(
        """(?i)(?:^|[-_/: .])(lyria|imagen|veo|sora|flux|dall[-_]?e|stable[-_]?diffusion|midjourney|whisper|tts|parler|kokoro|bark|suno|udio|embed|embedding|rerank|bge|e5|minilm|moderation|shieldgemma|musicgen|realtime|transcribe|tab_flash|autocomplete|\bfim\b)(?:$|[-_/: .])"""
    )

    private fun isNonChatMediaModel(modelId: String, displayName: String): Boolean =
        NON_CHAT_MEDIA_MODEL_REGEX.containsMatchIn(modelId) ||
            NON_CHAT_MEDIA_MODEL_REGEX.containsMatchIn(displayName)

    private fun isMetaAutoRouterAlias(modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        return m.startsWith("kilo-auto/") || m == "openrouter/auto" || m == "auto"
    }

    private fun isUnverifiedPublicFreeHost(baseUrl: String, providerId: String): Boolean {
        val lower = baseUrl.lowercase()
        return providerId == "prov-pollinations-free" ||
            lower.contains("text.pollinations.ai") ||
            lower.contains("ai-gateway.kilo.ai") ||
            lower.contains("opencode.ai")
    }

    private fun recommendEffort(
        profile: TaskProfile,
        tierProfile: ModelTierRegistry.ModelTierProfile,
        supportedEfforts: List<String>,
        mode: RoutingMode
    ): String? {
        tierProfile.explicitEffortTag?.let { return it }
        if (supportedEfforts.isEmpty()) return null
        val norm = supportedEfforts.map { it.trim().lowercase() }.distinct()
        fun firstMatch(vararg prefs: String): String? =
            prefs.firstOrNull { p -> norm.any { it == p } }
                ?.let { target -> norm.first { it == target } }

        return when {
            mode == RoutingMode.FASTEST ||
                (profile.complexity == TaskComplexity.LEVEL_1_SIMPLE && !profile.reasoningRequired && mode != RoutingMode.MAXIMUM_QUALITY) ->
                firstMatch("off", "none", "minimal", "low", "medium", "high")
            profile.complexity == TaskComplexity.LEVEL_1_SIMPLE ->
                firstMatch("low", "minimal", "medium", "high", "off", "none")
            profile.complexity == TaskComplexity.LEVEL_2_MEDIUM ->
                if (mode == RoutingMode.ECONOMY) firstMatch("low", "minimal", "medium", "high")
                else if (profile.reasoningRequired || CapabilityCategory.CODING in profile.requiredCapabilities || CapabilityCategory.AGENTIC in profile.requiredCapabilities)
                    firstMatch("high", "medium", "low")
                else firstMatch("medium", "low", "high", "minimal")
            profile.complexity == TaskComplexity.LEVEL_3_COMPLEX ->
                if (mode == RoutingMode.ECONOMY) firstMatch("medium", "high", "low")
                else firstMatch("high", "xhigh", "max", "medium", "low")
            else ->
                firstMatch("xhigh", "max", "high", "medium", "low")
        }
    }

    private fun scoreCandidate(
        rec: EnrichedModelRecord,
        profile: TaskProfile,
        preference: RoutingPreferenceConfig,
        mode: RoutingMode,
        w: ScoringWeights,
        totalWeight: Double,
        nowEpochMs: Long,
        activePin: SessionPinCache.PinEntry? = null,
        requiredTierMinRank: Int = 1,
        deprioritizeUnverifiedPublicFree: Boolean = false,
        effortTelemetry: Map<String, Pair<Double?, Double?>> = emptyMap(),
        userOverrideBonuses: Map<String, Double> = emptyMap()
    ): CandidateScoreBreakdown {
        val ep = rec.endpoint
        val id = rec.identity
        val reqCaps = profile.requiredCapabilities.ifEmpty { listOf(CapabilityCategory.GENERAL_INTELLIGENCE) }
        val tierProfile = ModelTierRegistry.resolve(ep.remoteModelId, id.canonicalId, id.isLocal)
        val chosenEffort = if (preference.effortControlByAuto) {
            recommendEffort(
                profile = profile,
                tierProfile = tierProfile,
                supportedEfforts = ep.technical.supportedReasoningEfforts,
                mode = mode
            )
        } else {
            tierProfile.explicitEffortTag
        }
        val banditCell = AdaptiveBandit.cellFor(
            category = profile.category,
            providerId = ep.providerId,
            modelId = ep.remoteModelId,
            canonicalId = id.canonicalId,
            isLocal = id.isLocal
        )

        // 1. Task-specific quality: measured benchmarks when available, else NadirClaw/LiteLLM tier prior (never fake CapabilityScore!)
        var knownCount = 0
        var weightedScoreSum = 0.0
        var confidenceSum = 0.0
        reqCaps.forEach { cat ->
            val capScore = rec.capabilityScores[cat]
            val measured = capScore?.score
            if (measured != null) {
                knownCount++
                val recencyMultiplier = recencyFactor(capScore.evaluationDateEpochMs, nowEpochMs)
                val evaluatorDiscount = if (capScore.isEvaluatorEstimated) 0.88 else 1.0
                val effective = (measured * evaluatorDiscount * recencyMultiplier)
                    .coerceIn(0.0, 100.0)
                weightedScoreSum += effective * (0.4 + 0.6 * capScore.confidence)
                confidenceSum += capScore.confidence
            }
        }

        val adaptiveOffset = if (rec.runtimeMetrics.adaptiveSampleCount >= 5) {
            rec.runtimeMetrics.adaptiveQualityOffset.coerceIn(-12.0, 12.0) * rec.runtimeMetrics.adaptiveConfidence
        } else 0.0
        // LiteLLM Beta bandit posterior delta relative to neutral prior
        val banditDelta = if (banditCell.sampleCount >= 2.0) {
            ((banditCell.mean - tierProfile.tier.baseBanditPrior) * 18.0).coerceIn(-12.0, 12.0)
        } else 0.0

        val tierStrengthBonus = if (reqCaps.any { it in tierProfile.strengths }) 4.0 else 0.0
        val qualityScore = if (knownCount > 0) {
            val denom = reqCaps.sumOf { cat ->
                val cs = rec.capabilityScores[cat]
                if (cs?.score != null) (0.4 + 0.6 * cs.confidence) else 0.0
            }.coerceAtLeast(1.0)
            ((weightedScoreSum / denom) + adaptiveOffset + banditDelta * 0.5).coerceIn(0.0, 100.0)
        } else {
            val tierBase = tierProfile.tier.fallbackQualityScore + tierStrengthBonus
            (tierBase + adaptiveOffset + banditDelta).coerceIn(20.0, 96.0)
        }

        // 2. Capability & metadata fit (tools, context headroom, structured output, reasoning flag).
        var capMatch = 60.0
        val bullets = mutableListOf<String>()
        if (profile.toolCallingRequired && ep.technical.supportsTools) {
            capMatch += 15.0
            bullets += "Supports tool calling"
        }
        val ctx = ep.technical.contextWindowTokens
        if (ctx != null) {
            val ratio = ctx.toDouble() / profile.estimatedContextTokens.coerceAtLeast(512)
            capMatch += when {
                ratio >= 8.0 -> 20.0
                ratio >= 3.0 -> 14.0
                ratio >= 1.5 -> 8.0
                else -> 3.0
            }
            bullets += "Compatible ${ctx / 1000}k context window"
        }
        if (profile.outputFormat == OutputFormat.JSON && ep.technical.supportsStructuredOutput) {
            capMatch += 10.0
        }
        if (knownCount > 0) {
            bullets.add(0, "Measured ${reqCaps.first().displayName} benchmark evidence (${qualityScore.toInt()}/100)")
        } else {
            bullets += "Tier ${tierProfile.tier.rank} specialist profile + live health"
        }
        capMatch = capMatch.coerceIn(0.0, 100.0)

        // 3. Reasoning suitability
        val reasoningScore = if (profile.reasoningRequired) {
            val logicalMeasured = rec.capabilityScores[CapabilityCategory.LOGICAL_REASONING]?.score
                ?: rec.capabilityScores[CapabilityCategory.MATHEMATICS]?.score
            when {
                logicalMeasured != null -> logicalMeasured
                ep.technical.supportsReasoning -> 78.0
                else -> 44.0
            }
        } else {
            // For Level 1 simple tasks, ultra-heavy reasoning models don't need extra bonus; fast crisp models score well.
            if (profile.complexity == TaskComplexity.LEVEL_1_SIMPLE && !ep.technical.supportsReasoning) 75.0 else 68.0
        }

        // 4. Reliability (provider + model health + circuit state)
        val provSuccess = rec.providerHealth.successRate
        val modSuccess = rec.modelHealth.successRate
        val observedSuccess = when {
            modSuccess != null && provSuccess != null -> modSuccess * 0.65 + provSuccess * 0.35
            modSuccess != null -> modSuccess
            provSuccess != null -> provSuccess
            else -> 0.90 // optimistic unpenalized start when no errors observed
        }
        var reliabilityScore = observedSuccess * 100.0
        if (rec.providerHealth.circuitState == CircuitState.HALF_OPEN || rec.modelHealth.circuitState == CircuitState.HALF_OPEN) {
            reliabilityScore *= 0.65
        }
        if (rec.providerHealth.consecutiveFailures > 0 || rec.modelHealth.consecutiveFailures > 0) {
            val maxConsec = maxOf(rec.providerHealth.consecutiveFailures, rec.modelHealth.consecutiveFailures)
            reliabilityScore = (reliabilityScore - maxConsec * 12.0).coerceAtLeast(10.0)
        }
        reliabilityScore = reliabilityScore.coerceIn(0.0, 100.0)
        if (reliabilityScore >= 85.0 && rec.providerHealth.state == HealthState.HEALTHY) {
            bullets += "Healthy provider endpoint (${ep.providerName})"
        }

        // 5. Latency & sustained token throughput per `(provider, model, effort)`
        val effortKey = chosenEffort?.lowercase() ?: "default"
        val effortPair = effortTelemetry["${ep.providerId}::${ep.remoteModelId}::$effortKey"]
            ?: effortTelemetry["${ep.providerId}::${id.canonicalId}::$effortKey"]
        val latencyMs = effortPair?.second
            ?: rec.modelHealth.avgLatencyMs
            ?: rec.providerHealth.avgLatencyMs
            ?: rec.runtimeMetrics.avgLatencyMs
        val ttftMs = rec.modelHealth.avgTtftMs ?: rec.runtimeMetrics.avgTtftMs
        val tps = effortPair?.first
            ?: rec.modelHealth.avgTokensPerSecond
            ?: rec.runtimeMetrics.avgTokensPerSecond
            ?: tierProfile.estimatedTpsPrior.let { basePrior ->
                when (chosenEffort) {
                    "off", "none", "minimal", "low" -> (basePrior * 1.25).coerceAtMost(160.0)
                    "high", "xhigh", "max" -> (basePrior * 0.65).coerceAtLeast(18.0)
                    else -> basePrior
                }
            }
        val estimatedColdStartLatencyMs = when (chosenEffort) {
            "off", "none", "minimal", "low" -> (tierProfile.estimatedLatencyPriorMs * 0.65).coerceAtLeast(520.0)
            "high", "xhigh", "max" -> (tierProfile.estimatedLatencyPriorMs * 1.35).coerceAtLeast(1_800.0)
            else -> tierProfile.estimatedLatencyPriorMs
        }
        val effectiveMeasuredLatencyMs = when {
            latencyMs != null -> latencyMs
            ttftMs != null -> ttftMs * 2.5
            else -> estimatedColdStartLatencyMs
        }
        // Logarithmic latency decay: 400ms -> ~94, 1500ms -> ~76, 5000ms -> ~55, 15000ms -> ~30
        val baseLatencyScore = (112.0 - 20.0 * ln((effectiveMeasuredLatencyMs / 250.0).coerceAtLeast(1.0))).coerceIn(8.0, 100.0)
        val tpsAdjustment = when {
            tps >= 120.0 -> 8.0
            tps >= 70.0 -> 4.5
            tps >= 40.0 -> 1.5
            tps < 18.0 -> -6.0
            else -> 0.0
        }
        val latencyScore = (baseLatencyScore + tpsAdjustment).coerceIn(8.0, 100.0)
        if (latencyMs != null && latencyMs < 1800.0) {
            bullets += "Fast observed latency (~${latencyMs.toInt()}ms)"
        } else if (tps >= 70.0) {
            bullets += "High token throughput (~${tps.toInt()} tok/s)"
        }

        // 6. Cost efficiency (use architecture cost prior when provider omits pricing instead of flat 62.0)
        val rawPrice = if (id.isLocal) 0.0 else blendedPricePer1M(ep)
        val blendedPrice = rawPrice ?: tierProfile.estimatedCostPer1MPrior
        val costScore = when {
            id.isLocal -> 98.0
            blendedPrice <= 0.0 -> 100.0
            else -> (100.0 / (1.0 + blendedPrice / 2.5)).coerceIn(5.0, 99.0)
        }
        if (id.isLocal || rawPrice == 0.0) {
            bullets += if (id.isLocal) "Zero API cost (runs locally)" else "Free / zero-cost tier"
        }

        // 7. Evidence confidence
        val confidenceScore = if (knownCount > 0) {
            ((confidenceSum / reqCaps.size) * 100.0).coerceIn(0.0, 100.0)
        } else {
            (rec.freshness.overallConfidence * 50.0).coerceIn(0.0, 50.0)
        }

        var rawTotal = (
            qualityScore * w.qualityWeight +
                capMatch * w.capabilityMatchWeight +
                reasoningScore * w.reasoningWeight +
                reliabilityScore * w.reliabilityWeight +
                latencyScore * w.latencyWeight +
                costScore * w.costWeight +
                confidenceScore * w.confidenceWeight
            ) / totalWeight

        // Privacy bonus / penalty
        if (mode == RoutingMode.PRIVACY_FIRST || profile.privacyRequirement == PrivacyRequirement.SENSITIVE) {
            when (ep.privacyTier) {
                PrivacyTier.LOCAL_DEVICE -> {
                    rawTotal += 18.0
                    bullets += "Maximum privacy (on-device)"
                }
                PrivacyTier.PRIVATE_SELF_HOSTED -> {
                    rawTotal += 12.0
                    bullets += "Private self-hosted endpoint"
                }
                PrivacyTier.CLOUD_ZERO_RETENTION -> rawTotal += 6.0
                PrivacyTier.CLOUD_STANDARD -> rawTotal -= 6.0
            }
        }

        // User preferred provider gentle tie-breaker
        if (ep.providerId in preference.preferredProviderIds) {
            rawTotal += 4.0
        }

        // Architectural tier & NadirClaw asymmetric safety rules (never let weak Tier-1 nano models win complex/expert tasks)
        val isFastTier = tierProfile.isFastArchitecture
        val isHeavyReasoner = tierProfile.isReasoningSpecialist
        val isCoderSpecialist = tierProfile.isCoderSpecialist

        val allowFastTierBonus = mode == RoutingMode.FASTEST ||
            ((mode == RoutingMode.BALANCED || mode == RoutingMode.ECONOMY) && profile.complexity == TaskComplexity.LEVEL_1_SIMPLE)
        if (allowFastTierBonus && (isFastTier || chosenEffort in setOf("off", "none", "minimal", "low"))) {
            rawTotal += 4.5
            bullets += "Fast-tier architecture for low latency"
        }
        // Simple-task value sweet spot: ultra-light/lite/mini + fast + affordable beats heavy frontier models
        // ONLY when the prompt does not require coding or multi-step reasoning.
        if (profile.complexity == TaskComplexity.LEVEL_1_SIMPLE &&
            mode != RoutingMode.MAXIMUM_QUALITY &&
            !profile.reasoningRequired &&
            CapabilityCategory.CODING !in profile.requiredCapabilities
        ) {
            val isAffordable = id.isLocal || rawPrice == null || rawPrice <= 1.5
            val isFastLow = !tierProfile.isHighEffortVariant &&
                (isFastTier || tierProfile.isLowEffortVariant || chosenEffort in setOf("off", "none", "minimal", "low"))
            if (isFastLow && isAffordable && qualityScore >= 52.0) {
                rawTotal += 4.0
                bullets += "Best speed-cost-quality balance for quick replies"
            }
            if (tierProfile.isUltraLightEconomy && qualityScore >= 50.0) {
                rawTotal += 7.0
                bullets += "Ultra-lightweight model preserves frontier quota"
            }
            if (tierProfile.isHighEffortVariant) {
                rawTotal -= 22.0
            } else if (tierProfile.tier == ModelTierRegistry.QualityTier.TIER_4_FLAGSHIP_REASONER && !isFastTier && !tierProfile.isLowEffortVariant) {
                rawTotal -= 14.0
            } else if (tierProfile.tier == ModelTierRegistry.QualityTier.TIER_3_FRONTIER && !tierProfile.isUltraLightEconomy) {
                rawTotal -= 5.0
            }
        }
        // LEVEL_2_MEDIUM sweet spot: keep straightforward non-reasoning explanations on crisp fast workhorses,
        // and reserve heavy reasoning / Hydrogen-High / Opus models for coding, debugging, math, builds, or Level 3+ turns
        if (profile.complexity == TaskComplexity.LEVEL_2_MEDIUM && mode in setOf(RoutingMode.BALANCED, RoutingMode.ECONOMY)) {
            val isProseOrSimpleQa = !profile.reasoningRequired &&
                CapabilityCategory.CODING !in profile.requiredCapabilities &&
                profile.category in setOf(TaskCategory.SIMPLE_QA, TaskCategory.CREATIVE_WRITING, TaskCategory.MULTILINGUAL)
            if (isProseOrSimpleQa) {
                if (tierProfile.isHighEffortVariant) {
                    rawTotal -= 16.0
                } else if (isFastTier && !isHeavyReasoner && !tierProfile.isUltraLightEconomy) {
                    rawTotal += 8.0
                    bullets += "Fast crisp workhorse for straightforward medium prompt"
                } else if (isHeavyReasoner || tierProfile.tier == ModelTierRegistry.QualityTier.TIER_4_FLAGSHIP_REASONER) {
                    rawTotal -= 8.0
                }
            } else if (tierProfile.tier in setOf(ModelTierRegistry.QualityTier.TIER_2_WORKHORSE, ModelTierRegistry.QualityTier.TIER_3_FRONTIER, ModelTierRegistry.QualityTier.TIER_4_FLAGSHIP_REASONER)) {
                rawTotal += 6.0
                bullets += "Capable frontier/workhorse fit for structured task"
            }
        }
        if (profile.category in setOf(TaskCategory.CREATIVE_WRITING, TaskCategory.MULTILINGUAL)) {
            if (!isHeavyReasoner && !tierProfile.isUltraLightEconomy && tierProfile.tier >= ModelTierRegistry.QualityTier.TIER_2_WORKHORSE) {
                rawTotal += 5.5
            } else if (isHeavyReasoner && !profile.reasoningRequired) {
                rawTotal -= 4.0
            }
        }
        if ((profile.reasoningRequired || profile.complexity >= TaskComplexity.LEVEL_3_COMPLEX) &&
            isHeavyReasoner && mode != RoutingMode.FASTEST
        ) {
            rawTotal += 8.5
        }
        if (CapabilityCategory.CODING in profile.requiredCapabilities || CapabilityCategory.DEBUGGING in profile.requiredCapabilities) {
            if (isCoderSpecialist) rawTotal += 7.5
            else if (tierProfile.isUltraLightEconomy && profile.complexity >= TaskComplexity.LEVEL_2_MEDIUM) rawTotal -= 7.0
        }
        // Asymmetric downgrade guard: penalize TIER_1_FAST on LEVEL_3_COMPLEX / LEVEL_4_EXPERT under BALANCED / MAXIMUM_QUALITY
        if (mode in setOf(RoutingMode.BALANCED, RoutingMode.MAXIMUM_QUALITY) &&
            profile.complexity >= TaskComplexity.LEVEL_3_COMPLEX &&
            tierProfile.tier.rank < requiredTierMinRank
        ) {
            rawTotal -= 14.0
        }
        // Upgrade-only session continuity bonus (NadirClaw SessionCache): keeps prompt prefix cache & stops mid-chat downgrades
        if (activePin != null &&
            activePin.providerId == ep.providerId &&
            activePin.modelId == ep.remoteModelId &&
            tierProfile.tier.rank >= activePin.tierRank
        ) {
            rawTotal += 4.5
            bullets += "Session continuity pinned for prompt cache"
        }
        // Strong live failure penalty: broken or repeatedly failing endpoints drop immediately behind healthy ones
        val maxConsecFail = maxOf(rec.providerHealth.consecutiveFailures, rec.modelHealth.consecutiveFailures)
        if (maxConsecFail > 0) {
            rawTotal -= (maxConsecFail * 18.0).coerceAtMost(45.0)
        }
        val modErr = rec.modelHealth.errorRate ?: 0.0
        if (modErr > 0.35 && (rec.modelHealth.consecutiveFailures > 0 || (rec.modelHealth.successRate ?: 1.0) < 0.65)) {
            rawTotal -= 14.0
        }
        if (rec.modelHealth.state == HealthState.DEGRADED || rec.modelHealth.circuitState == CircuitState.HALF_OPEN) {
            rawTotal -= 10.0
        }
        // Verified OAuth / API-key endpoints strongly beat unproven zero-key gateways until proven reliable
        val provenHealthyPublicFree = rec.runtimeMetrics.successfulRequests >= 2 && observedSuccess >= 0.95 &&
            rec.modelHealth.consecutiveFailures == 0 && rec.modelHealth.circuitState == CircuitState.CLOSED
        if (deprioritizeUnverifiedPublicFree &&
            isUnverifiedPublicFreeHost(ep.baseUrl, ep.providerId) &&
            mode != RoutingMode.ECONOMY &&
            !provenHealthyPublicFree
        ) {
            rawTotal -= 14.0
        }
        // Zero-key gateways like Kilo Auto / Pollinations: prefer kilo-auto/fast tiers ahead of unstable unkeyed deepseek-r1 on simple chats
        val lowerId = ep.remoteModelId.lowercase()
        if (ep.providerId == "prov-pollinations-free" && lowerId == "deepseek-r1" && profile.complexity == TaskComplexity.LEVEL_1_SIMPLE) {
            rawTotal -= 8.0
        }

        // For simple/fast chat turns, give cloud free/fast models slight preference over heavy local swaps unless Local Only/Privacy
        if (profile.complexity == TaskComplexity.LEVEL_1_SIMPLE &&
            mode != RoutingMode.LOCAL_ONLY &&
            mode != RoutingMode.PRIVACY_FIRST &&
            id.isLocal &&
            (latencyMs ?: 4000.0) > 2500.0
        ) {
            rawTotal -= 6.0
        }

        // Learned personal override centroid bonus (zero extra tokens, adapts to user's model preferences)
        val overrideKey = "${ep.providerId}:${ep.remoteModelId}"
        val overrideBonus = userOverrideBonuses[overrideKey] ?: 0.0
        if (overrideBonus > 0.25) {
            rawTotal += overrideBonus
            bullets += "Matches learned personal preference"
        }

        return CandidateScoreBreakdown(
            providerId = ep.providerId,
            providerName = ep.providerName,
            modelId = ep.remoteModelId,
            displayName = id.displayName,
            isLocal = id.isLocal,
            totalScore = rawTotal.coerceIn(0.0, 120.0),
            qualityComponent = qualityScore,
            capabilityComponent = capMatch,
            reasoningComponent = reasoningScore,
            reliabilityComponent = reliabilityScore,
            latencyComponent = latencyScore,
            costComponent = costScore,
            confidenceComponent = confidenceScore,
            knownEvidenceCount = knownCount,
            totalRequestedCapabilities = reqCaps.size,
            explanationBullets = bullets.distinct().take(4),
            recommendedEffort = chosenEffort
        )
    }

    private fun recencyFactor(evalEpochMs: Long?, nowEpochMs: Long): Double {
        if (evalEpochMs == null || evalEpochMs <= 0L) return 0.90
        val ageDays = ((nowEpochMs - evalEpochMs).coerceAtLeast(0L) / 86_400_000.0)
        return when {
            ageDays <= 30.0 -> 1.0
            ageDays <= 180.0 -> 0.95
            else -> 0.86
        }
    }

    private fun blendedPricePer1M(ep: ModelEndpointInfo): Double? {
        val i = ep.pricingInputPer1M
        val o = ep.pricingOutputPer1M
        return when {
            i != null && o != null -> i * 0.4 + o * 0.6
            i != null -> i
            o != null -> o
            else -> null
        }
    }

    private fun buildSummaryExplanation(
        selected: CandidateScoreBreakdown,
        profile: TaskProfile,
        mode: RoutingMode
    ): String {
        val reasons = selected.explanationBullets.joinToString("; ").ifBlank { "best overall fit" }
        return "Auto (${mode.displayName}) selected ${selected.displayName} (${selected.providerName}) " +
            "for ${profile.category.name.lowercase().replace('_', ' ')} (${profile.complexity.label}): $reasons."
    }
}
