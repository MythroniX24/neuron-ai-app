package com.neuron.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.RouterBenchmarkReport
import com.neuron.ai.core.intelligence.RoutingDecision
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.data.db.BenchmarkRunEntity
import com.neuron.ai.data.db.ModelHealthEntity
import com.neuron.ai.data.db.ProviderHealthEntity
import com.neuron.ai.data.db.RecoveryEventEntity
import com.neuron.ai.data.db.RoutingDecisionEntity
import com.neuron.ai.data.intelligence.AdaptiveLearningEngine
import com.neuron.ai.data.intelligence.BenchmarkLaboratory
import com.neuron.ai.data.intelligence.ExternalBenchmarkCollector
import com.neuron.ai.data.intelligence.RouterEvaluator
import com.neuron.ai.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ModelIntelligenceViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val repo = container.modelIntelligenceRepository
    private val discovery = container.modelDiscoveryService
    private val collector = container.externalBenchmarkCollector
    private val healthMonitor = container.providerHealthMonitor
    private val lab = container.benchmarkLaboratory
    private val settings = container.settingsRepository
    private val dispatchers = container.dispatchers

    val models: StateFlow<List<EnrichedModelRecord>> = repo.modelsSnapshot
    val providerHealth: StateFlow<List<ProviderHealthEntity>> = repo.providerHealth
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val modelHealth: StateFlow<List<ModelHealthEntity>> = repo.modelHealth
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val benchmarkRuns: StateFlow<List<BenchmarkRunEntity>> = repo.benchmarkRuns
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val routingDecisionRows: StateFlow<List<RoutingDecisionEntity>> = repo.routingDecisions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val recoveryEvents: StateFlow<List<RecoveryEventEntity>> = repo.recoveryEvents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val labStatus: StateFlow<BenchmarkLaboratory.LabStatus> = lab.labStatus

    val routingPreference: StateFlow<RoutingPreferenceConfig> = settings.routingPreference
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RoutingPreferenceConfig())

    val providerConfigs = container.providerRepository.configs

    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _routerReport = MutableStateFlow<RouterBenchmarkReport?>(null)
    val routerReport: StateFlow<RouterBenchmarkReport?> = _routerReport.asStateFlow()

    init {
        viewModelScope.launch(dispatchers.io) {
            kotlinx.coroutines.delay(220L)
            refreshRouterReport()
            if (models.value.isEmpty()) {
                discovery.syncAllCatalogs(includeRemoteProbe = true)
            }
            collector.ensureAutoEnriched()
        }
    }

    fun updateRoutingPreference(transform: (RoutingPreferenceConfig) -> RoutingPreferenceConfig) {
        viewModelScope.launch(dispatchers.io) {
            settings.setRoutingPreference(transform(routingPreference.value))
        }
    }

    fun syncCatalogs() {
        if (_isBusy.value) return
        viewModelScope.launch(dispatchers.io) {
            _isBusy.value = true
            _syncMessage.value = "Syncing catalogs & benchmarks…"
            runCatching {
                val res = discovery.syncAllCatalogs(includeRemoteProbe = true)
                val bench = collector.ensureAutoEnriched()
                _syncMessage.value = "${res.discoveredEndpointsCount} models · ${bench.collectedRecords} benchmarks (${res.durationMs + bench.durationMs}ms)"
            }.onFailure {
                _syncMessage.value = "Sync error: ${it.message}"
            }
            _isBusy.value = false
        }
    }

    fun collectExternalBenchmarks() {
        if (_isBusy.value) return
        viewModelScope.launch(dispatchers.io) {
            _isBusy.value = true
            _syncMessage.value = "Fetching LiveBench, OpenRouter & HF…"
            runCatching {
                discovery.syncAllCatalogs(includeRemoteProbe = false)
                val res = collector.collectAll(forceRefresh = true)
                val lb = res.sourceCounts["EXTERNAL_LIVEBENCH"] ?: 0
                val or = res.sourceCounts["EXTERNAL_OPENROUTER_METADATA"] ?: 0
                val hf = res.sourceCounts["EXTERNAL_HUGGINGFACE"] ?: 0
                _syncMessage.value = "LiveBench: $lb · OpenRouter: $or · HF: $hf (${res.durationMs}ms)"
            }.onFailure {
                _syncMessage.value = "Fetch failed: ${it.message}"
            }
            _isBusy.value = false
        }
    }

    fun runHealthCheck() {
        if (_isBusy.value) return
        viewModelScope.launch(dispatchers.io) {
            _isBusy.value = true
            _syncMessage.value = "Checking provider endpoints…"
            runCatching {
                val map = healthMonitor.runControlledHealthCheck(force = true)
                val healthy = map.values.count { it.name == "HEALTHY" }
                _syncMessage.value = "Health check finished: $healthy/${map.size} healthy"
            }.onFailure {
                _syncMessage.value = "Health check error: ${it.message}"
            }
            _isBusy.value = false
        }
    }

    fun toggleProviderEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch(dispatchers.io) {
            container.providerRepository.setEnabled(providerId, enabled)
            repo.setProviderEndpointsEnabled(providerId, enabled)
        }
    }

    fun resetBreaker(providerId: String, modelId: String? = null) {
        viewModelScope.launch(dispatchers.io) {
            healthMonitor.resetCircuitBreaker(providerId, modelId)
            _syncMessage.value = "Circuit breaker reset for ${modelId ?: providerId}"
        }
    }

    fun startBenchmark(
        targets: List<Pair<String, String>>,
        categories: Set<CapabilityCategory>,
        concurrency: Int,
        maxBudgetUsd: Double,
        evaluator: Pair<String, String>? = null
    ) {
        if (targets.isEmpty() || categories.isEmpty()) {
            _syncMessage.value = "Select at least 1 model and 1 category."
            return
        }
        lab.startBenchmarkRun(
            BenchmarkLaboratory.BenchmarkRunConfig(
                title = "Lab Run (${targets.size} model${if (targets.size > 1) "s" else ""})",
                targetEndpoints = targets,
                categories = categories,
                concurrencyLimit = concurrency,
                maxTotalBudgetUsd = maxBudgetUsd,
                perProviderBudgetUsd = maxBudgetUsd,
                evaluatorCandidate = evaluator
            )
        )
    }

    fun cancelBenchmark() {
        lab.cancelActiveRun()
    }

    fun refreshRouterReport() {
        viewModelScope.launch(dispatchers.io) {
            val decisions = repo.getRecentRoutingDecisions()
            val metrics = repo.getRecentPerformanceMetrics()
            val recoveries = repo.getRecentRecoveryEvents()
            _routerReport.value = RouterEvaluator.evaluate(decisions, metrics, recoveries)
        }
    }

    fun setArtificialAnalysisApiKey(apiKey: String) {
        viewModelScope.launch(dispatchers.io) {
            if (apiKey.isBlank()) {
                container.secureCredentials.remove(ExternalBenchmarkCollector.CRED_ARTIFICIAL_ANALYSIS_KEY)
                _syncMessage.value = "Artificial Analysis API key removed"
            } else {
                container.secureCredentials.put(ExternalBenchmarkCollector.CRED_ARTIFICIAL_ANALYSIS_KEY, apiKey.trim())
                _syncMessage.value = "Artificial Analysis key saved securely"
            }
        }
    }

    fun hasArtificialAnalysisKey(): Boolean =
        !container.secureCredentials.get(ExternalBenchmarkCollector.CRED_ARTIFICIAL_ANALYSIS_KEY).isNullOrBlank()
}

class ModelIntelligenceViewModelFactory(
    private val container: AppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return ModelIntelligenceViewModel(container) as T
    }
}
