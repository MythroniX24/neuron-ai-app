package com.neuron.ai.intelligence

import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.CircuitState
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.EndpointType
import com.neuron.ai.core.intelligence.FreshnessStatus
import com.neuron.ai.core.intelligence.HealthState
import com.neuron.ai.core.intelligence.ModelEndpoint
import com.neuron.ai.core.intelligence.ModelHealthSnapshot
import com.neuron.ai.core.intelligence.ModelIdentity
import com.neuron.ai.core.intelligence.ModelPricing
import com.neuron.ai.core.intelligence.ModelRuntimeMetrics
import com.neuron.ai.core.intelligence.ModelScoringEngine
import com.neuron.ai.core.intelligence.ModelTechnicalMetadata
import com.neuron.ai.core.intelligence.PrivacyTier
import com.neuron.ai.core.intelligence.ProviderHealthSnapshot
import com.neuron.ai.core.intelligence.PureSubwordSemanticRouterEngine
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.SemanticRouterModelId
import com.neuron.ai.core.intelligence.SessionPinCache
import com.neuron.ai.core.intelligence.TaskAnalyzer
import com.neuron.ai.core.intelligence.TaskCategory
import com.neuron.ai.core.intelligence.TaskComplexity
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
            endpoint = ModelEndpoint(
                endpointKey = "$providerId:$modelId",
                providerId = providerId,
                providerName = providerId,
                providerType = EndpointType.OPENAI_COMPATIBLE,
                baseUrl = "https://api.example.com/v1",
                remoteModelId = modelId,
                pricing = ModelPricing(inputPer1MTokensUsd = priceIn, outputPer1MTokensUsd = priceIn),
                technical = ModelTechnicalMetadata(
                    contextWindowTokens = 200_000,
                    supportsTools = true,
                    supportsVision = true,
                    supportsReasoning = true,
                    supportedReasoningEfforts = supportedEfforts
                ),
                privacyTier = PrivacyTier.CLOUD_STANDARD,
                enabled = true,
                isAvailable = true
            ),
            capabilityScores = emptyMap(),
            providerHealth = ProviderHealthSnapshot(
                providerId = providerId,
                state = HealthState.HEALTHY,
                circuitState = CircuitState.CLOSED,
                successRate = 0.99,
                avgLatencyMs = 800.0
            ),
            modelHealth = ModelHealthSnapshot(
                endpointKey = "$providerId:$modelId",
                state = HealthState.HEALTHY,
                circuitState = CircuitState.CLOSED,
                successRate = 0.99,
                avgLatencyMs = 900.0
            ),
            runtimeMetrics = ModelRuntimeMetrics(),
            freshness = FreshnessStatus(overallConfidence = 0.8)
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
        val baseWithCtx = TaskAnalyzer.analyze("isse sahi karo", history = history, routingPreference = ctxEnabledPref)
        val semWithCtx = engine.classify("isse sahi karo", baseWithCtx.contextSummaryUsed, ctxEnabledPref)
        val mergedWithCtx = TaskAnalyzer.mergeSemanticClassification(baseWithCtx, semWithCtx, ctxEnabledPref)

        assertEquals(TaskCategory.DEBUGGING, mergedWithCtx.category)
        assertEquals("kotlin", mergedWithCtx.programmingLanguage)
        assertTrue(mergedWithCtx.complexity >= TaskComplexity.LEVEL_3_COMPLEX)
        assertNotNull(mergedWithCtx.contextSummaryUsed)

        val ctxDisabledPref = RoutingPreferenceConfig(contextAwareRoutingEnabled = false)
        val baseNoCtx = TaskAnalyzer.analyze("isse sahi karo", history = history, routingPreference = ctxDisabledPref)
        assertNull(baseNoCtx.contextSummaryUsed)
        assertEquals(TaskCategory.SIMPLE_QA, baseNoCtx.category)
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
}
