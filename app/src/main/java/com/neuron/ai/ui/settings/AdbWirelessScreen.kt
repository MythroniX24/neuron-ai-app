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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Android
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
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WifiFind
import androidx.compose.material3.Button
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.neuron.ai.data.device.AdbDeviceInfo
import com.neuron.ai.data.device.AdbPairingNotifier
import com.neuron.ai.data.device.DeviceControlManager
import com.neuron.ai.data.device.DeviceControlMode
import com.neuron.ai.data.device.DeviceControlState
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronSlidingPillTrack
import com.neuron.ai.ui.components.neuronHorizontalStepTransition
import com.neuron.ai.ui.components.screenContentEntrance
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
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
    val state by manager.state.collectAsStateWithLifecycle()

    var pairHostPort by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var connectHostPort by remember { mutableStateOf("") }
    var logsExpanded by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            manager.startPairingPrompt()
        }
    }

    // Auto-fill mDNS discovered endpoints whenever fields are blank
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

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(220L)
        manager.refreshAdb()
        manager.refreshShizuku()
        scope.launch { manager.checkRoot(requestGrant = false) }
        if (manager.state.value.adbInstalled) {
            manager.startMdnsScan()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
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
            val ok = runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (ok) break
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Device Control", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = state.activeModeSummary(),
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

            // Top 3-Option Mode Selector: ADB / Shizuku / Root
            item {
                ModeSelectorCard(
                    selected = state.selectedMode,
                    state = state,
                    onSelect = { manager.selectMode(it) }
                )
            }

            item {
                AnimatedContent(
                    targetState = state.selectedMode,
                    transitionSpec = {
                        neuronHorizontalStepTransition(forward = targetState.ordinal >= initialState.ordinal)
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

            // Expandable Logs Card (clean, shared across modes)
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

@Composable
private fun ModeSelectorCard(
    selected: DeviceControlMode,
    state: DeviceControlState,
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Control Backend",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Used by AI & device tools",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = iconTint
                        )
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
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(color = dotColor, shape = CircleShape)
                        )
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
    // 1. Status & Step Progress Card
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

            // Determinate progress bar during ADB installation!
            AnimatedVisibility(visible = state.adbBusy && state.adbInstallProgress != null) {
                val progress = state.adbInstallProgress ?: 0f
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                }
            }

            state.adbVersion?.let { ver ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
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

            if (state.adbDevices.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.adbDevices.forEach { dev ->
                        DeviceBadgeRow(dev)
                    }
                }
            }
        }
    }

    // 2. Step 1 Gate OR Step 2 Wireless Pairing & Connect
    if (!state.adbInstalled) {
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
                Text("Install ADB First", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "Install `android-tools` inside Neuron's Termux runtime so wireless pairing, `adb pair`, `adb connect`, logcat, and shell tools work reliably.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    onClick = onInstallAdb,
                    enabled = !state.adbBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (state.adbBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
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
                    FilledTonalButton(onClick = onOpenSetup, enabled = !state.adbBusy) {
                        Text("Environment Setup", maxLines = 1)
                    }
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

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Step 2 (Wireless Pairing & Notification Prompt) unlocks right after ADB installs.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    } else {
        // Notification Pairing Prompt & Live mDNS Discovery Card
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
                    Icon(
                        imageVector = Icons.Outlined.WifiFind,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Quick Wireless Pairing Prompt", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "No split-screen needed — reply to the notification with your 6-digit code while Android's pairing dialog stays open.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Live mDNS status pills
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DiscoveryChip(
                        label = state.discoveredPairHostPort?.let { "Pair: $it" } ?: "Scanning Pair port…",
                        active = state.discoveredPairHostPort != null,
                        onClick = {
                            state.discoveredPairHostPort?.let(onPairHostPortChange)
                        }
                    )
                    DiscoveryChip(
                        label = state.discoveredConnectHostPort?.let { "Connect: $it" } ?: "Scanning Connect port…",
                        active = state.discoveredConnectHostPort != null,
                        onClick = {
                            state.discoveredConnectHostPort?.let(onConnectHostPortChange)
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                        Text(
                            text = if (state.pairingPromptActive) "Stop Prompt" else "Pairing Notification",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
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

        // Manual / Auto-Filled Pair & Connect Card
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
                Text("Pair & Connect", fontWeight = FontWeight.SemiBold)

                OutlinedTextField(
                    value = pairHostPort,
                    onValueChange = onPairHostPortChange,
                    label = { Text("Pair IP:PORT (auto-detected when open)") },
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
                    label = { Text("Connect IP:PORT (auto-detected)") },
                    placeholder = { Text("192.168.1.20:41567") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Enter Pair IP:PORT + code to pair first, or Connect IP:PORT directly if already paired.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPairAndConnect,
                        enabled = !state.adbBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (state.adbBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Working…", maxLines = 1)
                        } else {
                            Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pair & Connect", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    OutlinedButton(
                        onClick = onDisconnectAll,
                        enabled = !state.adbBusy
                    ) {
                        Text("Disconnect", maxLines = 1)
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = onInstallAdb, enabled = !state.adbBusy) {
                        Icon(Icons.Outlined.Build, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Reinstall ADB", maxLines = 1)
                    }
                    OutlinedButton(onClick = onOpenTerminal) {
                        Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open Shell", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceBadgeRow(dev: AdbDeviceInfo) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(
                        color = if (dev.isConnected) Color(0xFF16A34A) else Color(0xFFF59E0B),
                        shape = CircleShape
                    )
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = dev.serial,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.Medium
                )
                dev.model?.let { m ->
                    Text(
                        text = m,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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
private fun DiscoveryChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) Color(0xFF16A34A).copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (active) Color(0xFF16A34A).copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = active, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(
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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (state.isShizukuReady) Icons.Outlined.CheckCircle else Icons.Outlined.Android,
                    contentDescription = null,
                    tint = if (state.isShizukuReady) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (state.isShizukuReady) "Shizuku Ready" else "Shizuku Setup",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Run privileged shell & Android inspection directly via Shizuku without installing Termux ADB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.shizukuBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

            StatusCheckRow("1. Shizuku App", if (state.shizukuAppInstalled) "Installed" else "Not installed", state.shizukuAppInstalled)
            StatusCheckRow(
                "2. Shizuku Service",
                if (state.shizukuBinderAlive) "Running (API v${state.shizukuVersion ?: "?"} · UID ${state.shizukuUid ?: "?"})" else "Stopped",
                state.shizukuBinderAlive
            )
            StatusCheckRow(
                "3. App Permission",
                if (state.shizukuPermissionGranted) "Authorized" else "Not granted",
                state.shizukuPermissionGranted
            )

            state.shizukuError?.let { err ->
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

            state.shizukuTestOutput?.let { out ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = out,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }

            when {
                !state.shizukuAppInstalled -> {
                    Button(onClick = onOpenShizukuApp, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Download Shizuku")
                    }
                }
                !state.shizukuBinderAlive -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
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
                }
                !state.shizukuPermissionGranted -> {
                    Button(onClick = onRequestPermission, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.Shield, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Grant Shizuku Permission")
                    }
                }
                else -> {
                    Button(onClick = onTestShell, enabled = !state.shizukuBusy, modifier = Modifier.fillMaxWidth()) {
                        if (state.shizukuBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Testing Shell…")
                        } else {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Test Privileged Shell (`id`)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RootModeSection(
    state: DeviceControlState,
    onVerifyRoot: () -> Unit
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
                Icon(
                    imageVector = if (state.isRootReady) Icons.Outlined.CheckCircle else Icons.Outlined.Security,
                    contentDescription = null,
                    tint = if (state.isRootReady) Color(0xFF16A34A) else Color(0xFFF59E0B)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (state.isRootReady) "Root Access Ready" else "Root (`su`) Setup",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Use Magisk, KernelSU, or APatch superuser (`su`) directly for logcat, package dumps, and shell control.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.rootBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

            StatusCheckRow("1. `su` Binary", state.rootManagerHint ?: "Not detected", state.rootBinaryFound)
            StatusCheckRow("2. Superuser Grant", if (state.rootGranted) "UID 0 Granted" else "Not verified yet", state.rootGranted)
            state.rootSeLinux?.let { sel ->
                StatusCheckRow("3. SELinux", sel, true)
            }

            state.rootError?.let { err ->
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

            state.rootUidInfo?.let { info ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = info,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }

            Button(
                onClick = onVerifyRoot,
                enabled = !state.rootBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state.rootBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Requesting Root (`su`)…")
                } else {
                    Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.rootGranted) "Re-Verify Root (`su`)" else "Grant & Verify Root Access")
                }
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
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(
                        color = if (ok) Color(0xFF16A34A) else Color(0xFFF59E0B),
                        shape = CircleShape
                    )
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = if (ok) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurface
            )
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
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Console Logs (${logs.size})",
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (logs.isNotEmpty()) {
                    IconButton(onClick = onCopy, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy Logs", modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onClear, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear Logs", modifier = Modifier.size(16.dp))
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null
                )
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
