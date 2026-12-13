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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Science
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
import com.neuron.ai.core.intelligence.HealthState
import com.neuron.ai.core.intelligence.RoutingMode
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class IntelligenceTab(val label: String) {
    ROUTING("Auto Router"),
    MODELS("Models & Profiles"),
    HEALTH("Health"),
    BENCHMARK_LAB("Benchmark Lab"),
    HISTORY("History & Logs")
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

    var selectedTab by remember { mutableStateOf(IntelligenceTab.ROUTING) }
    var searchQuery by remember { mutableStateOf("") }
    var modelFilter by remember { mutableStateOf("All") }
    var compareIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var showAaKeyDialog by remember { mutableStateOf(false) }

    val screenBg = MaterialTheme.colorScheme.background

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = "Model Intelligence",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                    )
                    Text(
                        text = "${models.size} endpoints · Auto (${pref.mode.displayName})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                IconButton(onClick = { viewModel.syncCatalogs() }, enabled = !isBusy) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Sync catalogs")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
        )

        // Section tabs covering all Model Intelligence domains cleanly
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(
                    text = syncMsg.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        when (selectedTab) {
            IntelligenceTab.ROUTING -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item { Spacer(Modifier.height(4.dp)) }
                    item {
                        SectionCard("Routing Policy") {
                            RoutingMode.entries.forEach { mode ->
                                val active = pref.mode == mode
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            viewModel.updateRoutingPreference { it.copy(mode = mode) }
                                        }
                                        .background(
                                            if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                            else Color.Transparent
                                        )
                                        .padding(horizontal = 10.dp, vertical = 9.dp)
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            mode.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                        Text(
                                            mode.description,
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

                    item {
                        SectionCard("Parallel Execution & Safety") {
                            ToggleSettingRow(
                                title = "Transparent routing status",
                                subtitle = "Show task analysis, selection & recovery steps in chat timeline",
                                checked = pref.showTransparentStatus,
                                onCheckedChange = { v -> viewModel.updateRoutingPreference { it.copy(showTransparentStatus = v) } }
                            )
                            HorizontalDivider(Modifier.padding(vertical = 6.dp))
                            ToggleSettingRow(
                                title = "Multi-model decomposition",
                                subtitle = "Break complex prompts into parallel specialist subtasks",
                                checked = pref.multiModelOrchestrationEnabled,
                                onCheckedChange = { v -> viewModel.updateRoutingPreference { it.copy(multiModelOrchestrationEnabled = v) } }
                            )
                            HorizontalDivider(Modifier.padding(vertical = 6.dp))
                            ToggleSettingRow(
                                title = "Speculative fast race (off by default)",
                                subtitle = "Race top-2 models on simple speed-priority requests",
                                checked = pref.speculativeExecutionEnabled,
                                onCheckedChange = { v -> viewModel.updateRoutingPreference { it.copy(speculativeExecutionEnabled = v) } }
                            )
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            Text(
                                "Max Cost Cap ($/1M tokens)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val caps = listOf<Double?>(null, 0.0, 0.5, 2.0, 5.0, 15.0)
                                caps.forEach { cap ->
                                    FilterChip(
                                        selected = pref.maxCostPer1MTokensUsd == cap,
                                        onClick = { viewModel.updateRoutingPreference { it.copy(maxCostPer1MTokensUsd = cap) } },
                                        label = { Text(if (cap == null) "No Limit" else if (cap == 0.0) "Free/Local" else "$$cap") }
                                    )
                                }
                            }
                        }
                    }

                    item {
                        SectionCard("Catalog & External Benchmarks") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.syncCatalogs() },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Sync Catalogs")
                                }
                                OutlinedButton(
                                    onClick = { viewModel.collectExternalBenchmarks() },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Fetch Benchmarks")
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { showAaKeyDialog = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (viewModel.hasArtificialAnalysisKey()) "Artificial Analysis API Key: Configured"
                                    else "Add Artificial Analysis API Key (Optional)"
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(20.dp)) }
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
                            "Cloud" -> !m.identity.isLocal
                            "Vision" -> m.endpoint.technical.supportsVision
                            "Tools" -> m.endpoint.technical.supportsTools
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
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search discovered models or providers…") },
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Outlined.Close, contentDescription = "Clear")
                                    }
                                }
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf("All", "Cloud", "Local", "Tools", "Vision").forEach { f ->
                                FilterChip(
                                    selected = modelFilter == f,
                                    onClick = { modelFilter = f },
                                    label = { Text(f) }
                                )
                            }
                        }
                    }

                    if (comparedModels.size >= 2) {
                        item {
                            ModelComparisonCard(
                                models = comparedModels,
                                onClear = { compareIds = emptyList() }
                            )
                        }
                    }

                    items(filteredModels, key = { it.endpoint.id }) { rec ->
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
                    item { Spacer(Modifier.height(20.dp)) }
                }
            }

            IntelligenceTab.HEALTH -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Provider Health & Circuit Breakers",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            OutlinedButton(onClick = { viewModel.runHealthCheck() }, enabled = !isBusy) {
                                Icon(Icons.Outlined.HealthAndSafety, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Refresh")
                            }
                        }
                    }

                    items(providerConfigs, key = { it.id }) { cfg ->
                        val h = providerHealth.firstOrNull { it.providerId == cfg.id }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(cfg.displayName, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                                        val st = h?.state ?: if (cfg.enabled) "HEALTHY" else "DISABLED"
                                        val cb = h?.circuitState ?: CircuitState.CLOSED.name
                                        val lat = h?.avgLatencyMs?.let { "${it.toInt()}ms" } ?: "—"
                                        val sr = h?.successRate?.let { "${(it * 100).toInt()}% ok" } ?: "No requests yet"
                                        Text(
                                            "$st · Breaker: $cb · $lat · $sr",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = statusColor(st)
                                        )
                                    }
                                    NeuronAnimatedSwitch(
                                        checked = cfg.enabled,
                                        onCheckedChange = { viewModel.toggleProviderEnabled(cfg.id, it) }
                                    )
                                }
                                if (!h?.lastErrorSummary.isNullOrBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        "Last error: ${h?.lastErrorSummary}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                if (h?.circuitState == CircuitState.OPEN.name || h?.circuitState == CircuitState.HALF_OPEN.name || (h?.consecutiveFailures ?: 0) > 0) {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(onClick = { viewModel.resetBreaker(cfg.id) }) {
                                        Text("Reset Circuit Breaker")
                                    }
                                }
                            }
                        }
                    }

                    if (modelHealth.isNotEmpty()) {
                        item {
                            Text(
                                "Per-Model Telemetry (${modelHealth.size})",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                        items(modelHealth, key = { it.targetKey }) { mh ->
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
                                        Text(mh.modelId, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val ttft = mh.avgTtftMs?.let { "TTFT ${it.toInt()}ms · " } ?: ""
                                        val lat = mh.avgLatencyMs?.let { "Lat ${it.toInt()}ms · " } ?: ""
                                        val tps = mh.avgTokensPerSecond?.let { "${it.toInt()} tok/s" } ?: ""
                                        Text(
                                            "${mh.state} (${mh.circuitState}) · $ttft$lat$tps",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = statusColor(mh.state)
                                        )
                                    }
                                    if (mh.circuitState != CircuitState.CLOSED.name) {
                                        TextButton(onClick = { viewModel.resetBreaker(mh.providerId, mh.modelId) }) {
                                            Text("Reset")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(20.dp)) }
                }
            }

            IntelligenceTab.BENCHMARK_LAB -> {
                var selectedModelKeys by remember(models) {
                    mutableStateOf(models.filter { it.endpoint.enabled }.take(2).map { it.endpoint.id }.toSet())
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
                var concurrency by remember { mutableIntStateOf(2) }
                var budgetLimit by remember { mutableStateOf(0.50) }

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        SectionCard("Run Deterministic Benchmark Suite") {
                            if (labStatus.isRunning) {
                                val pct = if (labStatus.totalCases > 0) {
                                    labStatus.completedCases.toFloat() / labStatus.totalCases.toFloat()
                                } else 0f
                                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "${labStatus.currentLabel} (${labStatus.completedCases}/${labStatus.totalCases}, ${labStatus.passedCases} passed)",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(onClick = { viewModel.cancelBenchmark() }, modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Cancel Run")
                                }
                            } else {
                                Text("Categories", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(6.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                            onClick = {
                                                selectedCats = if (on) selectedCats - cat else selectedCats + cat
                                            },
                                            label = { Text(cat.displayName, style = MaterialTheme.typography.labelSmall) }
                                        )
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Text("Target Models (${selectedModelKeys.size} selected)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                models.filter { it.endpoint.enabled }.take(12).forEach { rec ->
                                    val checked = rec.endpoint.id in selectedModelKeys
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectedModelKeys = if (checked) selectedModelKeys - rec.endpoint.id else selectedModelKeys + rec.endpoint.id
                                            }
                                            .padding(vertical = 2.dp)
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = {
                                                selectedModelKeys = if (it) selectedModelKeys + rec.endpoint.id else selectedModelKeys - rec.endpoint.id
                                            }
                                        )
                                        Text(
                                            "${rec.identity.displayName} (${rec.endpoint.providerName})",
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
                                    Text("Start Benchmark Run")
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
                            Column(Modifier.padding(14.dp)) {
                                Text(run.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                                Text(
                                    "${run.status} · ${run.passedCases}/${run.completedCases} passed (of ${run.totalCases}) · $${String.format(Locale.US, "%.4f", run.totalCostUsd)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(20.dp)) }
                }
            }

            IntelligenceTab.HISTORY -> {
                var showRecoveryOnly by remember { mutableStateOf(false) }

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        routerReport?.let { rep ->
                            SectionCard("Router Performance Evaluation") {
                                Text(
                                    "Decisions evaluated: ${rep.sampleCount} · Accuracy: ${(rep.routingAccuracyRate * 100).toInt()}% · Quality Retention: ${(rep.qualityRetentionRate * 100).toInt()}%",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    "Avg Route Latency: ${rep.avgRoutingLatencyMs.toInt()}ms · Fallback Rate: ${(rep.fallbackRate * 100).toInt()}% · Avg Regret: ${String.format(Locale.US, "%.1f", rep.avgCandidateRegret)} pts",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !showRecoveryOnly,
                                onClick = { showRecoveryOnly = false },
                                label = { Text("Routing History (${decisions.size})") }
                            )
                            FilterChip(
                                selected = showRecoveryOnly,
                                onClick = { showRecoveryOnly = true },
                                label = { Text("Recovery Logs (${recoveries.size})") }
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
                                    Text(
                                        "${d.selectedModelId ?: "None"} · ${d.routingMode} · L${d.complexityLevel} ${d.taskCategory}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    Text(
                                        d.summaryReason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        "${formatTs(d.timestampEpochMs)} · ${d.orchestrationLatencyMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                            }
                        }
                    } else {
                        items(recoveries, key = { it.id }) { ev ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(
                                        "${ev.actionTaken}: ${ev.fromModelId} → ${ev.toModelId ?: "stop"}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    Text(
                                        "${ev.errorCategory}${ev.httpCode?.let { " ($it)" } ?: ""}: ${ev.detail}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        "${formatTs(ev.timestampEpochMs)} · ${ev.recoveryDurationMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(20.dp)) }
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
                Column {
                    Text(
                        "Stored encrypted in Android Keystore via SecureCredentialStore. Leave blank to clear.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text("API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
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
private fun SectionCard(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(record.identity.displayName, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${ep.providerName} · ${ep.remoteModelId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
                tech.contextWindowTokens?.let { BadgeChip("${it / 1000}k ctx") }
                if (tech.supportsTools) BadgeChip("Tools")
                if (tech.supportsVision) BadgeChip("Vision")
                if (tech.supportsReasoning) BadgeChip("Reasoning")
                if (ep.pricingInputPer1M != null) {
                    BadgeChip("$${String.format(Locale.US, "%.2f", ep.pricingInputPer1M)}/1M")
                } else if (record.identity.isLocal) {
                    BadgeChip("On-device")
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(Modifier.padding(top = 10.dp)) {
                    HorizontalDivider(Modifier.padding(bottom = 8.dp))
                    if (record.capabilityScores.isEmpty()) {
                        Text(
                            "Benchmark scores: UNKNOWN (not yet measured). Run Benchmark Lab or Fetch Benchmarks.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        record.capabilityScores.values.take(6).forEach { cs ->
                            val sTxt = cs.score?.let { "${it.toInt()}/100" } ?: "UNKNOWN"
                            Text(
                                "• ${cs.category.displayName}: $sTxt (${cs.evidenceSource.name.lowercase()}, conf=${(cs.confidence * 100).toInt()}%)",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    val rt = record.runtimeMetrics
                    if (rt.totalRequests > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Live telemetry: ${rt.successfulRequests}/${rt.totalRequests} ok · Avg ${rt.avgLatencyMs?.toInt() ?: 0}ms",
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
    SectionCard("Side-by-Side Comparison (${models.size})") {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            models.forEach { m ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.width(175.dp)
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text(m.identity.displayName, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(m.endpoint.providerName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        val ctx = m.endpoint.technical.contextWindowTokens?.let { "${it / 1000}k" } ?: "Unknown"
                        val codeSc = m.capabilityScores[CapabilityCategory.CODING]?.score?.let { "${it.toInt()}" } ?: "UNKNOWN"
                        val mathSc = m.capabilityScores[CapabilityCategory.MATHEMATICS]?.score?.let { "${it.toInt()}" } ?: "UNKNOWN"
                        val price = m.endpoint.pricingInputPer1M?.let { "$${String.format(Locale.US, "%.2f", it)}/1M" } ?: if (m.identity.isLocal) "Free (Local)" else "Unknown"
                        Text("Ctx: $ctx", style = MaterialTheme.typography.labelSmall)
                        Text("Coding: $codeSc", style = MaterialTheme.typography.labelSmall)
                        Text("Math: $mathSc", style = MaterialTheme.typography.labelSmall)
                        Text("Input Price: $price", style = MaterialTheme.typography.labelSmall)
                        Text("Tools: ${if (m.endpoint.technical.supportsTools) "Yes" else "No"}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = onClear) { Text("Clear Comparison") }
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
    SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
