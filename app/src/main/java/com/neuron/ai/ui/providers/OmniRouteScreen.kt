package com.neuron.ai.ui.providers

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import kotlinx.coroutines.launch

/**
 * Dedicated configuration & lifecycle screen for OmniRoute:
 * - Shows Download & Install gate first (never auto-downloads on screen open)
 * - Once installed, reveals expandable/collapsible sections for Runtime, Website Dashboard,
 *   searchable Imported Models, and Runtime Logs
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OmniRouteScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenDashboardInBrowser: (url: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val manager = container.omniRouteManager
    val status by manager.status.collectAsStateWithLifecycle()
    val autoStart by container.settingsRepository.omniRouteAutoStart
        .collectAsStateWithLifecycle(initialValue = false)

    var portText by remember(status.port) { mutableStateOf(status.port.toString()) }
    var apiKeyDraft by remember { mutableStateOf("") }
    var modelSearchQuery by remember { mutableStateOf("") }
    var importFeedback by remember { mutableStateOf<String?>(null) }
    var openingDashboard by remember { mutableStateOf(false) }
    var installAttemptedInSession by remember { mutableStateOf(false) }

    var runtimeExpanded by remember { mutableStateOf(true) }
    var dashboardExpanded by remember { mutableStateOf(true) }
    var modelsExpanded by remember { mutableStateOf(true) }
    var logsExpanded by remember { mutableStateOf(!status.installed) }
    var userCollapsedLogs by remember { mutableStateOf(false) }
    LaunchedEffect(status.busy) {
        if (status.busy && !userCollapsedLogs) {
            logsExpanded = true
        }
    }

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer

    LaunchedEffect(Unit) {
        manager.refreshStatus()
    }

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
                    Text("OmniRoute AI Gateway", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (status.running) "Running · ${status.baseUrl}"
                        else if (status.installed) "Installed · Stopped"
                        else "Not Installed",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (status.running) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                IconButton(onClick = { scope.launch { manager.refreshStatus() } }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh status")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = screenBg,
                scrolledContainerColor = screenBg
            )
        )

        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .screenContentEntrance()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            if (!status.installed) {
                // Install gate ONLY — never starts downloading until the user taps Download
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                ) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Download & Install OmniRoute",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "OmniRoute runs locally inside Neuron's Termux/Linux runtime to unify, load-balance, and auto-route models behind http://127.0.0.1:${status.port}. Download starts only when you tap below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (status.busy) {
                            val pct = status.progressPercent
                            val animatedOverall by animateFloatAsState(
                                targetValue = ((pct ?: 0) / 100f).coerceIn(0f, 1f),
                                animationSpec = tween(220, easing = FastOutSlowInEasing),
                                label = "omniOverallProgress"
                            )
                            Text(
                                text = "Overall Install · ${pct ?: 0}%",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (pct != null) {
                                LinearProgressIndicator(
                                    progress = { animatedOverall },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = status.currentItemLabel
                                        ?: status.statusMessage
                                        ?: "Installing Node.js + OmniRoute in background…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "Cancel",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier
                                        .clickable { manager.cancelInstall() }
                                        .padding(start = 12.dp, top = 4.dp, bottom = 4.dp)
                                )
                            }
                            val itemPct = status.currentItemPercent
                            if (itemPct != null) {
                                val animatedItem by animateFloatAsState(
                                    targetValue = (itemPct / 100f).coerceIn(0f, 1f),
                                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                                    label = "omniItemProgress"
                                )
                                LinearProgressIndicator(
                                    progress = { animatedItem },
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                enabled = !status.busy,
                                onClick = {
                                    installAttemptedInSession = true
                                    userCollapsedLogs = false
                                    logsExpanded = true
                                    manager.installOmniRoute()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (status.busy) "Installing…" else "Download & Install")
                            }
                            OutlinedButton(
                                enabled = !status.busy,
                                onClick = {
                                    installAttemptedInSession = true
                                    userCollapsedLogs = false
                                    logsExpanded = true
                                    manager.runDebugDiagnostics()
                                }
                            ) {
                                Text("Debug Check")
                            }
                        }
                    }
                }

                if (!status.lastError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                    ) {
                        Text(
                            text = status.lastError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            } else {
                // 1. Expandable Server & Auto-Start
                ExpandableOmniSection(
                    title = if (status.running) "Gateway Active · Port ${status.port}" else "Gateway Server (Stopped)",
                    subtitle = if (status.running) status.baseUrl else "Tap to start, stop, or toggle auto-launch",
                    statusDotColor = if (status.running) Color(0xFF10B981) else Color(0xFFF59E0B),
                    expanded = runtimeExpanded,
                    onToggle = { runtimeExpanded = !runtimeExpanded }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (status.busy) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(
                                enabled = !status.busy,
                                onClick = {
                                    installAttemptedInSession = true
                                    manager.installOmniRoute()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Reinstall")
                            }

                            Button(
                                enabled = !status.busy,
                                onClick = {
                                    scope.launch {
                                        val parsedPort = portText.toIntOrNull() ?: status.port
                                        if (status.running) manager.stopServer()
                                        else manager.startServer(parsedPort)
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (status.running) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (status.running) "Stop Server" else "Start Server")
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Start OmniRoute automatically",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    text = "Launch local router automatically when Neuron starts",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            NeuronAnimatedSwitch(
                                checked = autoStart,
                                onCheckedChange = { next ->
                                    scope.launch { manager.setAutoStart(next) }
                                }
                            )
                        }
                    }
                }

                // 2. Expandable Website Dashboard & Configuration Card
                ExpandableOmniSection(
                    title = "Dashboard Website & Port",
                    subtitle = status.dashboardUrl,
                    expanded = dashboardExpanded,
                    onToggle = { dashboardExpanded = !dashboardExpanded }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = portText,
                                onValueChange = { txt ->
                                    portText = txt.filter { it.isDigit() }.take(5)
                                    portText.toIntOrNull()?.let { p ->
                                        if (p in 1024..65535) scope.launch { manager.setPort(p) }
                                    }
                                },
                                label = { Text("Port") },
                                singleLine = true,
                                modifier = Modifier.width(110.dp)
                            )
                            OutlinedTextField(
                                value = apiKeyDraft,
                                onValueChange = { apiKeyDraft = it },
                                label = { Text("API Key (optional)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        OutlinedButton(
                            enabled = !openingDashboard && !status.busy,
                            onClick = {
                                openingDashboard = true
                                scope.launch {
                                    val parsedPort = portText.toIntOrNull() ?: status.port
                                    val url = manager.ensureDashboardReady(parsedPort)
                                    openingDashboard = false
                                    if (url != null) {
                                        onOpenDashboardInBrowser(url)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (openingDashboard) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Starting Dashboard…")
                            } else {
                                Icon(Icons.Outlined.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Open Website (${status.dashboardUrl})")
                            }
                        }
                    }
                }

                // 3. Expandable & Searchable Selective Model Picker Card
                val candidateModels = remember(status.discoveredModels, status.importedModels) {
                    if (status.discoveredModels.isNotEmpty()) status.discoveredModels else status.importedModels
                }
                val filteredModels = remember(candidateModels, modelSearchQuery) {
                    val q = modelSearchQuery.trim().lowercase()
                    if (q.isEmpty()) candidateModels
                    else candidateModels.filter { it.lowercase().contains(q) }
                }
                val selectedCount = status.selectedDraftModels.size

                ExpandableOmniSection(
                    title = "Models & Provider Sync (${status.importedModels.size} active)",
                    subtitle = if (candidateModels.isEmpty()) "Fetch available /v1/models and pick which ones to enable"
                    else "${status.importedModels.size} enabled in Chat · $selectedCount selected",
                    expanded = modelsExpanded,
                    onToggle = { modelsExpanded = !modelsExpanded }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            enabled = !status.busy,
                            onClick = {
                                importFeedback = null
                                scope.launch {
                                    val parsedPort = portText.toIntOrNull() ?: status.port
                                    manager.fetchAvailableModels(parsedPort, apiKeyDraft)
                                        .onSuccess { list ->
                                            importFeedback = "Found ${list.size} model(s). Select the models you want and tap Save."
                                        }
                                        .onFailure { err ->
                                            importFeedback = "Fetch failed: ${err.message}"
                                        }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (candidateModels.isEmpty()) "Fetch Models from OmniRoute" else "Refresh Available Models")
                        }

                        if (!importFeedback.isNullOrBlank()) {
                            Text(
                                text = importFeedback.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (importFeedback!!.startsWith("Fetch failed") || importFeedback!!.startsWith("Save failed")) MaterialTheme.colorScheme.error
                                else Color(0xFF10B981)
                            )
                        }

                        if (candidateModels.isNotEmpty()) {
                            OutlinedTextField(
                                value = modelSearchQuery,
                                onValueChange = { modelSearchQuery = it },
                                placeholder = { Text("Search models (e.g. claude, gpt, gemini)…") },
                                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                trailingIcon = {
                                    if (modelSearchQuery.isNotEmpty()) {
                                        IconButton(onClick = { modelSearchQuery = "" }) {
                                            Icon(Icons.Outlined.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = { manager.selectModels(filteredModels) },
                                        enabled = filteredModels.isNotEmpty()
                                    ) {
                                        Text(
                                            text = if (modelSearchQuery.isBlank()) "Select All" else "Select Matches (${filteredModels.size})",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                    }
                                    if (selectedCount > 0) {
                                        TextButton(onClick = { manager.clearSelectedModels() }) {
                                            Text(
                                                "Clear ($selectedCount)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "${filteredModels.size} of ${candidateModels.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (filteredModels.isEmpty()) {
                                Text(
                                    text = "No models matching \"$modelSearchQuery\".",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 280.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    items(filteredModels, key = { it }) { modelId ->
                                        val isSelected = modelId in status.selectedDraftModels
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                                            else MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                                            border = BorderStroke(
                                                0.8.dp,
                                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { manager.toggleModelSelection(modelId) }
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                            ) {
                                                Checkbox(
                                                    checked = isSelected,
                                                    onCheckedChange = { manager.toggleModelSelection(modelId) },
                                                    modifier = Modifier.size(22.dp)
                                                )
                                                Spacer(Modifier.width(10.dp))
                                                Text(
                                                    text = modelId,
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                                    ),
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Button(
                                enabled = !status.busy && selectedCount > 0,
                                onClick = {
                                    importFeedback = null
                                    scope.launch {
                                        val parsedPort = portText.toIntOrNull() ?: status.port
                                        manager.saveSelectedModels(parsedPort, apiKeyDraft)
                                            .onSuccess { list ->
                                                importFeedback = "Saved ${list.size} selected model(s) to AI Providers & Chat selector."
                                            }
                                            .onFailure { err ->
                                                importFeedback = "Save failed: ${err.message}"
                                            }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Save Selected Models ($selectedCount)")
                            }
                        }
                    }
                }
            }

            if (status.installed && !status.lastError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                ) {
                    Text(
                        text = status.lastError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (status.logs.isNotEmpty() || status.busy || installAttemptedInSession || !status.lastError.isNullOrBlank()) {
                var consoleCopied by remember { mutableStateOf(false) }
                val consoleListState = rememberLazyListState()
                LaunchedEffect(consoleCopied) {
                    if (consoleCopied) {
                        kotlinx.coroutines.delay(2_000L)
                        consoleCopied = false
                    }
                }
                LaunchedEffect(status.logs.size) {
                    if (status.logs.isNotEmpty()) {
                        consoleListState.animateScrollToItem(status.logs.lastIndex)
                    }
                }
                ExpandableOmniSection(
                    title = "Runtime & Debug Console (${status.logs.size})",
                    subtitle = if (status.busy) (status.statusMessage ?: "Running in background with notification…") else "Inspect installation & server diagnostics",
                    expanded = logsExpanded,
                    onToggle = {
                        val next = !logsExpanded
                        logsExpanded = next
                        userCollapsedLogs = !next
                    }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                enabled = status.logs.isNotEmpty(),
                                onClick = {
                                    clipboard.setText(AnnotatedString(status.logs.joinToString("\n")))
                                    consoleCopied = true
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (consoleCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (consoleCopied) "Copied Logs" else "Copy Logs")
                            }
                            OutlinedButton(
                                enabled = !status.busy,
                                onClick = {
                                    userCollapsedLogs = false
                                    logsExpanded = true
                                    manager.runDebugDiagnostics()
                                }
                            ) {
                                Text("Debug Check")
                            }
                            if (status.logs.isNotEmpty() && !status.busy) {
                                OutlinedButton(onClick = { manager.clearLogs() }) {
                                    Text("Clear")
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF0F172A),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            LazyColumn(
                                state = consoleListState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 90.dp, max = 260.dp)
                                    .padding(12.dp)
                            ) {
                                if (status.logs.isEmpty()) {
                                    item {
                                        Text(
                                            text = status.statusMessage ?: "Waiting for output…",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            color = Color(0xFFE2E8F0)
                                        )
                                    }
                                } else {
                                    itemsIndexed(
                                        items = status.logs,
                                        key = { idx, _ -> idx }
                                    ) { _, line ->
                                        Text(
                                            text = line,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            color = when {
                                                line.contains("error", ignoreCase = true) || line.contains("fail", ignoreCase = true) -> Color(0xFFF87171)
                                                line.contains("OK") || line.contains("ready", ignoreCase = true) -> Color(0xFF34D399)
                                                line.startsWith("===") || line.startsWith("[omniroute]") || line.startsWith("[diagnosis]") -> Color(0xFF38BDF8)
                                                else -> Color(0xFFE2E8F0)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandableOmniSection(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    statusDotColor: Color? = null,
    content: @Composable () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "omniChevron"
    )
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                if (statusDotColor != null) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(statusDotColor)
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
            ) {
                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                    content()
                }
            }
        }
    }
}
