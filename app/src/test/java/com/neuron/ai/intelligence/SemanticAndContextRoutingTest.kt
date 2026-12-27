package com.neuron.ai.intelligence

import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.intelligence.CircuitState
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.HealthScope
import com.neuron.ai.core.intelligence.HealthSnapshot
import com.neuron.ai.core.intelligence.HealthState
import com.neuron.ai.core.intelligence.ModelEndpointInfo
import com.neuron.ai.core.intelligence.ModelIdentity
import com.neuron.ai.core.intelligence.ModelScoringEngine
import com.neuron.ai.core.intelligence.PrivacyTier
import com.neuron.ai.core.intelligence.PureSubwordSemanticRouterEngine
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.SemanticRouterClassification
import com.neuron.ai.core.intelligence.SemanticRouterModelId
import com.neuron.ai.core.intelligence.SessionPinCache
import com.neuron.ai.core.intelligence.TaskAnalyzer
import com.neuron.ai.core.intelligence.TaskCategory
import com.neuron.ai.core.intelligence.TaskComplexity
import com.neuron.ai.core.intelligence.TechnicalMetadata
import com.neuron.ai.core.provider.ChatMessage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticAndContextRoutingTest {

    private fun testCandidate(
        providerId: String,
        modelId: String,
        supportedEfforts: List<String> = emptyList(),
        priceIn: Double? = 0.5
    ): EnrichedModelRecord {
        return EnrichedModelRecord(
            identity = ModelIdentity(
                canonicalId = modelId,
                displayName = modelId,
                family = "test",
                isLocal = false
            ),
            endpoint = ModelEndpointInfo(
                id = "$providerId::$modelId",
                canonicalModelId = modelId,
                providerId = providerId,
                providerName = providerId,
                providerKind = "OPENAI_COMPATIBLE",
                baseUrl = "https://api.example.com/v1",
                remoteModelId = modelId,
                enabled = true,
                isAvailable = true,
                privacyTier = PrivacyTier.CLOUD_STANDARD,
                pricingInputPer1M = priceIn,
                pricingOutputPer1M = priceIn?.times(2.0),
                technical = TechnicalMetadata(
                    supportsStreaming = true,
                    supportsTools = true,
                    supportsVision = true,
                    supportsReasoning = true,
                    contextWindowTokens = 200_000,
                    supportedReasoningEfforts = supportedEfforts
                )
            ),
            capabilityScores = emptyMap(),
            providerHealth = HealthSnapshot(
                targetId = providerId,
                scope = HealthScope.PROVIDER,
                state = HealthState.HEALTHY,
                circuitState = CircuitState.CLOSED,
                avgLatencyMs = 800.0,
                authValid = true
            ),
            modelHealth = HealthSnapshot(
                targetId = "$providerId::$modelId",
                scope = HealthScope.MODEL,
                state = HealthState.HEALTHY,
                circuitState = CircuitState.CLOSED,
                avgLatencyMs = 900.0,
                authValid = true
            )
        )
    }

    @Test
    fun `PureSubwordSemanticRouterEngine handles Hinglish debugging and negation prompts`() = runTest {
        val engine = PureSubwordSemanticRouterEngine()
        val pref = RoutingPreferenceConfig(semanticRouterEnabled = true, contextAwareRoutingEnabled = true)

        val debugCls = engine.classify("bhai app bar bar crash ho rhi hai error fix karo", null, pref)
        assertNotNull(debugCls)
        assertEquals(TaskCategory.DEBUGGING, debugCls!!.category)
        assertTrue(debugCls.complexity >= TaskComplexity.LEVEL_2_MEDIUM)

        val negationCls = engine.classify("code mat likho sirf concept samjhao theory batao", null, pref)
        assertNotNull(negationCls)
        val mergedNeg = TaskAnalyzer.mergeSemanticClassification(
            TaskAnalyzer.analyze("code mat likho sirf concept samjhao theory batao", routingPreference = pref),
            negationCls,
            pref
        )
        assertTrue(mergedNeg.category == TaskCategory.SIMPLE_QA || mergedNeg.category == TaskCategory.LOGICAL_REASONING)

        assertTrue(TaskAnalyzer.isFastGreetingBypass("hi", emptyList(), emptyList()))
        assertFalse(TaskAnalyzer.isFastGreetingBypass("fix this bug please", emptyList(), emptyList()))
    }

    @Test
    fun `Context-aware routing carries domain language and errors into follow-up prompts`() = runTest {
        val engine = PureSubwordSemanticRouterEngine()
        val history = listOf(
            ChatMessage(ChatMessage.Role.USER, "Analyze this Kotlin Room DAO crash"),
            ChatMessage(ChatMessage.Role.ASSISTANT, "Seeing NullPointerException in UserDao.kt"),
            ChatMessage(ChatMessage.Role.TOOL, "error exit code 1: unresolved reference in UserDao.kt")
        )

        val ctxEnabledPref = RoutingPreferenceConfig(contextAwareRoutingEnabled = true, contextHistoryTurns = 6)
        val baseWithCtx = TaskAnalyzer.analyze("make it faster", history = history, routingPreference = ctxEnabledPref)
        val semWithCtx = engine.classify("make it faster", baseWithCtx.contextSummaryUsed, ctxEnabledPref)
        val mergedWithCtx = TaskAnalyzer.mergeSemanticClassification(baseWithCtx, semWithCtx, ctxEnabledPref)

        assertEquals(TaskCategory.DEBUGGING, mergedWithCtx.category)
        assertEquals("kotlin", mergedWithCtx.programmingLanguage)
        assertTrue(mergedWithCtx.complexity >= TaskComplexity.LEVEL_3_COMPLEX)
        assertNotNull(mergedWithCtx.contextSummaryUsed)

        val ctxDisabledPref = RoutingPreferenceConfig(contextAwareRoutingEnabled = false)
        val baseNoCtx = TaskAnalyzer.analyze("make it faster", history = history, routingPreference = ctxDisabledPref)
        assertNull(baseNoCtx.contextSummaryUsed)
        assertEquals(TaskCategory.SIMPLE_QA, baseNoCtx.category)
        assertNull(baseNoCtx.programmingLanguage)
    }

    @Test
    fun `Personal override centroids bias ModelScoringEngine toward user preferred model`() = runTest {
        SessionPinCache.clear()
        val engine = PureSubwordSemanticRouterEngine()
        val m1 = testCandidate("p1", "claude-sonnet-5")
        val m2 = testCandidate("p1", "gpt-5")
        val prompt = "design a resilient kotlin offline sync queue with room database"

        repeat(4) {
            engine.recordUserOverride(prompt, "p1:claude-sonnet-5")
        }
        val cls = engine.classify(prompt, null, RoutingPreferenceConfig())
        val bonuses = engine.overrideScoreAdjustments(cls?.promptEmbedding, listOf("p1:claude-sonnet-5", "p1:gpt-5"))
        assertTrue((bonuses["p1:claude-sonnet-5"] ?: 0.0) > 2.0)

        val decision = ModelScoringEngine.decide(
            conversationId = "override-conv",
            taskProfile = TaskAnalyzer.analyze(prompt),
            candidates = listOf(m2, m1),
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED),
            includeShadowPolicies = false,
            userOverrideBonuses = bonuses
        )
        assertEquals("claude-sonnet-5", decision.selected?.modelId)

        engine.clearLearnedOverrides()
        val cleared = engine.overrideScoreAdjustments(cls?.promptEmbedding, listOf("p1:claude-sonnet-5"))
        assertTrue(cleared.isEmpty())
    }

    @Test
    fun `Auto effort control toggle and semantic passage ranking behave accurately`() = runTest {
        SessionPinCache.clear()
        val candidate = testCandidate("p1", "gemini-3-flash", supportedEfforts = listOf("low", "medium", "high"))
        val profile = TaskAnalyzer.analyze("architect a distributed multi-region database sync algorithm")

        val withEffort = ModelScoringEngine.decide(
            conversationId = "effort-on",
            taskProfile = profile,
            candidates = listOf(candidate),
            preference = RoutingPreferenceConfig(effortControlByAuto = true),
            includeShadowPolicies = false
        )
        assertNotNull(withEffort.selected?.recommendedEffort)

        val withoutEffort = ModelScoringEngine.decide(
            conversationId = "effort-off",
            taskProfile = profile,
            candidates = listOf(candidate),
            preference = RoutingPreferenceConfig(effortControlByAuto = false),
            includeShadowPolicies = false
        )
        assertNull(withoutEffort.selected?.recommendedEffort)

        val engine = PureSubwordSemanticRouterEngine()
        val sims = engine.rankPassages(
            query = "fix kotlin app crash",
            candidates = listOf(
                "doc1" to "android kotlin crash fix stacktrace debugging",
                "doc2" to "chocolate cake recipe sugar flour oven"
            )
        )
        assertTrue((sims["doc1"] ?: 0.0) > (sims["doc2"] ?: 0.0))

        val s1 = ContextReconstructionEngine.scoreHybridWithSemantic(
            query = "fix crash",
            content = "resolved app crash",
            semanticSimilarity = 0.85
        )
        val s2 = ContextReconstructionEngine.scoreHybridWithSemantic(
            query = "fix crash",
            content = "resolved app crash",
            semanticSimilarity = null
        )
        assertTrue(s1.score > s2.score)
        assertTrue(SemanticRouterModelId.MULTILINGUAL_E5_SMALL.isDownloadableOnnx)
    }

    @Test
    fun `Balanced Auto separates simple greeting, medium explanation, and deep research without flash-lite obsession`() = runTest {
        SessionPinCache.clear()
        val flashLite = testCandidate("p1", "gemini-3.1-flash-lite", priceIn = null)
        val flashFrontier = testCandidate("p1", "gemini-3-flash", priceIn = null)
        val hydrogenHigh = testCandidate("p1", "gemini-hydrogen-4-high", priceIn = null)
        val pool = listOf(hydrogenHigh, flashFrontier, flashLite)
        val pref = RoutingPreferenceConfig(mode = RoutingMode.BALANCED)
        val engine = PureSubwordSemanticRouterEngine()

        // 1. Simple greeting -> flash-lite
        val hiProfile = TaskAnalyzer.analyze("hi", toolsAvailable = true, routingPreference = pref)
        val hiDecision = ModelScoringEngine.decide("conv-tiers", hiProfile, pool, pref, includeShadowPolicies = false)
        assertEquals("gemini-3.1-flash-lite", hiDecision.selected?.modelId)

        // 2. Medium explanation -> balanced frontier (NOT trapped on flash-lite and NOT jumping to hydrogen-high)
        val medPrompt = "explain how TCP 3-way handshake works and summarize key points with examples"
        val medBase = TaskAnalyzer.analyze(medPrompt, toolsAvailable = true, routingPreference = pref)
        val medSem = engine.classify(medPrompt, null, pref)
        val medMerged = TaskAnalyzer.mergeSemanticClassification(medBase, medSem, pref)
        assertEquals(TaskComplexity.LEVEL_2_MEDIUM, medMerged.complexity)
        val medDecision = ModelScoringEngine.decide("conv-tiers", medMerged, pool, pref, includeShadowPolicies = false)
        assertEquals("gemini-3-flash", medDecision.selected?.modelId)

        // 3. Research query -> never flash-lite, not CODING, tools enabled, complexity >= LEVEL_3_COMPLEX
        val resPrompt = "research deep architecture and benchmarks of mixture of experts models with sources"
        val resBase = TaskAnalyzer.analyze(resPrompt, toolsAvailable = true, routingPreference = pref)
        val resSem = engine.classify(resPrompt, null, pref)
        val resMerged = TaskAnalyzer.mergeSemanticClassification(resBase, resSem, pref)
        assertEquals(TaskCategory.LOGICAL_REASONING, resMerged.category)
        assertTrue(resMerged.complexity >= TaskComplexity.LEVEL_3_COMPLEX)
        assertTrue(resMerged.toolCallingRequired)
        val lyria = testCandidate("p1", "google/lyria-3-pro-preview", priceIn = null)
        val resDecision = ModelScoringEngine.decide("conv-tiers-res", resMerged, pool + lyria, pref, includeShadowPolicies = false)
        assertTrue(resDecision.selected?.modelId != "gemini-3.1-flash-lite")
        assertTrue(resDecision.rejected.any { it.modelId == "google/lyria-3-pro-preview" })
    }

    @Test
    fun `semantic merge enforces user semanticMinConfidence and protects debugging tasks`() {
        val debugBase = TaskAnalyzer.analyze("fix NullPointerException crash in Kotlin stacktrace")
        val lowConf = SemanticRouterClassification(
            category = TaskCategory.CREATIVE_WRITING,
            complexity = TaskComplexity.LEVEL_1_SIMPLE,
            complexityScore = 1.0,
            reasoningNeed = 0.1,
            codingNeed = 0.1,
            agenticNeed = 0.0,
            confidence = 0.45,
            contextWeightUsed = 0.0,
            matchedAnchorPreview = "poem",
            engineSource = "onnx:multilingual-e5-small",
            latencyMs = 8L
        )
        val pref = RoutingPreferenceConfig(semanticRouterEnabled = true, semanticMinConfidence = 0.65)
        val mergedLow = TaskAnalyzer.mergeSemanticClassification(debugBase, lowConf, pref)
        assertEquals(debugBase.category, mergedLow.category)

        val weakOverride = lowConf.copy(category = TaskCategory.SIMPLE_QA, confidence = 0.68)
        val mergedProtected = TaskAnalyzer.mergeSemanticClassification(
            debugBase,
            weakOverride,
            pref.copy(semanticMinConfidence = 0.50)
        )
        assertEquals(TaskCategory.DEBUGGING, mergedProtected.category)
    }
}
