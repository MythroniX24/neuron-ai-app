package com.neuron.ai.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.data.device.AdbDeviceInfo
import com.neuron.ai.data.device.AdbPairingNotifier
import com.neuron.ai.data.device.DeviceControlManager
import com.neuron.ai.data.device.DeviceControlMode
import com.neuron.ai.data.device.DeviceControlState
import com.neuron.ai.data.device.vscreen.AutomationSpeedProfile
import com.neuron.ai.data.device.vscreen.VirtualScreenConfig
import com.neuron.ai.data.device.vscreen.VirtualScreenLifecycleState
import com.neuron.ai.data.device.vscreen.VirtualScreenOrientation
import com.neuron.ai.data.device.vscreen.VirtualScreenRuntimeSnapshot
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronSlidingPillTrack
import com.neuron.ai.ui.components.neuronScreenPaneTransition
import com.neuron.ai.ui.components.screenContentEntrance
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdbWirelessScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenTerminal: () -> Unit = {},
    onOpenSetup: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val manager = container.deviceControlManager
    val vscreen = manager.virtualScreen
    val state by manager.state.collectAsStateWithLifecycle()
    val vsState by vscreen.state.collectAsStateWithLifecycle()

    var pairHostPort by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var connectHostPort by remember { mutableStateOf("") }
    var logsExpanded by remember { mutableStateOf(false) }
    var settingsExpanded by remember { mutableStateOf(false) }
    var backendExpanded by remember { mutableStateOf(!state.activeModeReady()) }
    var telemetryExpanded by remember { mutableStateOf(false) }
    var showAppPicker by remember { mutableStateOf(false) }
    var appFilterQuery by remember { mutableStateOf("") }
    var benchmarkResult by remember { mutableStateOf<String?>(null) }
    var benchmarking by remember { mutableStateOf(false) }

    val previewViewerKey = remember { Any() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) manager.startPairingPrompt()
    }

    LaunchedEffect(state.discoveredPairHostPort) {
        val discovered = state.discoveredPairHostPort
        if (!discovered.isNullOrBlank() && pairHostPort.isBlank()) {
            pairHostPort = discovered
        }
    }
    LaunchedEffect(state.discoveredConnectHostPort) {
        val discovered = state.discoveredConnectHostPort
        if (!discovered.isNullOrBlank() && connectHostPort.isBlank()) {
            connectHostPort = discovered
        }
    }
    LaunchedEffect(state.selectedMode, state.isAdbConnected, state.isShizukuReady, state.isRootReady) {
        if (state.activeModeReady()) {
            backendExpanded = false
        }
    }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(180L)
        manager.refreshAdb()
        manager.refreshShizuku()
        vscreen.notifyAccessibilityChanged()
        scope.launch { manager.checkRoot(requestGrant = false) }
        if (manager.state.value.adbInstalled) {
            manager.startMdnsScan()
        }
    }

    LaunchedEffect(vsState.displayId, vsState.lifecycle) {
        vscreen.setPreviewActive(previewViewerKey, vsState.displayId != null, longSidePx = 720)
    }

    DisposableEffect(Unit) {
        onDispose {
            vscreen.setPreviewActive(previewViewerKey, false)
            manager.stopMdnsScan()
        }
    }

    fun openWirelessSettings() {
        val intents = listOf(
            Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS"),
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) break
        }
    }

    fun openAccessibilitySettings() {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun triggerPairingPrompt() {
        if (state.pairingPromptActive) {
            manager.stopPairingPrompt()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !AdbPairingNotifier.hasNotificationPermission(context)
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            manager.startPairingPrompt()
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
                        Text("Device Control & Virtual Screen", fontWeight = FontWeight.SemiBold)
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
                    IconButton(
                        onClick = {
                            vscreen.notifyAccessibilityChanged()
                            when (state.selectedMode) {
                                DeviceControlMode.ADB -> scope.launch { manager.refreshAdb() }
                                DeviceControlMode.SHIZUKU -> manager.refreshShizuku()
                                DeviceControlMode.ROOT -> scope.launch { manager.checkRoot(requestGrant = true) }
                            }
                        },
                        enabled = !state.adbBusy && !state.shizukuBusy && !state.rootBusy
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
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

            // 1. Live Virtual Screen Preview & Transport Stage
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

            // 2. Live Execution, Accessibility & Latency Telemetry Card
            item {
                AutomationTelemetryCard(
                    vsState = vsState,
                    backendReady = state.activeModeReady(),
                    expanded = telemetryExpanded,
                    benchmarking = benchmarking,
                    benchmarkResult = benchmarkResult,
                    onToggleExpanded = { telemetryExpanded = !telemetryExpanded },
                    onEnableA11yPriv = {
                        scope.launch { manager.enableAccessibilityViaPrivileged() }
                    },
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

            // 3. Advanced Virtual Screen Settings (Persisted & Live Applied)
            item {
                VirtualScreenSettingsCard(
                    vsState = vsState,
                    expanded = settingsExpanded,
                    onToggleExpand = { settingsExpanded = !settingsExpanded },
                    onSelectResolution = { preset ->
                        vscreen.updateConfig {
                            it.copy(width = preset.width, height = preset.height, dpi = preset.dpi)
                        }
                        if (vsState.displayId != null) {
                            scope.launch {
                                vscreen.stop()
                                vscreen.ensureStarted()
                            }
                        }
                    },
                    onSelectDpi = { dpi ->
                        vscreen.updateConfig { it.copy(dpi = dpi) }
                        if (vsState.displayId != null) {
                            scope.launch {
                                vscreen.stop()
                                vscreen.ensureStarted()
                            }
                        }
                    },
                    onSelectOrientation = { ori ->
                        vscreen.updateConfig { it.copy(orientation = ori) }
                        if (vsState.displayId != null) {
                            scope.launch {
                                vscreen.stop()
                                vscreen.ensureStarted()
                            }
                        }
                    },
                    onSelectFps = { fps -> vscreen.updateConfig { it.copy(targetFps = fps) } },
                    onSelectSpeed = { spd -> vscreen.updateConfig { it.copy(speedProfile = spd) } },
                    onToggleHideKeyboard = { vscreen.updateConfig { it.copy(hideSoftKeyboard = !it.hideSoftKeyboard) } },
                    onToggleMuteAudio = { vscreen.updateConfig { it.copy(muteAudio = !it.muteAudio) } },
                    onToggleKeepFocus = { vscreen.updateConfig { it.copy(keepMainFocus = !it.keepMainFocus) } }
                )
            }

            // 4. Control Backend Selector & Setup (ADB / Shizuku / Root)
            item {
                ModeSelectorCard(
                    selected = state.selectedMode,
                    state = state,
                    expanded = backendExpanded,
                    onToggleExpand = { backendExpanded = !backendExpanded },
                    onSelect = {
                        manager.selectMode(it)
                        backendExpanded = true
                    }
                )
            }

            if (backendExpanded || !state.activeModeReady()) {
                item {
                    AnimatedContent(
                        targetState = state.selectedMode,
                        transitionSpec = {
                            neuronScreenPaneTransition(forward = targetState.ordinal >= initialState.ordinal)
                        },
                        label = "device-control-mode"
                    ) { mode ->
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (mode) {
                                DeviceControlMode.ADB -> {
                                    AdbModeSection(
                                        state = state,
                                        pairHostPort = pairHostPort,
                                        pairCode = pairCode,
                                        connectHostPort = connectHostPort,
                                        onPairHostPortChange = { pairHostPort = it },
                                        onPairCodeChange = { pairCode = it.filter { ch -> ch.isDigit() }.take(8) },
                                        onConnectHostPortChange = { connectHostPort = it },
                                        onInstallAdb = { scope.launch { manager.installAdb() } },
                                        onOpenSetup = onOpenSetup,
                                        onOpenTerminal = onOpenTerminal,
                                        onOpenWirelessSettings = { openWirelessSettings() },
                                        onTogglePairingPrompt = { triggerPairingPrompt() },
                                        onPairAndConnect = {
                                            scope.launch {
                                                manager.pairAndConnect(pairHostPort, pairCode, connectHostPort)
                                            }
                                        },
                                        onDisconnectAll = { scope.launch { manager.disconnectAllAdb() } },
                                        onCopyCmd = { clipboard.setText(AnnotatedString(it)) }
                                    )
                                }

                                DeviceControlMode.SHIZUKU -> {
                                    ShizukuModeSection(
                                        state = state,
                                        onRefresh = { manager.refreshShizuku() },
                                        onRequestPermission = { manager.requestShizukuPermission() },
                                        onTestShell = { scope.launch { manager.testShizukuConnection() } },
                                        onOpenShizukuApp = {
                                            val launch = context.packageManager.getLaunchIntentForPackage(
                                                DeviceControlManager.SHIZUKU_PACKAGE
                                            )
                                            if (launch != null) {
                                                runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                            } else {
                                                val web = Intent(
                                                    Intent.ACTION_VIEW,
                                                    Uri.parse("https://github.com/RikkaApps/Shizuku/releases/latest")
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                runCatching { context.startActivity(web) }
                                            }
                                        }
                                    )
                                }

                                DeviceControlMode.ROOT -> {
                                    RootModeSection(
                                        state = state,
                                        onVerifyRoot = { scope.launch { manager.checkRoot(requestGrant = true) } }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5. Console Logs Card
            item {
                CollapsibleLogsCard(
                    logs = state.logs,
                    expanded = logsExpanded,
                    onToggle = { logsExpanded = !logsExpanded },
                    onCopy = { clipboard.setText(AnnotatedString(state.logs.joinToString("\n"))) },
                    onClear = { manager.clearLogs() }
                )
            }

            item { Spacer(Modifier.height(20.dp)) }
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
            // Header + Status Pills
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

            // Live Preview Viewport OR Empty Launch Stage
            if (isLive) {
                val frameBmp = remember(vsState.previewVersion) { previewBitmapProvider() }
                var boxSize by remember { mutableStateOf(IntSize.Zero) }
                val aspect = (vsState.width.toFloat() / vsState.height.coerceAtLeast(1)).coerceIn(0.35f, 2.2f)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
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

                            // Top overlay telemetry strip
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
                                "Start Virtual Screen to let AI run apps in the background while your main screen remains free."
                            } else {
                                "Connect Shizuku, ADB Wireless, or Root below first so Neuron AI can host a trusted Virtual Display."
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

            // Primary Controls Row
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isLive) {
                    Button(
                        onClick = onStart,
                        enabled = !isStarting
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
private fun AutomationTelemetryCard(
    vsState: VirtualScreenRuntimeSnapshot,
    backendReady: Boolean,
    expanded: Boolean,
    benchmarking: Boolean,
    benchmarkResult: String?,
    onToggleExpanded: () -> Unit,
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
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded),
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
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null
                )
            }

            // Metrics summary pills
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TelemetryPill("IPC", vsState.daemonPath, vsState.shellOwned)
                TelemetryPill("Done", "${vsState.completedActions}", vsState.completedActions > 0)
                TelemetryPill("Failed", "${vsState.failedActions}", vsState.failedActions == 0)
                TelemetryPill("Last", "${vsState.lastActionLatencyMs}ms", vsState.lastActionLatencyMs in 1..250)
                TelemetryPill("A11y", if (vsState.accessibilityConnected) "Fast Tree" else "Optional", vsState.accessibilityConnected)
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

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            vsState.recentActions.take(8).forEach { m ->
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
    }
}

@Composable
private fun TelemetryPill(label: String, value: String, healthy: Boolean) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VirtualScreenSettingsCard(
    vsState: VirtualScreenRuntimeSnapshot,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSelectResolution: (com.neuron.ai.data.device.vscreen.VirtualScreenResolutionPreset) -> Unit,
    onSelectDpi: (Int) -> Unit,
    onSelectOrientation: (VirtualScreenOrientation) -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectSpeed: (AutomationSpeedProfile) -> Unit,
    onToggleHideKeyboard: () -> Unit,
    onToggleMuteAudio: () -> Unit,
    onToggleKeepFocus: () -> Unit
) {
    val cfg = vsState.config
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Virtual Display & Speed Settings", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "${cfg.width}x${cfg.height} · ${cfg.dpi}dpi · ${cfg.targetFps}fps · ${cfg.speedProfile.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

                    Text("Resolution", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        VirtualScreenConfig.PRESETS.forEach { preset ->
                            ChoiceChip(
                                label = preset.label,
                                selected = cfg.width == preset.width && cfg.height == preset.height,
                                onClick = { onSelectResolution(preset) }
                            )
                        }
                    }

                    Text("Density (DPI)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VirtualScreenConfig.DPI_OPTIONS.forEach { dpi ->
                            ChoiceChip(
                                label = "$dpi dpi",
                                selected = cfg.dpi == dpi,
                                onClick = { onSelectDpi(dpi) }
                            )
                        }
                    }

                    Text("Orientation", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VirtualScreenOrientation.entries.forEach { ori ->
                            ChoiceChip(
                                label = ori.label,
                                selected = cfg.orientation == ori,
                                onClick = { onSelectOrientation(ori) }
                            )
                        }
                    }

                    Text("Preview Frame Rate", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VirtualScreenConfig.FPS_OPTIONS.forEach { fps ->
                            ChoiceChip(
                                label = "$fps FPS",
                                selected = cfg.targetFps == fps,
                                onClick = { onSelectFps(fps) }
                            )
                        }
                    }

                    Text("Execution Speed Profile", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AutomationSpeedProfile.entries.forEach { spd ->
                            ChoiceChip(
                                label = spd.label,
                                selected = cfg.speedProfile == spd,
                                onClick = { onSelectSpeed(spd) }
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    ToggleSettingRow("Hide Keyboard on Virtual Display", cfg.hideSoftKeyboard, onToggleHideKeyboard)
                    ToggleSettingRow("Mute Background App Audio", cfg.muteAudio, onToggleMuteAudio)
                    ToggleSettingRow("Keep Main Screen Focus", cfg.keepMainFocus, onToggleKeepFocus)
                }
            }
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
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
private fun ToggleSettingRow(label: String, checked: Boolean, onToggle: () -> Unit) {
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

@Composable
private fun ModeSelectorCard(
    selected: DeviceControlMode,
    state: DeviceControlState,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSelect: (DeviceControlMode) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Control Backend (${state.selectedMode.label})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (state.activeModeReady()) "Connected" else "Setup",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.activeModeReady()) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            NeuronSlidingPillTrack(
                segmentCount = DeviceControlMode.entries.size,
                selectedIndex = selected.ordinal,
                trackColor = MaterialTheme.colorScheme.surface,
                pillColor = MaterialTheme.colorScheme.primary,
                trackPadding = 4.dp,
                segmentGap = 4.dp,
                pillHeight = 40.dp
            ) {
                DeviceControlMode.entries.forEach { mode ->
                    val isSelected = selected == mode
                    val ready = when (mode) {
                        DeviceControlMode.ADB -> state.isAdbConnected
                        DeviceControlMode.SHIZUKU -> state.isShizukuReady
                        DeviceControlMode.ROOT -> state.isRootReady
                    }
                    val partial = when (mode) {
                        DeviceControlMode.ADB -> state.adbInstalled
                        DeviceControlMode.SHIZUKU -> state.shizukuBinderAlive
                        DeviceControlMode.ROOT -> state.rootBinaryFound
                    }
                    val targetDotColor = when {
                        ready -> Color(0xFF16A34A)
                        partial -> Color(0xFFF59E0B)
                        isSelected -> MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.45f)
                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                    }
                    val dotColor by animateColorAsState(
                        targetValue = targetDotColor,
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                        label = "deviceControlDotColor"
                    )
                    val iconTint by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = tween(240, easing = FastOutSlowInEasing),
                        label = "deviceControlIconTint"
                    )
                    val textColor by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        animationSpec = tween(240, easing = FastOutSlowInEasing),
                        label = "deviceControlTextColor"
                    )
                    val icon: ImageVector = when (mode) {
                        DeviceControlMode.ADB -> Icons.Outlined.Usb
                        DeviceControlMode.SHIZUKU -> Icons.Outlined.Android
                        DeviceControlMode.ROOT -> Icons.Outlined.Security
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(mode) }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = iconTint)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(5.dp))
                        Box(modifier = Modifier.size(7.dp).background(color = dotColor, shape = CircleShape))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdbModeSection(
    state: DeviceControlState,
    pairHostPort: String,
    pairCode: String,
    connectHostPort: String,
    onPairHostPortChange: (String) -> Unit,
    onPairCodeChange: (String) -> Unit,
    onConnectHostPortChange: (String) -> Unit,
    onInstallAdb: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenWirelessSettings: () -> Unit,
    onTogglePairingPrompt: () -> Unit,
    onPairAndConnect: () -> Unit,
    onDisconnectAll: () -> Unit,
    onCopyCmd: (String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val iconTint = when {
                    state.isAdbConnected -> Color(0xFF16A34A)
                    state.adbInstalled -> Color(0xFF2563EB)
                    else -> Color(0xFFF59E0B)
                }
                Icon(
                    imageVector = when {
                        state.isAdbConnected -> Icons.Outlined.CheckCircle
                        state.adbInstalled -> Icons.Outlined.Usb
                        else -> Icons.Outlined.WarningAmber
                    },
                    contentDescription = null,
                    tint = iconTint
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = when {
                            state.isAdbConnected -> "ADB Connected"
                            state.adbInstalled -> "Step 2: Pair & Connect Device"
                            else -> "Step 1: Install ADB Tools"
                        },
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = state.adbStatusNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.adbBusy && state.adbInstallProgress == null) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }

            AnimatedVisibility(visible = state.adbBusy && state.adbInstallProgress != null) {
                val progress = state.adbInstallProgress ?: 0f
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = state.adbInstallPhase ?: "Installing…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                    )
                }
            }

            state.adbVersion?.let { ver ->
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface) {
                    Text(
                        text = ver,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            state.adbError?.let { err ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.fillMaxWidth().padding(10.dp)
                    )
                }
            }

            if (state.adbDevices.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.adbDevices.forEach { dev -> DeviceBadgeRow(dev) }
                }
            }
        }
    }

    if (!state.adbInstalled) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Install ADB First", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "Install `android-tools` inside Neuron's Termux runtime for wireless pairing, Virtual Display daemon, logcat, and shell automation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(onClick = onInstallAdb, enabled = !state.adbBusy, modifier = Modifier.fillMaxWidth()) {
                    if (state.adbBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Installing ADB (${((state.adbInstallProgress ?: 0f) * 100).toInt()}%)…")
                    } else {
                        Icon(Icons.Outlined.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install ADB (android-tools)")
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilledTonalButton(onClick = onOpenSetup, enabled = !state.adbBusy) { Text("Environment Setup", maxLines = 1) }
                    OutlinedButton(onClick = onOpenTerminal) {
                        Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Terminal", maxLines = 1)
                    }
                    OutlinedButton(onClick = { onCopyCmd("pkg install -y android-tools") }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Cmd", maxLines = 1)
                    }
                }
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(imageVector = Icons.Outlined.WifiFind, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Quick Wireless Pairing Prompt", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Reply to the notification with your 6-digit code while Wireless Debugging stays open.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DiscoveryChip(
                        label = state.discoveredPairHostPort?.let { "Pair: $it" } ?: "Scanning Pair port…",
                        active = state.discoveredPairHostPort != null,
                        onClick = { state.discoveredPairHostPort?.let(onPairHostPortChange) }
                    )
                    DiscoveryChip(
                        label = state.discoveredConnectHostPort?.let { "Connect: $it" } ?: "Scanning Connect port…",
                        active = state.discoveredConnectHostPort != null,
                        onClick = { state.discoveredConnectHostPort?.let(onConnectHostPortChange) }
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onTogglePairingPrompt,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = if (state.pairingPromptActive) Icons.Outlined.Close else Icons.Outlined.NotificationsActive,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.pairingPromptActive) "Stop Prompt" else "Pairing Notification", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    FilledTonalButton(
                        onClick = onOpenWirelessSettings,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Wireless Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Pair & Connect", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = pairHostPort,
                    onValueChange = onPairHostPortChange,
                    label = { Text("Pair IP:PORT") },
                    placeholder = { Text("192.168.1.20:37123") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pairCode,
                    onValueChange = onPairCodeChange,
                    label = { Text("Pairing code (6 digits)") },
                    placeholder = { Text("123456") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = connectHostPort,
                    onValueChange = onConnectHostPortChange,
                    label = { Text("Connect IP:PORT") },
                    placeholder = { Text("192.168.1.20:41567") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPairAndConnect, enabled = !state.adbBusy, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pair & Connect", maxLines = 1)
                    }
                    OutlinedButton(onClick = onDisconnectAll, enabled = !state.adbBusy) {
                        Text("Disconnect", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceBadgeRow(dev: AdbDeviceInfo) {
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(8.dp).background(
                    color = if (dev.isConnected) Color(0xFF16A34A) else Color(0xFFF59E0B),
                    shape = CircleShape
                )
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(text = dev.serial, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), fontWeight = FontWeight.Medium)
                dev.model?.let { m -> Text(text = m, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text(
                text = dev.state,
                style = MaterialTheme.typography.labelSmall,
                color = if (dev.isConnected) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun DiscoveryChip(label: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) Color(0xFF16A34A).copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (active) Color(0xFF16A34A).copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
        ),
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable(enabled = active, onClick = onClick)
    ) {
        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(6.dp).background(
                    color = if (active) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    shape = CircleShape
                )
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = if (active) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ShizukuModeSection(
    state: DeviceControlState,
    onRefresh: () -> Unit,
    onRequestPermission: () -> Unit,
    onTestShell: () -> Unit,
    onOpenShizukuApp: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (state.isShizukuReady) Icons.Outlined.CheckCircle else Icons.Outlined.Android,
                    contentDescription = null,
                    tint = if (state.isShizukuReady) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (state.isShizukuReady) "Shizuku Ready" else "Shizuku Setup", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Direct UID 2000 Binder IPC for sub-10ms Virtual Screen & device control without ADB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.shizukuBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            StatusCheckRow("1. Shizuku App", if (state.shizukuAppInstalled) "Installed" else "Not installed", state.shizukuAppInstalled)
            StatusCheckRow("2. Shizuku Service", if (state.shizukuBinderAlive) "Running (API v${state.shizukuVersion ?: "?"} · UID ${state.shizukuUid ?: "?"})" else "Stopped", state.shizukuBinderAlive)
            StatusCheckRow("3. App Permission", if (state.shizukuPermissionGranted) "Authorized" else "Not granted", state.shizukuPermissionGranted)

            state.shizukuError?.let { err ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)) {
                    Text(text = err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.fillMaxWidth().padding(10.dp))
                }
            }
            state.shizukuTestOutput?.let { out ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface) {
                    Text(text = out, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(10.dp))
                }
            }

            when {
                !state.shizukuAppInstalled -> Button(onClick = onOpenShizukuApp, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Download Shizuku")
                }
                !state.shizukuBinderAlive -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = onOpenShizukuApp, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open Shizuku", maxLines = 1)
                    }
                    OutlinedButton(onClick = onRefresh, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Recheck", maxLines = 1)
                    }
                }
                !state.shizukuPermissionGranted -> Button(onClick = onRequestPermission, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Shield, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Grant Shizuku Permission")
                }
                else -> Button(onClick = onTestShell, enabled = !state.shizukuBusy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.shizukuBusy) "Testing…" else "Verify Shizuku Shell (`id`)")
                }
            }
        }
    }
}

@Composable
private fun RootModeSection(state: DeviceControlState, onVerifyRoot: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (state.isRootReady) Icons.Outlined.CheckCircle else Icons.Outlined.Security,
                    contentDescription = null,
                    tint = if (state.isRootReady) Color(0xFF16A34A) else Color(0xFFF59E0B)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (state.isRootReady) "Root Access Ready" else "Root (`su`) Setup", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                    Text("Magisk / KernelSU / APatch superuser backend for Virtual Screen & full OS automation.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.rootBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            StatusCheckRow("1. `su` Binary", state.rootManagerHint ?: "Not detected", state.rootBinaryFound)
            StatusCheckRow("2. Superuser Grant", if (state.rootGranted) "UID 0 Granted" else "Not verified yet", state.rootGranted)
            state.rootSeLinux?.let { sel -> StatusCheckRow("3. SELinux", sel, true) }
            state.rootError?.let { err ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)) {
                    Text(text = err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.fillMaxWidth().padding(10.dp))
                }
            }
            Button(onClick = onVerifyRoot, enabled = !state.rootBusy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.rootGranted) "Re-Verify Root (`su`)" else "Grant & Verify Root Access")
            }
        }
    }
}

@Composable
private fun StatusCheckRow(label: String, value: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(7.dp).background(color = if (ok) Color(0xFF16A34A) else Color(0xFFF59E0B), shape = CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text = value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, color = if (ok) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun CollapsibleLogsCard(
    logs: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(text = "Console Logs (${logs.size})", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (logs.isNotEmpty()) {
                    IconButton(onClick = onCopy, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy Logs", modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onClear, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear Logs", modifier = Modifier.size(16.dp))
                    }
                }
                Icon(imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
            }
            AnimatedVisibility(visible = expanded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = if (logs.isEmpty()) "No logs yet." else logs.takeLast(120).joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
