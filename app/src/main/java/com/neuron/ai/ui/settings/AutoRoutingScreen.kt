package com.neuron.ai.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AltRoute
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.core.intelligence.SemanticEngineState
import com.neuron.ai.core.intelligence.SemanticRouterModelId
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.components.staggeredEntrance
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AutoRoutingScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: AutoRoutingViewModel =
        viewModel(factory = AutoRoutingViewModelFactory(container))

    val pref by viewModel.routingPreference.collectAsStateWithLifecycle()
    val status by viewModel.semanticStatus.collectAsStateWithLifecycle()
    val actionMsg by viewModel.actionMessage.collectAsStateWithLifecycle()
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()
    val isTesting by viewModel.isTesting.collectAsStateWithLifecycle()

    var testPrompt by remember { mutableStateOf("bhai app bar bar crash ho rhi hai fix karo") }
    var simulateCtx by remember { mutableStateOf(true) }

    val isDark = com.neuron.ai.ui.theme.LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "Auto Routing",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
        )

        AnimatedVisibility(visible = !actionMsg.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(
                    text = actionMsg.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Live Semantic Engine Status
            item {
                RoutingCard(
                    title = "Semantic Router Engine",
                    modifier = Modifier.staggeredEntrance(0)
                ) {
                    val badgeColor = when (status.state) {
                        SemanticEngineState.READY_ONNX -> Color(0xFF10B981)
                        SemanticEngineState.DOWNLOADING -> MaterialTheme.colorScheme.primary
                        SemanticEngineState.DOWNLOADED_IDLE -> Color(0xFF3B82F6)
                        SemanticEngineState.FALLBACK_SUBWORD -> Color(0xFFF59E0B)
                        SemanticEngineState.ERROR -> MaterialTheme.colorScheme.error
                    }
                    val stateLabel = when (status.state) {
                        SemanticEngineState.READY_ONNX -> "ONNX Active"
                        SemanticEngineState.DOWNLOADING -> "Downloading"
                        SemanticEngineState.DOWNLOADED_IDLE -> "Downloaded"
                        SemanticEngineState.FALLBACK_SUBWORD -> "Subword Fallback"
                        SemanticEngineState.ERROR -> "Error"
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = badgeColor.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = stateLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = badgeColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${status.lastEngineSource} · ${status.lastLatencyMs} ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (status.state == SemanticEngineState.DOWNLOADING) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { status.progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${status.downloadStage} (${formatMb(status.downloadedBytes)} / ${formatMb(status.totalBytes)})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (!status.errorMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = status.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    RoutingSwitchRow(
                        label = "Enable AI Semantic Router",
                        checked = pref.semanticRouterEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updatePreference { it.copy(semanticRouterEnabled = enabled) }
                        }
                    )
                }
            }

            // 2. Select / Download Semantic ONNX Routing Models
            item {
                RoutingCard(
                    title = "Routing AI Models",
                    modifier = Modifier.staggeredEntrance(1)
                ) {
                    SemanticRouterModelId.entries.forEachIndexed { idx, model ->
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 8.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                        }
                        val isSelected = pref.semanticRouterModelId == model
                        val isDownloaded = !model.isDownloadableOnnx || model in status.downloadedModels
                        val isDownloadingThis = status.state == SemanticEngineState.DOWNLOADING && status.selectedModel == model

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = model.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                            )
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                                        ) {
                                            Text(
                                                text = model.shortBadge,
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = model.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }

                                Spacer(Modifier.width(8.dp))

                                when {
                                    isDownloadingThis -> {
                                        Text(
                                            text = "${(status.progressFraction * 100).toInt()}%",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    isSelected && isDownloaded -> {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color(0xFF10B981).copy(alpha = 0.14f)
                                        ) {
                                            Text(
                                                text = "Active",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = Color(0xFF10B981),
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                        if (model.isDownloadableOnnx) {
                                            IconButton(
                                                onClick = { viewModel.deleteModel(model) },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    Icons.Outlined.DeleteOutline,
                                                    contentDescription = "Delete",
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    isDownloaded -> {
                                        OutlinedButton(
                                            onClick = { viewModel.selectOrDownloadModel(model) },
                                            enabled = status.state != SemanticEngineState.DOWNLOADING
                                        ) {
                                            Text("Use", style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (model.isDownloadableOnnx) {
                                            IconButton(
                                                onClick = { viewModel.deleteModel(model) },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    Icons.Outlined.DeleteOutline,
                                                    contentDescription = "Delete",
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    else -> {
                                        Button(
                                            onClick = { viewModel.downloadModel(model) },
                                            enabled = status.state != SemanticEngineState.DOWNLOADING
                                        ) {
                                            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(formatMb(model.approxSizeBytes), style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Context-Aware Routing Controls
            item {
                RoutingCard(
                    title = "Context-Aware Routing",
                    modifier = Modifier.staggeredEntrance(2)
                ) {
                    RoutingSwitchRow(
                        label = "Route using conversation context",
                        checked = pref.contextAwareRoutingEnabled,
                        onCheckedChange = { v -> viewModel.updatePreference { it.copy(contextAwareRoutingEnabled = v) } }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    RoutingSwitchRow(
                        label = "Semantic memory & history search",
                        checked = pref.semanticMemorySearchEnabled,
                        onCheckedChange = { v -> viewModel.updatePreference { it.copy(semanticMemorySearchEnabled = v) } }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    RoutingSwitchRow(
                        label = "Auto thinking / effort selection",
                        checked = pref.effortControlByAuto,
                        onCheckedChange = { v -> viewModel.updatePreference { it.copy(effortControlByAuto = v) } }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Text(
                        text = "Context history window (turns)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(2, 4, 6, 10).forEach { turns ->
                            FilterChip(
                                selected = pref.contextHistoryTurns == turns,
                                onClick = { viewModel.updatePreference { it.copy(contextHistoryTurns = turns) } },
                                label = { Text("$turns turns", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }

            // 4. Routing Mode
            item {
                RoutingCard(
                    title = "Routing Mode",
                    modifier = Modifier.staggeredEntrance(3)
                ) {
                    RoutingMode.entries.forEachIndexed { idx, mode ->
                        val active = pref.mode == mode
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.updatePreference { it.copy(mode = mode) } }
                                .padding(vertical = 9.dp, horizontal = 4.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.displayName,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                )
                                Text(
                                    text = mode.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (active) {
                                Icon(
                                    Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 5. Execution, Cost & Semantic Confidence
            item {
                RoutingCard(
                    title = "Execution & Cost Limits",
                    modifier = Modifier.staggeredEntrance(4)
                ) {
                    RoutingSwitchRow(
                        label = "Show routing steps in chat",
                        checked = pref.showTransparentStatus,
                        onCheckedChange = { v -> viewModel.updatePreference { it.copy(showTransparentStatus = v) } }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    RoutingSwitchRow(
                        label = "Multi-model decomposition",
                        checked = pref.multiModelOrchestrationEnabled,
                        onCheckedChange = { v -> viewModel.updatePreference { it.copy(multiModelOrchestrationEnabled = v) } }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    RoutingSwitchRow(
                        label = "Parallel speculative race",
                        checked = pref.speculativeExecutionEnabled,
                        onCheckedChange = { v -> viewModel.updatePreference { it.copy(speculativeExecutionEnabled = v) } }
                    )

                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Text("Cost cap", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf<Double?>(null, 0.0, 0.5, 2.0, 5.0).forEach { cap ->
                            FilterChip(
                                selected = pref.maxCostPer1MTokensUsd == cap,
                                onClick = { viewModel.updatePreference { it.copy(maxCostPer1MTokensUsd = cap) } },
                                label = {
                                    Text(
                                        when (cap) {
                                            null -> "Any Cost"
                                            0.0 -> "Free Only"
                                            else -> "≤ $$cap/1M"
                                        },
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            )
                        }
                    }

                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Text("Semantic confidence gate", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(0.35 to "Loose", 0.42 to "Balanced", 0.55 to "Strict", 0.68 to "High").forEach { (th, label) ->
                            FilterChip(
                                selected = kotlin.math.abs(pref.semanticMinConfidence - th) < 0.02,
                                onClick = { viewModel.updatePreference { it.copy(semanticMinConfidence = th) } },
                                label = { Text("$label (${String.format(Locale.US, "%.2f", th)})", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    if (status.overrideCount > 0) {
                        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        OutlinedButton(
                            onClick = { viewModel.clearLearnedOverrides() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Reset learned personal overrides (${status.overrideCount})",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

            // 6. Live Route Tester (Zero API Tokens)
            item {
                RoutingCard(
                    title = "Live Route Tester (0 Tokens)",
                    modifier = Modifier.staggeredEntrance(5)
                ) {
                    OutlinedTextField(
                        value = testPrompt,
                        onValueChange = { testPrompt = it },
                        label = { Text("Sample prompt") },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(
                            checked = simulateCtx,
                            onCheckedChange = { simulateCtx = it }
                        )
                        Text(
                            text = "Simulate active coding error context",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { viewModel.testRoute(testPrompt, simulateCtx) },
                            enabled = !isTesting && testPrompt.isNotBlank()
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Test", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    testResult?.let { res ->
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val dec = res.decision
                                val sel = dec.selected
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Outlined.AltRoute, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (sel != null) "${sel.displayName} (${sel.providerName})" else "No eligible model",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                val effort = sel?.recommendedEffort?.let { " · effort: $it" }.orEmpty()
                                Text(
                                    text = "${dec.taskProfile.category.name} · ${dec.taskProfile.complexity.label}$effort · ${res.totalTestMs}ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Engine: ${dec.taskProfile.analysisSource} · Ctx weight: ${(res.contextWeightUsed * 100).toInt()}%" +
                                        (dec.taskProfile.semanticConfidence?.let { " · Conf: ${(it * 100).toInt()}%" } ?: ""),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                res.matchedAnchorPreview?.let { anchor ->
                                    Text(
                                        text = "Anchor: $anchor",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun RoutingCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun RoutingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        NeuronAnimatedSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

private fun formatMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
