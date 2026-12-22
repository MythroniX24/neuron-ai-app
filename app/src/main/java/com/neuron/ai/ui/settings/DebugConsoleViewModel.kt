package com.neuron.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.diagnostics.CodingEngineTelemetry
import com.neuron.ai.core.diagnostics.DiagnosticEntry
import com.neuron.ai.core.diagnostics.DiagnosticsLog
import com.neuron.ai.core.intelligence.ModelScoringEngine
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.SemanticDiagnosticReport
import com.neuron.ai.core.intelligence.SemanticRouterEngine
import com.neuron.ai.core.intelligence.TaskAnalyzer
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.data.google.BackendHealth
import com.neuron.ai.data.google.GoogleConnectorDiagnostics
import com.neuron.ai.data.intelligence.FaultManager
import com.neuron.ai.data.intelligence.ModelDiscoveryService
import com.neuron.ai.data.intelligence.ModelIntelligenceRepository
import com.neuron.ai.data.local.GgufReader
import com.neuron.ai.data.local.LocalEngineLoader
import com.neuron.ai.data.local.LocalModelRepository
import com.neuron.ai.data.local.VisionProjector
import com.neuron.ai.data.web.ImageResolutionStats
import com.neuron.ai.data.web.WikipediaImageResolver
import com.neuron.ai.di.AppContainer
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Backs Settings → Debug console.
 *
 * Collects everything that explains a failure without logcat and without
 * guesswork: the local engine (build flags, device memory, real .gguf files,
 * llama.cpp's captured log), the Google connectors (installed APK signing
 * SHA-1, client id, backend, last consent status code, live probe), the
 * card-image pipeline (lookup counters, misses, provider timeouts) and the
 * reply-layout settings that are actually in effect. Everything disk or
 * network bound runs on the IO dispatcher.
 */
class DebugConsoleViewModel(
    private val repository: LocalModelRepository,
    private val dispatchers: DispatcherProvider,
    private val googleDiagnostics: GoogleConnectorDiagnostics? = null,
    private val imageResolver: WikipediaImageResolver? = null,
    private val diagnostics: DiagnosticsLog? = null,
    private val semanticRouterEngine: SemanticRouterEngine? = null,
    private val modelIntelligenceRepository: ModelIntelligenceRepository? = null,
    private val modelDiscoveryService: ModelDiscoveryService? = null,
    private val faultManager: FaultManager? = null,
    private val settingsRepository: SettingsRepository? = null,
    private val contextSnapshotProvider: (() -> com.neuron.ai.context.model.ContextDebugSnapshot?)? = null
) : ViewModel() {

    private val _snapshot = MutableStateFlow<DebugSnapshot?>(null)
    val snapshot: StateFlow<DebugSnapshot?> = _snapshot.asStateFlow()

    private val _health = MutableStateFlow<BackendHealth?>(null)
    val health: StateFlow<BackendHealth?> = _health.asStateFlow()

    private val _autoRoutingCheckLog = MutableStateFlow<String?>(null)
    val autoRoutingCheckLog: StateFlow<String?> = _autoRoutingCheckLog.asStateFlow()

    private val _codingEngineCheckLog = MutableStateFlow<String?>(null)
    val codingEngineCheckLog: StateFlow<String?> = _codingEngineCheckLog.asStateFlow()

    /** When the user opens the console right after a failed local load,
     *  pass the failed model so the screen can call it out.
     *  The model may have been unregistered by the time we run — that's fine. */
    var failedLoadHint: FailedLoadReference? = null
        private set

    /** One .gguf in the models directory, with what the parser makes of it. */
    data class FileReport(
        val name: String,
        val detail: String,
        /** true when the header could not be read — the likely culprit. */
        val suspect: Boolean
    )

    /** Google connector facts, mirrored for the screen. */
    data class ConnectorReport(
        val configured: Boolean,
        val webClientId: String,
        val backendUrl: String,
        val signingSha1: String?,
        val accounts: List<GoogleConnectorDiagnostics.AccountReport>,
        val lastSignInError: String?,
        val lastConnectError: String?,
        val lastBackendError: String?
    )

    data class AutoRoutingReport(
        val preference: RoutingPreferenceConfig,
        val semanticDiag: SemanticDiagnosticReport?,
        val catalogCount: Int,
        val recentDecisions: List<String>,
        val recentRecoveries: List<String>
    )

    data class DebugSnapshot(
        val nativeLibraryLoaded: Boolean,
        val engineVersion: String,
        val backends: String,
        val gpuAvailable: Boolean,
        val visionAvailable: Boolean,
        val registeredModels: Int,
        val totalRamGb: String,
        val freeRamGb: String,
        val modelsOnDisk: String,
        val storageUsed: String,
        val modelFiles: List<FileReport>,
        val logText: String,
        /** When the user arrived here right after a local-model load failure,
         *  this names the model that failed (if it is still registered) and a
         *  short human reason — surfaced as a banner so the llama.cpp log is
         *  the obvious thing to read.
         */
        val failedLoad: FailedLoadReference? = null,
        /** Google connectors / OAuth state. */
        val connector: ConnectorReport? = null,
        /** Card-image pipeline counters. */
        val imageStats: ImageResolutionStats? = null,
        /** Newest-last in-app diagnostics feed. */
        val diagnosticEntries: List<DiagnosticEntry> = emptyList(),
        /** Auto Routing + ONNX Semantic Router live report. */
        val autoRouting: AutoRoutingReport? = null,
        /** Latest ContextOrchestrator telemetry snapshot. */
        val contextSnapshot: com.neuron.ai.context.model.ContextDebugSnapshot? = null,
        /** Coding Engine (Context + Stuck + Recovery + Plan/Act) live telemetry. */
        val codingEngine: CodingEngineTelemetry.Snapshot = CodingEngineTelemetry.snapshot()
    )

    /** Optional context for the "arrived here after a crash" flow. */
    data class FailedLoadReference(
        val modelId: String,
        val displayName: String,
        val reason: String
    )

    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    suspend fun refreshNow() {
        _snapshot.value = collect()
    }

    fun setFailedLoadHint(modelId: String, displayName: String, reason: String) {
        failedLoadHint = FailedLoadReference(modelId, displayName, reason)
        refresh()
    }

    /** Drops the native log ring buffer; call off the main thread. */
    suspend fun clearLog() = withContext(dispatchers.io) {
        LocalEngineLoader.clearDiagnosticsLog()
        diagnostics?.clear()
    }

    /** Live probe of the connector Worker; the result lands in [health]. */
    fun probeBackend() {
        val google = googleDiagnostics ?: return
        viewModelScope.launch(dispatchers.io) {
            _health.value = google.checkBackend()
            _snapshot.value = collect()
        }
    }

    private suspend fun collect(): DebugSnapshot = withContext(dispatchers.io) {
        val engine = LocalEngineLoader.diagnostics()
        val (totalRam, freeRam) = repository.deviceMemory()
        val models = repository.models.value
        val files = (repository.modelsDir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }
            .sortedBy { it.name }
            .map { file -> report(file, models.any { it.fileName == file.name }) }
        DebugSnapshot(
            nativeLibraryLoaded = engine.nativeLibraryLoaded,
            engineVersion = engine.engineVersion,
            backends = engine.backends,
            gpuAvailable = engine.gpuAvailable,
            visionAvailable = engine.visionAvailable,
            registeredModels = models.size,
            totalRamGb = gb(totalRam),
            freeRamGb = gb(freeRam),
            modelsOnDisk = "${files.size} file(s)",
            storageUsed = gb(repository.storageUsedBytes()),
            modelFiles = files,
            logText = engine.logText,
            failedLoad = failedLoadHint,
            connector = googleDiagnostics?.snapshot()?.let { snapshot ->
                ConnectorReport(
                    configured = snapshot.configured,
                    webClientId = snapshot.webClientId,
                    backendUrl = snapshot.backendUrl,
                    signingSha1 = snapshot.build.signingSha1,
                    accounts = snapshot.accounts,
                    lastSignInError = snapshot.lastSignInError,
                    lastConnectError = snapshot.lastConnectError,
                    lastBackendError = snapshot.lastBackendError
                )
            },
            imageStats = imageResolver?.stats?.value,
            diagnosticEntries = diagnostics?.snapshot().orEmpty(),
            autoRouting = collectAutoRoutingReport(),
            contextSnapshot = contextSnapshotProvider?.invoke(),
            codingEngine = CodingEngineTelemetry.snapshot()
        )
    }

    fun runCodingEngineSelfTest() {
        viewModelScope.launch(dispatchers.io) {
            _codingEngineCheckLog.value = "[check] Running 12 Coding Engine verification probes…"
            val tempDir = File(repository.modelsDir.parentFile ?: File("."), "selftest-tmp")
            tempDir.mkdirs()
            val results = com.neuron.ai.data.diagnostics.CodingEngineSelfTest.runAll(tempDir)
            _codingEngineCheckLog.value = com.neuron.ai.data.diagnostics.CodingEngineSelfTest.formatReport(results)
            _snapshot.value = collect()
        }
    }

    private suspend fun collectAutoRoutingReport(): AutoRoutingReport? {
        val repo = modelIntelligenceRepository ?: return null
        val pref = runCatching { settingsRepository?.routingPreference?.first() }.getOrNull()
            ?: RoutingPreferenceConfig()
        val semDiag = runCatching { semanticRouterEngine?.inspectDiagnostics() }.getOrNull()
        val decisions = runCatching { repo.getRecentRoutingDecisions() }.getOrElse { emptyList() }
            .take(8)
            .map { dec ->
                val chosen = dec.selected?.let { "${it.providerName}::${it.modelId} (eff=${it.recommendedEffort ?: "auto"})" } ?: "none"
                "${dec.routingMode} · ${dec.taskProfile.category}/${dec.taskProfile.complexity.label} [${dec.taskProfile.analysisSource}] -> $chosen (${dec.orchestrationLatencyMs}ms): ${dec.summaryReason.take(90)}"
            }
        val recoveries = runCatching { repo.getRecentRecoveryEvents() }.getOrElse { emptyList() }
            .take(6)
            .map { rec ->
                "${rec.fromProviderId}:${rec.fromModelId} -> ${rec.toProviderId ?: "none"}:${rec.toModelId ?: "none"} [${rec.actionTaken} · ${rec.errorCategory}]"
            }
        return AutoRoutingReport(
            preference = pref,
            semanticDiag = semDiag,
            catalogCount = repo.modelsSnapshot.value.size,
            recentDecisions = decisions,
            recentRecoveries = recoveries
        )
    }

    fun runAutoRoutingSelfTest() {
        viewModelScope.launch(dispatchers.io) {
            _autoRoutingCheckLog.value = "[check] Warming semantic router & testing sample prompts…"
            val sb = StringBuilder()
            val warmOk = runCatching { semanticRouterEngine?.warmUp() ?: false }.getOrElse { err ->
                sb.appendLine("[error] warmUp exception: ${err::class.simpleName}: ${err.message}")
                false
            }
            val semDiag = runCatching { semanticRouterEngine?.inspectDiagnostics() }.getOrNull()
            sb.appendLine("=== Auto Routing Live Check ===")
            sb.appendLine("warmUp=$warmOk · state=${semDiag?.status?.state} · selected=${semDiag?.status?.selectedModel?.id} · vocab=${semDiag?.vocabSizeLoaded ?: 0}")
            if (!semDiag?.lastLoadError.isNullOrBlank()) {
                sb.appendLine("loadError=${semDiag?.lastLoadError}")
            }
            semDiag?.diskModels?.forEach { dm ->
                sb.appendLine(
                    "disk[${dm.modelId.id}]: onnx=${dm.onnxExists}(${humanSize(dm.onnxBytes)}) " +
                        "tok=${dm.tokenizerExists}(${humanSize(dm.tokenizerBytes)}) anchors=${dm.anchorsCacheExists} loaded=${dm.isCurrentlyLoaded}"
                )
            }

            val repo = modelIntelligenceRepository
            val snapshot = if (repo != null) {
                repo.modelsSnapshot.value.ifEmpty {
                    runCatching { modelDiscoveryService?.syncAllCatalogs(includeRemoteProbe = false) }
                    repo.modelsSnapshot.value
                }
            } else emptyList()
            val pref = runCatching { settingsRepository?.routingPreference?.first() }.getOrNull()
                ?: RoutingPreferenceConfig()
            sb.appendLine("pref: mode=${pref.mode}, sem=${pref.semanticRouterEnabled}, ctx=${pref.contextAwareRoutingEnabled}(${pref.contextHistoryTurns}), effortAuto=${pref.effortControlByAuto}, minConf=${pref.semanticMinConfidence}, speculative=${pref.speculativeExecutionEnabled}")
            val openCircuits = faultManager?.openCircuitsSummary().orEmpty()
            if (openCircuits.isNotEmpty()) {
                sb.appendLine("openCircuits: ${openCircuits.joinToString(", ")}")
            }
            sb.appendLine("catalog=${snapshot.size} endpoints")

            val probes = listOf(
                "hi",
                "research deep architecture and benchmarks of MoE models with sources",
                "explain how TCP 3-way handshake works with a quick example",
                "bhai app bar bar crash ho rhi hai error fix karo"
            )
            probes.forEach { p ->
                val base = TaskAnalyzer.analyze(p, toolsAvailable = true, routingPreference = pref)
                val sem = if (pref.semanticRouterEnabled && semanticRouterEngine != null && !TaskAnalyzer.isFastGreetingBypass(p, emptyList(), emptyList())) {
                    runCatching { semanticRouterEngine.classify(p, null, pref) }.getOrNull()
                } else null
                val merged = TaskAnalyzer.mergeSemanticClassification(base, sem, pref)
                val decision = ModelScoringEngine.decide(
                    conversationId = "debug-probe-${p.hashCode()}",
                    taskProfile = merged,
                    candidates = snapshot,
                    preference = pref,
                    includeShadowPolicies = false,
                    effortTelemetry = faultManager?.effortTelemetrySnapshot().orEmpty(),
                    liveCircuitStateProvider = faultManager?.let { it::liveCircuitStatePair }
                )
                val sel = decision.selected
                sb.appendLine()
                sb.appendLine("Prompt: \"$p\"")
                sb.appendLine("  Merged: ${merged.category} · ${merged.complexity.label} · src=${merged.analysisSource} · tools=${merged.toolCallingRequired} · reason=${merged.reasoningRequired} · ${merged.analysisTimeMs}ms")
                if (sem != null) {
                    sb.appendLine("  Semantic: ${sem.category}/${sem.complexity} conf=${String.format(java.util.Locale.US, "%.2f", sem.confidence)} anchors=[${sem.matchedAnchorPreview}]")
                }
                sb.appendLine("  Selected: ${sel?.let { "${it.displayName} (${it.providerName}) eff=${it.recommendedEffort ?: "auto"} score=${String.format(java.util.Locale.US, "%.1f", it.totalScore)}" } ?: "NONE (${decision.summaryReason})"}")
                decision.fallbackQueue.take(2).forEachIndexed { idx, fb ->
                    sb.appendLine("  Runner#${idx + 2}: ${fb.displayName} (${fb.providerName}) eff=${fb.recommendedEffort ?: "auto"} score=${String.format(java.util.Locale.US, "%.1f", fb.totalScore)}")
                }
            }
            _autoRoutingCheckLog.value = sb.toString().trimEnd()
            _snapshot.value = collect()
        }
    }

    /**
     * Re-parses one file. The interesting part is the FAILURE text: it says
     * exactly where the header went wrong, which is what the user asked to
     * be able to see.
     */
    private fun report(file: File, registered: Boolean): FileReport {
        val size = humanSize(file.length())
        val projector = VisionProjector.isProjectorFile(file.name)
        return try {
            val info = GgufReader.parse(file)
            FileReport(
                name = file.name,
                detail = buildString {
                    append(size)
                    append(" • v").append(info.version)
                    append(" • ").append(info.architecture ?: "unknown arch")
                    info.quantization?.let { append(" • ").append(it) }
                    append(" • ").append(info.metadataKVCount).append(" metadata keys")
                    append(" • ctx ").append(info.contextLength ?: 0)
                    if (projector) append(" • vision projector")
                    if (registered) append(" • registered") else append(" • NOT registered")
                },
                suspect = false
            )
        } catch (t: Throwable) {
            FileReport(
                name = file.name,
                detail = "$size • HEADER PROBLEM: ${t.message ?: t::class.simpleName}"
                        + (if (registered) " • registered" else " • NOT registered"),
                suspect = true
            )
        }
    }

    /** Plain-text dump for the Copy report button. */
    fun reportText(data: DebugSnapshot): String = buildString {
        appendLine("Neuron AI debug report")
        appendLine("engine: ${data.engineVersion}")
        appendLine("native library: ${if (data.nativeLibraryLoaded) "loaded" else "NOT LOADED"}")
        appendLine("backends loaded: ${data.backends}")
        appendLine("gpu (vulkan): ${data.gpuAvailable}")
        appendLine("vision loaded: ${data.visionAvailable}")
        appendLine("ram: ${data.totalRamGb} total / ${data.freeRamGb} free")
        appendLine("models: ${data.registeredModels} registered, ${data.modelsOnDisk}, ${data.storageUsed}")
        appendLine()
        appendLine("Model files:")
        if (data.modelFiles.isEmpty()) appendLine("  (none)")
        data.modelFiles.forEach { appendLine("  ${it.name} — ${it.detail}") }
        appendLine()
        appendLine("llama.cpp log:")
        appendLine(if (data.logText.isBlank()) "  (empty)" else data.logText.trimEnd())
        data.connector?.let { connector ->
            appendLine()
            appendLine("Google connectors:")
            appendLine("  configured: ${connector.configured}")
            appendLine("  web client: ${connector.webClientId}")
            appendLine("  backend: ${connector.backendUrl}")
            appendLine("  signing SHA-1: ${connector.signingSha1 ?: "unavailable"}")
            appendLine("  last sign-in error: ${connector.lastSignInError ?: "none"}")
            appendLine("  last connect error: ${connector.lastConnectError ?: "none"}")
            appendLine("  last backend error: ${connector.lastBackendError ?: "none"}")
            if (connector.accounts.isEmpty()) appendLine("  accounts: (none)")
            connector.accounts.forEach { account ->
                appendLine(
                    "  account: ${account.email ?: account.id} — " +
                        account.services.joinToString(", ") { it.label }.ifBlank { "no service scope" }
                )
            }
            _health.value?.let { health ->
                appendLine("  backend probe: ${health.status} in ${health.latencyMs}ms — ${health.detail}")
            }
        }
        data.imageStats?.let { stats ->
            appendLine()
            appendLine("Card images: ${stats.summary}")
        }
        appendLine()
        appendLine("Reply spacing: chosen by the AI per reply (no user setting).")
        if (data.diagnosticEntries.isNotEmpty()) {
            appendLine()
            appendLine("Diagnostics log (newest last):")
            data.diagnosticEntries.takeLast(60).forEach { appendLine("  ${it.asLine()}") }
        }
        data.failedLoad?.let { failed ->
            appendLine()
            appendLine("FAILED LOAD (auto-diagnostics):")
            appendLine("  model: ${failed.displayName} (${failed.modelId})")
            appendLine("  reason: ${failed.reason}")
        }
        data.autoRouting?.let { ar ->
            appendLine()
            appendLine("Auto Routing & Semantic AI:")
            appendLine("  mode: ${ar.preference.mode} · semantic=${ar.preference.semanticRouterEnabled} (${ar.preference.semanticRouterModelId.id})")
            appendLine("  contextAware: ${ar.preference.contextAwareRoutingEnabled} (${ar.preference.contextHistoryTurns} turns) · effortAuto=${ar.preference.effortControlByAuto}")
            appendLine("  catalog endpoints: ${ar.catalogCount}")
            ar.semanticDiag?.let { sd ->
                appendLine("  semantic state: ${sd.status.state} · source=${sd.status.lastEngineSource} · vocab=${sd.vocabSizeLoaded ?: 0} · anchors=${sd.status.anchorCount} · cache=${sd.embeddingCacheSize} · overrides=${sd.status.overrideCount} · lastMs=${sd.status.lastLatencyMs}")
                if (!sd.lastLoadError.isNullOrBlank()) {
                    appendLine("  semantic error: ${sd.lastLoadError}")
                }
                sd.diskModels.forEach { dm ->
                    appendLine("  disk[${dm.modelId.id}]: onnx=${humanSize(dm.onnxBytes)} tok=${humanSize(dm.tokenizerBytes)} anchors=${dm.anchorsCacheExists} loaded=${dm.isCurrentlyLoaded}")
                }
            }
            if (ar.recentDecisions.isNotEmpty()) {
                appendLine("  recent decisions:")
                ar.recentDecisions.forEach { appendLine("    - $it") }
            }
            if (ar.recentRecoveries.isNotEmpty()) {
                appendLine("  recent recoveries/races:")
                ar.recentRecoveries.forEach { appendLine("    - $it") }
            }
        }
        _autoRoutingCheckLog.value?.let { probe ->
            appendLine()
            appendLine(probe)
        }
        data.contextSnapshot?.let { ctx ->
            appendLine()
            appendLine("Context Management Telemetry:")
            appendLine("  profile=${ctx.profile} · window=${ctx.modelWindowTokens} · reservedSysTools=${ctx.reservedSystemAndToolTokens} · usableHistory=${ctx.usableHistoryBudgetTokens}")
            appendLine("  used=${ctx.estimatedHistoryTokens} tok · candidates=${ctx.candidateCount} · kept=${ctx.keptCount} · dropped=${ctx.droppedCount} · checkpoints=${ctx.compactionCheckpointsUsed}")
            appendLine("  split: sys=${ctx.staticSystemTokens} · ckpt=${ctx.compactionTokens} · ws=${ctx.workspaceTokens} · mem=${ctx.memoryTokens} · rag=${ctx.ragTokens} · recall=${ctx.recallTokens} · chat=${ctx.recentChatTokens}")
            appendLine("  cacheHit=${ctx.cacheHit} · recallMs=${ctx.recallLatencyMs} · calibration=${String.format(java.util.Locale.US, "%.2fx", ctx.calibrationFactor)}")
        }
        val ce = data.codingEngine
        appendLine()
        appendLine("Coding Engine Telemetry (OpenCode + Cline + OpenHands):")
        appendLine("  mode=${ce.currentAgentMode} · planWrites=${ce.planWrites} · planShellAllowed=${ce.planGuardAllowed} · planShellBlocked=${ce.planGuardBlocked} · handoffs=${ce.planToActHandoffs}")
        appendLine("  context: staleDedup=${ce.staleReadDedupCommitted} (saved=${ce.staleReadBytesSaved}B) · spillover=${ce.spilloverEntriesLive} live (${ce.spilloverBytesLive}B), pageReads=${ce.spilloverPageReads} · precomputeHit/Miss=${ce.backgroundPrecomputeHits}/${ce.backgroundPrecomputeMisses} (avg=${ce.backgroundPrecomputeAvgMs}ms) · invariantRepairs=${ce.viewInvariantRepairs} · basicFallbacks=${ce.basicOverflowFallbacks}")
        appendLine("  execution: stuck(obs=${ce.sameActionObsCaught}, errNudge=${ce.actionErrorNudges}, errAbort=${ce.actionErrorAborts}, altCycle=${ce.alternatingCyclesCaught}, monologue=${ce.monologueLoopsCaught}) · argRepairs=${ce.toolInputRepairs} · recovery(transient=${ce.transientRetries}, maxTok=${ce.maxTokenRecoveries}, overflow=${ce.overflowRecoveries}, steer=${ce.userSteers}) · parallelBatches=${ce.parallelBatches} (lockWaits=${ce.serializedLockWaits}) · checkpointsSaved/Restored=${ce.checkpointsSaved}/${ce.checkpointsRestored}")
        appendLine("  codingCore: codeEdit(exact=${ce.codeEditExact}, fuzzy=${ce.codeEditFuzzy}, missHint=${ce.codeEditMissHint}) · multiPatch=${ce.multiFilePatchApplied}(${ce.multiFilePatchFiles}f) · nav(grep=${ce.codeGrepCalls}, glob=${ce.codeGlobCalls}, outline=${ce.codeOutlineCalls}) · blindOverwriteBlocked=${ce.blindOverwritesBlocked}")
        _codingEngineCheckLog.value?.let { probe ->
            appendLine()
            appendLine(probe)
        }
    }

    private fun gb(bytes: Long): String {
        val value = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return String.format("%.2f GB", value)
    }

    private fun humanSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        else -> "$bytes B"
    }
}

class DebugConsoleViewModelFactory(
    private val container: AppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        DebugConsoleViewModel(
            repository = container.localModelRepository,
            dispatchers = container.dispatchers,
            googleDiagnostics = container.googleConnectorDiagnostics,
            imageResolver = container.comparisonImageResolver,
            diagnostics = container.diagnostics,
            semanticRouterEngine = container.semanticRouterEngine,
            modelIntelligenceRepository = container.modelIntelligenceRepository,
            modelDiscoveryService = container.modelDiscoveryService,
            faultManager = container.faultManager,
            settingsRepository = container.settingsRepository,
            contextSnapshotProvider = { container.latestContextSnapshot.value }
        ) as T
}
