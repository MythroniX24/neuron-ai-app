package com.neuron.ai.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.neuron.ai.data.terminal.TerminalManager
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.screenContentEntrance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class AdbUiState(
    val busy: Boolean = false,
    val adbInstalled: Boolean = false,
    val adbVersion: String? = null,
    val devicesOutput: String = "",
    val statusNote: String = "Not checked yet.",
    val lastError: String? = null
)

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
    val terminalManager = container.terminalManager

    var state by remember { mutableStateOf(AdbUiState()) }
    var pairHostPort by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var connectHostPort by remember { mutableStateOf("") }
    val logs = remember { mutableStateListOf<String>() }

    fun appendLog(line: String) {
        if (line.isBlank()) return
        logs.add(line)
        if (logs.size > 250) repeat(logs.size - 250) { logs.removeAt(0) }
    }

    suspend fun runShell(title: String, command: String, timeoutMs: Long = 120_000L): Pair<Int, String> {
        appendLog("$ $title")
        val session = terminalManager.sessionFor("adb-wireless-ui", null, null)
        val before = session.output.value.lastOrNull()?.seq ?: 0L
        val exit = session.execute(command = command, timeoutMs = timeoutMs, workingDir = null)
        val lines = session.output.value.filter { it.seq > before }
        val out = lines.joinToString("\n") { l ->
            if (l.stream == com.neuron.ai.data.terminal.TerminalLine.Stream.STDERR) "[err] ${l.text}" else l.text
        }.trim()
        if (out.isNotBlank()) out.lines().takeLast(120).forEach { appendLog(it) }
        appendLog("[exit $exit]")
        return exit to out
    }

    fun refresh() {
        if (state.busy) return
        scope.launch {
            state = state.copy(busy = true, lastError = null, statusNote = "Checking ADB...")
            try {
                val (vCode, vOut) = withContext(Dispatchers.IO) {
                    runShell("adb version", "command -v adb >/dev/null 2>&1 && adb version | head -n 2 || echo __ADB_MISSING__")
                }
                val installed = vCode == 0 && !vOut.contains("__ADB_MISSING__")
                val version = vOut.lineSequence().firstOrNull { it.contains("Android Debug Bridge") || it.startsWith("Version") }?.trim()
                val devices = if (installed) {
                    withContext(Dispatchers.IO) { runShell("adb devices -l", "adb devices -l", timeoutMs = 30_000L).second }
                } else ""
                state = state.copy(
                    busy = false,
                    adbInstalled = installed,
                    adbVersion = version,
                    devicesOutput = devices,
                    statusNote = if (installed) "ADB ready." else "ADB not installed in Linux/Termux runtime.",
                    lastError = null
                )
            } catch (t: Throwable) {
                state = state.copy(busy = false, lastError = t.message ?: "Check failed", statusNote = "Check failed.")
            }
        }
    }

    fun installAdb() {
        if (state.busy) return
        scope.launch {
            state = state.copy(busy = true, lastError = null, statusNote = "Installing android-tools...")
            try {
                val cmd = """
                    if command -v pkg >/dev/null 2>&1; then
                      pkg update -y || true
                      pkg install -y android-tools
                    elif command -v apk >/dev/null 2>&1; then
                      apk update
                      apk add android-tools
                    elif command -v apt-get >/dev/null 2>&1; then
                      apt-get update -y
                      apt-get install -y adb android-tools-adb || apt-get install -y android-tools-adb
                    else
                      echo "No supported package manager found (pkg/apk/apt-get)."
                      exit 1
                    fi
                    command -v adb >/dev/null 2>&1 && adb version | head -n 2
                """.trimIndent()
                val (code, out) = withContext(Dispatchers.IO) { runShell("install android-tools", cmd, timeoutMs = 300_000L) }
                val ok = code == 0 && !out.contains("No supported package manager")
                state = state.copy(
                    busy = false,
                    adbInstalled = ok || state.adbInstalled,
                    statusNote = if (ok) "android-tools installed." else "Install failed.",
                    lastError = if (ok) null else out.lineSequence().lastOrNull()?.take(180)
                )
                refresh()
            } catch (t: Throwable) {
                state = state.copy(busy = false, lastError = t.message ?: "Install failed", statusNote = "Install failed.")
            }
        }
    }

    fun pairAndConnect() {
        if (state.busy) return
        val connect = connectHostPort.trim()
        val pair = pairHostPort.trim()
        val code = pairCode.trim()
        val hostPortRegex = Regex("^[a-zA-Z0-9._\\-:\\[\\]]+:\\d{2,5}$")
        if (!hostPortRegex.matches(connect)) {
            state = state.copy(lastError = "Connect IP:PORT invalid (example: 192.168.1.20:5555)")
            return
        }
        if (pair.isNotBlank() && (!hostPortRegex.matches(pair) || code.length < 4)) {
            state = state.copy(lastError = "Pair IP:PORT or pairing code invalid")
            return
        }
        scope.launch {
            state = state.copy(busy = true, lastError = null, statusNote = "Connecting...")
            try {
                val cmd = buildString {
                    appendLine("command -v adb >/dev/null 2>&1 || { echo __ADB_MISSING__; exit 127; }")
                    if (pair.isNotBlank()) {
                        appendLine("adb pair ${shellQuote(pair)} ${shellQuote(code)}")
                    }
                    appendLine("adb connect ${shellQuote(connect)}")
                    appendLine("adb devices -l")
                }
                val (codeExit, out) = withContext(Dispatchers.IO) { runShell("adb pair/connect", cmd, timeoutMs = 60_000L) }
                state = state.copy(
                    busy = false,
                    devicesOutput = out,
                    statusNote = if (codeExit == 0) "Connect command finished." else "Connect failed.",
                    lastError = if (codeExit == 0) null else out.lineSequence().lastOrNull()?.take(180)
                )
            } catch (t: Throwable) {
                state = state.copy(busy = false, lastError = t.message ?: "Connect failed", statusNote = "Connect failed.")
            }
        }
    }

    fun disconnectAll() {
        if (state.busy) return
        scope.launch {
            state = state.copy(busy = true, lastError = null, statusNote = "Disconnecting...")
            try {
                val (_, out) = withContext(Dispatchers.IO) { runShell("adb disconnect", "adb disconnect || true; adb devices -l", timeoutMs = 30_000L) }
                state = state.copy(busy = false, devicesOutput = out, statusNote = "Disconnected.")
            } catch (t: Throwable) {
                state = state.copy(busy = false, lastError = t.message ?: "Disconnect failed")
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ADB Wireless", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { refresh() }, enabled = !state.busy) {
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
            item { Spacer(Modifier.height(4.dp)) }

            item {
                StatusCard(state = state, onOpenSetup = onOpenSetup, onOpenTerminal = onOpenTerminal)
            }

            item {
                GuideCard(
                    onOpenWirelessSettings = {
                        val intents = listOf(
                            Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS"),
                            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                            Intent(Settings.ACTION_SETTINGS)
                        )
                        for (i in intents) {
                            val ok = runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
                            if (ok) break
                        }
                    },
                    onCopy = { clipboard.setText(AnnotatedString(it)) }
                )
            }

            item {
                ActionCard(
                    busy = state.busy,
                    adbInstalled = state.adbInstalled,
                    onInstall = { installAdb() },
                    onRefresh = { refresh() },
                    onDisconnect = { disconnectAll() }
                )
            }

            item {
                PairConnectCard(
                    busy = state.busy,
                    pairHostPort = pairHostPort,
                    pairCode = pairCode,
                    connectHostPort = connectHostPort,
                    onPairHostPort = { pairHostPort = it },
                    onPairCode = { pairCode = it },
                    onConnectHostPort = { connectHostPort = it },
                    onConnect = { pairAndConnect() }
                )
            }

            item {
                OutputCard(title = "Devices", body = state.devicesOutput.ifBlank { "No device output yet." }, onCopy = { clipboard.setText(AnnotatedString(state.devicesOutput)) })
            }

            item {
                OutputCard(title = "Logs", body = if (logs.isEmpty()) "No logs yet." else logs.takeLast(120).joinToString("\n"), onCopy = { clipboard.setText(AnnotatedString(logs.joinToString("\n"))) })
            }

            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun StatusCard(
    state: AdbUiState,
    onOpenSetup: () -> Unit,
    onOpenTerminal: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (state.adbInstalled) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = if (state.adbInstalled) Color(0xFF16A34A) else Color(0xFFF59E0B)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (state.adbInstalled) "ADB ready" else "ADB setup needed", fontWeight = FontWeight.SemiBold)
                    Text(state.statusNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            state.adbVersion?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.lastError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onOpenSetup) { Text("Setup Screen") }
                OutlinedButton(onClick = onOpenTerminal) { Text("Terminal") }
            }
        }
    }
}

@Composable
private fun GuideCard(
    onOpenWirelessSettings: () -> Unit,
    onCopy: (String) -> Unit
) {
    val steps = listOf(
        "Install android-tools (button below).",
        "Developer Options → Wireless debugging ON (same Wi-Fi).",
        "Tap 'Pair device with pairing code'. Use split-screen so the pairing dialog stays open (port/code changes if it closes).",
        "Enter Pair IP:PORT + Pairing code. Then enter Connect IP:PORT from the main Wireless debugging screen (different port).",
        "Tap Pair & Connect. If already paired before, only Connect IP:PORT is needed."
    )
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Guide", fontWeight = FontWeight.SemiBold)
            steps.forEachIndexed { i, s ->
                Row(verticalAlignment = Alignment.Top) {
                    Text("${i + 1}.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(22.dp))
                    Text(s, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onOpenWirelessSettings) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open Wireless Debugging")
                }
                OutlinedButton(onClick = { onCopy("pkg install android-tools") }) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy install cmd")
                }
            }
        }
    }
}

@Composable
private fun ActionCard(
    busy: Boolean,
    adbInstalled: Boolean,
    onInstall: () -> Unit,
    onRefresh: () -> Unit,
    onDisconnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Actions", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onInstall, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (adbInstalled) "Reinstall" else "Install ADB")
                }
                OutlinedButton(onClick = onRefresh, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Refresh")
                }
            }
            OutlinedButton(onClick = onDisconnect, enabled = !busy) {
                Text("Disconnect all")
            }
        }
    }
}

@Composable
private fun PairConnectCard(
    busy: Boolean,
    pairHostPort: String,
    pairCode: String,
    connectHostPort: String,
    onPairHostPort: (String) -> Unit,
    onPairCode: (String) -> Unit,
    onConnectHostPort: (String) -> Unit,
    onConnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Pair & Connect", fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = pairHostPort,
                onValueChange = onPairHostPort,
                label = { Text("Pair IP:PORT (from pairing dialog)") },
                placeholder = { Text("192.168.1.20:37123") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = pairCode,
                onValueChange = onPairCode,
                label = { Text("Pairing code (6 digits)") },
                placeholder = { Text("123456") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = connectHostPort,
                onValueChange = onConnectHostPort,
                label = { Text("Connect IP:PORT (from Wireless debugging screen)") },
                placeholder = { Text("192.168.1.20:41567") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "Pair port and connect port are different.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onConnect, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Pair & Connect")
            }
        }
    }
}

@Composable
private fun OutputCard(
    title: String,
    body: String,
    onCopy: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
