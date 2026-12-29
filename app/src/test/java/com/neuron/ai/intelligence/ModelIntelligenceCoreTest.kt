package com.neuron.ai.intelligence

import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.intelligence.AdaptiveBandit
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.CapabilityScore
import com.neuron.ai.core.intelligence.CircuitBreakerRegistry
import com.neuron.ai.core.intelligence.CircuitState
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.ErrorCategory
import com.neuron.ai.core.intelligence.EvidenceSource
import com.neuron.ai.core.intelligence.FaultClassifier
import com.neuron.ai.core.intelligence.HealthScope
import com.neuron.ai.core.intelligence.HealthSnapshot
import com.neuron.ai.core.intelligence.HealthState
import com.neuron.ai.core.intelligence.HeuristicResponseVerifier
import com.neuron.ai.core.intelligence.Modality
import com.neuron.ai.core.intelligence.ModelEndpointInfo
import com.neuron.ai.core.intelligence.ModelIdentity
import com.neuron.ai.core.intelligence.ModelScoringEngine
import com.neuron.ai.core.intelligence.ModelTierRegistry
import com.neuron.ai.core.intelligence.PrivacyTier
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.SessionPinCache
import com.neuron.ai.core.intelligence.TaskAnalyzer
import com.neuron.ai.core.intelligence.TaskCategory
import com.neuron.ai.core.intelligence.TaskComplexity
import com.neuron.ai.core.intelligence.TechnicalMetadata
import com.neuron.ai.core.intelligence.TurnSignalDetector
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ProposedToolCall
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.data.db.PerformanceMetricEntity
import com.neuron.ai.data.db.RoutingFeedbackEntity
import com.neuron.ai.data.intelligence.AdaptiveLearningEngine
import com.neuron.ai.data.intelligence.ModelCanonicalizer
import com.neuron.ai.data.intelligence.ProviderHealthMonitor
import com.neuron.ai.data.intelligence.RouterEvaluator
import com.neuron.ai.data.provider.ModelCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ModelIntelligenceCoreTest {

    private fun sampleCandidate(
        providerId: String,
        modelId: String,
        isLocal: Boolean = false,
        privacyTier: PrivacyTier = if (isLocal) PrivacyTier.LOCAL_DEVICE else PrivacyTier.CLOUD_STANDARD,
        supportsVision: Boolean = false,
        supportsTools: Boolean = true,
        contextTokens: Int = 128_000,
        priceIn: Double? = if (isLocal) 0.0 else 1.5,
        codingScore: Double? = null,
        mathScore: Double? = null,
        avgLatencyMs: Double? = null,
        providerState: HealthState = HealthState.HEALTHY,
        providerCircuit: CircuitState = CircuitState.CLOSED,
        authValid: Boolean = true
    ): EnrichedModelRecord {
        val caps = linkedMapOf<CapabilityCategory, CapabilityScore>()
        if (codingScore != null) {
            caps[CapabilityCategory.CODING] = CapabilityScore(
                category = CapabilityCategory.CODING,
                score = codingScore,
                confidence = 0.85,
                evidenceSource = EvidenceSource.INTERNAL_LAB_OBJECTIVE,
                evaluationDateEpochMs = System.currentTimeMillis(),
                sampleCount = 6
            )
        }
        if (mathScore != null) {
            caps[CapabilityCategory.MATHEMATICS] = CapabilityScore(
                category = CapabilityCategory.MATHEMATICS,
                score = mathScore,
                confidence = 0.85,
                evidenceSource = EvidenceSource.EXTERNAL_HUGGINGFACE,
                evaluationDateEpochMs = System.currentTimeMillis(),
                sampleCount = 3
            )
        }
        return EnrichedModelRecord(
            identity = ModelIdentity(
                canonicalId = modelId,
                displayName = modelId,
                family = ModelCanonicalizer.detectFamily(modelId),
                isLocal = isLocal
            ),
            endpoint = ModelEndpointInfo(
                id = "$providerId::$modelId",
                canonicalModelId = modelId,
                providerId = providerId,
                providerName = providerId,
                providerKind = if (isLocal) "LOCAL_LLAMA" else "OPENAI_COMPATIBLE",
                baseUrl = if (isLocal) "local://gguf" else "https://api.example.com/v1",
                remoteModelId = modelId,
                enabled = true,
                isAvailable = true,
                privacyTier = privacyTier,
                pricingInputPer1M = priceIn,
                pricingOutputPer1M = priceIn?.times(2.0),
                technical = TechnicalMetadata(
                    supportsStreaming = true,
                    supportsTools = supportsTools,
                    supportsVision = supportsVision,
                    supportsReasoning = true,
                    contextWindowTokens = contextTokens
                )
            ),
            capabilityScores = caps,
            providerHealth = HealthSnapshot(
                targetId = providerId,
                scope = HealthScope.PROVIDER,
                state = providerState,
                circuitState = providerCircuit,
                avgLatencyMs = avgLatencyMs,
                authValid = authValid
            ),
            modelHealth = HealthSnapshot(
                targetId = "$providerId::$modelId",
                scope = HealthScope.MODEL,
                avgLatencyMs = avgLatencyMs
            )
        )
    }

    @Test
    fun `TaskAnalyzer classifies coding, math, vision, and simple prompts accurately`() {
        val codeProfile = TaskAnalyzer.analyze(
            prompt = "Debug this NullPointerException crash in Kotlin ViewModel and refactor the Flow architecture.",
            toolsAvailable = true
        )
        assertEquals(TaskCategory.DEBUGGING, codeProfile.category)
        assertTrue(CapabilityCategory.CODING in codeProfile.requiredCapabilities)
        assertTrue(CapabilityCategory.DEBUGGING in codeProfile.requiredCapabilities)
        assertEquals("kotlin", codeProfile.programmingLanguage)
        assertTrue(codeProfile.complexity >= TaskComplexity.LEVEL_2_MEDIUM)

        val visionProfile = TaskAnalyzer.analyze(
            prompt = "What error is shown in this screenshot?",
            attachments = listOf(
                Attachment(
                    id = "att1",
                    displayName = "shot.png",
                    mimeType = "image/png",
                    sizeBytes = 1000,
                    localPath = "/tmp/shot.png",
                    kind = Attachment.Kind.IMAGE
                )
            )
        )
        assertEquals(TaskCategory.MULTIMODAL_VISION, visionProfile.category)
        assertTrue(Modality.IMAGE in visionProfile.inputModalities)

        val simpleProfile = TaskAnalyzer.analyze("What is the capital of Japan?")
        assertEquals(TaskCategory.SIMPLE_QA, simpleProfile.category)
        assertEquals(TaskComplexity.LEVEL_1_SIMPLE, simpleProfile.complexity)
    }

    @Test
    fun `ModelScoringEngine enforces hard capability, context, local-only, and cost filters`() {
        val profile = TaskAnalyzer.analyze(
            prompt = "Inspect this UI image and call fs.readfile to compare architecture",
            attachments = listOf(
                Attachment(
                    id = "a1",
                    displayName = "ui.png",
                    mimeType = "image/png",
                    sizeBytes = 500,
                    localPath = "/tmp/ui.png",
                    kind = Attachment.Kind.IMAGE
                )
            ),
            toolsAvailable = true
        )
        val noVision = sampleCandidate("p1", "text-only", supportsVision = false, supportsTools = true)
        val tinyCtx = sampleCandidate("p2", "tiny-ctx", supportsVision = true, contextTokens = 64)
        val expensive = sampleCandidate("p3", "pricey-vision", supportsVision = true, priceIn = 20.0, codingScore = 95.0)
        val localGood = sampleCandidate("local", "local-vl", isLocal = true, supportsVision = true, supportsTools = true, priceIn = 0.0, codingScore = 80.0)
        val cloudGood = sampleCandidate("p4", "good-vision", supportsVision = true, supportsTools = true, priceIn = 1.0, codingScore = 88.0)

        val decision = ModelScoringEngine.decide(
            conversationId = "c1",
            taskProfile = profile,
            candidates = listOf(noVision, tinyCtx, expensive, localGood, cloudGood),
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED, maxCostPer1MTokensUsd = 5.0)
        )

        assertTrue(decision.rejected.any { it.modelId == "text-only" && it.reason.contains("Vision") })
        assertTrue(decision.rejected.any { it.modelId == "tiny-ctx" && it.reason.contains("Context") })
        assertTrue(decision.rejected.any { it.modelId == "pricey-vision" && it.reason.contains("budget") })
        assertNotNull(decision.selected)
        assertEquals("good-vision", decision.selected!!.modelId)

        // LOCAL_ONLY must reject cloudGood
        val localDecision = ModelScoringEngine.decide(
            conversationId = "c1",
            taskProfile = profile,
            candidates = listOf(cloudGood, localGood),
            preference = RoutingPreferenceConfig(mode = RoutingMode.LOCAL_ONLY)
        )
        assertEquals("local-vl", localDecision.selected?.modelId)
        assertTrue(localDecision.rejected.any { it.modelId == "good-vision" && it.reason.contains("Local-only") })
    }

    @Test
    fun `ModelScoringEngine ranks candidates by FASTEST vs MAXIMUM_QUALITY vs ECONOMY without fake scores`() {
        val profile = TaskAnalyzer.analyze("Implement binary search in Python with clean unit tests.")
        val slowGenius = sampleCandidate("p1", "genius-slow", codingScore = 96.0, avgLatencyMs = 6000.0, priceIn = 15.0)
        val fastFree = sampleCandidate("p2", "fast-free", codingScore = 76.0, avgLatencyMs = 450.0, priceIn = 0.0)
        val unknownBench = sampleCandidate("p3", "unbenchmarked", codingScore = null, avgLatencyMs = 1500.0, priceIn = 2.0)

        val maxQ = ModelScoringEngine.decide(
            "c1", profile, listOf(fastFree, slowGenius, unknownBench),
            RoutingPreferenceConfig(mode = RoutingMode.MAXIMUM_QUALITY)
        )
        assertEquals("genius-slow", maxQ.selected?.modelId)
        assertTrue(maxQ.shadowEvaluations.isNotEmpty())

        val fastest = ModelScoringEngine.decide(
            "c1", profile, listOf(slowGenius, fastFree),
            RoutingPreferenceConfig(mode = RoutingMode.FASTEST)
        )
        assertEquals("fast-free", fastest.selected?.modelId)

        val eco = ModelScoringEngine.decide(
            "c1", profile, listOf(slowGenius, fastFree),
            RoutingPreferenceConfig(mode = RoutingMode.ECONOMY)
        )
        assertEquals("fast-free", eco.selected?.modelId)

        // Unknown candidate keeps knownEvidenceCount == 0
        val unkRec = maxQ.fallbackQueue.firstOrNull { it.modelId == "unbenchmarked" }
        if (unkRec != null) {
            assertEquals(0, unkRec.knownEvidenceCount)
        }
    }

    @Test
    fun `FaultClassifier and CircuitBreaker classify errors and transition CLOSED to OPEN to HALF_OPEN`() {
        val f400 = FaultClassifier.classify("HTTP 400 Invalid argument: bad temperature", httpStatusCode = 400)
        assertEquals(ErrorCategory.REQUEST_SPECIFIC, f400.category)
        assertFalse(f400.isRetryableSameModel)
        assertTrue(f400.shouldFallbackToOtherCandidate)
        assertTrue(f400.shouldOpenModelCircuit)

        val f401 = FaultClassifier.classify("Unauthorized API key", httpStatusCode = 401)
        assertEquals(ErrorCategory.AUTHENTICATION, f401.category)
        assertTrue(f401.shouldOpenProviderCircuit)
        assertTrue(f401.shouldFallbackToOtherCandidate)

        val f429 = FaultClassifier.classify("Rate limited", httpStatusCode = 429, retryAfterHeader = "2")
        assertEquals(ErrorCategory.TEMPORARY, f429.category)
        assertEquals(2000L, f429.suggestedRetryAfterMs)
        assertTrue(f429.isRetryableSameModel)

        val fDns = FaultClassifier.classify(null, throwable = UnknownHostException("api.down"))
        assertEquals(ErrorCategory.NETWORK, fDns.category)
        val fTimeout = FaultClassifier.classify(null, throwable = SocketTimeoutException("timed out"))
        assertEquals(ErrorCategory.TEMPORARY, fTimeout.category)

        // Circuit breaker lifecycle with controllable clock
        var now = 1_000L
        val cb = CircuitBreakerRegistry(failureThreshold = 2, openCooldownMs = 10_000L, clock = { now })
        assertTrue(cb.allowRequest("p1"))
        cb.recordFailure("p1")
        assertEquals(CircuitState.CLOSED, cb.currentState("p1").state)
        cb.recordFailure("p1")
        assertEquals(CircuitState.OPEN, cb.currentState("p1").state)
        assertFalse(cb.allowRequest("p1"))

        now += 10_500L
        // First probe moves OPEN -> HALF_OPEN; concurrent second caller is blocked until probe completes
        assertTrue(cb.allowRequest("p1"))
        assertEquals(CircuitState.HALF_OPEN, cb.currentState("p1").state)
        assertFalse(cb.allowRequest("p1"))
        cb.recordSuccess("p1")
        assertEquals(CircuitState.CLOSED, cb.currentState("p1").state)
    }

    @Test
    fun `AdaptiveLearningEngine respects sample threshold and resists outliers`() {
        val now = System.currentTimeMillis()
        val few = List(3) { idx ->
            PerformanceMetricEntity("m$idx", "r$idx", "p1", "m1", "m1", "CODING", 900L, 200L, 40.0, 100, 200, 0.01, true, false, false, null, now)
        }
        val underThresh = AdaptiveLearningEngine.summarizeRuntime(few, emptyList(), now)
        assertEquals(0.0, underThresh.adaptiveQualityOffset, 0.001)

        val many = List(7) { idx ->
            val lat = if (idx == 6) 90_000L else 1_000L
            PerformanceMetricEntity("m$idx", "r$idx", "p1", "m1", "m1", "CODING", lat, 150L, 45.0, 100, 200, 0.01, true, false, false, null, now)
        }
        val fb = listOf(RoutingFeedbackEntity("fb1", "d1", "m1", "p1", "CODING", 1, null, now))
        val active = AdaptiveLearningEngine.summarizeRuntime(many, fb, now)
        assertTrue(active.adaptiveQualityOffset > 0.0)
        // Winsorized mean keeps outlier 90,000ms clamped strongly below raw mean
        assertTrue((active.avgLatencyMs ?: 99999.0) < 15_000.0)
    }

    @Test
    fun `ModelCanonicalizer deduplicates gateway prefixes and GGUF suffixes cleanly`() {
        val a = ModelCanonicalizer.normalize("anthropic/claude-sonnet-4-6-20260501")
        val b = ModelCanonicalizer.normalize("claude-sonnet-4-6")
        assertEquals(a.canonicalId, b.canonicalId)

        val local = ModelCanonicalizer.normalize("local-Qwen2.5-7B-Instruct-Q4_K_M.gguf", isLocal = true)
        assertEquals("local:qwen2.5-7b-instruct", local.canonicalId)

        // LiveBench effort/thinking variant matching
        assertTrue(
            ModelCanonicalizer.matchesExternalName(
                "claude-sonnet-4-6",
                emptyList(),
                "claude-sonnet-4-6-thinking-auto-medium-effort"
            )
        )
        assertTrue(
            ModelCanonicalizer.matchesExternalName(
                "gemini-3.1-pro",
                emptyList(),
                "gemini-3.1-pro-preview-high"
            )
        )
    }

    @Test
    fun `ModelCapabilities and OpenAIWireCodec message fault strings resolve accurately`() {
        assertFalse(com.neuron.ai.data.provider.ModelCapabilities.estimateCatalogVision("deepseek-r1", visionEnabled = true))
        assertTrue(com.neuron.ai.data.provider.ModelCapabilities.estimateCatalogVision("gemini-2.5-flash", visionEnabled = true))
        assertTrue(com.neuron.ai.data.provider.ModelCapabilities.estimateVision("gpt-4o", visionEnabled = false))

        val rl = FaultClassifier.classify("Rate limit reached. Wait a moment and try again.")
        assertEquals(429, rl.httpCode)
        assertEquals(ErrorCategory.TEMPORARY, rl.category)

        val se = FaultClassifier.classify("Provider server error. Try again shortly.")
        assertEquals(503, se.httpCode)
        assertEquals(ErrorCategory.PROVIDER_OUTAGE, se.category)
    }

    @Test
    fun `Balanced Auto routes simple chats to fast models and expert coding to benchmark leaders`() {
        val fastFlash = sampleCandidate(
            providerId = "p-google",
            modelId = "gemini-hydrogen-flash",
            supportsVision = true,
            codingScore = 82.0,
            mathScore = 80.0,
            avgLatencyMs = 420.0
        )
        val deepOpus = sampleCandidate(
            providerId = "p-anthropic",
            modelId = "claude-opus-5-5",
            supportsVision = true,
            codingScore = 95.0,
            mathScore = 93.0,
            avgLatencyMs = 4_800.0,
            priceIn = 15.0
        )
        val candidates = listOf(deepOpus, fastFlash)

        // Simple greeting -> speed/cost prioritized under Balanced
        val simpleProfile = TaskAnalyzer.analyze("hi, good morning!")
        assertEquals(TaskComplexity.LEVEL_1_SIMPLE, simpleProfile.complexity)
        val simpleDecision = ModelScoringEngine.decide(
            conversationId = "c-simple",
            taskProfile = simpleProfile,
            candidates = candidates,
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED),
            includeShadowPolicies = false
        )
        assertEquals("gemini-hydrogen-flash", simpleDecision.selected?.modelId)

        // Complex expert architecture/debugging request -> benchmark quality & reasoning prioritized
        val expertProfile = TaskAnalyzer.analyze(
            "Architect a distributed fault-tolerant Kotlin microservice pipeline, debug race conditions in coroutine Mutex locking, and prove time complexity."
        )
        val expertDecision = ModelScoringEngine.decide(
            conversationId = "c-expert",
            taskProfile = expertProfile,
            candidates = candidates,
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED),
            includeShadowPolicies = false
        )
        assertEquals("claude-opus-5-5", expertDecision.selected?.modelId)
    }

    @Test
    fun `ModelTierRegistry classifies 2025-2026 frontier, flagship, and fast models accurately`() {
        val opus = ModelTierRegistry.resolve("claude-opus-5-5")
        val sonnet = ModelTierRegistry.resolve("claude-sonnet-5")
        val codex = ModelTierRegistry.resolve("gpt-5.3-codex")
        val gemPro = ModelTierRegistry.resolve("gemini-3-pro")
        val gemFlash = ModelTierRegistry.resolve("gemini-3-flash")
        val deepV4 = ModelTierRegistry.resolve("deepseek-v4-pro")
        val mini = ModelTierRegistry.resolve("gpt-4o-mini")

        assertEquals(ModelTierRegistry.QualityTier.TIER_4_FLAGSHIP_REASONER, opus.tier)
        assertEquals(ModelTierRegistry.QualityTier.TIER_3_FRONTIER, sonnet.tier)
        assertEquals(ModelTierRegistry.QualityTier.TIER_4_FLAGSHIP_REASONER, codex.tier)
        assertTrue(codex.isCoderSpecialist)
        assertEquals(ModelTierRegistry.QualityTier.TIER_4_FLAGSHIP_REASONER, gemPro.tier)
        assertEquals(ModelTierRegistry.QualityTier.TIER_3_FRONTIER, gemFlash.tier)
        assertTrue(gemFlash.isFastArchitecture)
        assertEquals(ModelTierRegistry.QualityTier.TIER_4_FLAGSHIP_REASONER, deepV4.tier)
        assertEquals(ModelTierRegistry.QualityTier.TIER_1_FAST, mini.tier)
    }

    @Test
    fun `TaskAnalyzer detects Hinglish debugging requests and stalled tool loops`() {
        val hinglish = TaskAnalyzer.analyze("ye website crash ho rahi hai error fix karo")
        assertEquals(TaskCategory.DEBUGGING, hinglish.category)
        assertTrue(hinglish.complexity.ordinal >= TaskComplexity.LEVEL_2_MEDIUM.ordinal)
        assertTrue(CapabilityCategory.DEBUGGING in hinglish.requiredCapabilities)

        val repeatedCall = ProposedToolCall(callId = "c1", toolId = "read_file", argumentsJson = """{"path":"a"}""")
        val history = listOf(
            ChatMessage(ChatMessage.Role.USER, "run tests"),
            ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(repeatedCall)),
            ChatMessage(ChatMessage.Role.TOOL, "error exit 1"),
            ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(repeatedCall.copy(callId = "c2"))),
            ChatMessage(ChatMessage.Role.TOOL, "error exit 1"),
            ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(repeatedCall.copy(callId = "c3"))),
            ChatMessage(ChatMessage.Role.TOOL, "error exit 1")
        )
        val stalledProfile = TaskAnalyzer.analyze("still failing", history = history)
        assertTrue(stalledProfile.complexity.ordinal >= TaskComplexity.LEVEL_3_COMPLEX.ordinal)
        assertTrue(TurnSignalDetector.detectStalledToolLoop(listOf("read_file:a", "read_file:a", "read_file:a")))
    }

    @Test
    fun `AdaptiveBandit updates Beta posteriors and TurnSignalDetector catches Hinglish feedback`() {
        AdaptiveBandit.clearForTests()
        val base = AdaptiveBandit.cellFor(TaskCategory.CODING, "p-test", "claude-sonnet-5")
        val baseMean = base.mean

        repeat(4) {
            AdaptiveBandit.recordOutcome(
                category = TaskCategory.CODING,
                providerId = "p-test",
                modelId = "claude-sonnet-5",
                successDelta = 1.0
            )
        }
        val improved = AdaptiveBandit.cellFor(TaskCategory.CODING, "p-test", "claude-sonnet-5")
        assertTrue(improved.mean > baseMean)

        val sat = TurnSignalDetector.detectUserSignals("fix login bug", "badhiya kaam ho gaya shukriya")
        assertTrue(sat.satisfaction)
        assertFalse(sat.disengagement)

        val dis = TurnSignalDetector.detectUserSignals("fix login bug", "ye bilkul kaam nahi kar raha band kar")
        assertTrue(dis.disengagement)
    }

    @Test
    fun `SessionPinCache enforces upgrade-only pinning and invalidates failed endpoints`() {
        SessionPinCache.clear()
        val initial = SessionPinCache.upgradeOrKeep("conv-pin", RoutingMode.BALANCED, "p1", "gemini-3-flash", 2, nowEpochMs = 1_000L)
        assertEquals(2, initial.tierRank)

        // Attempt downgrade to tier 1 stays pinned to tier 2 model
        val kept = SessionPinCache.upgradeOrKeep("conv-pin", RoutingMode.BALANCED, "p2", "gpt-4o-mini", 1, nowEpochMs = 2_000L)
        assertEquals("gemini-3-flash", kept.modelId)
        assertEquals(2, kept.tierRank)

        // Upgrade to tier 4 updates pin cleanly
        val upgraded = SessionPinCache.upgradeOrKeep("conv-pin", RoutingMode.BALANCED, "p3", "claude-opus-5", 4, nowEpochMs = 3_000L)
        assertEquals("claude-opus-5", upgraded.modelId)

        SessionPinCache.invalidateEndpoint("p3", "claude-opus-5")
        assertNull(SessionPinCache.getValidPin("conv-pin", RoutingMode.BALANCED, nowEpochMs = 3_500L))
    }

    @Test
    fun `HeuristicResponseVerifier gates empty refusals and invalid JSON while allowing valid output`() {
        assertFalse(HeuristicResponseVerifier.verify("write code", "").accepted)
        assertFalse(HeuristicResponseVerifier.verify("help me", "I cannot help with that request as an AI language model.").accepted)
        assertFalse(HeuristicResponseVerifier.verify("return json", "Sure here is some text", expectJson = true).accepted)
        assertTrue(HeuristicResponseVerifier.verify("return json", """{"status":"ok","items":[1,2]}""", expectJson = true).accepted)
    }

    @Test
    fun `ModelScoringEngine keeps unbenchmarked frontier models above unverified free public gateways`() {
        AdaptiveBandit.clearForTests()
        SessionPinCache.clear()

        val baseKilo = sampleCandidate(
            providerId = "p-kilo",
            modelId = "kilo-free-router",
            supportsVision = false,
            priceIn = 0.0
        )
        val unverifiedFree = baseKilo.copy(
            endpoint = baseKilo.endpoint.copy(baseUrl = "https://ai-gateway.kilo.ai/v1")
        )
        val frontierSonnet = sampleCandidate(
            providerId = "p-anthropic",
            modelId = "claude-sonnet-5",
            supportsVision = true,
            priceIn = 3.0
        )

        val codingProfile = TaskAnalyzer.analyze("Build a Kotlin REST API client with retry logic and unit tests")
        val decision = ModelScoringEngine.decide(
            conversationId = "c-unbenchmarked-priority",
            taskProfile = codingProfile,
            candidates = listOf(unverifiedFree, frontierSonnet),
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED),
            includeShadowPolicies = false
        )
        assertEquals("claude-sonnet-5", decision.selected?.modelId)
    }

    @Test
    fun `Balanced Auto never picks gemini-hydrogen-4-high for simple hi and recommends low or off effort`() {
        AdaptiveBandit.clearForTests()
        SessionPinCache.clear()

        val hydrogenHigh = sampleCandidate(
            providerId = "p-ag",
            modelId = "gemini-hydrogen-4-high",
            supportsVision = true,
            priceIn = 3.5
        )
        val hydrogenLow = sampleCandidate(
            providerId = "p-ag",
            modelId = "gemini-hydrogen-4-low",
            supportsVision = true,
            priceIn = 0.2
        )
        val geminiFlashBase = sampleCandidate(
            providerId = "p-google",
            modelId = "gemini-3-flash",
            supportsVision = true,
            priceIn = 0.1
        )
        val geminiFlash = geminiFlashBase.copy(
            endpoint = geminiFlashBase.endpoint.copy(
                technical = geminiFlashBase.endpoint.technical.copy(
                    supportedReasoningEfforts = listOf("off", "minimal", "low", "medium", "high")
                )
            )
        )

        val hiProfile = TaskAnalyzer.analyze("hi")
        val simpleDecision = ModelScoringEngine.decide(
            conversationId = "c-hi-balanced",
            taskProfile = hiProfile,
            candidates = listOf(hydrogenHigh, hydrogenLow, geminiFlash),
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED),
            includeShadowPolicies = false
        )
        assertNotNull(simpleDecision.selected)
        assertFalse(simpleDecision.selected!!.modelId == "gemini-hydrogen-4-high")
        assertTrue(simpleDecision.selected!!.recommendedEffort in setOf("off", "minimal", "low"))

        // Hard expert coding task -> recommends high effort cleanly
        val hardProfile = TaskAnalyzer.analyze(
            "Architect a distributed coroutine scheduler with Kotlin Mutex recovery, debug race conditions, and analyze time complexity."
        )
        val hardDecision = ModelScoringEngine.decide(
            conversationId = "c-hard-effort",
            taskProfile = hardProfile,
            candidates = listOf(geminiFlash),
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED),
            includeShadowPolicies = false
        )
        assertEquals("high", hardDecision.selected?.recommendedEffort)
    }

    @Test
    fun `ModelCapabilities collapses split Antigravity effort variants into one model with effort mapping`() {
        val rawIds = listOf(
            "gemini-hydrogen-4-high",
            "gemini-hydrogen-4-low",
            "gemini-hydrogen-4-medium",
            "gpt-4o-mini"
        )
        val collapsed = ModelCapabilities.collapseEffortVariants(
            rawModelIds = rawIds,
            providerKind = ProviderConfig.Kind.ANTIGRAVITY
        )
        assertEquals(2, collapsed.size)
        val hydrogen = collapsed.first { it.primaryModelId == "gemini-hydrogen-4" }
        assertEquals(listOf("low", "medium", "high"), hydrogen.supportedEfforts)

        val resolved = ModelCapabilities.resolveExecutionModelAndEffort(
            selectedModelId = hydrogen.primaryModelId,
            requestedEffort = "high",
            variantIdByEffort = hydrogen.variantIdByEffort
        )
        assertEquals("gemini-hydrogen-4-high", resolved.first)
        assertEquals("high", resolved.second)
    }

    @Test
    fun `ModelCapabilities detects nested thinkingConfig and supported_parameters efforts`() {
        val obj1 = Json.parseToJsonElement(
            """{"id":"gemini-4-flash","thinkingConfig":{"supportedThinkingLevels":["off","minimal","low","high"]}}"""
        ).jsonObject
        val detected1 = ModelCapabilities.extractSupportedEffortsFromJson(obj1, "gemini-4-flash", isAntigravity = true)
        assertEquals(listOf("off", "minimal", "low", "high"), detected1)

        val obj2 = Json.parseToJsonElement(
            """{"id":"qwen/qwen3-235b","supported_parameters":["tools","enable_thinking","reasoning"]}"""
        ).jsonObject
        val detected2 = ModelCapabilities.extractSupportedEffortsFromJson(
            obj = obj2,
            rawId = "qwen/qwen3-235b",
            hasExplicitParamSchema = true,
            supportedParams = setOf("tools", "enable_thinking", "reasoning")
        )
        assertTrue("off" in detected2 && "low" in detected2 && "high" in detected2)
    }

    @Test
    fun `ProviderHealthMonitor output tok per sec counts thinking and tool outputs and ignores input or cached tokens`() {
        // Provider reported 100 output tokens (even with huge input + cached prompt tokens) -> TPS identical
        val (out1, tps1) = ProviderHealthMonitor.computeOutputTokensPerSecond(
            reportedOutputTokens = 200,
            generatedOutputChars = 400,
            totalLatencyMs = 2_500L,
            ttftMs = 500L
        )
        assertEquals(200, out1)
        assertNotNull(tps1)
        assertEquals(100.0, tps1!!, 0.5) // 200 tokens / 2.0s active gen = 100 tok/s

        // When provider omits usage -> estimates strictly from output + thinking + tool chars (~800 chars = 200 tok)
        val (outEst, tpsEst) = ProviderHealthMonitor.computeOutputTokensPerSecond(
            reportedOutputTokens = null,
            generatedOutputChars = 800,
            totalLatencyMs = 2_500L,
            ttftMs = 500L
        )
        assertEquals(200, outEst)
        assertEquals(100.0, tpsEst!!, 0.5)
    }

    @Test
    fun `Balanced Auto picks gemini-3-5-flash-lite over gemini-hydrogen-4-low for simple hi even when pricing is null`() {
        AdaptiveBandit.clearForTests()
        SessionPinCache.clear()

        val flashLite = sampleCandidate(
            providerId = "p-ag",
            modelId = "gemini-3.5-flash-lite",
            supportsVision = true,
            avgLatencyMs = null,
            priceIn = null
        )
        val hydrogenLow = sampleCandidate(
            providerId = "p-ag",
            modelId = "gemini-hydrogen-4-low",
            supportsVision = true,
            avgLatencyMs = null,
            priceIn = null
        )

        val hiProfile = TaskAnalyzer.analyze("hi")
        val decision = ModelScoringEngine.decide(
            conversationId = "c-flash-lite-vs-hydrogen-low",
            taskProfile = hiProfile,
            candidates = listOf(hydrogenLow, flashLite),
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED),
            includeShadowPolicies = false
        )
        assertEquals("gemini-3.5-flash-lite", decision.selected?.modelId)
    }

    @Test
    fun `permanent and 400 faults open model circuit immediately and allow multi-provider fallback`() {
        val permFault = FaultClassifier.classify("Upstream model returned permanent error")
        assertEquals(ErrorCategory.PERMANENT, permFault.category)
        assertTrue(permFault.shouldOpenModelCircuit)
        assertTrue(permFault.shouldFallbackToOtherCandidate)

        val f400 = FaultClassifier.classify("Provider rejected parameter foo (400)", httpStatusCode = 400)
        assertEquals(ErrorCategory.REQUEST_SPECIFIC, f400.category)
        assertTrue(f400.shouldOpenModelCircuit)
        assertTrue(f400.shouldFallbackToOtherCandidate)

        var now = 1_000L
        val cb = CircuitBreakerRegistry(failureThreshold = 3, openCooldownMs = 45_000L, clock = { now })
        cb.recordFailure("model::antigravity::gemini-4-hydrogen-high", immediateOpen = true)
        assertFalse(cb.allowRequest("model::antigravity::gemini-4-hydrogen-high"))
        assertEquals(CircuitState.OPEN, cb.currentState("model::antigravity::gemini-4-hydrogen-high").state)

        val brokenPrimary = sampleCandidate(providerId = "antigravity", modelId = "gemini-4-hydrogen-high", priceIn = null)
        val backup = sampleCandidate(providerId = "prov-kilo-free", modelId = "z-ai/glm-5.3:free", priceIn = 0.0)
        val profile = TaskAnalyzer.analyze("explain quicksort vs mergesort with complexity", toolsAvailable = false)
        val decision = ModelScoringEngine.decide(
            conversationId = "cb-test",
            taskProfile = profile,
            candidates = listOf(brokenPrimary, backup),
            preference = RoutingPreferenceConfig(),
            includeShadowPolicies = false,
            liveCircuitStateProvider = { pid, mid ->
                cb.currentState("provider::$pid").state to cb.currentState("model::$pid::$mid").state
            }
        )
        assertEquals("z-ai/glm-5.3:free", decision.selected?.modelId)
        assertTrue(decision.rejected.any { it.modelId == "gemini-4-hydrogen-high" && it.reason.contains("circuit breaker", true) })
    }

    @Test
    fun `short simple chat prompt in long history does not falsely escalate to complex flagship`() {
        val longHistory = (1..10).flatMap { idx ->
            listOf(
                ChatMessage(ChatMessage.Role.USER, "Previous long coding discussion part $idx " + "kotlin coroutines ".repeat(40)),
                ChatMessage(ChatMessage.Role.ASSISTANT, "Detailed architecture answer $idx " + "implementation details ".repeat(45))
            )
        }
        val pref = RoutingPreferenceConfig(mode = RoutingMode.BALANCED, contextAwareRoutingEnabled = true)
        val base = TaskAnalyzer.analyze("what is the capital of Japan?", history = longHistory, routingPreference = pref)
        assertEquals(TaskCategory.SIMPLE_QA, base.category)
        assertEquals(TaskComplexity.LEVEL_1_SIMPLE, base.complexity)
    }

    @Test
    fun `fault classifier detects varied provider context overflow messages without opening model circuit`() {
        val samples = listOf(
            "HTTP 400: prompt is too long: 140000 tokens > 128000",
            "This model's maximum context length is 32768 tokens",
            "context_length_exceeded: reduce the length of your messages",
            "Input exceeds the maximum token limit"
        )
        for (sample in samples) {
            val fault = FaultClassifier.classify(sample)
            assertEquals(ErrorCategory.REQUEST_SPECIFIC, fault.category)
            assertTrue(fault.shouldFallbackToOtherCandidate)
            assertFalse(fault.shouldOpenModelCircuit)
            assertTrue(fault.userSummary.contains("context limit", ignoreCase = true))
        }
    }

    @Test
    fun `creation and 3d prompts auto-escalate to high complexity and high effort without manual toggle`() {
        val prompts = listOf(
            "ek detailed sports car ka 3d model banao",
            "build a full interactive weather dashboard website",
            "create a 3D racing game with realistic physics"
        )
        for (prompt in prompts) {
            val profile = TaskAnalyzer.analyze(prompt, toolsAvailable = true)
            assertTrue(
                "Expected CODING capability on '$prompt'",
                CapabilityCategory.CODING in profile.requiredCapabilities
            )
            assertTrue("Expected reasoningRequired on '$prompt'", profile.reasoningRequired)
            assertTrue(
                "Expected >= LEVEL_3_COMPLEX on '$prompt' but was ${profile.complexity}",
                profile.complexity >= TaskComplexity.LEVEL_3_COMPLEX
            )

            val candidate = sampleCandidate(
                providerId = "p1",
                modelId = "gpt-5.2"
            ).let { rec ->
                rec.copy(
                    endpoint = rec.endpoint.copy(
                        technical = rec.endpoint.technical.copy(
                            supportedReasoningEfforts = listOf("low", "medium", "high")
                        )
                    )
                )
            }
            val decision = ModelScoringEngine.decide(
                conversationId = "auto-deep-think-test",
                taskProfile = profile,
                candidates = listOf(candidate),
                preference = RoutingPreferenceConfig(
                    mode = RoutingMode.BALANCED,
                    effortControlByAuto = true
                ),
                includeShadowPolicies = false
            )
            assertEquals("high", decision.selected?.recommendedEffort)
        }
    }
}
