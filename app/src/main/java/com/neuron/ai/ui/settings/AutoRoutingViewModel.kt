package com.neuron.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.intelligence.ModelScoringEngine
import com.neuron.ai.core.intelligence.RoutingDecision
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.SemanticRouterModelId
import com.neuron.ai.core.intelligence.SemanticRouterStatus
import com.neuron.ai.core.intelligence.TaskAnalyzer
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AutoRoutingViewModel(
    private val container: AppContainer
) : ViewModel() {

    data class RouteTestResult(
        val decision: RoutingDecision,
        val matchedAnchorPreview: String?,
        val contextWeightUsed: Double,
        val totalTestMs: Long
    )

    private val settings = container.settingsRepository
    private val semanticEngine = container.semanticRouterEngine
    private val intelligenceRepo = container.modelIntelligenceRepository
    private val discoveryService = container.modelDiscoveryService
    private val faultManager = container.faultManager
    private val dispatchers = container.dispatchers

    val routingPreference: StateFlow<RoutingPreferenceConfig> = settings.routingPreference
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RoutingPreferenceConfig())

    val semanticStatus: StateFlow<SemanticRouterStatus> = semanticEngine.status

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _testResult = MutableStateFlow<RouteTestResult?>(null)
    val testResult: StateFlow<RouteTestResult?> = _testResult.asStateFlow()

    private val _isTesting = MutableStateFlow(false)
    val isTesting: StateFlow<Boolean> = _isTesting.asStateFlow()

    init {
        viewModelScope.launch(dispatchers.io) {
            kotlinx.coroutines.delay(220L)
            if (intelligenceRepo.modelsSnapshot.value.isEmpty()) {
                runCatching { discoveryService.syncAllCatalogs(includeRemoteProbe = false) }
            }
            semanticEngine.warmUp()
        }
    }

    fun updatePreference(transform: (RoutingPreferenceConfig) -> RoutingPreferenceConfig) {
        viewModelScope.launch(dispatchers.io) {
            val updated = transform(routingPreference.value)
            settings.setRoutingPreference(updated)
            if (updated.semanticRouterEnabled && updated.semanticRouterModelId.isDownloadableOnnx) {
                if (updated.semanticRouterModelId in semanticStatus.value.downloadedModels) {
                    semanticEngine.warmUp()
                }
            }
        }
    }

    fun selectOrDownloadModel(modelId: SemanticRouterModelId) {
        viewModelScope.launch(dispatchers.io) {
            if (!modelId.isDownloadableOnnx || modelId in semanticStatus.value.downloadedModels) {
                settings.setRoutingPreference(
                    routingPreference.value.copy(
                        semanticRouterEnabled = true,
                        semanticRouterModelId = modelId
                    )
                )
                val ok = semanticEngine.warmUp()
                _actionMessage.value = if (modelId.isDownloadableOnnx && ok) {
                    "${modelId.displayName} active"
                } else {
                    "${modelId.displayName} selected"
                }
            } else {
                downloadModel(modelId)
            }
        }
    }

    fun downloadModel(modelId: SemanticRouterModelId) {
        viewModelScope.launch(dispatchers.io) {
            _actionMessage.value = null
            val res = semanticEngine.downloadModel(modelId)
            _actionMessage.value = if (res.isSuccess) {
                "${modelId.displayName} ready on-device"
            } else {
                "Download failed: ${res.exceptionOrNull()?.message ?: "network error"}"
            }
        }
    }

    fun deleteModel(modelId: SemanticRouterModelId) {
        viewModelScope.launch(dispatchers.io) {
            semanticEngine.deleteModel(modelId)
            if (routingPreference.value.semanticRouterModelId == modelId) {
                settings.setRoutingPreference(
                    routingPreference.value.copy(semanticRouterModelId = SemanticRouterModelId.FAST_SUBWORD_ONLY)
                )
            }
            _actionMessage.value = "Removed ${modelId.displayName} weights"
        }
    }

    fun clearLearnedOverrides() {
        semanticEngine.clearLearnedOverrides()
        _actionMessage.value = "Cleared learned personal routing preferences"
    }

    fun testRoute(prompt: String, simulateCodingContext: Boolean) {
        val clean = prompt.trim()
        if (clean.isBlank() || _isTesting.value) return
        viewModelScope.launch(dispatchers.io) {
            _isTesting.value = true
            val startedNs = System.nanoTime()
            runCatching {
                val pref = routingPreference.value
                val snapshot = intelligenceRepo.modelsSnapshot.value.ifEmpty {
                    discoveryService.syncAllCatalogs(includeRemoteProbe = false)
                    intelligenceRepo.modelsSnapshot.value
                }
                val history = if (simulateCodingContext && pref.contextAwareRoutingEnabled) {
                    listOf(
                        ChatMessage(ChatMessage.Role.USER, "Review my Kotlin Room DAO and fix this NullPointerException crash"),
                        ChatMessage(ChatMessage.Role.ASSISTANT, "Checking stacktrace in UserDao.kt lines 42-60…"),
                        ChatMessage(ChatMessage.Role.TOOL, "error exit code 1: unresolved reference in AppDatabase.kt")
                    )
                } else emptyList()

                val baseProfile = TaskAnalyzer.analyze(
                    prompt = clean,
                    history = history,
                    toolsAvailable = true,
                    routingPreference = pref
                )
                val semantic = if (pref.semanticRouterEnabled && !TaskAnalyzer.isFastGreetingBypass(clean, emptyList(), history)) {
                    semanticEngine.classify(clean, baseProfile.contextSummaryUsed, pref)
                } else null
                val merged = TaskAnalyzer.mergeSemanticClassification(baseProfile, semantic, pref)
                val overrides = semanticEngine.overrideScoreAdjustments(
                    semantic?.promptEmbedding,
                    snapshot.map { "${it.endpoint.providerId}:${it.endpoint.remoteModelId}" }
                )
                val decision = ModelScoringEngine.decide(
                    conversationId = "route-preview-test",
                    taskProfile = merged,
                    candidates = snapshot,
                    preference = pref,
                    includeShadowPolicies = false,
                    effortTelemetry = faultManager.effortTelemetrySnapshot(),
                    userOverrideBonuses = overrides
                )
                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                _testResult.value = RouteTestResult(
                    decision = decision,
                    matchedAnchorPreview = semantic?.matchedAnchorPreview,
                    contextWeightUsed = semantic?.contextWeightUsed ?: 0.0,
                    totalTestMs = elapsedMs
                )
            }.onFailure { err ->
                _actionMessage.value = "Route test error: ${err.message}"
            }
            _isTesting.value = false
        }
    }
}

class AutoRoutingViewModelFactory(
    private val container: AppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return AutoRoutingViewModel(container) as T
    }
}
