package com.neuron.ai.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.CircuitState
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.components.staggeredEntrance
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class IntelligenceTab(val label: String) {
    ROUTER("Router"),
    MODELS("Models"),
    HEALTH("Health"),
    BENCH_LAB("Bench Lab"),
    LOGS("Logs")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ModelIntelligenceScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: ModelIntelligenceViewModel =
        viewModel(factory = ModelIntelligenceViewModelFactory(container))

    val models by viewModel.models.collectAsStateWithLifecycle()
    val providerHealth by viewModel.providerHealth.collectAsStateWithLifecycle()
    val modelHealth by viewModel.modelHealth.collectAsStateWithLifecycle()
    val benchmarkRuns by viewModel.benchmarkRuns.collectAsStateWithLifecycle()
    val decisions by viewModel.routingDecisionRows.collectAsStateWithLifecycle()
    val recoveries by viewModel.recoveryEvents.collectAsStateWithLifecycle()
    val labStatus by viewModel.labStatus.collectAsStateWithLifecycle()
    val pref by viewModel.routingPreference.collectAsStateWithLifecycle()
    val providerConfigs by viewModel.providerConfigs.collectAsStateWithLifecycle()
    val syncMsg by viewModel.syncMessage.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val routerReport by viewModel.routerReport.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableStateOf(IntelligenceTab.ROUTER) }
    var searchQuery by remember { mutableStateOf("") }
    var modelFilter by remember { mutableStateOf("All") }
    var compareIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var showAaKeyDialog by remember { mutableStateOf(false) }

    val isDark = com.neuron.ai.ui.theme.LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer

    val measuredCount = remember(models) { models.count { it.capabilityScores.isNotEmpty() } }
    val enabledProvCount = remember(providerConfigs) { providerConfigs.count { it.enabled } }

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
                    text = "Model Intelligence",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                IconButton(onClick = { viewModel.syncCatalogs() }, enabled = !isBusy) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Sync")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
        )

        // Compact 3-KPI strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .staggeredEntrance(0),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            KpiChip(label = "Models", value = "${models.size}", modifier = Modifier.weight(1f))
            KpiChip(label = "Benchmarked", value = "$measuredCount", modifier = Modifier.weight(1f))
            KpiChip(label = "Providers", value = "$enabledProvCount/${providerConfigs.size}", modifier = Modifier.weight(1f))
        }

        Spacer(Modifier.height(8.dp))

        // Clean segmented tab bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .staggeredEntrance(1),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IntelligenceTab.entries.forEach { tab ->
                FilterChip(
                    selected = selectedTab == tab,
                    onClick = { selectedTab = tab },
                    label = { Text(tab.label, style = MaterialTheme.typography.labelMedium) }
                )
            }
        }

        AnimatedVisibility(visible = !syncMsg.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(
                    text = syncMsg.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        androidx.compose.animation.AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)) togetherWith
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))
            },
            label = "intelTabContent",
            modifier = Modifier.weight(1f).screenContentEntrance()
        ) { activeIntelTab ->
        when (activeIntelTab) {
            IntelligenceTab.ROUTER -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        CleanCard("Routing Mode") {
                            RoutingMode.entries.forEachIndexed { idx, mode ->
                                val active = pref.mode == mode
                                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.updateRoutingPreference { it.copy(mode = mode) } }
                                        .padding(vertical = 10.dp, horizontal = 4.dp)
                                ) {
                                    Text(
                                        mode.displayName,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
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

                    item {
                        CleanCard("Execution & Cost") {
                            CleanSwitchRow(
                                label = "Routing status steps",
                                checked = pref.showTransparentStatus,
                                onCheckedChange = { v -> viewModel.updateRoutingPreference { it.copy(showTransparentStatus = v) } }
                            )
                            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            CleanSwitchRow(
                                label = "Multi-model decomposition",
                                checked = pref.multiModelOrchestrationEnabled,
                                onCheckedChange = { v -> viewModel.updateRoutingPreference { it.copy(multiModelOrchestrationEnabled = v) } }
                            )
                            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            CleanSwitchRow(
                                label = "Parallel speculative race",
                                checked = pref.speculativeExecutionEnabled,
                                onCheckedChange = { v -> viewModel.updateRoutingPreference { it.copy(speculativeExecutionEnabled = v) } }
                            )
                            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf<Double?>(null, 0.0, 0.5, 2.0, 5.0).forEach { cap ->
                                    FilterChip(
                                        selected = pref.maxCostPer1MTokensUsd == cap,
                                        onClick = { viewModel.updateRoutingPreference { it.copy(maxCostPer1MTokensUsd = cap) } },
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
                        }
                    }

                    item {
                        CleanCard("Data & Benchmarks") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.syncCatalogs() },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f)
                                ) { Text("Sync All") }
                                OutlinedButton(
                                    onClick = { viewModel.collectExternalBenchmarks() },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f)
                                ) { Text("Fetch Scores") }
                            }
                            Spacer(Modifier.height(6.dp))
                            TextButton(
                                onClick = { showAaKeyDialog = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (viewModel.hasArtificialAnalysisKey()) "Artificial Analysis Key: Saved"
                                    else "Artificial Analysis Key (Optional)",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }

            IntelligenceTab.MODELS -> {
                val filteredModels = remember(models, searchQuery, modelFilter) {
                    val q = searchQuery.trim()
                    models.filter { m ->
                        val qOk = q.isBlank() ||
                            m.identity.displayName.contains(q, true) ||
                            m.endpoint.remoteModelId.contains(q, true) ||
                            m.endpoint.providerName.contains(q, true)
                        val fOk = when (modelFilter) {
                            "Local" -> m.identity.isLocal
                            "Vision" -> m.endpoint.technical.supportsVision
                            "Tools" -> m.endpoint.technical.supportsTools
                            "Reasoning" -> m.endpoint.technical.supportsReasoning
                            else -> true
                        }
                        qOk && fOk
                    }
                }
                val comparedModels = remember(models, compareIds) {
                    models.filter { it.endpoint.id in compareIds }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search models…") },
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Outlined.Close, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("All", "Vision", "Tools", "Reasoning", "Local").forEach { f ->
                                FilterChip(
                                    selected = modelFilter == f,
                                    onClick = { modelFilter = f },
                                    label = { Text(f, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }

                    if (comparedModels.size >= 2) {
                        item(key = "model-comparison-card") {
                            ModelComparisonCard(models = comparedModels, onClear = { compareIds = emptyList() })
                        }
                    }

                    items(filteredModels, key = { it.endpoint.id }, contentType = { "model_card" }) { rec ->
                        val inCompare = rec.endpoint.id in compareIds
                        ModelProfileCard(
                            record = rec,
                            isComparing = inCompare,
                            onToggleCompare = {
                                compareIds = if (inCompare) {
                                    compareIds - rec.endpoint.id
                                } else {
                                    (compareIds + rec.endpoint.id).takeLast(3)
                                }
                            }
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }

            IntelligenceTab.HEALTH -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Providers (${providerConfigs.size})",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            OutlinedButton(onClick = { viewModel.runHealthCheck() }, enabled = !isBusy) {
                                Text("Check All", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    items(providerConfigs, key = { it.id }, contentType = { "provider_health" }) { cfg ->
                        val h = providerHealth.firstOrNull { it.providerId == cfg.id }
                        val st = h?.state ?: if (cfg.enabled) "HEALTHY" else "DISABLED"
                        val cb = h?.circuitState ?: CircuitState.CLOSED.name
                        val lat = h?.avgLatencyMs?.let { "${it.toInt()}ms" } ?: "—"
                        val sr = h?.successRate?.let { "${(it * 100).toInt()}%" } ?: "—"

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(statusColor(st))
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(cfg.displayName, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "$cb · $lat · $sr ok",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    NeuronAnimatedSwitch(
                                        checked = cfg.enabled,
                                        onCheckedChange = { viewModel.toggleProviderEnabled(cfg.id, it) }
                                    )
                                }
                                if (!h?.lastErrorSummary.isNullOrBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        h?.lastErrorSummary.orEmpty(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (cb != CircuitState.CLOSED.name || (h?.consecutiveFailures ?: 0) > 0) {
                                    Spacer(Modifier.height(6.dp))
                                    TextButton(onClick = { viewModel.resetBreaker(cfg.id) }) {
                                        Text("Reset Breaker", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }

                    if (modelHealth.isNotEmpty()) {
                        item(key = "header-models-telemetry") {
                            Text(
                                "Models Telemetry",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        items(modelHealth, key = { it.targetKey }, contentType = { "model_health" }) { mh ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(statusColor(mh.state))
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(mh.modelId, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val ttft = mh.avgTtftMs?.let { "TTFT ${it.toInt()}ms · " } ?: ""
                                        val lat = mh.avgLatencyMs?.let { "${it.toInt()}ms" } ?: "—"
                                        Text(
                                            "${mh.circuitState} · $ttft$lat",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (mh.circuitState != CircuitState.CLOSED.name) {
                                        TextButton(onClick = { viewModel.resetBreaker(mh.providerId, mh.modelId) }) {
                                            Text("Reset", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }

            IntelligenceTab.BENCH_LAB -> {
                var selectedModelKeys by remember(models) {
                    mutableStateOf(models.filter { it.endpoint.enabled && it.endpoint.isAvailable }.take(2).map { it.endpoint.id }.toSet())
                }
                var selectedCats by remember {
                    mutableStateOf(
                        setOf(
                            CapabilityCategory.CODING,
                            CapabilityCategory.MATHEMATICS,
                            CapabilityCategory.LOGICAL_REASONING,
                            CapabilityCategory.STRUCTURED_OUTPUT
                        )
                    )
                }
                val concurrency by remember { mutableIntStateOf(2) }
                val budgetLimit by remember { mutableStateOf(0.50) }

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        CleanCard("Benchmark Lab") {
                            if (labStatus.isRunning) {
                                val pct = if (labStatus.totalCases > 0) {
                                    labStatus.completedCases.toFloat() / labStatus.totalCases.toFloat()
                                } else 0f
                                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "${labStatus.completedCases}/${labStatus.totalCases} · ${labStatus.passedCases} passed",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(onClick = { viewModel.cancelBenchmark() }, modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Stop")
                                }
                            } else {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf(
                                        CapabilityCategory.CODING,
                                        CapabilityCategory.MATHEMATICS,
                                        CapabilityCategory.LOGICAL_REASONING,
                                        CapabilityCategory.INSTRUCTION_FOLLOWING,
                                        CapabilityCategory.STRUCTURED_OUTPUT,
                                        CapabilityCategory.TOOL_CALLING,
                                        CapabilityCategory.DATA_ANALYSIS,
                                        CapabilityCategory.LONG_CONTEXT,
                                        CapabilityCategory.MULTILINGUAL
                                    ).forEach { cat ->
                                        val on = cat in selectedCats
                                        FilterChip(
                                            selected = on,
                                            onClick = { selectedCats = if (on) selectedCats - cat else selectedCats + cat },
                                            label = { Text(cat.displayName, style = MaterialTheme.typography.labelSmall) }
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                models.filter { it.endpoint.enabled && it.endpoint.isAvailable }.take(8).forEach { rec ->
                                    val checked = rec.endpoint.id in selectedModelKeys
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectedModelKeys = if (checked) selectedModelKeys - rec.endpoint.id else selectedModelKeys + rec.endpoint.id
                                            }
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = {
                                                selectedModelKeys = if (it) selectedModelKeys + rec.endpoint.id else selectedModelKeys - rec.endpoint.id
                                            }
                                        )
                                        Text(
                                            "${rec.identity.displayName} · ${rec.endpoint.providerName}",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = {
                                        val targets = models.filter { it.endpoint.id in selectedModelKeys }
                                            .map { it.endpoint.providerId to it.endpoint.remoteModelId }
                                        viewModel.startBenchmark(targets, selectedCats, concurrency, budgetLimit)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Run Suite")
                                }
                            }
                        }
                    }

                    items(benchmarkRuns, key = { it.id }) { run ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(12.dp)
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(run.title, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold))
                                    Text(
                                        "${run.status} · ${run.passedCases}/${run.completedCases} passed",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    "$${String.format(Locale.US, "%.3f", run.totalCostUsd)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }

            IntelligenceTab.LOGS -> {
                var showRecoveryOnly by remember { mutableStateOf(false) }

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        routerReport?.let { rep ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KpiChip("Accuracy", "${(rep.routingAccuracyRate * 100).toInt()}%", Modifier.weight(1f))
                                KpiChip("Route Time", "${rep.avgRoutingLatencyMs.toInt()}ms", Modifier.weight(1f))
                                KpiChip("Fallback", "${(rep.fallbackRate * 100).toInt()}%", Modifier.weight(1f))
                            }
                        }
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !showRecoveryOnly,
                                onClick = { showRecoveryOnly = false },
                                label = { Text("Routing (${decisions.size})") }
                            )
                            FilterChip(
                                selected = showRecoveryOnly,
                                onClick = { showRecoveryOnly = true },
                                label = { Text("Recovery (${recoveries.size})") }
                            )
                        }
                    }

                    if (!showRecoveryOnly) {
                        items(decisions, key = { it.decisionId }) { d ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(
                                            d.selectedModelId ?: "No Match",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            formatTs(d.timestampEpochMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        "${d.routingMode} · L${d.complexityLevel} ${d.taskCategory} · ${d.orchestrationLatencyMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    } else {
                        items(recoveries, key = { it.id }, contentType = { "recovery_row" }) { ev ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(
                                        "${ev.fromModelId} → ${ev.toModelId ?: "stop"} (${ev.actionTaken})",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${ev.errorCategory} · ${ev.recoveryDurationMs}ms · ${ev.detail}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
        }
    }

    if (showAaKeyDialog) {
        var keyDraft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAaKeyDialog = false },
            title = { Text("Artificial Analysis API Key") },
            text = {
                OutlinedTextField(
                    value = keyDraft,
                    onValueChange = { keyDraft = it },
                    label = { Text("API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setArtificialAnalysisApiKey(keyDraft)
                    showAaKeyDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAaKeyDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun KpiChip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(value, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary))
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CleanCard(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun CleanSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        NeuronAnimatedSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelProfileCard(
    record: EnrichedModelRecord,
    isComparing: Boolean,
    onToggleCompare: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val ep = record.endpoint
    val tech = ep.technical

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (isComparing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(record.identity.displayName, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        ep.providerName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onToggleCompare) {
                    Icon(Icons.Outlined.CompareArrows, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isComparing) "Added" else "Compare", style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                tech.contextWindowTokens?.let { BadgeChip("${it / 1000}k") }
                if (tech.supportsVision) BadgeChip("Vision")
                if (tech.supportsTools) BadgeChip("Tools")
                if (tech.supportsReasoning) BadgeChip("Reasoning")
                record.capabilityScores[CapabilityCategory.GENERAL_INTELLIGENCE]?.score?.let {
                    BadgeChip("Score ${it.toInt()}")
                }
                if (ep.pricingInputPer1M != null) {
                    BadgeChip(if (ep.pricingInputPer1M == 0.0) "Free" else "$${String.format(Locale.US, "%.2f", ep.pricingInputPer1M)}/1M")
                } else if (record.identity.isLocal) {
                    BadgeChip("Local")
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(Modifier.padding(top = 8.dp)) {
                    HorizontalDivider(Modifier.padding(bottom = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    if (record.capabilityScores.isEmpty()) {
                        Text(
                            "Scores: UNKNOWN",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            record.capabilityScores.values.take(6).forEach { cs ->
                                val sTxt = cs.score?.let { "${it.toInt()}" } ?: "?"
                                Text(
                                    "${cs.category.displayName}: $sTxt",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                    val rt = record.runtimeMetrics
                    if (rt.totalRequests > 0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${rt.successfulRequests}/${rt.totalRequests} ok · ${rt.avgLatencyMs?.toInt() ?: 0}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelComparisonCard(
    models: List<EnrichedModelRecord>,
    onClear: () -> Unit
) {
    CleanCard("Comparison (${models.size})") {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            models.forEach { m ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.width(160.dp)
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text(m.identity.displayName, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(m.endpoint.providerName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        val ctx = m.endpoint.technical.contextWindowTokens?.let { "${it / 1000}k" } ?: "—"
                        val codeSc = m.capabilityScores[CapabilityCategory.CODING]?.score?.let { "${it.toInt()}" } ?: "—"
                        val mathSc = m.capabilityScores[CapabilityCategory.MATHEMATICS]?.score?.let { "${it.toInt()}" } ?: "—"
                        val vis = if (m.endpoint.technical.supportsVision) "Yes" else "No"
                        Text("Ctx: $ctx · Vis: $vis", style = MaterialTheme.typography.labelSmall)
                        Text("Code: $codeSc · Math: $mathSc", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        TextButton(onClick = onClear) { Text("Clear", style = MaterialTheme.typography.labelSmall) }
    }
}

@Composable
private fun BadgeChip(label: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun statusColor(state: String): Color = when (state) {
    "HEALTHY", "CLOSED" -> Color(0xFF10B981)
    "DEGRADED", "HALF_OPEN", "RATE_LIMITED" -> Color(0xFFF59E0B)
    else -> MaterialTheme.colorScheme.error
}

private fun formatTs(epochMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
