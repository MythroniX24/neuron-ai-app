package com.neuron.ai.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Debug console.
 *
 * Written because "Model file could not be loaded (corrupt or unsupported
 * GGUF)" told the user nothing: llama.cpp knows exactly why a load failed
 * (out of memory, unknown architecture, truncated file, a Vulkan device that
 * cannot allocate the buffer) and says so on its own logger, which we now
 * capture. This screen surfaces that log next to the device memory, the
 * build flags and the actual file on disk — and lets the whole thing be
 * copied into a bug report without logcat.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DebugConsoleScreen(
    container: AppContainer,
    onBack: () -> Unit,
    /** When the user arrives here right after a local-model load/runtime failure,
     *  the failed model id and a short human reason can be passed so the screen
     *  highlights the relevant section and pre-fills the copy-report affordance.
     *  Both nullable — pass null for a clean console open. */
    failedModelId: String? = null,
    reason: String? = null
) {
    val viewModel: DebugConsoleViewModel =
        viewModel(factory = DebugConsoleViewModelFactory(container))
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val health by viewModel.health.collectAsStateWithLifecycle()
    val autoRoutingCheckLog by viewModel.autoRoutingCheckLog.collectAsStateWithLifecycle()
    val codingEngineCheckLog by viewModel.codingEngineCheckLog.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }

    // When the user lands here right after a crash, wire the failed-load hint
    // into the ViewModel so the banner + copy-report affordance appear.
    LaunchedEffect(failedModelId, reason) {
        if (failedModelId != null && reason != null) {
            // Try to resolve a display name from the repository; if the model
            // was already unregistered we fall back to the raw id.
            val displayName = container.localModelRepository.models.value
                .firstOrNull { it.id == failedModelId }
                ?.displayName
                ?: failedModelId
            viewModel.setFailedLoadHint(failedModelId, displayName, reason)
        }
    }

    // Reading the native log and stat-ing model files touches disk, so it
    // must not run on the main thread.
    LaunchedEffect(Unit) { viewModel.refresh() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
    ) {
        TopAppBar(
            title = { Text("Debug console", style = MaterialTheme.typography.titleMedium) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            )
        )

        if (snapshot == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(Spacing.lg),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Collecting…", style = MaterialTheme.typography.bodyMedium)
            }
            return@Column
        }

        val data = snapshot ?: return@Column

        data.failedLoad?.let { failed ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = "Load failed after backends were ready",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Model \"${failed.displayName}\" could not run on this device. " +
                        "The llama.cpp log below shows exactly what happened — usually " +
                        "GPU offload failed and the CPU path was also unable to load the model.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
            }
        }

        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg)
                .screenContentEntrance()
        ) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = Spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                viewModel.refreshNow()
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy
                ) { Text("Refresh") }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                withContext(Dispatchers.IO) { viewModel.clearLog() }
                                viewModel.refreshNow()
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy
                ) { Text("Clear log") }
                val copyLabel = data.failedLoad?.let {
                    "Copy failed-load report"
                } ?: "Copy report"
                OutlinedButton(
                    onClick = { clipboard.setText(AnnotatedString(viewModel.reportText(data))) },
                    colors = ButtonDefaults.outlinedButtonColors()
                ) { Text(copyLabel) }
                OutlinedButton(
                    onClick = { viewModel.runAutoRoutingSelfTest() },
                    enabled = !busy
                ) { Text("Test Auto Routing") }
                OutlinedButton(
                    onClick = { viewModel.runCodingEngineSelfTest() },
                    enabled = !busy
                ) { Text("Test Coding Engine") }
            }

            SectionTitle("Coding Engine (Context · Execution · Plan/Act)")
            val ce = data.codingEngine
            KeyValue("Agent mode", ce.currentAgentMode.name)
            KeyValue("Stale-read dedup", "${ce.staleReadDedupCommitted} committed (${humanSizeUi(ce.staleReadBytesSaved)} saved)")
            KeyValue("Spillover cache", "${ce.spilloverEntriesLive} live (${humanSizeUi(ce.spilloverBytesLive)}) · ${ce.spilloverPageReads} page reads")
            KeyValue("Precompute hits / misses", "${ce.backgroundPrecomputeHits} / ${ce.backgroundPrecomputeMisses} (avg ${ce.backgroundPrecomputeAvgMs} ms)")
            KeyValue("View invariant repairs / Fallbacks", "${ce.viewInvariantRepairs} / ${ce.basicOverflowFallbacks}")
            KeyValue(
                "Stuck detector",
                "obs=${ce.sameActionObsCaught} · nudge=${ce.actionErrorNudges} · abort=${ce.actionErrorAborts} · cycle=${ce.alternatingCyclesCaught} · mono=${ce.monologueLoopsCaught}"
            )
            KeyValue("Tool arg repairs", ce.toolInputRepairs.toString())
            KeyValue(
                "Provider recoveries",
                "transient=${ce.transientRetries} · maxTok=${ce.maxTokenRecoveries} · overflow=${ce.overflowRecoveries} · steer=${ce.userSteers}"
            )
            KeyValue("Parallel batches / Lock waits", "${ce.parallelBatches} / ${ce.serializedLockWaits}")
            KeyValue("Turn checkpoints (saved / restored)", "${ce.checkpointsSaved} / ${ce.checkpointsRestored}")
            KeyValue(
                "Plan mode guard",
                "writes=${ce.planWrites} · shell allowed=${ce.planGuardAllowed} · blocked=${ce.planGuardBlocked} · handoffs=${ce.planToActHandoffs}"
            )
            KeyValue(
                "Code edit / patch",
                "exact=${ce.codeEditExact} · fuzzy=${ce.codeEditFuzzy} · missHint=${ce.codeEditMissHint} · multiPatch=${ce.multiFilePatchApplied}(${ce.multiFilePatchFiles}f)"
            )
            KeyValue(
                "Code nav & guard",
                "grep=${ce.codeGrepCalls} · glob=${ce.codeGlobCalls} · outline=${ce.codeOutlineCalls} · blindBlocked=${ce.blindOverwritesBlocked}"
            )
            codingEngineCheckLog?.let { probeText ->
                Text(
                    text = probeText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(vertical = Spacing.xs)
                )
            }

            SectionTitle("Auto Routing & Semantic AI")
            data.autoRouting?.let { ar ->
                KeyValue("Routing mode", ar.preference.mode.displayName)
                KeyValue("Selected AI router", "${ar.preference.semanticRouterModelId.id} (${if (ar.preference.semanticRouterEnabled) "on" else "off"})")
                KeyValue("Context-aware routing", "${yesNo(ar.preference.contextAwareRoutingEnabled)} (${ar.preference.contextHistoryTurns} turns)")
                KeyValue("Catalog endpoints", ar.catalogCount.toString())
                ar.semanticDiag?.let { sd ->
                    KeyValue("ONNX / Engine state", sd.status.state.name)
                    KeyValue("Last engine source", "${sd.status.lastEngineSource} (${sd.status.lastLatencyMs} ms)")
                    KeyValue("Vocab / Anchors", "${sd.vocabSizeLoaded ?: 0} tokens · ${sd.status.anchorCount} anchors")
                    if (!sd.lastLoadError.isNullOrBlank()) {
                        Text(
                            text = "Load error: ${sd.lastLoadError}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    sd.diskModels.forEach { dm ->
                        val tag = if (dm.isCurrentlyLoaded) "LOADED" else if (dm.onnxExists && dm.tokenizerExists) "ON DISK" else "NOT DOWNLOADED"
                        KeyValue(
                            dm.modelId.displayName,
                            "$tag (${dm.onnxBytes / (1024 * 1024)} MB / ${dm.tokenizerBytes / (1024 * 1024)} MB)"
                        )
                    }
                }
                if (ar.recentDecisions.isNotEmpty()) {
                    Text(
                        text = "Recent decisions:\n" + ar.recentDecisions.joinToString("\n") { "• $it" },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = Spacing.xs)
                    )
                }
                autoRoutingCheckLog?.let { probeText ->
                    Text(
                        text = probeText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = Spacing.xs)
                    )
                }
            } ?: Text(
                text = "Auto Routing diagnostics unavailable.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SectionTitle("Engine")
            KeyValue("Native library", if (data.nativeLibraryLoaded) "loaded" else "NOT LOADED")
            KeyValue("Build", data.engineVersion)
            KeyValue("Backends loaded", data.backends)
            if (data.backends.startsWith("NONE")) {
                Text(
                    text = "ggml found no compute backend — every model will fail with " +
                        "\"no backends are loaded\". This is an installation problem, not a " +
                        "bad model file. Reinstalling the APK normally fixes it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            KeyValue("GPU (Vulkan)", yesNo(data.gpuAvailable))
            KeyValue("Vision projector loaded", yesNo(data.visionAvailable))
            KeyValue("Registered models", data.registeredModels.toString())
            if (data.registeredModels == 0) {
                Text(
                    text = "No model is registered — nothing can be loaded until a download finishes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            SectionTitle("Device")
            KeyValue("Total RAM", data.totalRamGb)
            KeyValue("Free RAM", data.freeRamGb)
            KeyValue("Models on disk", data.modelsOnDisk)
            KeyValue("Storage used", data.storageUsed)

            // ---- Google connectors: why a connect attempt fails ----------------
            SectionTitle("Google connectors")
            data.connector?.let { connector ->
                KeyValue("Configured", yesNo(connector.configured))
                KeyValue("Web client", connector.webClientId)
                KeyValue("Backend", connector.backendUrl)
                KeyValue("Signing SHA-1", connector.signingSha1 ?: "unavailable")
                KeyValue("Accounts", connector.accounts.size.toString())
                connector.accounts.forEach { account ->
                    Text(
                        text = "• ${account.email ?: account.id} — " +
                            account.services.joinToString(", ") { it.label }
                                .ifBlank { "no service scope" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                connector.lastSignInError?.let { error ->
                    Text(
                        text = "Last sign-in error: $error",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    text = "Google matches the Android OAuth client by package name + " +
                        "signing certificate. Code 10 (DEVELOPER_ERROR) means the SHA-1 " +
                        "above is not registered for this package — a CI-built debug APK " +
                        "has a different key from a local build.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { viewModel.probeBackend() },
                    modifier = Modifier.padding(top = Spacing.xs)
                ) { Text("Test connector backend") }
                health?.let { result ->
                    KeyValue(
                        "Backend probe",
                        (if (result.ok) "OK" else "FAILED") +
                            " ${result.status} in ${result.latencyMs}ms"
                    )
                    Text(
                        text = result.detail.take(300),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result.ok) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.error
                    )
                }
            } ?: Text(
                text = "Connector diagnostics unavailable in this build.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // ---- Card images: why a picture shows the placeholder -------------
            SectionTitle("Card images")
            data.imageStats?.let { stats ->
                KeyValue("Lookups", stats.lookups.toString())
                KeyValue("Resolved", stats.resolved.toString())
                KeyValue("No image found", stats.misses.toString())
                KeyValue("Lookup failed", stats.failures.toString())
                Text(
                    text = "A phrase resolves through progressively simpler variants; " +
                        "\"no image found\" is a real empty result, \"lookup failed\" is " +
                        "a network/HTTP problem.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } ?: Text(
                text = "Image resolver unavailable in this build.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // ---- Reply spacing: AI-controlled, per reply ----------------------
            SectionTitle("Reply spacing")
            Text(
                text = "Line spacing, list spacing and the gap between paragraphs are " +
                    "chosen by the AI for every reply (ui.reply_spacing) and stored on " +
                    "that message. There is no user-facing spacing setting, so a reply " +
                    "never inherits a global choice.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SectionTitle("Model files")
            if (data.modelFiles.isEmpty()) {
                Text(
                    text = "No .gguf files in the models directory.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                data.modelFiles.forEach { file ->
                    Column(modifier = Modifier.padding(vertical = Spacing.xs)) {
                        Text(
                            text = file.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = file.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (file.suspect) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            SectionTitle("Diagnostics log")
            Text(
                text = if (data.diagnosticEntries.isEmpty()) {
                    "(empty — no connector or image activity yet)"
                } else {
                    data.diagnosticEntries.takeLast(60).joinToString("\n") { it.asLine() }
                },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = Spacing.sm)
            )

            SectionTitle("llama.cpp log")
            Text(
                text = if (data.logText.isBlank()) "(empty — nothing logged yet)" else data.logText.trimEnd(),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = Spacing.lg)
            )
        }
    }
}

private fun yesNo(value: Boolean): String = if (value) "yes" else "no"

private fun humanSizeUi(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun SectionTitle(text: String) {
    Column {
        HorizontalDivider(modifier = Modifier.padding(top = Spacing.lg, bottom = Spacing.sm))
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun KeyValue(key: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = key,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.9f)
        )
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.3f)
        )
    }
}