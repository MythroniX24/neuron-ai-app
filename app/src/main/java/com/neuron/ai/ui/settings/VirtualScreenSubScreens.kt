package com.neuron.ai.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.data.device.vscreen.AutomationSpeedProfile
import com.neuron.ai.data.device.vscreen.VirtualScreenConfig
import com.neuron.ai.data.device.vscreen.VirtualScreenLifecycleState
import com.neuron.ai.data.device.vscreen.VirtualScreenOrientation
import com.neuron.ai.data.device.vscreen.VirtualScreenRuntimeSnapshot
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.screenContentEntrance
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VirtualScreenMonitorScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSetup: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val manager = container.deviceControlManager
    val vscreen = manager.virtualScreen
    val state by manager.state.collectAsStateWithLifecycle()
    val vsState by vscreen.state.collectAsStateWithLifecycle()

    var showAppPicker by remember { mutableStateOf(false) }
    var appFilterQuery by remember { mutableStateOf("") }
    val previewViewerKey = remember { Any() }

    LaunchedEffect(vsState.displayId, vsState.lifecycle) {
        vscreen.setPreviewActive(previewViewerKey, vsState.displayId != null, longSidePx = 720)
    }

    DisposableEffect(Unit) {
        onDispose {
            vscreen.setPreviewActive(previewViewerKey, false)
        }
    }

    if (showAppPicker) {
        val apps = remember(appFilterQuery) { vscreen.listInstalledApps(appFilterQuery, limit = 60) }
        AlertDialog(
            onDismissRequest = { showAppPicker = false },
            title = { Text("Launch App on Virtual Screen", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = appFilterQuery,
                        onValueChange = { appFilterQuery = it },
                        placeholder = { Text("Filter installed apps…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(apps, key = { it.second }) { (label, pkg) ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        showAppPicker = false
                                        scope.launch { vscreen.launchApp(pkg, target = "virtual") }
                                    }
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(label, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        pkg,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAppPicker = false }) { Text("Close") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Virtual Screen", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${vsState.lifecycle.label} · ${state.activeModeSummary()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Virtual Screen Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Spacer(Modifier.height(2.dp)) }

            if (!state.activeModeReady()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Outlined.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "${state.selectedMode.label} backend not connected yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(onClick = onOpenSetup) {
                                Text("Setup")
                            }
                        }
                    }
                }
            }

            item {
                VirtualScreenStageCard(
                    vsState = vsState,
                    backendReady = state.activeModeReady(),
                    previewBitmapProvider = { vscreen.previewBitmap() },
                    onStart = { scope.launch { vscreen.ensureStarted() } },
                    onStop = { scope.launch { vscreen.stop() } },
                    onTogglePause = { scope.launch { vscreen.setAgentPaused(!vsState.agentPaused) } },
                    onEmergencyStop = { scope.launch { vscreen.emergencyStop() } },
                    onToggleTakeover = { vscreen.setUserTakeover(!vsState.userTakeover) },
                    onLaunchApp = { showAppPicker = true },
                    onUserTap = { nx, ny -> vscreen.userTapPreview(nx, ny) },
                    onUserSwipe = { x1, y1, x2, y2 -> vscreen.userSwipePreview(x1, y1, x2, y2) }
                )
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DeviceTelemetryScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val manager = container.deviceControlManager
    val vscreen = manager.virtualScreen
    val state by manager.state.collectAsStateWithLifecycle()
    val vsState by vscreen.state.collectAsStateWithLifecycle()

    var benchmarkResult by remember { mutableStateOf<String?>(null) }
    var benchmarking by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vscreen.notifyAccessibilityChanged()
    }

    fun openAccessibilitySettings() {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Telemetry & Logs", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${vsState.completedActions} actions · ${state.logs.size} log lines",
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Spacer(Modifier.height(2.dp)) }

            item {
                AutomationTelemetrySection(
                    vsState = vsState,
                    backendReady = state.activeModeReady(),
                    benchmarking = benchmarking,
                    benchmarkResult = benchmarkResult,
                    onEnableA11yPriv = { scope.launch { manager.enableAccessibilityViaPrivileged() } },
                    onOpenA11ySettings = { openAccessibilitySettings() },
                    onRunBenchmark = {
                        if (!benchmarking) {
                            benchmarking = true
                            scope.launch {
                                benchmarkResult = vscreen.runLatencyBenchmark()
                                benchmarking = false
                            }
                        }
                    }
                )
            }

            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text(text = "Console Logs (${state.logs.size})", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (state.logs.isNotEmpty()) {
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(state.logs.joinToString("\n"))) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy Logs", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { manager.clearLogs() },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear Logs", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = if (state.logs.isEmpty()) "No logs yet." else state.logs.takeLast(120).joinToString("\n"),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VirtualScreenSettingsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val vscreen = container.deviceControlManager.virtualScreen
    val vsState by vscreen.state.collectAsStateWithLifecycle()
    val cfg = vsState.config

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Virtual Screen Settings", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${cfg.width}x${cfg.height} · ${cfg.dpi}dpi · ${cfg.targetFps}fps",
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Spacer(Modifier.height(2.dp)) }

            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text("Display Geometry", fontWeight = FontWeight.SemiBold)
                        }

                        Text("Resolution", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            VirtualScreenConfig.PRESETS.forEach { preset ->
                                ChoiceChipPill(
                                    label = preset.label,
                                    selected = cfg.width == preset.width && cfg.height == preset.height,
                                    onClick = {
                                        vscreen.updateConfig {
                                            it.copy(width = preset.width, height = preset.height, dpi = preset.dpi)
                                        }
                                        if (vsState.displayId != null) {
                                            scope.launch {
                                                vscreen.stop()
                                                vscreen.ensureStarted()
                                            }
                                        }
                                    }
                                )
                            }
                        }

                        Text("Density (DPI)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VirtualScreenConfig.DPI_OPTIONS.forEach { dpi ->
                                ChoiceChipPill(
                                    label = "$dpi dpi",
                                    selected = cfg.dpi == dpi,
                                    onClick = {
                                        vscreen.updateConfig { it.copy(dpi = dpi) }
                                        if (vsState.displayId != null) {
                                            scope.launch {
                                                vscreen.stop()
                                                vscreen.ensureStarted()
                                            }
                                        }
                                    }
                                )
                            }
                        }

                        Text("Orientation", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VirtualScreenOrientation.entries.forEach { ori ->
                                ChoiceChipPill(
                                    label = ori.label,
                                    selected = cfg.orientation == ori,
                                    onClick = {
                                        vscreen.updateConfig { it.copy(orientation = ori) }
                                        if (vsState.displayId != null) {
                                            scope.launch {
                                                vscreen.stop()
                                                vscreen.ensureStarted()
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Performance & Input", fontWeight = FontWeight.SemiBold)

                        Text("Preview Frame Rate", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VirtualScreenConfig.FPS_OPTIONS.forEach { fps ->
                                ChoiceChipPill(
                                    label = "$fps FPS",
                                    selected = cfg.targetFps == fps,
                                    onClick = { vscreen.updateConfig { it.copy(targetFps = fps) } }
                                )
                            }
                        }

                        Text("Execution Speed Profile", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AutomationSpeedProfile.entries.forEach { spd ->
                                ChoiceChipPill(
                                    label = spd.label,
                                    selected = cfg.speedProfile == spd,
                                    onClick = { vscreen.updateConfig { it.copy(speedProfile = spd) } }
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        ToggleSettingItem("Hide Keyboard on Virtual Display", cfg.hideSoftKeyboard) {
                            vscreen.updateConfig { it.copy(hideSoftKeyboard = !it.hideSoftKeyboard) }
                        }
                        ToggleSettingItem("Mute Background App Audio", cfg.muteAudio) {
                            vscreen.updateConfig { it.copy(muteAudio = !it.muteAudio) }
                        }
                        ToggleSettingItem("Keep Main Screen Focus", cfg.keepMainFocus) {
                            vscreen.updateConfig { it.copy(keepMainFocus = !it.keepMainFocus) }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VirtualScreenStageCard(
    vsState: VirtualScreenRuntimeSnapshot,
    backendReady: Boolean,
    previewBitmapProvider: () -> android.graphics.Bitmap?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTogglePause: () -> Unit,
    onEmergencyStop: () -> Unit,
    onToggleTakeover: () -> Unit,
    onLaunchApp: () -> Unit,
    onUserTap: (Float, Float) -> Unit,
    onUserSwipe: (Float, Float, Float, Float) -> Unit
) {
    val isLive = vsState.displayId != null && vsState.lifecycle != VirtualScreenLifecycleState.STOPPED
    val isStarting = vsState.lifecycle == VirtualScreenLifecycleState.STARTING
    val badgeColor = when (vsState.lifecycle) {
        VirtualScreenLifecycleState.ACTIVE -> Color(0xFF16A34A)
        VirtualScreenLifecycleState.PAUSED, VirtualScreenLifecycleState.RECOVERING -> Color(0xFFF59E0B)
        VirtualScreenLifecycleState.ERROR -> Color(0xFFDC2626)
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.PhonelinkSetup,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = if (isLive) "Virtual Display #${vsState.displayId}" else "Isolated Virtual Screen",
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = vsState.activeTaskLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = badgeColor.copy(alpha = 0.13f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(badgeColor, CircleShape)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = vsState.lifecycle.label.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor
                        )
                    }
                }
            }

            if (isLive) {
                val frameBmp = remember(vsState.previewVersion) { previewBitmapProvider() }
                var boxSize by remember { mutableStateOf(IntSize.Zero) }
                val aspect = (vsState.width.toFloat() / vsState.height.coerceAtLeast(1)).coerceIn(0.35f, 2.2f)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF0F172A),
                        border = BorderStroke(
                            1.5.dp,
                            if (vsState.userTakeover) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                            .onSizeChanged { boxSize = it }
                            .pointerInput(vsState.displayId, boxSize) {
                                detectTapGestures { offset ->
                                    if (boxSize.width > 0 && boxSize.height > 0) {
                                        onUserTap(
                                            offset.x / boxSize.width.toFloat(),
                                            offset.y / boxSize.height.toFloat()
                                        )
                                    }
                                }
                            }
                            .pointerInput(vsState.displayId, boxSize) {
                                var startPos = Offset.Zero
                                var endPos = Offset.Zero
                                detectDragGestures(
                                    onDragStart = { start ->
                                        startPos = start
                                        endPos = start
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        endPos = change.position
                                    },
                                    onDragEnd = {
                                        if (boxSize.width > 0 && boxSize.height > 0) {
                                            onUserSwipe(
                                                startPos.x / boxSize.width.toFloat(),
                                                startPos.y / boxSize.height.toFloat(),
                                                endPos.x / boxSize.width.toFloat(),
                                                endPos.y / boxSize.height.toFloat()
                                            )
                                        }
                                    }
                                )
                            }
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (frameBmp != null && !frameBmp.isRecycled) {
                                Image(
                                    bitmap = frameBmp.asImageBitmap(),
                                    contentDescription = "Live Virtual Display Preview",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Waiting for app frame…",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.78f)
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color.Black.copy(alpha = 0.62f),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 8.dp)
                            ) {
                                Text(
                                    text = "${vsState.width}x${vsState.height} · ${String.format("%.0f", vsState.measuredFps)} FPS",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (backendReady) {
                                "Start Virtual Screen to let AI operate apps in a background display while your main screen stays free."
                            } else {
                                "Connect Shizuku, ADB Wireless, or Root in Setup first so Neuron AI can host a trusted Virtual Display."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Config: ${vsState.config.width}x${vsState.config.height}@${vsState.config.dpi}dpi · ${vsState.config.speedProfile.label}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            vsState.lastError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isLive) {
                    Button(
                        onClick = onStart,
                        enabled = !isStarting && backendReady
                    ) {
                        if (isStarting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Starting…")
                        } else {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Start Virtual Screen")
                        }
                    }
                } else {
                    Button(
                        onClick = onLaunchApp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Outlined.Apps, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open App")
                    }

                    FilledTonalButton(
                        onClick = onTogglePause,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = if (vsState.agentPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (vsState.agentPaused) "Resume AI" else "Pause AI")
                    }

                    FilledTonalButton(
                        onClick = onToggleTakeover,
                        colors = if (vsState.userTakeover) {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        } else {
                            ButtonDefaults.filledTonalButtonColors()
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Outlined.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (vsState.userTakeover) "Release Touch" else "Take Over")
                    }

                    OutlinedButton(
                        onClick = onEmergencyStop,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text("E-Stop", color = MaterialTheme.colorScheme.error)
                    }

                    OutlinedButton(
                        onClick = onStop,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Destroy")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutomationTelemetrySection(
    vsState: VirtualScreenRuntimeSnapshot,
    backendReady: Boolean,
    benchmarking: Boolean,
    benchmarkResult: String?,
    onEnableA11yPriv: () -> Unit,
    onOpenA11ySettings: () -> Unit,
    onRunBenchmark: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Speed, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Automation Engine & Telemetry", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = vsState.currentAiAction ?: "Avg ${vsState.avgActionLatencyMs}ms · P95 ${vsState.p95ActionLatencyMs}ms · ${vsState.completedActions} done",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TelemetryPillBadge("IPC", vsState.daemonPath, vsState.shellOwned)
                TelemetryPillBadge("Done", "${vsState.completedActions}", vsState.completedActions > 0)
                TelemetryPillBadge("Failed", "${vsState.failedActions}", vsState.failedActions == 0)
                TelemetryPillBadge("Last", "${vsState.lastActionLatencyMs}ms", vsState.lastActionLatencyMs in 1..250)
                TelemetryPillBadge("A11y", if (vsState.accessibilityConnected) "Fast Tree" else "Optional", vsState.accessibilityConnected)
            }

            if (!vsState.accessibilityConnected) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.AccessibilityNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Enable Read-Only Accessibility Bridge for ~10ms UI inspection & full Unicode/Hindi typing.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (backendReady) {
                                FilledTonalButton(
                                    onClick = onEnableA11yPriv,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("Enable One-Tap", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            OutlinedButton(
                                onClick = onOpenA11ySettings,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Open Settings", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Hardware Latency Benchmark", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                OutlinedButton(
                    onClick = onRunBenchmark,
                    enabled = !benchmarking,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (benchmarking) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Measuring…", style = MaterialTheme.typography.labelSmall)
                    } else {
                        Text("Run Benchmark", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            benchmarkResult?.let { bench ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = bench,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }

            if (vsState.recentActions.isNotEmpty()) {
                Text("Recent Actions", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    vsState.recentActions.take(12).forEach { m ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(
                                            if (m.success) Color(0xFF16A34A) else Color(0xFFDC2626),
                                            CircleShape
                                        )
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${m.action}: ${m.target}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${m.durationMs}ms · ${m.path}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryPillBadge(label: String, value: String, healthy: Boolean) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(
                        if (healthy) Color(0xFF16A34A) else Color(0xFF94A3B8),
                        CircleShape
                    )
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = "$label: $value",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ChoiceChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun ToggleSettingItem(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall)
        Switch(checked = checked, onCheckedChange = { onToggle() })
    }
}
