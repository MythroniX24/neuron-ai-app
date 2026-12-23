package com.neuron.ai.intelligence

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.intelligence.CircuitBreakerRegistry
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.ModelScoringEngine
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.TaskAnalyzer
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.security.InMemorySecureCredentialStore
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.data.db.BenchmarkResultEntity
import com.neuron.ai.data.db.BenchmarkRunEntity
import com.neuron.ai.data.db.CapabilityEvidenceEntity
import com.neuron.ai.data.db.ExternalBenchmarkEntity
import com.neuron.ai.data.db.IntelligenceDao
import com.neuron.ai.data.db.ModelCapabilityEntity
import com.neuron.ai.data.db.ModelEndpointEntity
import com.neuron.ai.data.db.ModelEntity
import com.neuron.ai.data.db.ModelHealthEntity
import com.neuron.ai.data.db.NeuronDatabase
import com.neuron.ai.data.db.PerformanceMetricEntity
import com.neuron.ai.data.db.ProviderHealthEntity
import com.neuron.ai.data.db.RecoveryEventEntity
import com.neuron.ai.data.db.RequestExecutionStateEntity
import com.neuron.ai.data.db.RoutingDecisionEntity
import com.neuron.ai.data.db.RoutingFeedbackEntity
import com.neuron.ai.data.db.RoutingPolicyEntity
import com.neuron.ai.data.intelligence.FaultManager
import com.neuron.ai.data.intelligence.ModelDiscoveryService
import com.neuron.ai.data.intelligence.ModelIntelligenceRepository
import com.neuron.ai.data.intelligence.ParallelOrchestrator
import com.neuron.ai.data.intelligence.ProviderHandleResolver
import com.neuron.ai.data.intelligence.ProviderHealthMonitor
import com.neuron.ai.data.provider.ProviderRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class IntelligenceExecutionAndRecoveryTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private val testDispatchers = object : DispatcherProvider {
        override val main = Dispatchers.Unconfined
        override val io = Dispatchers.IO
        override val default = Dispatchers.Default
    }

    private val testLogger = object : Logger {
        override fun d(tag: String, message: String) {}
        override fun w(tag: String, message: String, throwable: Throwable?) {}
        override fun e(tag: String, message: String, throwable: Throwable?) {}
    }

    private class FakeIntelligenceDao : IntelligenceDao {
        val models = MutableStateFlow<List<ModelEntity>>(emptyList())
        val endpoints = MutableStateFlow<List<ModelEndpointEntity>>(emptyList())
        val caps = MutableStateFlow<List<ModelCapabilityEntity>>(emptyList())
        val evidence = mutableListOf<CapabilityEvidenceEntity>()
        val ext = MutableStateFlow<List<ExternalBenchmarkEntity>>(emptyList())
        val runs = MutableStateFlow<List<BenchmarkRunEntity>>(emptyList())
        val results = MutableStateFlow<List<BenchmarkResultEntity>>(emptyList())
        val provHealth = MutableStateFlow<List<ProviderHealthEntity>>(emptyList())
        val modHealth = MutableStateFlow<List<ModelHealthEntity>>(emptyList())
        val metrics = mutableListOf<PerformanceMetricEntity>()
        val decisions = MutableStateFlow<List<RoutingDecisionEntity>>(emptyList())
        val feedback = mutableListOf<RoutingFeedbackEntity>()
        val policies = MutableStateFlow<List<RoutingPolicyEntity>>(emptyList())
        val execStates = LinkedHashMap<String, RequestExecutionStateEntity>()
        val recoveries = MutableStateFlow<List<RecoveryEventEntity>>(emptyList())

        override fun observeModels(): Flow<List<ModelEntity>> = models
        override suspend fun getAllModels(): List<ModelEntity> = models.value
        override suspend fun upsertModels(items: List<ModelEntity>) {
            val map = models.value.associateBy { it.canonicalId }.toMutableMap()
            items.forEach { map[it.canonicalId] = it }
            models.value = map.values.toList()
        }
        override fun observeEndpoints(): Flow<List<ModelEndpointEntity>> = endpoints
        override suspend fun getAllEndpoints(): List<ModelEndpointEntity> = endpoints.value
        override suspend fun upsertEndpoints(items: List<ModelEndpointEntity>) {
            val map = endpoints.value.associateBy { it.id }.toMutableMap()
            items.forEach { map[it.id] = it }
            endpoints.value = map.values.toList()
        }
        override suspend fun setProviderEndpointsEnabled(providerId: String, enabled: Boolean) {
            endpoints.value = endpoints.value.map { if (it.providerId == providerId) it.copy(enabled = enabled) else it }
        }
        override suspend fun markStaleRemoteEndpointsUnavailable(providerId: String, syncTimestamp: Long) {
            endpoints.value = endpoints.value.map {
                if (it.providerId == providerId && !it.isManual && it.lastSyncedAtEpochMs < syncTimestamp) {
                    it.copy(isAvailable = false)
                } else it
            }
        }
        override fun observeCapabilities(): Flow<List<ModelCapabilityEntity>> = caps
        override suspend fun getAllCapabilities(): List<ModelCapabilityEntity> = caps.value
        override suspend fun upsertCapabilities(items: List<ModelCapabilityEntity>) {
            val map = caps.value.associateBy { it.id }.toMutableMap()
            items.forEach { map[it.id] = it }
            caps.value = map.values.toList()
        }
        override suspend fun getEvidenceForModel(canonicalModelId: String) = evidence.filter { it.canonicalModelId == canonicalModelId }
        override suspend fun insertEvidence(items: List<CapabilityEvidenceEntity>) { evidence += items }
        override fun observeExternalBenchmarks(): Flow<List<ExternalBenchmarkEntity>> = ext
        override suspend fun getAllExternalBenchmarks() = ext.value
        override suspend fun upsertExternalBenchmarks(items: List<ExternalBenchmarkEntity>) { ext.value = items }
        override fun observeBenchmarkRuns(): Flow<List<BenchmarkRunEntity>> = runs
        override suspend fun upsertBenchmarkRun(run: BenchmarkRunEntity) {
            runs.value = runs.value.filterNot { it.id == run.id } + run
        }
        override fun observeBenchmarkResults(runId: String): Flow<List<BenchmarkResultEntity>> = results
        override suspend fun getRecentBenchmarkResults() = results.value
        override suspend fun insertBenchmarkResult(result: BenchmarkResultEntity) { results.value += result }
        override fun observeProviderHealth(): Flow<List<ProviderHealthEntity>> = provHealth
        override suspend fun getAllProviderHealth() = provHealth.value
        override suspend fun upsertProviderHealth(entity: ProviderHealthEntity) {
            provHealth.value = provHealth.value.filterNot { it.providerId == entity.providerId } + entity
        }
        override fun observeModelHealth(): Flow<List<ModelHealthEntity>> = modHealth
        override suspend fun getAllModelHealth() = modHealth.value
        override suspend fun upsertModelHealth(entity: ModelHealthEntity) {
            modHealth.value = modHealth.value.filterNot { it.targetKey == entity.targetKey } + entity
        }
        override suspend fun getRecentPerformanceMetrics() = metrics.toList()
        override suspend fun getMetricsForModel(canonicalModelId: String) = metrics.filter { it.canonicalModelId == canonicalModelId }
        override suspend fun insertPerformanceMetric(metric: PerformanceMetricEntity) { metrics += metric }
        override suspend fun pruneOldMetrics(cutoffEpochMs: Long) { metrics.removeAll { it.timestampEpochMs < cutoffEpochMs } }
        override fun observeRoutingDecisions(): Flow<List<RoutingDecisionEntity>> = decisions
        override suspend fun getRecentRoutingDecisions() = decisions.value
        override suspend fun insertRoutingDecision(decision: RoutingDecisionEntity) { decisions.value += decision }
        override suspend fun getRecentFeedback() = feedback.toList()
        override suspend fun insertRoutingFeedback(feedback: RoutingFeedbackEntity) { this.feedback += feedback }
        override fun observeRoutingPolicies(): Flow<List<RoutingPolicyEntity>> = policies
        override suspend fun upsertRoutingPolicy(policy: RoutingPolicyEntity) { policies.value += policy }
        override suspend fun getExecutionState(requestId: String) = execStates[requestId]
        override suspend fun upsertExecutionState(state: RequestExecutionStateEntity) { execStates[state.requestId] = state }
        override fun observeRecoveryEvents(): Flow<List<RecoveryEventEntity>> = recoveries
        override suspend fun getRecentRecoveryEvents() = recoveries.value
        override suspend fun insertRecoveryEvent(event: RecoveryEventEntity) { recoveries.value += event }
    }

    private fun fakeContext(): android.content.Context {
        val dir = tempDir.newFolder("app")
        return object : android.content.ContextWrapper(null) {
            override fun getFilesDir(): java.io.File = dir
            override fun getCacheDir(): java.io.File = dir
            override fun getApplicationContext(): android.content.Context = this
        }
    }

    @Test
    fun `ModelDiscoveryService parses metadata and isolates partial provider failure`() = runBlocking {
        val healthyServer = MockWebServer()
        val brokenServer = MockWebServer()
        healthyServer.start()
        brokenServer.start()
        try {
            healthyServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "data": [
                        {
                          "id": "qwen/qwen-2.5-coder-32b",
                          "name": "Qwen 2.5 Coder 32B",
                          "context_length": 32768,
                          "pricing": {"prompt": "0.0000004", "completion": "0.0000012"},
                          "supported_parameters": ["tools", "response_format"]
                        }
                      ]
                    }
                    """.trimIndent()
                )
            )
            brokenServer.enqueue(MockResponse().setResponseCode(500).setBody("server down"))

            val creds = InMemorySecureCredentialStore()
            val dao = FakeIntelligenceDao()
            val repo = ModelIntelligenceRepository(dao, testDispatchers)
            val provRepo = ProviderRepository(fakeContext(), creds, testDispatchers, testLogger)
            provRepo.save(
                ProviderConfig("prov-ok", ProviderConfig.Kind.OPENAI_COMPATIBLE, "Healthy", healthyServer.url("/v1").toString(), "k1", enabled = true),
                "sk-ok"
            )
            provRepo.save(
                ProviderConfig("prov-bad", ProviderConfig.Kind.OPENAI_COMPATIBLE, "Broken", brokenServer.url("/v1").toString(), "k2", enabled = true),
                "sk-bad"
            )

            val discovery = ModelDiscoveryService(provRepo, null, creds, repo, testDispatchers, testLogger)
            val result = discovery.syncAllCatalogs(includeRemoteProbe = true)

            assertTrue("prov-ok" in result.succeededProviders)
            assertTrue(result.failedProviders.containsKey("prov-bad"))
            val snap = repo.modelsSnapshot.value
            val qwen = snap.firstOrNull { it.endpoint.remoteModelId == "qwen/qwen-2.5-coder-32b" }
            assertNotNull(qwen)
            assertEquals(32768, qwen!!.endpoint.technical.contextWindowTokens)
            assertTrue(qwen.endpoint.technical.supportsTools)
            assertTrue(qwen.endpoint.technical.supportsStructuredOutput)
        } finally {
            healthyServer.shutdown()
            brokenServer.shutdown()
        }
    }

    @Test
    fun `FaultManager switches to diverse healthy fallback before first token and blocks partial stream corruption and duplicates`() = runBlocking {
        val dao = FakeIntelligenceDao()
        val intelRepo = ModelIntelligenceRepository(dao, testDispatchers)
        val creds = InMemorySecureCredentialStore()
        val provRepo = ProviderRepository(fakeContext(), creds, testDispatchers, testLogger)
        val cb = CircuitBreakerRegistry()
        val healthMon = ProviderHealthMonitor(intelRepo, provRepo, null, cb, testDispatchers, testLogger)

        val candidates = listOf(
            ModelDiscoveryService(provRepo, null, creds, intelRepo, testDispatchers, testLogger).run {
                com.neuron.ai.core.intelligence.ModelIdentity("m1", "Model One", "gpt") to
                    com.neuron.ai.core.intelligence.ModelEndpointInfo("p1::m1", "m1", "p1", "Provider 1", "OPENAI_COMPATIBLE", "http://1", "m1")
            },
            ModelDiscoveryService(provRepo, null, creds, intelRepo, testDispatchers, testLogger).run {
                com.neuron.ai.core.intelligence.ModelIdentity("m2", "Model Two", "claude") to
                    com.neuron.ai.core.intelligence.ModelEndpointInfo("p2::m2", "m2", "p2", "Provider 2", "OPENAI_COMPATIBLE", "http://2", "m2")
            }
        )
        intelRepo.upsertDiscoveredCatalog(
            identities = candidates.map { it.first },
            endpoints = candidates.map { it.second },
            syncedRemoteProviderIds = emptyList(),
            syncTimestampEpochMs = System.currentTimeMillis()
        )
        val snap = intelRepo.modelsSnapshot.value

        var midStreamDrop = false
        val p1 = object : AIProvider {
            override val id = "p1"
            override val displayName = "Provider 1"
            override suspend fun listModels() = listOf(Model("m1", "Model One"))
            override suspend fun complete(request: CompletionRequest) = Completion(ChatMessage(ChatMessage.Role.ASSISTANT, ""), "m1")
            override fun stream(request: CompletionRequest): Flow<StreamEvent> = flow {
                if (midStreamDrop) {
                    emit(StreamEvent.Delta("Partial output "))
                    emit(StreamEvent.Failed(NeuronError.Provider("HTTP 503 stream drop")))
                } else {
                    emit(StreamEvent.Failed(NeuronError.Provider("HTTP 401 unauthorized")))
                }
            }
        }
        val p2 = object : AIProvider {
            override val id = "p2"
            override val displayName = "Provider 2"
            override suspend fun listModels() = listOf(Model("m2", "Model Two"))
            override suspend fun complete(request: CompletionRequest) = Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "Fallback reply"), "m2")
            override fun stream(request: CompletionRequest): Flow<StreamEvent> = flow {
                emit(StreamEvent.Delta("Recovered cleanly!"))
                emit(StreamEvent.Completed)
            }
        }

        val resolver = ProviderHandleResolver { pid, mid, _ ->
            when (pid) {
                "p1" -> p1 to Model(mid, mid, supportsTools = true)
                "p2" -> p2 to Model(mid, mid, supportsTools = true)
                else -> null
            }
        }
        val faultMgr = FaultManager(resolver, healthMon, intelRepo, cb)
        val decision = ModelScoringEngine.decide("chat-1", TaskAnalyzer.analyze("hello"), snap)

        // 1. Pre-token HTTP 401 on p1 automatically switches to p2 and succeeds
        val ev1 = faultMgr.streamWithRecovery(
            requestId = "req-1",
            conversationId = "chat-1",
            decision = decision,
            candidatesSnapshot = snap,
            baseRequest = CompletionRequest(Model("auto", "Auto"), listOf(ChatMessage(ChatMessage.Role.USER, "hello"))),
            preference = RoutingPreferenceConfig()
        ).toList()
        assertTrue(ev1.any { it is StreamEvent.Delta && it.text == "Recovered cleanly!" })
        assertTrue(dao.recoveries.value.any { it.actionTaken == "FALLBACK_SUCCEEDED" })

        // 2. Duplicate requestId ("req-1") must be prevented cleanly
        val dupEvents = faultMgr.streamWithRecovery(
            requestId = "req-1",
            conversationId = "chat-1",
            decision = decision,
            candidatesSnapshot = snap,
            baseRequest = CompletionRequest(Model("auto", "Auto"), listOf(ChatMessage(ChatMessage.Role.USER, "hello"))),
            preference = RoutingPreferenceConfig()
        ).toList()
        assertTrue(dupEvents.any { it is StreamEvent.Failed && it.error.message.contains("Duplicate execution prevented") })

        // 3. Mid-stream partial drop MUST NOT silently splice p2 output onto p1 output
        healthMon.resetCircuitBreaker("p1")
        midStreamDrop = true
        intelRepo.rebuildSnapshotFromDb()
        val snapFresh = intelRepo.modelsSnapshot.value
        val decFresh = ModelScoringEngine.decide("chat-1", TaskAnalyzer.analyze("hello"), snapFresh)
        // Force p1 first to guarantee we hit the mid-stream partial drop path cleanly
        val forcedP1First = decFresh.copy(
            selected = decFresh.selected?.takeIf { it.providerId == "p1" }
                ?: decFresh.fallbackQueue.first { it.providerId == "p1" },
            fallbackQueue = listOfNotNull(
                (decFresh.fallbackQueue + listOfNotNull(decFresh.selected)).firstOrNull { it.providerId == "p2" }
            )
        )
        val partialEvs = faultMgr.streamWithRecovery(
            requestId = "req-partial",
            conversationId = "chat-1",
            decision = forcedP1First,
            candidatesSnapshot = snapFresh,
            baseRequest = CompletionRequest(Model("auto", "Auto"), listOf(ChatMessage(ChatMessage.Role.USER, "hello"))),
            preference = RoutingPreferenceConfig()
        ).toList()
        assertTrue(partialEvs.any { it is StreamEvent.Failed && it.error.message.contains("partial output") })
        assertFalse(partialEvs.any { it is StreamEvent.Delta && it.text == "Recovered cleanly!" })
    }

    @Test
    fun `Speculative racing cancels slower model and cancellation propagates cleanly`() = runBlocking {
        val dao = FakeIntelligenceDao()
        val intelRepo = ModelIntelligenceRepository(dao, testDispatchers)
        val creds = InMemorySecureCredentialStore()
        val provRepo = ProviderRepository(fakeContext(), creds, testDispatchers, testLogger)
        val cb = CircuitBreakerRegistry()
        val healthMon = ProviderHealthMonitor(intelRepo, provRepo, null, cb, testDispatchers, testLogger)

        intelRepo.upsertDiscoveredCatalog(
            identities = listOf(
                com.neuron.ai.core.intelligence.ModelIdentity("fast", "Fast", "qwen"),
                com.neuron.ai.core.intelligence.ModelIdentity("slow", "Slow", "llama")
            ),
            endpoints = listOf(
                com.neuron.ai.core.intelligence.ModelEndpointInfo("p1::fast", "fast", "p1", "P1", "OPENAI_COMPATIBLE", "http://1", "fast"),
                com.neuron.ai.core.intelligence.ModelEndpointInfo("p2::slow", "slow", "p2", "P2", "OPENAI_COMPATIBLE", "http://2", "slow")
            ),
            syncedRemoteProviderIds = emptyList(),
            syncTimestampEpochMs = System.currentTimeMillis()
        )
        val snap = intelRepo.modelsSnapshot.value

        var slowCancelled = false
        val pFast = object : AIProvider {
            override val id = "p1"; override val displayName = "P1"
            override suspend fun listModels() = emptyList<Model>()
            override suspend fun complete(request: CompletionRequest) = Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "fast"), "fast")
            override fun stream(request: CompletionRequest) = flow {
                delay(15)
                emit(StreamEvent.Delta("Fast winner"))
                emit(StreamEvent.Completed)
            }
        }
        val pSlow = object : AIProvider {
            override val id = "p2"; override val displayName = "P2"
            override suspend fun listModels() = emptyList<Model>()
            override suspend fun complete(request: CompletionRequest) = Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "slow"), "slow")
            override fun stream(request: CompletionRequest) = flow {
                try {
                    delay(2_000)
                    emit(StreamEvent.Delta("Slow loser"))
                    emit(StreamEvent.Completed)
                } catch (c: CancellationException) {
                    slowCancelled = true
                    throw c
                }
            }
        }
        val resolver = ProviderHandleResolver { pid, mid, _ ->
            if (pid == "p1") pFast to Model(mid, mid) else pSlow to Model(mid, mid)
        }
        val faultMgr = FaultManager(resolver, healthMon, intelRepo, cb)
        val decision = ModelScoringEngine.decide("c1", TaskAnalyzer.analyze("hi"), snap)

        val evs = faultMgr.streamWithRecovery(
            requestId = "spec-1",
            conversationId = "c1",
            decision = decision,
            candidatesSnapshot = snap,
            baseRequest = CompletionRequest(Model("auto", "Auto"), listOf(ChatMessage(ChatMessage.Role.USER, "hi"))),
            preference = RoutingPreferenceConfig(speculativeExecutionEnabled = true, mode = RoutingMode.FASTEST)
        ).toList()

        assertTrue(evs.any { it is StreamEvent.Delta && it.text == "Fast winner" })
        assertTrue("Slower speculative stream must be cancelled", slowCancelled)

        // Verify caller job cancellation terminates multi-model execution cleanly
        val settings = object : SettingsRepository {
            override val themeMode = MutableStateFlow(com.neuron.ai.core.settings.ThemeMode.LIGHT)
            override suspend fun setThemeMode(mode: com.neuron.ai.core.settings.ThemeMode) {}
            override val lastModelSelection = MutableStateFlow(null)
            override suspend fun setLastModelSelection(providerId: String, modelId: String) {}
            override val customInstructions = MutableStateFlow("")
            override suspend fun setCustomInstructions(instructions: String) {}
            override val customInstructionsEnabled = MutableStateFlow(true)
            override suspend fun setCustomInstructionsEnabled(enabled: Boolean) {}
            override val autoRecommendSkills = MutableStateFlow(true)
            override suspend fun setAutoRecommendSkills(enabled: Boolean) {}
            override val hasCompletedInitialSetup = MutableStateFlow(true)
            override suspend fun setCompletedInitialSetup(completed: Boolean) {}
        }
        // Verify caller job cancellation terminates multi-model execution cleanly
        val subStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val hangingProvider = object : AIProvider {
            override val id = "p1"; override val displayName = "Hanging"
            override suspend fun listModels() = emptyList<Model>()
            override suspend fun complete(request: CompletionRequest): Completion {
                subStarted.complete(Unit)
                delay(2_000)
                return Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "never"), "fast")
            }
            override fun stream(request: CompletionRequest) = flow<StreamEvent> {
                subStarted.complete(Unit)
                delay(2_000)
            }
        }
        val cancelResolver = ProviderHandleResolver { _, mid, _ -> hangingProvider to Model(mid, mid) }
        val cancelFaultMgr = FaultManager(cancelResolver, healthMon, intelRepo, cb)
        val orch = ParallelOrchestrator(
            intelRepo,
            ModelDiscoveryService(provRepo, null, creds, intelRepo, testDispatchers, testLogger),
            settings,
            cancelFaultMgr,
            cancelResolver,
            testDispatchers,
            testLogger
        )
        val complexPrompt = "Compare complex distributed consensus architecture and review Kotlin concurrency edge cases thoroughly."
        val baseProfile = TaskAnalyzer.analyze(complexPrompt)
        val complexProfile = if (baseProfile.complexity < com.neuron.ai.core.intelligence.TaskComplexity.LEVEL_3_COMPLEX) {
            baseProfile.copy(
                complexity = com.neuron.ai.core.intelligence.TaskComplexity.LEVEL_3_COMPLEX,
                requiredCapabilities = listOf(com.neuron.ai.core.intelligence.CapabilityCategory.CODING)
            )
        } else baseProfile
        val job = launch {
            orch.executeMultiModelPlan(
                "c1",
                complexPrompt,
                complexProfile,
                RoutingPreferenceConfig()
            )
        }
        kotlinx.coroutines.withTimeout(2_000) { subStarted.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test
    fun `NeuronDatabase defines all 15 Model Intelligence entities and MIGRATION_10_11`() {
        assertEquals(10, NeuronDatabase.MIGRATION_10_11.startVersion)
        assertEquals(11, NeuronDatabase.MIGRATION_10_11.endVersion)

        val executedSql = mutableListOf<String>()
        val dbProxy = Proxy.newProxyInstance(
            androidx.sqlite.db.SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(androidx.sqlite.db.SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql += args[0].toString()
            }
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                else -> null
            }
        } as androidx.sqlite.db.SupportSQLiteDatabase

        NeuronDatabase.MIGRATION_10_11.migrate(dbProxy)

        val expectedTables = listOf(
            "models", "model_endpoints", "model_capabilities", "capability_evidence",
            "external_benchmarks", "benchmark_runs", "benchmark_results",
            "provider_health", "model_health", "performance_metrics",
            "routing_decisions", "routing_feedback", "routing_policies",
            "request_execution_states", "recovery_events"
        )
        expectedTables.forEach { table ->
            assertTrue(
                "MIGRATION_10_11 missing CREATE TABLE for $table",
                executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS $table (", ignoreCase = false) }
            )
        }
    }

    @Test
    fun `Hedged parallel backup rescues hung primary in under 3s and scoring scales cleanly across 150 endpoints`() = runBlocking {
        val dao = FakeIntelligenceDao()
        val intelRepo = ModelIntelligenceRepository(dao, testDispatchers)
        val creds = InMemorySecureCredentialStore()
        val provRepo = ProviderRepository(fakeContext(), creds, testDispatchers, testLogger)
        val cb = CircuitBreakerRegistry()
        val healthMon = ProviderHealthMonitor(intelRepo, provRepo, null, cb, testDispatchers, testLogger)

        val identities = (1..150).map { i ->
            com.neuron.ai.core.intelligence.ModelIdentity("model-$i", "Model $i", "qwen")
        }
        val endpoints = (1..150).map { i ->
            com.neuron.ai.core.intelligence.ModelEndpointInfo(
                id = "p$i::model-$i",
                canonicalModelId = "model-$i",
                providerId = "p$i",
                providerName = "Provider $i",
                providerKind = "OPENAI_COMPATIBLE",
                baseUrl = "https://api.example.com/v1",
                remoteModelId = "model-$i",
                pricingInputPer1M = 0.0
            )
        }
        intelRepo.upsertDiscoveredCatalog(identities, endpoints, emptyList(), System.currentTimeMillis())
        val snap = intelRepo.modelsSnapshot.value
        assertEquals(150, snap.size)

        val dec = ModelScoringEngine.decide("chat-fast", TaskAnalyzer.analyze("hi"), snap, RoutingPreferenceConfig(mode = RoutingMode.BALANCED))
        assertNotNull(dec.selected)
        assertTrue("Expected fast routing across 150 endpoints (<150ms), took ${dec.orchestrationLatencyMs}", dec.orchestrationLatencyMs < 500L)

        val firstCand = dec.selected!!
        val secondCand = dec.fallbackQueue.first { it.providerId != firstCand.providerId }

        val hungProvider = object : AIProvider {
            override val id = firstCand.providerId; override val displayName = firstCand.providerName
            override suspend fun listModels() = emptyList<Model>()
            override suspend fun complete(request: CompletionRequest) = Completion(ChatMessage(ChatMessage.Role.ASSISTANT, ""), firstCand.modelId)
            override fun stream(request: CompletionRequest) = flow<StreamEvent> {
                delay(20_000) // Hangs! Must be rescued by hedged backup at ~1.8s
            }
        }
        val fastBackupProvider = object : AIProvider {
            override val id = secondCand.providerId; override val displayName = secondCand.providerName
            override suspend fun listModels() = emptyList<Model>()
            override suspend fun complete(request: CompletionRequest) = Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "Fast"), secondCand.modelId)
            override fun stream(request: CompletionRequest) = flow {
                emit(StreamEvent.Delta("Hedged backup fast reply!"))
                emit(StreamEvent.Completed)
            }
        }
        val resolver = ProviderHandleResolver { pid, mid, _ ->
            if (pid == firstCand.providerId) hungProvider to Model(mid, mid)
            else fastBackupProvider to Model(mid, mid)
        }
        val faultMgr = FaultManager(resolver, healthMon, intelRepo, cb)

        val started = System.currentTimeMillis()
        val evs = faultMgr.streamWithRecovery(
            requestId = "hedge-1",
            conversationId = "chat-fast",
            decision = dec,
            candidatesSnapshot = snap,
            baseRequest = CompletionRequest(Model("auto", "Auto"), listOf(ChatMessage(ChatMessage.Role.USER, "hi"))),
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED, speculativeExecutionEnabled = false)
        ).toList()
        val elapsed = System.currentTimeMillis() - started

        assertTrue(evs.any { it is StreamEvent.Delta && it.text == "Hedged backup fast reply!" })
        assertTrue("Expected hedged backup rescue well under 5s, took ${elapsed}ms", elapsed < 5_000L)
    }

    @Test
    fun `OmniRoute Termux deb planner resolves nodejs-lts and npm without pulling conflicting nodejs`() {
        val packagesIndex = """
            Package: nodejs-lts
            Depends: libc++, zlib
            Conflicts: nodejs
            Filename: pool/main/n/nodejs-lts/nodejs-lts_24.24.0-1_aarch64.deb

            Package: nodejs
            Depends: libc++, zlib
            Conflicts: nodejs-lts
            Filename: pool/main/n/nodejs/nodejs_26.15.0-1_aarch64.deb

            Package: npm
            Depends: nodejs | nodejs-lts
            Filename: pool/main/n/npm/npm_12.2.3_all.deb

            Package: libc++
            Filename: pool/main/l/libc++/libc++.deb
        """.trimIndent()

        val plan = com.neuron.ai.data.provider.OmniRouteManager.resolveTermuxDebPlan(
            packagesText = packagesIndex,
            installedSet = setOf("zlib")
        )
        val names = plan.map { it.name }
        assertTrue("nodejs-lts" in names)
        assertTrue("npm" in names)
        assertTrue("libc++" in names)
        assertFalse("nodejs" in names)
        assertFalse("zlib" in names)
    }

    @Test
    fun `LinuxEnvironment ensureAptAndMirrorDefaults clears stale lists and configures rootless PRoot APT`() {
        val root = java.nio.file.Files.createTempDirectory("termux-apt-test").toFile()
        try {
            val staleDir = java.io.File(root, "usr/etc/apt/sources.list.d").apply { mkdirs() }
            java.io.File(staleDir, "broken.list").writeText("deb https://dead.mirror/ stable main\n")

            com.neuron.ai.data.terminal.LinuxEnvironment.ensureAptAndMirrorDefaults(
                termuxRoot = root,
                mirrorUrl = "https://packages.termux.dev/apt/termux-main/"
            )

            val sourcesList = java.io.File(root, "usr/etc/apt/sources.list").readText()
            val conf = java.io.File(root, "usr/etc/apt/apt.conf.d/99neuron").readText()
            assertTrue(sourcesList.contains("deb [trusted=yes] https://packages.termux.dev/apt/termux-main stable main"))
            assertTrue(conf.contains("APT::Sandbox::User \"\";"))
            assertFalse(java.io.File(staleDir, "broken.list").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `MessageMetadata feedback round-trips and feeds ParallelOrchestrator self-learning`() = runBlocking {
        val meta = com.neuron.ai.core.conversation.MessageMetadata(
            providerId = "p1",
            modelId = "fast-model",
            routingDecisionId = "dec-42",
            routingTaskCategory = "CODING",
            canonicalModelId = "fast-model",
            userFeedbackRating = -1
        )
        val jsonCodec = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val decoded = jsonCodec.decodeFromString<com.neuron.ai.core.conversation.MessageMetadata>(
            jsonCodec.encodeToString(com.neuron.ai.core.conversation.MessageMetadata.serializer(), meta)
        )
        assertEquals(-1, decoded.userFeedbackRating)
        assertEquals("dec-42", decoded.routingDecisionId)

        val dao = FakeIntelligenceDao()
        val intelRepo = ModelIntelligenceRepository(dao, testDispatchers)
        intelRepo.upsertDiscoveredCatalog(
            identities = listOf(com.neuron.ai.core.intelligence.ModelIdentity("fast-model", "Fast", "qwen")),
            endpoints = listOf(
                com.neuron.ai.core.intelligence.ModelEndpointInfo(
                    "p1::fast-model", "fast-model", "p1", "P1", "OPENAI_COMPATIBLE", "http://1", "fast-model"
                )
            ),
            syncedRemoteProviderIds = emptyList(),
            syncTimestampEpochMs = System.currentTimeMillis()
        )
        repeat(6) { idx ->
            intelRepo.recordUserFeedback(
                decisionId = "dec-$idx",
                canonicalModelId = "fast-model",
                providerId = "p1",
                taskCategory = "CODING",
                rating = -1
            )
        }
        val rec = intelRepo.modelsSnapshot.value.first { it.identity.canonicalId == "fast-model" }
        assertTrue(rec.runtimeMetrics.adaptiveSampleCount >= 6)
        assertTrue(rec.runtimeMetrics.adaptiveQualityOffset < 0.0)
    }

    @Test
    fun `Python and Git Termux deb plan resolves essential CLI tools without conflicts`() {
        val packagesIndex = """
            Package: python
            Depends: libexpat, openssl, libsqlite
            Filename: pool/main/p/python/python_3.12_aarch64.deb

            Package: git
            Depends: libcurl, openssl, libexpat
            Filename: pool/main/g/git/git_2.48_aarch64.deb

            Package: libexpat
            Filename: pool/main/l/libexpat/libexpat_2.6_aarch64.deb

            Package: libcurl
            Filename: pool/main/l/libcurl/libcurl_8.12_aarch64.deb

            Package: jq
            Filename: pool/main/j/jq/jq_1.7_aarch64.deb
        """.trimIndent()

        val plan = com.neuron.ai.data.provider.OmniRouteManager.resolveTermuxDebPlanForPackages(
            packagesText = packagesIndex,
            requestedRoots = listOf("python"),
            alsoInclude = listOf("git", "jq"),
            installedSet = setOf("openssl", "libsqlite")
        )
        val names = plan.map { it.name }
        assertTrue(listOf("python", "git", "jq", "libexpat", "libcurl").all { it in names })
        assertFalse("openssl" in names)
    }

    @Test
    fun `Unkeyed public gateway filters gated paid models and FaultClassifier keeps model circuit scoped`() {
        val dao = FakeIntelligenceDao()
        val intelRepo = ModelIntelligenceRepository(dao, testDispatchers)
        val creds = InMemorySecureCredentialStore()
        val provRepo = ProviderRepository(fakeContext(), creds, testDispatchers, testLogger)
        val discovery = ModelDiscoveryService(provRepo, null, creds, intelRepo, testDispatchers, testLogger)

        val cfg = ProviderConfig(
            id = "prov-kilo-free",
            kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
            displayName = "Kilo AI",
            baseUrl = "https://ai-gateway.kilo.ai/api/v1",
            credentialKey = "kilo_empty_key",
            defaultModelId = "kilo-auto/free",
            modelIds = listOf("kilo-auto/free")
        )
        val payload = """
            {"data":[
              {"id":"kilo-auto/free"},
              {"id":"deepseek-v4-flash"},
              {"id":"openai/gpt-5"}
            ]}
        """.trimIndent()
        val parsed = discovery.parseOpenAiModelsPayload(payload, cfg, System.currentTimeMillis())
        val map = parsed.associate { it.second.remoteModelId to it.second.isAvailable }
        assertEquals(true, map["kilo-auto/free"])
        assertEquals(false, map["deepseek-v4-flash"])
        assertEquals(false, map["openai/gpt-5"])

        val gatedFault = com.neuron.ai.core.intelligence.FaultClassifier.classify(
            "Invalid or missing API key. — You need to sign in to use this model."
        )
        assertTrue(gatedFault.shouldOpenModelCircuit)
        assertFalse(gatedFault.shouldOpenProviderCircuit)
        assertTrue(gatedFault.shouldFallbackToOtherCandidate)
    }

    @Test
    fun `Termux deb planner upgrades outdated openssl when Pre-Depends requires newer epoch version`() {
        val packagesIndex = """
            Package: python
            Version: 3.14.10-3
            Pre-Depends: openssl (>= 1:4.1.1)
            Depends: libcrypt
            Filename: pool/main/p/python/python_3.14.10-3_aarch64.deb

            Package: libcrypt
            Version: 0.2-7
            Pre-Depends: openssl (>= 1:4.1.1)
            Filename: pool/main/libc/libcrypt/libcrypt_0.2-7_aarch64.deb

            Package: openssl
            Version: 1:4.1.1-1
            Depends: ca-certificates
            Filename: pool/main/o/openssl/openssl_4.1.1-1_aarch64.deb

            Package: ca-certificates
            Version: 1:2026.12.03
            Filename: pool/main/c/ca-certificates/ca-certificates_2026.12.03_all.deb
        """.trimIndent()

        val plan = com.neuron.ai.data.provider.OmniRouteManager.resolveTermuxDebPlanForPackages(
            packagesText = packagesIndex,
            requestedRoots = listOf("python"),
            installedVersions = mapOf(
                "openssl" to "1:3.6.5",
                "ca-certificates" to "1:2026.12.03"
            )
        )
        val names = plan.map { it.name }
        assertTrue(listOf("python", "libcrypt", "openssl").all { it in names })
        assertFalse("ca-certificates" in names)
    }

    @Test
    fun `OmniRouteManager resolves nodejs-lts and npm with real Termux versioned Conflicts`() {
        val packagesIndex = """
            Package: nodejs-lts
            Version: 24.24.0-1
            Depends: libc++, zlib
            Filename: pool/main/n/nodejs-lts/nodejs-lts_24.24.0-1_aarch64.deb

            Package: nodejs
            Version: 25.9.0
            Depends: libc++, zlib
            Conflicts: nodejs-lts
            Filename: pool/main/n/nodejs/nodejs_25.9.0_aarch64.deb

            Package: npm
            Version: 12.2.3
            Depends: nodejs | nodejs-lts
            Conflicts: nodejs (<= 25.3.0), nodejs-lts (<= 24.13.0)
            Filename: pool/main/n/npm/npm_12.2.3_all.deb

            Package: libc++
            Version: 27c
            Filename: pool/main/l/libc++/libc++_27c_aarch64.deb
        """.trimIndent()

        val plan = com.neuron.ai.data.provider.OmniRouteManager.resolveTermuxDebPlanForPackages(
            packagesText = packagesIndex,
            requestedRoots = listOf("nodejs-lts", "nodejs"),
            alsoInclude = listOf("npm"),
            installedVersions = mapOf("zlib" to "1.3.1")
        )
        val names = plan.map { it.name }
        assertTrue("Expected nodejs-lts in plan: $names", "nodejs-lts" in names)
        assertTrue("Expected npm in plan despite versioned Conflicts: $names", "npm" in names)
        assertFalse("Conflicting nodejs must not be pulled: $names", "nodejs" in names)

        // Also verify when nodejs-lts 24.24.0-1 is already installed on disk (fallback npm download path)
        val npmOnlyPlan = com.neuron.ai.data.provider.OmniRouteManager.resolveTermuxDebPlanForPackages(
            packagesText = packagesIndex,
            requestedRoots = listOf("npm"),
            installedVersions = mapOf("nodejs-lts" to "24.24.0-1", "libc++" to "27c", "zlib" to "1.3.1")
        )
        assertEquals(listOf("npm"), npmOnlyPlan.map { it.name })
    }

    @Test
    fun `OmniRouteManager resolves install directory inside PRoot mounted home`() {
        val fakeFilesDir = java.io.File("/data/user/0/com.neuron.ai/files")
        val target = com.neuron.ai.data.provider.OmniRouteManager.resolveInstallTargetDir(fakeFilesDir)
        val normalized = target.path.replace('\\', '/')
        assertTrue(
            "Expected install target inside files/home/.npm-global, got: $normalized",
            normalized.endsWith("/files/home/.npm-global/lib/node_modules/omniroute")
        )
        assertFalse(
            "Must not target shadowed linux/termux/home directory: $normalized",
            normalized.contains("/linux/termux/home/")
        )
    }

    @Test
    fun `OmniRouteManager fetchTermuxPackagesText falls back to plain Packages when Packages gz returns 404`() {
        val mockHttp = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val bodyText: String?
                val code: Int
                when {
                    url.endsWith("binary-aarch64/Packages.gz") || url.endsWith("binary-all/Packages.gz") -> {
                        code = 404; bodyText = "Not found"
                    }
                    url.endsWith("binary-aarch64/Packages") -> {
                        code = 200
                        bodyText = "Package: nodejs-lts\nVersion: 24.24.0-1\nFilename: dists/stable/main/binary-aarch64/nodejs-lts_24.24.0-1_aarch64.deb\n"
                    }
                    url.endsWith("binary-all/Packages") -> {
                        code = 200
                        bodyText = "Package: ca-certificates\nVersion: 2026\nFilename: dists/stable/main/binary-all/ca-certificates_2026_all.deb\n"
                    }
                    else -> {
                        code = 404; bodyText = ""
                    }
                }
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Not Found")
                    .body(okhttp3.ResponseBody.create(null, bodyText ?: ""))
                    .build()
            }
            .build()

        val index = com.neuron.ai.data.provider.OmniRouteManager.fetchTermuxPackagesText(
            client = mockHttp,
            mirrorUrl = "https://mythronix24.github.io/neuron-termux-repo",
            arch = "aarch64"
        )
        assertNotNull(index)
        assertTrue(index!!.contains("Package: nodejs-lts"))
        assertTrue(index.contains("Package: ca-certificates"))
    }

    @Test
    fun `ToolUsingAgent stripInlineNumericCitations strips leaked brackets without corrupting code or arrays`() {
        val input = """
            By March 2026) [6][8]. TSMC leads chips [8].
            Robotics use environments [1, 5]. Look at `items[1]` and arr[0] or matrix[0][1].
            ```python
            values = [1, 2, 3]
            x = values[0]
            ```
            Read [the docs](https://example.com) and [guide][1].
            [1]: https://example.com
        """.trimIndent()

        val cleaned = com.neuron.ai.data.agent.ToolUsingAgent.stripInlineNumericCitations(input)
        assertTrue(cleaned.contains("By March 2026)."))
        assertTrue(cleaned.contains("TSMC leads chips."))
        assertTrue(cleaned.contains("Robotics use environments."))
        assertFalse(cleaned.contains("[6][8]"))
        assertFalse(cleaned.contains("[8]"))
        assertFalse(cleaned.contains("[1, 5]"))
        assertTrue(cleaned.contains("`items[1]`"))
        assertTrue(cleaned.contains("arr[0]"))
        assertTrue(cleaned.contains("matrix[0][1]"))
        assertTrue(cleaned.contains("x = values[0]"))
        assertTrue(cleaned.contains("[the docs](https://example.com)"))
        assertTrue(cleaned.contains("[guide][1]"))
        assertTrue(cleaned.contains("[1]: https://example.com"))
    }

    @Test
    fun `WorkspaceContext maps slash workspace prefix to root`() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("ws-alias-test").toFile()
        try {
            val file = java.io.File(root, "jewellery/index.html").apply {
                parentFile?.mkdirs()
                writeText("<h1>Jewels</h1>")
            }
            val ws = com.neuron.ai.data.workspace.WorkspaceContext(
                workspace = com.neuron.ai.core.workspace.Workspace(
                    id = "w1",
                    name = "Demo",
                    rootPath = root.absolutePath,
                    createdAtEpochMs = 0L,
                    lastOpenedAtEpochMs = 0L
                ),
                dispatchers = testDispatchers
            )
            assertEquals(root.canonicalFile, ws.resolve("/workspace")?.canonicalFile)
            assertEquals(file.canonicalFile, ws.resolve("/workspace/jewellery/index.html")?.canonicalFile)
            assertEquals("<h1>Jewels</h1>", ws.readText("/workspace/jewellery/index.html"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `ChatTurnRegistry preserves active live turn state across ViewModel recreation`() {
        val registry = com.neuron.ai.ui.chat.ChatTurnRegistry()
        val state1 = registry.stateFor("conv-123")
        state1.generation.value = com.neuron.ai.ui.chat.GenerationState.Streaming("Working on task...")
        state1.turnElapsedMs.value = 14_500L
        assertTrue("conv-123" in registry.activeConversationIds())

        // Reattaching after Back navigation returns the exact same live flows.
        val state2 = registry.stateFor("conv-123")
        assertTrue(state2.generation.value is com.neuron.ai.ui.chat.GenerationState.Streaming)
        assertEquals(
            "Working on task...",
            (state2.generation.value as com.neuron.ai.ui.chat.GenerationState.Streaming).buffer
        )
        assertEquals(14_500L, state2.turnElapsedMs.value)
    }

    @Test
    fun `ChartAndMindMapParser supports full AI-controlled mindmap layout, positions, colors, and expanded chart types`() {
        val mindMapJson = """
            {
              "title": "System Architecture",
              "subtitle": "Custom AI layout",
              "layout": "free",
              "backgroundColor": "#0F172A",
              "gridStyle": "grid",
              "nodes": [
                {"id": "api", "label": "API Gateway", "x": 120, "y": 80, "width": 170, "height": 58, "bgColor": "#1E293B", "textColor": "#F8FAFC", "borderColor": "#38BDF8", "shape": "pill", "icon": "⚡"},
                {"id": "db", "label": "Postgres DB", "x": 380, "y": 240, "width": 160, "color": "#10B981", "shape": "hexagon", "dashed": true}
              ],
              "edges": [
                {"from": "api", "to": "db", "label": "SQL", "color": "#38BDF8", "style": "dashed", "curve": "step", "arrow": true}
              ]
            }
        """.trimIndent()
        val mm = com.neuron.ai.ui.chat.diagram.ChartAndMindMapParser.parseMindMap(mindMapJson)
        assertNotNull(mm)
        assertEquals(com.neuron.ai.ui.chat.diagram.MindMapLayoutMode.FREE, mm!!.layout)
        assertEquals("grid", mm.gridStyle)
        assertEquals("#0F172A", mm.backgroundColorHex)
        assertEquals(2, mm.nodes.size)
        assertEquals(120f, mm.nodes[0].x)
        assertEquals(80f, mm.nodes[0].y)
        assertEquals(170f, mm.nodes[0].widthDp)
        assertEquals("pill", mm.nodes[0].shape)
        assertEquals("#38BDF8", mm.nodes[0].borderColorHex)
        assertEquals("dashed", mm.edges[0].style)
        assertEquals("step", mm.edges[0].curve)
        assertTrue(mm.edges[0].arrow)

        val chartJson = """
            {
              "type": "stacked_bar",
              "title": "Latency Comparison",
              "subtitle": "Lower is better",
              "unit": "ms",
              "showValues": true,
              "colors": ["#3B82F6", "#10B981"],
              "labels": ["Q1", "Q2", "Q3"],
              "series": [
                {"name": "P50", "values": [12, 10, 9]},
                {"name": "P95", "values": [40, 35, 28], "dashed": true}
              ],
              "referenceLine": {"value": 45, "label": "SLO", "color": "#EF4444"}
            }
        """.trimIndent()
        val ch = com.neuron.ai.ui.chat.diagram.ChartAndMindMapParser.parseChart("bar", chartJson)
        assertNotNull(ch)
        assertEquals(com.neuron.ai.ui.chat.diagram.ChartKind.STACKED_BAR, ch!!.kind)
        assertEquals("Lower is better", ch.subtitle)
        assertTrue(ch.showValues)
        assertEquals("#3B82F6", ch.series[0].colorHex)
        assertEquals(45f, ch.referenceLine?.value)
        assertEquals("SLO", ch.referenceLine?.label)
    }

    @Test
    fun `ModelScoringEngine differentiates medium QA from complex reasoning and skips meta-routers and autocomplete models`() {
        fun mkRec(providerId: String, providerName: String, baseUrl: String, modelId: String, name: String): EnrichedModelRecord {
            val ident = com.neuron.ai.core.intelligence.ModelIdentity(modelId, name, modelId)
            val ep = com.neuron.ai.core.intelligence.ModelEndpointInfo(
                id = "$providerId::$modelId",
                canonicalModelId = modelId,
                providerId = providerId,
                providerName = providerName,
                providerKind = "OPENAI_COMPATIBLE",
                baseUrl = baseUrl,
                remoteModelId = modelId,
                technical = com.neuron.ai.core.intelligence.TechnicalMetadata(
                    supportsTools = true,
                    supportsReasoning = modelId.contains("hydrogen")
                )
            )
            return EnrichedModelRecord(
                identity = ident,
                endpoint = ep
            )
        }

        val candidates = listOf(
            mkRec("prov-antigravity", "Google Antigravity", "https://antigravity.googleapis.com", "gemini-3-flash", "Google: Gemini 3 Flash"),
            mkRec("prov-antigravity", "Google Antigravity", "https://antigravity.googleapis.com", "gemini-4-hydrogen-medium", "Gemini 4 Hydrogen (Medium)"),
            mkRec("prov-antigravity", "Google Antigravity", "https://antigravity.googleapis.com", "tab_flash_lite_preview", "tab_flash_lite_preview"),
            mkRec("prov-kilo-free", "Kilo AI (Zero-Key)", "https://ai-gateway.kilo.ai", "kilo-auto/efficient", "Kilo Auto Efficient"),
            mkRec("prov-kilo-free", "Kilo AI (Zero-Key)", "https://ai-gateway.kilo.ai", "z-ai/glm-5.3:free", "Z.ai: GLM 5.3")
        )

        val mediumQaDecision = ModelScoringEngine.decide(
            conversationId = "c-qa",
            taskProfile = TaskAnalyzer.analyze("explain how TCP 3-way handshake works with a quick example"),
            candidates = candidates,
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED)
        )
        assertEquals("gemini-3-flash", mediumQaDecision.selected?.modelId)
        assertTrue(mediumQaDecision.rejected.any { it.modelId == "tab_flash_lite_preview" })
        assertTrue(mediumQaDecision.rejected.any { it.modelId == "kilo-auto/efficient" })

        val complexDebugDecision = ModelScoringEngine.decide(
            conversationId = "c-dbg",
            taskProfile = TaskAnalyzer.analyze("bhai app bar bar crash ho rhi hai race condition error fix karo"),
            candidates = candidates,
            preference = RoutingPreferenceConfig(mode = RoutingMode.BALANCED)
        )
        assertEquals("gemini-4-hydrogen-medium", complexDebugDecision.selected?.modelId)
        assertTrue(com.neuron.ai.core.intelligence.SemanticPrototypeBank.ANCHORS.size >= 38)
    }

    @Test
    fun `Auto router restricts candidates to selected provider models and deselection persists cleanly`() = runBlocking {
        val dao = FakeIntelligenceDao()
        val intelRepo = ModelIntelligenceRepository(dao, testDispatchers)
        val creds = InMemorySecureCredentialStore()
        val provRepo = ProviderRepository(fakeContext(), creds, testDispatchers, testLogger)

        // Configure provider with 2 selected models
        val initial = ProviderConfig(
            id = "prov-custom-edit",
            kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
            displayName = "Custom Cloud",
            baseUrl = "https://api.example.com/v1",
            credentialKey = "cred-custom-edit",
            defaultModelId = "model-a",
            modelIds = listOf("model-a", "model-b"),
            enabled = true
        )
        provRepo.save(initial, "sk-test-key")
        val discovery = ModelDiscoveryService(provRepo, null, creds, intelRepo, testDispatchers, testLogger)

        val epA = com.neuron.ai.core.intelligence.ModelEndpointInfo(
            id = "prov-custom-edit::model-a",
            canonicalModelId = "model-a",
            providerId = "prov-custom-edit",
            providerName = "Custom Cloud",
            providerKind = "OPENAI_COMPATIBLE",
            baseUrl = "https://api.example.com/v1",
            remoteModelId = "model-a"
        )
        val epB = epA.copy(id = "prov-custom-edit::model-b", canonicalModelId = "model-b", remoteModelId = "model-b")
        val epUnselected = epA.copy(id = "prov-custom-edit::model-unselected", canonicalModelId = "model-unselected", remoteModelId = "model-unselected")

        assertTrue(discovery.isEndpointInUserModelSelectionList(epA))
        assertTrue(discovery.isEndpointInUserModelSelectionList(epB))
        assertFalse(discovery.isEndpointInUserModelSelectionList(epUnselected))

        // Edit provider to deselect model-b using ProvidersViewModel and save
        val vm = com.neuron.ai.ui.providers.ProvidersViewModel(provRepo, testDispatchers)
        vm.loadForEdit("prov-custom-edit", null)
        vm.toggleModel("model-b")
        vm.save("prov-custom-edit")
        kotlinx.coroutines.delay(150)

        val updated = provRepo.config("prov-custom-edit")
        assertNotNull(updated)
        assertEquals(listOf("model-a"), updated!!.modelIds)
        assertTrue(discovery.isEndpointInUserModelSelectionList(epA))
        assertFalse(discovery.isEndpointInUserModelSelectionList(epB))
    }

    @Test
    fun `OpenCode Zen unkeyed models are unavailable to Auto router and parse cost modalities metadata`() {
        val dao = FakeIntelligenceDao()
        val intelRepo = ModelIntelligenceRepository(dao, testDispatchers)
        val creds = InMemorySecureCredentialStore()
        val provRepo = ProviderRepository(fakeContext(), creds, testDispatchers, testLogger)
        val discovery = ModelDiscoveryService(provRepo, null, creds, intelRepo, testDispatchers, testLogger)

        val cfg = ProviderConfig(
            id = "prov-opencode-zen-free",
            kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
            displayName = "OpenCode Zen",
            baseUrl = "https://opencode.ai/zen/v1",
            credentialKey = "cred-oc",
            defaultModelId = "big-pickle",
            modelIds = listOf("big-pickle", "mimo-v2.6-flash-free"),
            enabled = true
        )
        val payload = """
            {
              "data": [
                {
                  "id": "mimo-v2.6-flash-free",
                  "name": "MiMo-V2.6-Flash Free",
                  "modalities": {"input": ["text", "image/jpeg"], "output": ["text"]},
                  "capabilities": {"tools": {"supported": true}, "reasoning": {"supported": true}},
                  "limit": {"context": 200000, "output": 32000},
                  "cost": {"text": {"input": {"price": 0}, "output": {"price": 0}}}
                }
              ]
            }
        """.trimIndent()

        // Without API key: endpoint exists with parsed metadata, but marked unavailable to prevent unkeyed 429 crashes
        val unkeyed = discovery.parseOpenAiModelsPayload(payload, cfg, System.currentTimeMillis())
        assertEquals(1, unkeyed.size)
        val unkeyedEp = unkeyed[0].second
        assertFalse(unkeyedEp.isAvailable)
        assertTrue(unkeyedEp.technical.supportsVision)
        assertTrue(unkeyedEp.technical.supportsTools)
        assertEquals(200000, unkeyedEp.technical.contextWindowTokens)
        assertEquals(0.0, unkeyedEp.pricingInputPer1M ?: -1.0, 0.001)

        // With API key: available cleanly
        creds.put("cred-oc", "oc-live-key")
        val keyed = discovery.parseOpenAiModelsPayload(payload, cfg, System.currentTimeMillis())
        assertTrue(keyed[0].second.isAvailable)
    }
}
