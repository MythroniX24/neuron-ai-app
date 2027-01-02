package com.neuron.ai.data.device

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import com.neuron.ai.BuildConfig
import com.neuron.ai.IShizukuShellService
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.data.device.vscreen.NeuronAccessibilityService
import com.neuron.ai.data.device.vscreen.VirtualScreenEngine
import com.neuron.ai.data.terminal.LinuxBootstrapInstaller
import com.neuron.ai.data.terminal.LinuxDistro
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class AdbDeviceInfo(
    val serial: String,
    val state: String,
    val model: String? = null,
    val details: String = ""
) {
    val isConnected: Boolean get() = state.equals("device", ignoreCase = true)
}

data class DeviceControlState(
    val selectedMode: DeviceControlMode = DeviceControlMode.ADB,
    // ADB state
    val adbBusy: Boolean = false,
    val adbInstalled: Boolean = false,
    val adbVersion: String? = null,
    val adbDevices: List<AdbDeviceInfo> = emptyList(),
    val adbDevicesOutput: String = "",
    val adbStatusNote: String = "Tap Refresh or Install ADB to check status.",
    val adbError: String? = null,
    val adbInstallPhase: String? = null,
    val adbInstallProgress: Float? = null,
    val pairingPromptActive: Boolean = false,
    val discoveredPairHostPort: String? = null,
    val discoveredConnectHostPort: String? = null,
    val mdnsError: String? = null,
    // Shizuku state
    val shizukuBusy: Boolean = false,
    val shizukuAppInstalled: Boolean = false,
    val shizukuBinderAlive: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val shizukuVersion: Int? = null,
    val shizukuUid: Int? = null,
    val shizukuServiceBound: Boolean = false,
    val shizukuTestOutput: String? = null,
    val shizukuError: String? = null,
    // Root state
    val rootBusy: Boolean = false,
    val rootBinaryFound: Boolean = false,
    val rootGranted: Boolean = false,
    val rootManagerHint: String? = null,
    val rootUidInfo: String? = null,
    val rootSeLinux: String? = null,
    val rootError: String? = null,
    // Shared logs
    val logs: List<String> = emptyList()
) {
    val isAdbConnected: Boolean get() = adbInstalled && adbDevices.any { it.isConnected }
    val isShizukuReady: Boolean get() = shizukuBinderAlive && shizukuPermissionGranted
    val isRootReady: Boolean get() = rootGranted

    fun activeModeReady(): Boolean = when (selectedMode) {
        DeviceControlMode.ADB -> isAdbConnected
        DeviceControlMode.SHIZUKU -> isShizukuReady
        DeviceControlMode.ROOT -> isRootReady
    }

    fun activeModeSummary(): String = when (selectedMode) {
        DeviceControlMode.ADB -> when {
            !adbInstalled -> "ADB not installed"
            isAdbConnected -> "ADB connected (${adbDevices.count { it.isConnected }} device)"
            else -> "ADB installed (pair/connect needed)"
        }
        DeviceControlMode.SHIZUKU -> when {
            !shizukuAppInstalled -> "Shizuku app not installed"
            !shizukuBinderAlive -> "Shizuku not running"
            !shizukuPermissionGranted -> "Shizuku permission needed"
            else -> "Shizuku ready (UID ${shizukuUid ?: 2000})"
        }
        DeviceControlMode.ROOT -> when {
            rootGranted -> "Root granted (UID 0)"
            rootBinaryFound -> "Root su found (tap Verify)"
            else -> "Root not detected"
        }
    }
}

/**
 * Unified Android Device Control coordinator supporting ADB Wireless (with fast .deb installer
 * and native mDNS + notification inline-reply pairing prompt), Shizuku (API v13 UserService),
 * and Root (`su`). Shared cleanly between UI and AI tools ([com.neuron.ai.data.tool.AdbTools]).
 */
class DeviceControlManager(
    context: Context,
    private val dispatchers: DispatcherProvider,
    private val terminalManager: TerminalManager,
    private val linuxBootstrapInstaller: LinuxBootstrapInstaller,
    deferInitialLoad: Boolean = false
) {
    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val adbMutex = Mutex()
    private val shizukuBindMutex = Mutex()

    private val mdnsDiscovery by lazy { AdbMdnsDiscovery(appContext) }

    val virtualScreen: VirtualScreenEngine by lazy {
        VirtualScreenEngine(
            context = appContext,
            dispatchers = dispatchers,
            activeModeProvider = { _state.value.selectedMode },
            shellExecutor = { mode, cmd, timeoutMs ->
                when (mode) {
                    DeviceControlMode.SHIZUKU -> runShizukuShell(cmd, timeoutMs)
                    DeviceControlMode.ROOT -> runRootShell(cmd, timeoutMs)
                    DeviceControlMode.ADB -> executeAdbDeviceCommand(cmd, serial = null, timeoutMs = timeoutMs)
                }
            },
            logSink = { appendLog(it) }
        )
    }

    private val _state = MutableStateFlow(
        if (deferInitialLoad) DeviceControlState()
        else DeviceControlState(
            selectedMode = DeviceControlMode.fromId(prefs.getString(KEY_SELECTED_MODE, null))
        )
    )
    val state: StateFlow<DeviceControlState> = _state.asStateFlow()

    @Volatile
    private var shizukuService: IShizukuShellService? = null
    private var shizukuListenersRegistered = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshShizuku()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shizukuService = null
        updateState {
            it.copy(
                shizukuBinderAlive = false,
                shizukuServiceBound = false,
                shizukuError = "Shizuku service stopped."
            )
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_PERMISSION_REQ_CODE) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            appendLog("[shizuku] Permission ${if (granted) "granted" else "denied"}.")
            updateState {
                it.copy(
                    shizukuPermissionGranted = granted,
                    shizukuError = if (granted) null else "Shizuku permission denied by user."
                )
            }
            if (granted) {
                scope.launch { testShizukuConnection() }
            }
        }
    }

    init {
        if (deferInitialLoad) {
            scope.launch {
                val savedMode = DeviceControlMode.fromId(prefs.getString(KEY_SELECTED_MODE, null))
                updateState { it.copy(selectedMode = savedMode) }
                registerShizukuListeners()
                observeMdnsEndpoints()
            }
        } else {
            registerShizukuListeners()
            scope.launch { observeMdnsEndpoints() }
        }
    }

    private suspend fun observeMdnsEndpoints() {
        mdnsDiscovery.endpoints.collect { ep ->
            val activePrompt = _state.value.pairingPromptActive
            updateState {
                it.copy(
                    discoveredPairHostPort = ep.pairHostPort,
                    discoveredConnectHostPort = ep.connectHostPort,
                    mdnsError = ep.error
                )
            }
            if (activePrompt) {
                AdbPairingNotifier.showSearchingOrReady(
                    context = appContext,
                    pairHostPort = ep.pairHostPort,
                    connectHostPort = ep.connectHostPort
                )
            }
        }
    }

    private fun registerShizukuListeners() {
        if (shizukuListenersRegistered) return
        shizukuListenersRegistered = true
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
        }
    }

    fun selectMode(mode: DeviceControlMode) {
        val changed = _state.value.selectedMode != mode
        prefs.edit().putString(KEY_SELECTED_MODE, mode.id).apply()
        updateState { it.copy(selectedMode = mode) }
        appendLog("[mode] Switched Device Control mode to ${mode.label}.")
        if (changed) {
            scope.launch { virtualScreen.onBackendModeChanged() }
        }
        when (mode) {
            DeviceControlMode.ADB -> scope.launch { refreshAdb() }
            DeviceControlMode.SHIZUKU -> refreshShizuku()
            DeviceControlMode.ROOT -> scope.launch { checkRoot(requestGrant = false) }
        }
    }

    fun clearLogs() {
        updateState { it.copy(logs = emptyList()) }
    }

    // =========================================================================
    // 1. ADB Installation, Status, mDNS Discovery & Notification Pairing Prompt
    // =========================================================================

    fun startMdnsScan() {
        mdnsDiscovery.start()
    }

    fun stopMdnsScan() {
        if (!_state.value.pairingPromptActive) {
            mdnsDiscovery.stop()
        }
    }

    fun startPairingPrompt(): Boolean {
        if (!AdbPairingNotifier.hasNotificationPermission(appContext)) {
            updateState {
                it.copy(adbError = "Notification permission is required to show the pairing prompt.")
            }
            return false
        }
        mdnsDiscovery.start()
        updateState { it.copy(pairingPromptActive = true, adbError = null) }
        val ep = mdnsDiscovery.endpoints.value
        AdbPairingNotifier.showSearchingOrReady(
            context = appContext,
            pairHostPort = ep.pairHostPort,
            connectHostPort = ep.connectHostPort
        )
        appendLog("[adb] Wireless pairing notification prompt started (mDNS scanning active).")
        return true
    }

    fun refreshPairingPrompt(message: String? = null) {
        val ep = mdnsDiscovery.endpoints.value
        AdbPairingNotifier.showSearchingOrReady(
            context = appContext,
            pairHostPort = ep.pairHostPort,
            connectHostPort = ep.connectHostPort,
            feedbackMessage = message
        )
    }

    fun stopPairingPrompt() {
        updateState { it.copy(pairingPromptActive = false) }
        AdbPairingNotifier.cancel(appContext)
        mdnsDiscovery.stop()
        appendLog("[adb] Pairing prompt stopped.")
    }

    suspend fun refreshAdb() = adbMutex.withLock {
        updateState { it.copy(adbBusy = true, adbError = null, adbStatusNote = "Checking ADB binary & connected devices…") }
        try {
            val (vCode, vOut) = runAdbShellRaw(
                title = "adb version",
                command = """
                    mkdir -p "${'$'}{HOME:-/data/data/com.termux/files/home}/.android" "${'$'}{TMPDIR:-/tmp}" 2>/dev/null || true
                    if ! command -v adb >/dev/null 2>&1; then
                      echo "__ADB_MISSING__"
                      exit 127
                    fi
                    adb version | head -n 2
                """.trimIndent(),
                timeoutMs = 20_000L
            )
            val installed = vCode == 0 && !vOut.contains("__ADB_MISSING__")
            val version = vOut.lineSequence()
                .firstOrNull { it.contains("Android Debug Bridge") || it.startsWith("Version") }
                ?.trim()

            var devicesOut = ""
            var parsedDevices = emptyList<AdbDeviceInfo>()
            if (installed) {
                val (_, devOut) = runAdbShellRaw(
                    title = "adb devices -l",
                    command = """
                        mkdir -p "${'$'}{HOME:-/data/data/com.termux/files/home}/.android" "${'$'}{TMPDIR:-/tmp}" 2>/dev/null || true
                        export ADB_MDNS=0
                        adb start-server >/dev/null 2>&1 || true
                        adb devices -l
                    """.trimIndent(),
                    timeoutMs = 25_000L
                )
                devicesOut = devOut
                parsedDevices = parseAdbDevices(devOut)
            }
            val connectedCount = parsedDevices.count { it.isConnected }
            val note = when {
                !installed -> "ADB not installed yet. Run Step 1 to install android-tools."
                connectedCount > 0 -> "ADB ready · $connectedCount connected device(s)."
                else -> "ADB installed · Waiting for Wireless Debugging pair/connect."
            }
            updateState {
                it.copy(
                    adbBusy = false,
                    adbInstalled = installed,
                    adbVersion = version,
                    adbDevices = parsedDevices,
                    adbDevicesOutput = devicesOut,
                    adbStatusNote = note,
                    adbError = null
                )
            }
        } catch (t: Throwable) {
            updateState {
                it.copy(
                    adbBusy = false,
                    adbStatusNote = "ADB check failed.",
                    adbError = t.message ?: "ADB check failed"
                )
            }
        }
    }

    suspend fun installAdb() = adbMutex.withLock {
        if (_state.value.adbBusy) return@withLock
        updateState {
            it.copy(
                adbBusy = true,
                adbError = null,
                adbInstallPhase = "Checking Linux runtime…",
                adbInstallProgress = 0.04f,
                adbStatusNote = "Installing android-tools (ADB)…"
            )
        }
        appendLog("[adb-install] Starting ADB installation…")
        try {
            LinuxEnvironment.initialize(appContext)
            val currentShell = LinuxEnvironment.resolveShell(appContext)
            var ok = false

            if (currentShell.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX) {
                updateState { it.copy(adbInstallPhase = "Installing android-tools via pkg/apt…", adbInstallProgress = 0.25f) }
                val (code, _) = LinuxEnvironment.dpkgMutex.withLock {
                    runAdbShellRaw(
                        title = "pkg install -y android-tools",
                        command = "apt-get update -y && apt-get install -y android-tools && command -v adb >/dev/null 2>&1 && adb version | head -n 2",
                        timeoutMs = 240_000L
                    )
                }
                ok = code == 0
            } else if (currentShell.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_ALPINE) {
                updateState { it.copy(adbInstallPhase = "Installing android-tools in Alpine…", adbInstallProgress = 0.25f) }
                val (code, _) = runAdbShellRaw(
                    title = "apk add android-tools",
                    command = "apk update && apk add --no-cache android-tools && command -v adb >/dev/null 2>&1 && adb version | head -n 2",
                    timeoutMs = 240_000L
                )
                ok = code == 0
            } else {
                // Use Termux parallel HTTPS .deb resolver (automatically bootstraps Termux first if missing!)
                ok = linuxBootstrapInstaller.ensureTermuxAndInstallPackages(
                    packages = listOf("android-tools"),
                    onProgress = { pct, msg ->
                        updateState {
                            it.copy(
                                adbInstallPhase = msg,
                                adbInstallProgress = (pct / 100f).coerceIn(0.05f, 0.94f),
                                adbStatusNote = msg
                            )
                        }
                    },
                    onLog = { line -> appendLog(line) }
                )
                if (!ok) {
                    appendLog("[adb-install] Fast .deb installer did not finish cleanly — trying apt-get fallback…")
                    updateState { it.copy(adbInstallPhase = "Retrying via apt-get…", adbInstallProgress = 0.72f) }
                    val fallbackCmd = """
                        export PATH="/data/data/com.termux/files/usr/bin:/data/data/com.termux/files/usr/bin/applets:${'$'}PATH"
                        export DEBIAN_FRONTEND=noninteractive
                        mkdir -p /data/data/com.termux/cache/apt/archives/partial 2>/dev/null || true
                        (dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true)
                        apt-get update -y </dev/null && apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" android-tools </dev/null
                    """.trimIndent()
                    val (aptCode, _) = LinuxEnvironment.dpkgMutex.withLock {
                        runAdbShellRaw("apt-get install android-tools", fallbackCmd, timeoutMs = 240_000L)
                    }
                    ok = aptCode == 0
                }
            }

            updateState { it.copy(adbInstallPhase = "Verifying adb binary…", adbInstallProgress = 0.96f) }
            val (vCode, vOut) = runAdbShellRaw(
                title = "verify adb",
                command = """
                    mkdir -p "${'$'}{HOME:-/data/data/com.termux/files/home}/.android" "${'$'}{TMPDIR:-/tmp}" 2>/dev/null || true
                    export ADB_MDNS=0
                    command -v adb >/dev/null 2>&1 && adb version | head -n 2
                """.trimIndent(),
                timeoutMs = 20_000L
            )
            val verified = vCode == 0 && !vOut.isBlank()
            val version = vOut.lineSequence()
                .firstOrNull { it.contains("Android Debug Bridge") || it.startsWith("Version") }
                ?.trim()

            updateState {
                it.copy(
                    adbBusy = false,
                    adbInstalled = verified,
                    adbVersion = version ?: it.adbVersion,
                    adbInstallPhase = null,
                    adbInstallProgress = null,
                    adbStatusNote = if (verified) "ADB installed & ready!" else "ADB install did not verify.",
                    adbError = if (verified) null else (vOut.lineSequence().lastOrNull() ?: "Install failed — check Logs.")
                )
            }
            if (verified) {
                mdnsDiscovery.start()
            }
        } catch (t: Throwable) {
            appendLog("[error] ${t.message ?: "ADB installation failed"}")
            updateState {
                it.copy(
                    adbBusy = false,
                    adbInstallPhase = null,
                    adbInstallProgress = null,
                    adbStatusNote = "ADB install failed.",
                    adbError = t.message ?: "ADB install failed"
                )
            }
        }
    }

    /** Enqueues inline pairing code handling on [scope] so broadcast receivers finish immediately. */
    fun submitPairingFromNotificationAsync(rawInput: String) {
        scope.launch {
            runCatching { pairFromNotificationInput(rawInput) }
        }
    }

    /**
     * Handles inline notification replies. Supports:
     * - `"123456"` (uses mDNS discovered pairing endpoint)
     * - `"37123 123456"` or `"192.168.1.5:37123 123456"` (explicit port/host + code)
     */
    suspend fun pairFromNotificationInput(rawInput: String) {
        val tokens = rawInput.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        var explicitPair: String? = null
        var code: String? = null

        when {
            tokens.size == 1 && tokens[0].all { it.isDigit() } && tokens[0].length >= 4 -> {
                code = tokens[0]
            }
            tokens.size >= 2 -> {
                val first = tokens[0]
                val second = tokens[1]
                if (first.all { it.isDigit() } && first.length in 4..5 && !first.contains(':')) {
                    val host = mdnsDiscovery.endpoints.value.pairHostPort?.substringBeforeLast(':')
                        ?: mdnsDiscovery.endpoints.value.connectHostPort?.substringBeforeLast(':')
                        ?: "127.0.0.1"
                    explicitPair = "$host:$first"
                    code = second
                } else {
                    explicitPair = first
                    code = second
                }
            }
        }

        if (code.isNullOrBlank()) {
            AdbPairingNotifier.showSearchingOrReady(
                appContext,
                mdnsDiscovery.endpoints.value.pairHostPort,
                mdnsDiscovery.endpoints.value.connectHostPort,
                feedbackMessage = "Invalid code format — enter 6 digits."
            )
            return
        }

        var pairEndpoint = explicitPair ?: mdnsDiscovery.endpoints.value.pairHostPort
        if (pairEndpoint.isNullOrBlank()) {
            // Brief wait in case mDNS resolved right as notification was replied to
            mdnsDiscovery.start()
            repeat(8) {
                delay(300L)
                pairEndpoint = mdnsDiscovery.endpoints.value.pairHostPort
                if (!pairEndpoint.isNullOrBlank()) return@repeat
            }
        }

        if (pairEndpoint.isNullOrBlank()) {
            AdbPairingNotifier.showSearchingOrReady(
                appContext,
                pairHostPort = null,
                connectHostPort = mdnsDiscovery.endpoints.value.connectHostPort,
                feedbackMessage = "Pairing port not found yet — reply with PORT CODE (e.g. 37123 $code)"
            )
            return
        }

        val result = pairAndConnectInternal(
            pairHostPort = pairEndpoint,
            pairCode = code,
            connectHostPort = mdnsDiscovery.endpoints.value.connectHostPort
        )
        if (result.first) {
            updateState { it.copy(pairingPromptActive = false) }
            AdbPairingNotifier.showResult(
                appContext,
                success = true,
                title = "ADB Paired & Connected",
                detail = result.second
            )
        } else {
            AdbPairingNotifier.showSearchingOrReady(
                appContext,
                pairHostPort = mdnsDiscovery.endpoints.value.pairHostPort,
                connectHostPort = mdnsDiscovery.endpoints.value.connectHostPort,
                feedbackMessage = "Pairing failed: ${result.second.take(80)}"
            )
        }
    }

    suspend fun pairAndConnect(
        pairHostPort: String,
        pairCode: String,
        connectHostPort: String
    ): Pair<Boolean, String> = pairAndConnectInternal(
        pairHostPort = pairHostPort.trim(),
        pairCode = pairCode.trim(),
        connectHostPort = connectHostPort.trim()
    )

    private suspend fun pairAndConnectInternal(
        pairHostPort: String?,
        pairCode: String?,
        connectHostPort: String?
    ): Pair<Boolean, String> = adbMutex.withLock {
        val pair = pairHostPort?.trim().orEmpty()
        val code = pairCode?.trim().orEmpty()
        var connect = connectHostPort?.trim().orEmpty()

        if (pair.isBlank() && connect.isBlank()) {
            val msg = "Enter either Pair IP:PORT + code or Connect IP:PORT."
            updateState { it.copy(adbError = msg) }
            return@withLock false to msg
        }
        if (pair.isNotBlank() && (!HOST_PORT_REGEX.matches(pair) || !code.all { it.isDigit() } || code.length < 4)) {
            val msg = "Invalid Pair IP:PORT or 6-digit pairing code."
            updateState { it.copy(adbError = msg) }
            return@withLock false to msg
        }
        if (connect.isNotBlank() && !HOST_PORT_REGEX.matches(connect)) {
            val msg = "Invalid Connect IP:PORT (example: 192.168.1.20:41567)."
            updateState { it.copy(adbError = msg) }
            return@withLock false to msg
        }

        updateState {
            it.copy(
                adbBusy = true,
                adbError = null,
                adbStatusNote = if (pair.isNotBlank()) "Pairing with $pair…" else "Connecting to $connect…"
            )
        }

        return@withLock try {
            val prep = """
                mkdir -p "${'$'}{HOME:-/data/data/com.termux/files/home}/.android" "${'$'}{TMPDIR:-/tmp}" 2>/dev/null || true
                export ADB_MDNS=0
                command -v adb >/dev/null 2>&1 || { echo "__ADB_MISSING__"; exit 127; }
                adb start-server >/dev/null 2>&1 || true
            """.trimIndent()

            if (pair.isNotBlank()) {
                val (pairExit, pairOut) = runAdbShellRaw(
                    title = "adb pair $pair",
                    command = "$prep\nadb pair ${shellQuote(pair)} ${shellQuote(code)}",
                    timeoutMs = 35_000L
                )
                if (pairExit != 0 || pairOut.contains("Failed", ignoreCase = true) || pairOut.contains("__ADB_MISSING__")) {
                    val errText = if (pairOut.contains("__ADB_MISSING__")) {
                        "ADB is not installed yet — complete Step 1 first."
                    } else {
                        pairOut.lineSequence().lastOrNull { it.isNotBlank() } ?: "Pairing failed (exit $pairExit)"
                    }
                    updateState { it.copy(adbBusy = false, adbStatusNote = "Pairing failed.", adbError = errText) }
                    return@withLock false to errText
                }
            }

            // If user only entered Pair info, wait briefly for mDNS connect service to resolve automatically
            if (connect.isBlank()) {
                repeat(8) {
                    connect = mdnsDiscovery.endpoints.value.connectHostPort.orEmpty()
                    if (connect.isNotBlank()) return@repeat
                    delay(300L)
                }
            }

            val finalCmd = buildString {
                appendLine(prep)
                if (connect.isNotBlank()) {
                    appendLine("adb connect ${shellQuote(connect)}")
                }
                appendLine("adb devices -l")
            }
            val (connExit, connOut) = runAdbShellRaw(
                title = if (connect.isNotBlank()) "adb connect $connect" else "adb devices -l",
                command = finalCmd,
                timeoutMs = 35_000L
            )
            val parsed = parseAdbDevices(connOut)
            val connectedCount = parsed.count { it.isConnected }
            val success = connExit == 0 && (connectedCount > 0 || (pair.isNotBlank() && connect.isBlank()))
            val summary = when {
                connectedCount > 0 -> "Connected ($connectedCount active device)"
                pair.isNotBlank() && connect.isBlank() -> "Paired successfully! Tap Connect once Wireless Debugging port appears."
                else -> connOut.lineSequence().lastOrNull { it.isNotBlank() } ?: "Connect finished (check device list)"
            }
            updateState {
                it.copy(
                    adbBusy = false,
                    adbDevices = parsed,
                    adbDevicesOutput = connOut,
                    adbStatusNote = summary,
                    adbError = if (success) null else summary
                )
            }
            success to summary
        } catch (t: Throwable) {
            val err = t.message ?: "ADB connect error"
            updateState { it.copy(adbBusy = false, adbStatusNote = "Connect failed.", adbError = err) }
            false to err
        }
    }

    suspend fun disconnectAllAdb() = adbMutex.withLock {
        updateState { it.copy(adbBusy = true, adbError = null, adbStatusNote = "Disconnecting ADB targets…") }
        try {
            val (_, out) = runAdbShellRaw(
                title = "adb disconnect",
                command = "export ADB_MDNS=0; adb disconnect || true; adb devices -l",
                timeoutMs = 20_000L
            )
            val parsed = parseAdbDevices(out)
            updateState {
                it.copy(
                    adbBusy = false,
                    adbDevices = parsed,
                    adbDevicesOutput = out,
                    adbStatusNote = "Disconnected wireless ADB sessions."
                )
            }
        } catch (t: Throwable) {
            updateState { it.copy(adbBusy = false, adbError = t.message ?: "Disconnect failed") }
        }
    }

    // =========================================================================
    // 2. Shizuku Status, Permission & Privileged UserService
    // =========================================================================

    fun refreshShizuku() {
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    SHIZUKU_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)

        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val preV11 = if (binderAlive) runCatching { Shizuku.isPreV11() }.getOrDefault(false) else false
        val version = if (binderAlive && !preV11) runCatching { Shizuku.getVersion() }.getOrNull() else null
        val uid = if (binderAlive && !preV11) runCatching { Shizuku.getUid() }.getOrNull() else null
        val permGranted = if (binderAlive && !preV11) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        } else false

        val errMsg = when {
            !installed -> "Shizuku app is not installed."
            !binderAlive -> "Shizuku service is not running. Open Shizuku and start it via Wireless Debugging or Root."
            preV11 -> "Shizuku version is older than v11. Please update Shizuku."
            else -> null
        }

        updateState {
            it.copy(
                shizukuAppInstalled = installed,
                shizukuBinderAlive = binderAlive,
                shizukuPermissionGranted = permGranted,
                shizukuVersion = version,
                shizukuUid = uid,
                shizukuServiceBound = shizukuService != null,
                shizukuError = errMsg
            )
        }
    }

    fun requestShizukuPermission() {
        registerShizukuListeners()
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            updateState {
                it.copy(shizukuError = "Start Shizuku first, then tap Grant Permission.")
            }
            return
        }
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(true)) {
            updateState { it.copy(shizukuError = "Shizuku v11+ is required.") }
            return
        }
        val already = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (already) {
            refreshShizuku()
            scope.launch { testShizukuConnection() }
            return
        }
        runCatching {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQ_CODE)
        }.onFailure { err ->
            updateState { it.copy(shizukuError = err.message ?: "Failed to request Shizuku permission") }
        }
    }

    suspend fun testShizukuConnection(): Pair<Boolean, String> {
        updateState { it.copy(shizukuBusy = true, shizukuError = null) }
        val (code, out) = runShizukuShell("id && uname -r")
        val ok = code == 0 && out.contains("uid=", ignoreCase = true)
        appendLog("[shizuku] Test (exit $code): ${out.take(180)}")
        updateState {
            it.copy(
                shizukuBusy = false,
                shizukuServiceBound = shizukuService != null,
                shizukuTestOutput = out.ifBlank { "exit $code" },
                shizukuError = if (ok) null else out.ifBlank { "Shizuku shell test failed (exit $code)." }
            )
        }
        refreshShizuku()
        return ok to out
    }

    private suspend fun ensureShizukuService(): IShizukuShellService? = shizukuBindMutex.withLock {
        shizukuService?.let { svc ->
            if (svc.asBinder().isBinderAlive) return@withLock svc
            shizukuService = null
        }
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return@withLock null
        if (runCatching { Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED }.getOrDefault(true)) {
            return@withLock null
        }

        val bound = withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<IShizukuShellService?> { cont ->
                val args = Shizuku.UserServiceArgs(
                    ComponentName(appContext.packageName, ShizukuShellService::class.java.name)
                )
                    .daemon(false)
                    .processNameSuffix("shizuku_shell")
                    .version(BuildConfig.VERSION_CODE)

                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        val svc = binder?.let { IShizukuShellService.Stub.asInterface(it) }
                        shizukuService = svc
                        updateState { it.copy(shizukuServiceBound = svc != null) }
                        if (cont.isActive) cont.resume(svc)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        shizukuService = null
                        updateState { it.copy(shizukuServiceBound = false) }
                    }
                }
                runCatching {
                    Shizuku.bindUserService(args, conn)
                }.onFailure { err ->
                    appendLog("[shizuku] bindUserService failed: ${err.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        bound
    }

    suspend fun runShizukuShell(command: String, timeoutMs: Long = 30_000L): Pair<Int, String> = withContext(dispatchers.io) {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return@withContext 1 to "Shizuku binder is not running."
        }
        if (runCatching { Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED }.getOrDefault(true)) {
            return@withContext 1 to "Shizuku permission not granted. Open Settings → Device Control → Shizuku and grant permission."
        }
        val svc = ensureShizukuService()
            ?: return@withContext 1 to "Could not bind Shizuku UserService. Check that Shizuku is running cleanly."
        val effectiveMs = timeoutMs.coerceIn(1_000L, 600_000L)
        runCatching {
            val raw = withTimeoutOrNull(effectiveMs + 3_000L) {
                svc.runShellTimeout(command, effectiveMs)
            }
            if (raw == null) {
                shizukuService = null
                124 to "Shizuku command timed out after ${effectiveMs / 1000}s."
            } else {
                ShizukuShellService.parseResult(raw)
            }
        }.getOrElse { err ->
            shizukuService = null
            1 to (err.message ?: "Shizuku IPC error")
        }
    }

    // =========================================================================
    // 3. Root (`su`) Detection, Verification & Execution
    // =========================================================================

    suspend fun checkRoot(requestGrant: Boolean = true): Pair<Boolean, String> = withContext(dispatchers.io) {
        updateState { it.copy(rootBusy = true, rootError = null) }
        val suPaths = listOf(
            "/sbin/su", "/system/bin/su", "/system/xbin/su",
            "/vendor/bin/su", "/su/bin/su", "/data/local/tmp/su"
        )
        val hasSuBinary = suPaths.any { File(it).exists() } ||
            (System.getenv("PATH")?.split(':')?.any { dir -> File(dir, "su").exists() } == true)

        val managerHint = when {
            File("/data/adb/ksu").exists() -> "KernelSU"
            File("/data/adb/ap").exists() -> "APatch"
            File("/data/adb/magisk").exists() -> "Magisk"
            hasSuBinary -> "su binary"
            else -> null
        }

        if (!requestGrant) {
            updateState {
                it.copy(
                    rootBusy = false,
                    rootBinaryFound = hasSuBinary,
                    rootManagerHint = managerHint
                )
            }
            return@withContext _state.value.rootGranted to (_state.value.rootUidInfo ?: "Tap Verify Root Access to test su")
        }

        val (code, out) = runSuProcess("id; echo __SEL__=$(getenforce 2>/dev/null || echo unknown); uname -r")
        val granted = code == 0 && out.contains("uid=0", ignoreCase = true)
        val uidLine = out.lineSequence().firstOrNull { it.contains("uid=") }?.trim()
        val seLine = out.lineSequence().firstOrNull { it.startsWith("__SEL__=") }?.removePrefix("__SEL__=")?.trim()
        appendLog("[root] check (exit $code): ${out.replace('\n', ' ').take(180)}")

        updateState {
            it.copy(
                rootBusy = false,
                rootBinaryFound = hasSuBinary || granted,
                rootGranted = granted,
                rootManagerHint = managerHint ?: if (granted) "Superuser (su)" else null,
                rootUidInfo = uidLine ?: out.take(180).ifBlank { null },
                rootSeLinux = seLine,
                rootError = if (granted) null else out.ifBlank {
                    "Root access denied or `su` unavailable on this device."
                }
            )
        }
        granted to out
    }

    suspend fun runRootShell(command: String, timeoutMs: Long = 30_000L): Pair<Int, String> = withContext(dispatchers.io) {
        runSuProcess(command, timeoutMs)
    }

    private fun runSuProcess(command: String, timeoutMs: Long = 25_000L): Pair<Int, String> {
        val effectiveTimeoutMs = timeoutMs.coerceIn(1_000L, 600_000L)
        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            runCatching { process.outputStream.close() }
            val buffer = ByteArrayOutputStream()
            val maxBytes = 64 * 1024
            val drainThread = Thread {
                val chunk = ByteArray(4096)
                runCatching {
                    process.inputStream.use { input ->
                        while (true) {
                            val read = input.read(chunk)
                            if (read <= 0) break
                            synchronized(buffer) {
                                val remaining = maxBytes - buffer.size()
                                if (remaining > 0) buffer.write(chunk, 0, minOf(read, remaining))
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = process.waitFor(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                drainThread.join(400L)
                return 124 to "Root command timed out after ${effectiveTimeoutMs / 1000}s (did Superuser dialog dismiss?)"
            }
            drainThread.join(600L)
            process.exitValue() to synchronized(buffer) { buffer.toString(Charsets.UTF_8.name()).trim() }
        } catch (t: Throwable) {
            127 to (t.message ?: "`su` binary could not be executed.")
        }
    }

    // =========================================================================
    // 4. Unified Agent Tool Backend (ADB / Shizuku / Root)
    // =========================================================================

    /**
     * Runs an Android device shell command using the active configured [DeviceControlMode]
     * (`ADB`, `Shizuku`, or `Root`). Automatically respects `serial` when in ADB mode.
     */
    suspend fun executeDeviceShell(
        command: String,
        serial: String? = null,
        timeoutMs: Long = 30_000L
    ): Pair<Int, String> {
        val mode = _state.value.selectedMode
        return when (mode) {
            DeviceControlMode.SHIZUKU -> runShizukuShell(command, timeoutMs = timeoutMs)
            DeviceControlMode.ROOT -> runRootShell(command, timeoutMs = timeoutMs)
            DeviceControlMode.ADB -> executeAdbDeviceCommand(command, serial = serial, timeoutMs = timeoutMs)
        }
    }

    private suspend fun executeAdbDeviceCommand(
        command: String,
        serial: String? = null,
        timeoutMs: Long = 30_000L
    ): Pair<Int, String> {
        val targetFlag = serial?.takeIf { SERIAL_REGEX.matches(it) }?.let { "-s '$it'" }.orEmpty()
        val script = """
            mkdir -p "${'$'}{HOME:-/data/data/com.termux/files/home}/.android" "${'$'}{TMPDIR:-/tmp}" 2>/dev/null || true
            export ADB_MDNS=0
            if ! command -v adb >/dev/null 2>&1; then
              echo "__ADB_MISSING__"
              exit 127
            fi
            adb start-server >/dev/null 2>&1 || true
            adb $targetFlag shell ${shellQuote(command)}
        """.trimIndent()
        return runAdbShellRaw("adb shell", script, timeoutMs = timeoutMs)
    }

    /**
     * Safely appends Neuron's read-only [NeuronAccessibilityService] to
     * `enabled_accessibility_services` via the active privileged backend without
     * disturbing any already-enabled services.
     */
    suspend fun enableAccessibilityViaPrivileged(): Pair<Boolean, String> = withContext(dispatchers.io) {
        val svcComponent = "${appContext.packageName}/${NeuronAccessibilityService::class.java.name}"
        val shortComponent = "${appContext.packageName}/.data.device.vscreen.NeuronAccessibilityService"
        val (_, existing) = executeDeviceShell("settings get secure enabled_accessibility_services", timeoutMs = 8_000L)
        val cleaned = existing.trim().takeUnless { it == "null" || it.isBlank() }.orEmpty()
        val parts = cleaned.split(':').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (svcComponent !in parts && shortComponent !in parts) {
            parts += svcComponent
        }
        val joined = parts.joinToString(":")
        val (code, out) = executeDeviceShell(
            "settings put secure enabled_accessibility_services ${shellQuote(joined)} && settings put secure accessibility_enabled 1",
            timeoutMs = 8_000L
        )
        if (code == 0) {
            delay(250L)
            virtualScreen.notifyAccessibilityChanged()
            appendLog("[a11y] Enabled $svcComponent via ${_state.value.selectedMode.label}.")
            true to "Neuron Accessibility Service enabled."
        } else {
            false to out.ifBlank { "Could not enable Accessibility Service (grant WRITE_SECURE_SETTINGS or enable in Android Settings)." }
        }
    }

    suspend fun runAdbShellRaw(
        title: String,
        command: String,
        timeoutMs: Long = 60_000L
    ): Pair<Int, String> {
        appendLog("$ $title")
        val session = terminalManager.sessionFor("adb-wireless-ui", null, null)
        val before = session.output.value.lastOrNull()?.seq ?: 0L
        val exit = session.execute(command = command, timeoutMs = timeoutMs, workingDir = null)
        val lines = session.output.value.filter { it.seq > before }
        val out = lines.joinToString("\n") { l ->
            if (l.stream == TerminalLine.Stream.STDERR) "[err] ${l.text}" else l.text
        }.trim()
        if (out.isNotBlank()) {
            out.lines().takeLast(60).forEach { appendLog(it) }
        }
        appendLog("[exit $exit]")
        return exit to out
    }

    private fun parseAdbDevices(rawOutput: String): List<AdbDeviceInfo> {
        return rawOutput.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") && !it.startsWith("[err]") }
            .mapNotNull { line ->
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 2) return@mapNotNull null
                val serial = parts[0]
                val devState = parts[1]
                val model = parts.firstOrNull { it.startsWith("model:") }?.substringAfter("model:")
                AdbDeviceInfo(
                    serial = serial,
                    state = devState,
                    model = model,
                    details = parts.drop(2).joinToString(" ")
                )
            }
            .toList()
    }

    private fun appendLog(line: String) {
        if (line.isBlank()) return
        updateState { current ->
            val updated = (current.logs + line).takeLast(250)
            current.copy(logs = updated)
        }
    }

    private inline fun updateState(transform: (DeviceControlState) -> DeviceControlState) {
        synchronized(this) {
            _state.value = transform(_state.value)
        }
    }

    companion object {
        private const val PREFS_NAME = "neuron_device_control"
        private const val KEY_SELECTED_MODE = "selected_mode"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val SHIZUKU_PERMISSION_REQ_CODE = 4402
        private val HOST_PORT_REGEX = Regex("^[a-zA-Z0-9._\\-:\\[\\]]+:\\d{2,5}$")
        private val SERIAL_REGEX = Regex("^[a-zA-Z0-9._:\\-\\[\\]]+$")

        fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
    }
}
