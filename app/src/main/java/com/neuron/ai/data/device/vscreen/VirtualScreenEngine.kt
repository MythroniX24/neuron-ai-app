/*
 * Neuron AI — Unified Virtual Screen & Ultra-Fast Phone Automation Engine
 *
 * Integrates Agent-VScreen VirtualDisplay + Binder IPC injection + Accessibility
 * tree inspection + event-driven settle waits directly into Neuron's DeviceControlManager.
 */
package com.neuron.ai.data.device.vscreen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.data.device.DeviceControlMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Single coordinator for Android Virtual Display creation, third-party app launching
 * (using the real device's apps and accounts on an isolated virtual display),
 * ultra-fast IPC input injection, UI inspection/caching, batch execution, and
 * real-time telemetry.
 */
class VirtualScreenEngine(
    context: Context,
    private val dispatchers: DispatcherProvider,
    private val activeModeProvider: () -> DeviceControlMode,
    private val shellExecutor: suspend (DeviceControlMode, String, Long) -> Pair<Int, String>,
    private val logSink: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val lifecycleMutex = Mutex()
    private val actionMutex = Mutex()

    private val remote = VScreenRemoteClient(
        context = appContext,
        activeModeProvider = activeModeProvider,
        shellRunner = shellExecutor
    ).apply {
        onConnectionLost = {
            scope.launch { handleBinderLost() }
        }
    }

    private var activeDisplay: VScreenDisplay? = null
    private var telemetryJob: Job? = null
    private var keepAwakeCounter = 0

    private val _state = MutableStateFlow(VirtualScreenRuntimeSnapshot(config = loadSavedConfig()))
    val state: StateFlow<VirtualScreenRuntimeSnapshot> = _state.asStateFlow()

    @Volatile
    private var cachedSnapshot: VScreenUiSnapshot? = null

    @Volatile
    private var lastReportedSnapshot: VScreenUiSnapshot? = null

    private val latencySamples = ArrayDeque<Long>(48)
    private val recentMetrics = ArrayDeque<AutomationActionMetric>(32)

    data class ActionExecutionResult(
        val ok: Boolean,
        val message: String,
        val durationMs: Long,
        val backend: String,
        val uiChanged: Boolean = false
    )

    private fun loadSavedConfig(): VirtualScreenConfig {
        return VirtualScreenConfig(
            width = prefs.getInt("width", 720).coerceIn(360, 1440),
            height = prefs.getInt("height", 1600).coerceIn(480, 3200),
            dpi = prefs.getInt("dpi", 320).coerceIn(160, 640),
            orientation = VirtualScreenOrientation.fromId(prefs.getString("orientation", null)),
            targetFps = prefs.getInt("target_fps", 30).coerceIn(5, 60),
            speedProfile = AutomationSpeedProfile.fromId(prefs.getString("speed_profile", null)),
            hideSoftKeyboard = prefs.getBoolean("hide_soft_keyboard", true),
            muteAudio = prefs.getBoolean("mute_audio", false),
            keepMainFocus = prefs.getBoolean("keep_main_focus", true)
        )
    }

    fun updateConfig(transform: (VirtualScreenConfig) -> VirtualScreenConfig) {
        val next = transform(_state.value.config)
        prefs.edit()
            .putInt("width", next.width)
            .putInt("height", next.height)
            .putInt("dpi", next.dpi)
            .putString("orientation", next.orientation.id)
            .putInt("target_fps", next.targetFps)
            .putString("speed_profile", next.speedProfile.id)
            .putBoolean("hide_soft_keyboard", next.hideSoftKeyboard)
            .putBoolean("mute_audio", next.muteAudio)
            .putBoolean("keep_main_focus", next.keepMainFocus)
            .apply()
        activeDisplay?.minFrameIntervalMs = next.minFrameIntervalMs()
        if (next.orientation == VirtualScreenOrientation.LANDSCAPE) {
            activeDisplay?.turnOverride = null
        }
        updateRuntime { it.copy(config = next) }
    }

    fun isVirtualDisplayActive(): Boolean = activeDisplay?.let { !it.released } == true

    fun activeDisplayIdOrMain(): Int = activeDisplay?.takeIf { !it.released }?.displayId ?: Display.DEFAULT_DISPLAY

    fun previewBitmap(): Bitmap? = activeDisplay?.takeIf { !it.released }?.previewFrame()

    fun setPreviewActive(viewer: Any, active: Boolean, longSidePx: Int = 720) {
        val d = activeDisplay?.takeIf { !it.released } ?: return
        if (active) {
            val interval = _state.value.config.minFrameIntervalMs()
            d.setPreview(viewer, interval, longSidePx)
        } else {
            d.clearPreview(viewer)
        }
    }

    fun notifyAccessibilityChanged() {
        val connected = NeuronAccessibilityService.getInstance() != null
        updateRuntime { it.copy(accessibilityConnected = connected) }
    }

    suspend fun ensureStarted(configOverride: VirtualScreenConfig? = null): Result<VScreenDisplay> {
        configOverride?.let { overrideCfg -> updateConfig { overrideCfg } }
        val stale = activeDisplay?.takeIf { !it.released && (!it.shellOwned || !remote.isConnected()) }
        if (stale != null) {
            stop(shutdownDaemon = false)
        }
        return lifecycleMutex.withLock {
            withContext(dispatchers.io) {
                val existing = activeDisplay?.takeIf { !it.released && it.shellOwned && remote.isConnected() }
                if (existing != null) {
                    if (existing.parked) {
                        existing.unpark { id, surf -> remote.setSurface(id, surf) }
                    }
                    updateRuntime {
                        it.copy(
                            lifecycle = if (it.agentPaused) VirtualScreenLifecycleState.PAUSED else VirtualScreenLifecycleState.ACTIVE,
                            displayId = existing.displayId,
                            width = existing.width,
                            height = existing.height,
                            dpi = existing.dpi,
                            shellOwned = existing.shellOwned,
                            trusted = existing.trusted,
                            daemonPath = remote.daemonPath,
                            daemonUid = remote.daemonUid,
                            accessibilityConnected = NeuronAccessibilityService.getInstance() != null
                        )
                    }
                    return@withContext Result.success(existing)
                }

                updateRuntime {
                    it.copy(
                        lifecycle = VirtualScreenLifecycleState.STARTING,
                        lastError = null,
                        accessibilityConnected = NeuronAccessibilityService.getInstance() != null
                    )
                }

                val connRes = remote.ensureConnected()
                if (connRes.isFailure) {
                    val err = connRes.exceptionOrNull()?.message ?: "Device Control backend not ready"
                    logSink("[vscreen] Service connection failed: $err")
                    updateRuntime {
                        it.copy(
                            lifecycle = VirtualScreenLifecycleState.ERROR,
                            lastError = err
                        )
                    }
                    return@withContext Result.failure(
                        connRes.exceptionOrNull() ?: IllegalStateException(err)
                    )
                }

                val cfg = _state.value.config
                val (effW, effH) = cfg.effectiveDimensions()
                val created = VScreenDisplay.createWithShell(
                    context = appContext,
                    width = effW,
                    height = effH,
                    dpi = cfg.dpi,
                    remoteCreate = { name, w, h, dpi, surf ->
                        remote.createDisplay(name, w, h, dpi, surf)
                    }
                )

                created.onFailure { err ->
                    updateRuntime {
                        it.copy(
                            lifecycle = VirtualScreenLifecycleState.ERROR,
                            lastError = err.message ?: "Failed to create Virtual Display"
                        )
                    }
                    logSink("[vscreen] Create failed: ${err.message}")
                    return@withContext Result.failure(err)
                }

                val display = created.getOrThrow()
                display.minFrameIntervalMs = cfg.minFrameIntervalMs()
                display.onGeometryChanged = {
                    val cur = activeDisplay
                    if (cur === display) {
                        cachedSnapshot = null
                        updateRuntime {
                            it.copy(width = cur.width, height = cur.height)
                        }
                    }
                }
                activeDisplay = display
                cachedSnapshot = null
                remote.bumpEpoch()
                remote.fence(display.displayId, remote.currentEpoch(), agentAllowed = true)

                if (cfg.hideSoftKeyboard && display.shellOwned) {
                    remote.hideIme(display.displayId)
                }
                if (display.shellOwned) {
                    remote.wakeDisplay(display.displayId)
                }

                logSink(
                    "[vscreen] Created display #${display.displayId} (${display.width}x${display.height}@${display.dpi}dpi " +
                        "shellOwned=${display.shellOwned} trusted=${display.trusted})"
                )

                updateRuntime {
                    it.copy(
                        lifecycle = VirtualScreenLifecycleState.ACTIVE,
                        displayId = display.displayId,
                        width = display.width,
                        height = display.height,
                        dpi = display.dpi,
                        shellOwned = display.shellOwned,
                        trusted = display.trusted,
                        daemonPath = if (display.shellOwned) remote.daemonPath else "app_owned",
                        daemonUid = remote.daemonUid,
                        agentPaused = false,
                        userTakeover = false,
                        lastError = null,
                        activeTaskLabel = "Ready on Virtual Display #${display.displayId}"
                    )
                }
                startTelemetryPump(display)
                Result.success(display)
            }
        }
    }

    suspend fun stop(shutdownDaemon: Boolean = false): Boolean = lifecycleMutex.withLock {
        withContext(dispatchers.io) {
            telemetryJob?.cancel()
            telemetryJob = null
            val d = activeDisplay
            activeDisplay = null
            cachedSnapshot = null
            lastReportedSnapshot = null
            if (d != null) {
                remote.fence(d.displayId, remote.bumpEpoch(), agentAllowed = false)
                d.release { id -> remote.releaseDisplay(id) }
                logSink("[vscreen] Destroyed display #${d.displayId}.")
            }
            if (shutdownDaemon) {
                remote.shutdown()
            } else {
                remote.unmuteAllAudio()
            }
            updateRuntime {
                it.copy(
                    lifecycle = VirtualScreenLifecycleState.STOPPED,
                    displayId = null,
                    measuredFps = 0f,
                    activePackage = null,
                    activeActivity = null,
                    activeTaskLabel = "Stopped",
                    currentAiAction = null,
                    agentPaused = false,
                    userTakeover = false
                )
            }
            d != null
        }
    }

    suspend fun onBackendModeChanged() {
        stop(shutdownDaemon = true)
        remote.resetForModeSwitch()
        updateRuntime {
            it.copy(
                daemonPath = "disconnected",
                daemonUid = null,
                lastError = null
            )
        }
    }

    suspend fun park(): Boolean = withContext(dispatchers.io) {
        val d = activeDisplay?.takeIf { !it.released } ?: return@withContext false
        val ok = d.park { id -> remote.parkDisplay(id) }
        if (ok) {
            updateRuntime { it.copy(lifecycle = VirtualScreenLifecycleState.PARKED, measuredFps = 0f) }
            logSink("[vscreen] Parked display #${d.displayId} to save power.")
        }
        ok
    }

    suspend fun resumeFromPark(): Boolean = withContext(dispatchers.io) {
        val d = activeDisplay?.takeIf { !it.released } ?: return@withContext false
        val ok = d.unpark { id, surf -> remote.setSurface(id, surf) }
        if (ok) {
            updateRuntime {
                it.copy(
                    lifecycle = if (it.agentPaused) VirtualScreenLifecycleState.PAUSED else VirtualScreenLifecycleState.ACTIVE
                )
            }
        }
        ok
    }

    suspend fun setAgentPaused(paused: Boolean) {
        val epoch = remote.bumpEpoch()
        activeDisplay?.takeIf { !it.released }?.let { d ->
            remote.fence(d.displayId, epoch, agentAllowed = !paused && !_state.value.userTakeover)
        }
        updateRuntime {
            it.copy(
                agentPaused = paused,
                lifecycle = when {
                    activeDisplay == null || activeDisplay?.released == true -> VirtualScreenLifecycleState.STOPPED
                    paused -> VirtualScreenLifecycleState.PAUSED
                    activeDisplay?.parked == true -> VirtualScreenLifecycleState.PARKED
                    else -> VirtualScreenLifecycleState.ACTIVE
                },
                currentAiAction = if (paused) "Paused by user" else null
            )
        }
        logSink("[vscreen] Agent automation ${if (paused) "paused (InputFence locked)" else "resumed"}.")
    }

    suspend fun emergencyStop() {
        val epoch = remote.bumpEpoch()
        activeDisplay?.takeIf { !it.released }?.let { d ->
            remote.fence(d.displayId, epoch, agentAllowed = false)
        }
        updateRuntime {
            it.copy(
                agentPaused = true,
                currentAiAction = "Emergency stopped",
                lifecycle = if (activeDisplay?.released == false) VirtualScreenLifecycleState.PAUSED else VirtualScreenLifecycleState.STOPPED
            )
        }
        logSink("[vscreen] Emergency Stop triggered — cancelled in-flight gestures immediately.")
    }

    fun setUserTakeover(enabled: Boolean) {
        val epoch = remote.bumpEpoch()
        activeDisplay?.takeIf { !it.released }?.let { d ->
            remote.fence(d.displayId, epoch, agentAllowed = !enabled && !_state.value.agentPaused)
        }
        updateRuntime {
            it.copy(userTakeover = enabled)
        }
    }

    fun userTapPreview(normX: Float, normY: Float) {
        val d = activeDisplay?.takeIf { !it.released } ?: return
        val px = (normX.coerceIn(0f, 1f) * d.width).roundToInt()
        val py = (normY.coerceIn(0f, 1f) * d.height).roundToInt()
        scope.launch {
            val (ix, iy) = d.toInput(px.toFloat(), py.toFloat())
            remote.injectDrag(
                displayId = d.displayId,
                x1 = ix.roundToInt(),
                y1 = iy.roundToInt(),
                x2 = ix.roundToInt(),
                y2 = iy.roundToInt(),
                durationMs = 0,
                holdMs = 36,
                epoch = VScreenInputFence.USER
            )
            d.boost(1_500L)
            cachedSnapshot = null
        }
    }

    fun userSwipePreview(normX1: Float, normY1: Float, normX2: Float, normY2: Float) {
        val d = activeDisplay?.takeIf { !it.released } ?: return
        val x1 = (normX1.coerceIn(0f, 1f) * d.width)
        val y1 = (normY1.coerceIn(0f, 1f) * d.height)
        val x2 = (normX2.coerceIn(0f, 1f) * d.width)
        val y2 = (normY2.coerceIn(0f, 1f) * d.height)
        scope.launch {
            val (ix1, iy1) = d.toInput(x1, y1)
            val (ix2, iy2) = d.toInput(x2, y2)
            remote.injectDrag(
                displayId = d.displayId,
                x1 = ix1.roundToInt(),
                y1 = iy1.roundToInt(),
                x2 = ix2.roundToInt(),
                y2 = iy2.roundToInt(),
                durationMs = 220,
                holdMs = -1,
                epoch = VScreenInputFence.USER
            )
            d.boost(1_800L)
            cachedSnapshot = null
        }
    }

    private fun startTelemetryPump(display: VScreenDisplay) {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            launch {
                display.previewVersion.collect { ver ->
                    updateRuntime {
                        it.copy(
                            previewVersion = ver,
                            measuredFps = display.measuredFps,
                            accessibilityConnected = NeuronAccessibilityService.getInstance() != null
                        )
                    }
                }
            }
            while (isActive && !display.released) {
                delay(900L)
                if (++keepAwakeCounter % 15 == 0 && display.shellOwned) {
                    remote.touchKeepAlive(display.displayId)
                    remote.keepDisplayAwake(display.displayId)
                }
                val tasks = if (display.shellOwned) remote.listTasks(display.displayId).getOrNull() else null
                val front = tasks?.firstOrNull { it.visible && it.isAppTask }
                    ?: tasks?.firstOrNull { it.visible }
                    ?: tasks?.firstOrNull()
                if (front != null && display.shellOwned) {
                    if (!VScreenTaskWindows.isFullscreen(front.windowingMode)) {
                        remote.normalizeWindows(display.displayId)
                    }
                }
                val pkg = front?.pkg
                val act = front?.rootTop ?: front?.component
                updateRuntime {
                    it.copy(
                        measuredFps = display.measuredFps,
                        activePackage = pkg ?: it.activePackage,
                        activeActivity = act ?: it.activeActivity,
                        activeTaskLabel = pkg?.let { p -> "Running $p" } ?: it.activeTaskLabel,
                        accessibilityConnected = NeuronAccessibilityService.getInstance() != null
                    )
                }
            }
        }
    }

    private suspend fun handleBinderLost() {
        val d = activeDisplay ?: return
        if (d.released) return
        logSink("[vscreen] Privileged daemon binder died — attempting recovery…")
        updateRuntime { it.copy(lifecycle = VirtualScreenLifecycleState.RECOVERING, daemonPath = "reconnecting") }
        val reconnected = remote.ensureConnected()
        if (reconnected.isFailure) {
            updateRuntime {
                it.copy(
                    lifecycle = VirtualScreenLifecycleState.ERROR,
                    lastError = reconnected.exceptionOrNull()?.message ?: "Daemon connection lost"
                )
            }
            return
        }
        val list = remote.listDisplays().getOrNull().orEmpty()
        val match = list.firstOrNull { it.isNotEmpty() && it[0] == d.displayId }
        if (match == null) {
            // Display died with daemon — mark cleanly so next action recreates it automatically
            d.release()
            activeDisplay = null
            updateRuntime {
                it.copy(
                    lifecycle = VirtualScreenLifecycleState.STOPPED,
                    displayId = null,
                    lastError = "Virtual Display disconnected and was reset cleanly."
                )
            }
        } else {
            d.swapReaderSurface { id, s -> remote.setSurface(id, s) }
            updateRuntime {
                it.copy(
                    lifecycle = VirtualScreenLifecycleState.ACTIVE,
                    daemonPath = remote.daemonPath
                )
            }
        }
    }

    // =========================================================================
    // Launch & Switch Apps on Virtual Display (Real Apps, Accounts & Data)
    // =========================================================================

    fun resolveInstalledApp(query: String): Pair<String, String>? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        val match = resolved.firstOrNull {
            it.activityInfo.packageName.equals(clean, ignoreCase = true) ||
                it.loadLabel(pm).toString().equals(clean, ignoreCase = true)
        } ?: resolved.firstOrNull {
            it.loadLabel(pm).toString().contains(clean, ignoreCase = true) ||
                it.activityInfo.packageName.contains(clean, ignoreCase = true)
        } ?: return null
        val pkg = match.activityInfo.packageName
        val cls = match.activityInfo.name
        val component = ComponentName(pkg, cls).flattenToShortString()
        val label = match.loadLabel(pm).toString()
        return label to component
    }

    suspend fun launchApp(
        appQuery: String,
        target: String = "auto",
        mode: String = "root",
        explicitActivity: String? = null
    ): ActionExecutionResult = withContext(dispatchers.io) {
        val t0 = SystemClock.elapsedRealtime()
        checkAgentAdmitted("launch_app")?.let { refused ->
            return@withContext recordMetric("launch_app", appQuery, t0, false, "fence", refused)
        }

        val resolved = resolveInstalledApp(appQuery)
        val pkg = resolved?.second?.substringBefore('/')
            ?: appQuery.trim().takeIf { SAFE_PKG_REGEX.matches(it) }
            ?: return@withContext recordMetric("launch_app", appQuery, t0, false, "pm", "Installed app '$appQuery' not found.")
        val label = resolved?.first ?: pkg
        val component = when {
            !explicitActivity.isNullOrBlank() && explicitActivity.contains('/') -> explicitActivity.trim()
            !explicitActivity.isNullOrBlank() -> "$pkg/${explicitActivity.trim()}"
            resolved != null -> resolved.second
            else -> resolveLauncherShell(pkg) ?: pkg
        }

        val useVirtual = when (target.lowercase()) {
            "main", "0" -> false
            "virtual" -> {
                val res = ensureStarted()
                if (res.isFailure) {
                    return@withContext recordMetric(
                        "launch_app",
                        label,
                        t0,
                        false,
                        "vscreen",
                        res.exceptionOrNull()?.message ?: "Could not start Virtual Display"
                    )
                }
                true
            }
            else -> {
                if (isVirtualDisplayActive()) true
                else {
                    // Auto-start Virtual Display whenever Shizuku/ADB/Root is ready
                    ensureStarted().isSuccess && activeDisplay?.shellOwned == true
                }
            }
        }

        if (!useVirtual) {
            val intent = appContext.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent != null) {
                val ok = runCatching {
                    withContext(dispatchers.main) { appContext.startActivity(intent) }
                    true
                }.getOrDefault(false)
                if (ok) {
                    return@withContext recordMetric(
                        "launch_app",
                        "$label (main)",
                        t0,
                        true,
                        "main_intent",
                        "Opened $label ($pkg) on main display #0."
                    )
                }
            }
            val (code, out) = runShellCommand("am start -W -f 0x10000000 -n ${shellQuote(component)}")
            return@withContext recordMetric(
                "launch_app",
                "$label (main)",
                t0,
                code == 0,
                "shell_am",
                if (code == 0) "Opened $label ($pkg) on main display #0." else "Launch failed: $out"
            )
        }

        val display = activeDisplay?.takeIf { !it.released }
            ?: return@withContext recordMetric("launch_app", label, t0, false, "vscreen", "Virtual Display not active.")

        if (!display.shellOwned) {
            return@withContext recordMetric(
                "launch_app",
                label,
                t0,
                false,
                "app_display",
                "Virtual Display #${display.displayId} is app-owned (untrusted). Connect Shizuku, ADB Wireless, or Root so Android allows launching 3rd-party apps inside the Virtual Display."
            )
        }

        setCurrentAiAction("Launching $label…")
        val cfg = _state.value.config
        if (cfg.muteAudio) remote.muteAudio(pkg)
        if (cfg.hideSoftKeyboard) remote.hideIme(display.displayId)

        // Remember current display-0 top task if we want to ensure main screen stays focused
        val mainTasksBefore = if (cfg.keepMainFocus) {
            remote.listTasks(Display.DEFAULT_DISPLAY).getOrNull()?.firstOrNull { it.visible }?.taskId
        } else null

        val normMode = mode.lowercase()
        if (normMode == "restart") {
            runShellCommand("am force-stop ${shellQuote(pkg)}")
            delay(120L)
        } else if (normMode == "keep") {
            val existingTask = remote.listTasks(display.displayId).getOrNull()?.firstOrNull { it.pkg == pkg }
            if (existingTask != null) {
                val focused = remote.focusTask(existingTask.taskId, display.displayId).getOrDefault(false)
                if (focused) {
                    remote.normalizeWindows(display.displayId)
                    cachedSnapshot = null
                    return@withContext recordMetric(
                        "launch_app",
                        label,
                        t0,
                        true,
                        "task_focus",
                        "Brought $label ($pkg) forward on Virtual Display #${display.displayId}."
                    )
                }
            }
        } else if (normMode == "root") {
            val oldTask = remote.listTasks(display.displayId).getOrNull()?.firstOrNull { it.pkg == pkg }
            if (oldTask != null) {
                remote.removeTask(oldTask.taskId, display.displayId)
            }
        }

        // Launch directly onto virtual display using NEW_TASK | MULTIPLE_TASK (0x18000000)
        // so the user's open copy of the app on the main screen stays completely separate.
        val launchCmd = "am start -W --display ${display.displayId} --windowingMode 1 -f 0x18000000 -n ${shellQuote(component)}"
        var (code, out) = runShellCommand(launchCmd, 14_000L)
        if (out.contains("Unknown option") || out.contains("windowingMode")) {
            val fallback = "am start -W --display ${display.displayId} -f 0x18000000 -n ${shellQuote(component)}"
            val res = runShellCommand(fallback, 14_000L)
            code = res.first
            out = res.second
        }
        if (code != 0 || out.contains("Error:") || out.contains("Status: error")) {
            return@withContext recordMetric(
                "launch_app",
                label,
                t0,
                false,
                "shell_am",
                "Failed launching $label on Virtual Display #${display.displayId}: $out"
            )
        }

        // Verify event-driven arrival without static 2s sleep
        val landed = waitForCondition(cfg.speedProfile.postLaunchWaitMs, cfg.speedProfile.pollIntervalMs) {
            val tasks = remote.listTasks(display.displayId).getOrNull()
            tasks?.any { it.pkg == pkg && it.visible } == true ||
                tasks?.any { it.pkg == pkg } == true
        }

        remote.normalizeWindows(display.displayId)
        if (mainTasksBefore != null) {
            remote.restoreMainFocus(display.displayId, mainTasksBefore)
        }
        display.boost(2_000L)
        cachedSnapshot = null

        val tasksAfter = remote.listTasks(display.displayId).getOrNull()
        val frontPkg = tasksAfter?.firstOrNull { it.visible }?.pkg ?: tasksAfter?.firstOrNull()?.pkg
        if (!landed && frontPkg != pkg) {
            return@withContext recordMetric(
                "launch_app",
                label,
                t0,
                false,
                "verify_launch",
                "Started $component on display #${display.displayId}, but top task is '${frontPkg ?: "none"}'. ROM may restrict background virtual display activity."
            )
        }
        updateRuntime {
            it.copy(
                activePackage = pkg,
                activeActivity = tasksAfter?.firstOrNull { t -> t.pkg == pkg }?.rootTop ?: component,
                activeTaskLabel = "$label on #${display.displayId}"
            )
        }
        recordMetric(
            "launch_app",
            label,
            t0,
            true,
            remote.daemonPath,
            "Launched $label ($pkg) cleanly on Virtual Display #${display.displayId} (${display.width}x${display.height})."
        )
    }

    private suspend fun resolveLauncherShell(pkg: String): String? {
        val (code, out) = runShellCommand(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER ${shellQuote(pkg)}",
            5_000L
        )
        if (code != 0) return null
        return out.lineSequence().map { it.trim() }.lastOrNull { it.contains('/') && !it.contains(' ') }
    }

    // =========================================================================
    // Fast Screen Inspection (Accessibility IPC -> Pipe XML Fallback + Cache)
    // =========================================================================

    suspend fun inspectScreen(
        displayTarget: String = "auto",
        forceRefresh: Boolean = false
    ): Result<VScreenUiSnapshot> = withContext(dispatchers.io) {
        val displayId = resolveTargetDisplayId(displayTarget)
        val display = if (displayId > 0) activeDisplay?.takeIf { !it.released && it.displayId == displayId } else null
        val (w, h) = display?.let { it.width to it.height } ?: mainScreenDimensions()
        val frameVer = display?.version ?: -1L
        val a11yService = NeuronAccessibilityService.getInstance()
        val a11yChangedAt = NeuronAccessibilityService.contentChangedAt(displayId)
        val now = SystemClock.elapsedRealtime()
        val cacheTtl = _state.value.config.speedProfile.cacheTtlMs

        if (!forceRefresh) {
            cachedSnapshot?.let { cached ->
                val sameDisplay = cached.displayId == displayId
                val sameFrame = display == null || cached.frameVersion == frameVer
                val sameA11y = cached.source != "a11y_ipc" || cached.capturedAtMs >= a11yChangedAt
                val freshEnough = (now - cached.capturedAtMs) <= cacheTtl
                if (sameDisplay && sameFrame && sameA11y && freshEnough) {
                    return@withContext Result.success(cached.copy(fromCache = true))
                }
            }
        }

        val tasks = if (displayId > 0 && display?.shellOwned == true) {
            remote.listTasks(displayId).getOrNull()
        } else null
        val frontTask = tasks?.firstOrNull { it.visible && it.isAppTask }
            ?: tasks?.firstOrNull { it.visible }
            ?: tasks?.firstOrNull()

        // Tier 1: Sub-15ms live Accessibility IPC snapshot (works on ANY virtual display too!)
        if (a11yService != null) {
            val a11ySnap = a11yService.snapshotForDisplay(
                displayId = displayId,
                width = w,
                height = h,
                foregroundPackage = frontTask?.pkg,
                foregroundActivity = frontTask?.rootTop ?: frontTask?.component,
                frameVersion = frameVer,
                toFrame = { r -> display?.toFrame(r) ?: r }
            )
            if (a11ySnap != null && (a11ySnap.elements.isNotEmpty() || displayId > 0)) {
                lastReportedSnapshot = cachedSnapshot
                cachedSnapshot = a11ySnap
                return@withContext Result.success(a11ySnap)
            }
        }

        // Tier 2: Fast shell `uiautomator dump --compressed` over active Binder pipe or active backend
        if (displayId == Display.DEFAULT_DISPLAY || display?.shellOwned == true) {
            val tmpXml = "/data/local/tmp/neuron_ui_${displayId}.xml"
            val dumpCmd = if (displayId > 0 && Build.VERSION.SDK_INT >= 30) {
                // On Android 11+, try --display if supported, else standard uiautomator
                "(uiautomator dump --compressed --display $displayId $tmpXml >/dev/null 2>&1 || uiautomator dump --compressed $tmpXml >/dev/null 2>&1) && cat $tmpXml && rm -f $tmpXml"
            } else {
                "uiautomator dump --compressed $tmpXml >/dev/null 2>&1 && cat $tmpXml && rm -f $tmpXml"
            }
            val (code, xmlOut) = runShellCommand(dumpCmd, 8_000L)
            if (code == 0 && xmlOut.contains("<node")) {
                val parsed = VScreenUiHierarchyParser.parseXml(
                    xml = xmlOut,
                    displayId = displayId,
                    width = w,
                    height = h,
                    foregroundPackage = frontTask?.pkg,
                    foregroundActivity = frontTask?.rootTop ?: frontTask?.component,
                    capturedAtMs = SystemClock.elapsedRealtime(),
                    frameVersion = frameVer
                )
                lastReportedSnapshot = cachedSnapshot
                cachedSnapshot = parsed
                return@withContext Result.success(parsed)
            }
        }

        // Fallback empty snapshot carrying foreground metadata + dimensions (canvas/game or a11y off)
        val minimal = VScreenUiSnapshot(
            displayId = displayId,
            width = w,
            height = h,
            foregroundPackage = frontTask?.pkg,
            foregroundActivity = frontTask?.rootTop ?: frontTask?.component,
            elements = emptyList(),
            source = if (displayId > 0) "vscreen_metadata" else "main_metadata",
            capturedAtMs = SystemClock.elapsedRealtime(),
            frameVersion = frameVer
        )
        lastReportedSnapshot = cachedSnapshot
        cachedSnapshot = minimal
        Result.success(minimal)
    }

    fun previousSnapshot(): VScreenUiSnapshot? = lastReportedSnapshot

    // =========================================================================
    // Fast In-Memory Screenshot Capture (Zero Shell Overhead on Virtual Display)
    // =========================================================================

    suspend fun captureScreenshotFile(
        displayTarget: String = "auto",
        fresh: Boolean = true
    ): Result<Pair<File, String>> = withContext(dispatchers.io) {
        val t0 = SystemClock.elapsedRealtime()
        val displayId = resolveTargetDisplayId(displayTarget)
        val dir = File(appContext.cacheDir, "vscreen_shots").apply { mkdirs() }
        val outFile = File(dir, "screen_${displayId}_${System.currentTimeMillis()}.png")

        if (displayId > 0) {
            val d = activeDisplay?.takeIf { !it.released && it.displayId == displayId }
                ?: return@withContext Result.failure(IllegalStateException("Virtual Display #$displayId not active."))
            if (fresh) {
                d.requestFreshFrame()
                d.awaitNewFrame(d.version, 350L, urgent = true)
            }
            val bmp = d.awaitUsableFrame(500L)
                ?: return@withContext Result.failure(IllegalStateException("No frame captured yet on Virtual Display #$displayId (check if app draws FLAG_SECURE)."))
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 92, fos)
            }
            val dt = SystemClock.elapsedRealtime() - t0
            return@withContext Result.success(
                outFile to "Virtual Display #$displayId (${bmp.width}x${bmp.height}) captured in ${dt}ms via ImageReader buffer."
            )
        }

        val tmpRemote = "/data/local/tmp/neuron_screencap_0.png"
        val (code, out) = runShellCommand("screencap -p $tmpRemote && cat $tmpRemote | base64 && rm -f $tmpRemote", 10_000L)
        if (code != 0 || out.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Main display screencap failed: $out"))
        }
        val cleanedB64 = out.replace("\n", "").replace("\r", "").trim()
        val bytes = android.util.Base64.decode(cleanedB64, android.util.Base64.DEFAULT)
        outFile.writeBytes(bytes)
        val dt = SystemClock.elapsedRealtime() - t0
        Result.success(outFile to "Main display #0 captured in ${dt}ms (${bytes.size / 1024} KB).")
    }

    suspend fun captureVisionAttachment(
        displayTarget: String = "auto",
        fresh: Boolean = true
    ): Result<Pair<Attachment, String>> = withContext(dispatchers.io) {
        val shotRes = captureScreenshotFile(displayTarget = displayTarget, fresh = fresh)
        shotRes.map { (srcFile, summary) ->
            val attachDir = File(appContext.filesDir, "attachments").apply { mkdirs() }
            // Keep at most 20 recent Virtual Screen screenshots to preserve storage
            attachDir.listFiles { f -> f.name.endsWith("_vscreen.png") }
                ?.sortedBy { it.lastModified() }
                ?.dropLast(19)
                ?.forEach { runCatching { it.delete() } }

            val attId = "att-" + java.util.UUID.randomUUID().toString().take(8)
            val dstFile = File(attachDir, "${attId}_vscreen.png")
            srcFile.copyTo(dstFile, overwrite = true)
            runCatching { srcFile.delete() }
            val attachment = Attachment(
                id = attId,
                displayName = "virtual_screen.png",
                mimeType = "image/png",
                sizeBytes = dstFile.length(),
                localPath = dstFile.relativeTo(appContext.filesDir).path,
                kind = Attachment.Kind.IMAGE
            )
            attachment to summary
        }
    }

    // =========================================================================
    // Ultra-Fast Action Primitives (Event-Driven Settle, Zero Fixed 2s Sleeps)
    // =========================================================================

    suspend fun tap(
        displayTarget: String = "auto",
        x: Int? = null,
        y: Int? = null,
        elementId: Int? = null,
        text: String? = null,
        resourceId: String? = null,
        doubleTap: Boolean = false,
        longPressMs: Int = 0,
        retryIfUnchanged: Boolean = false
    ): ActionExecutionResult = actionMutex.withLock {
        withContext(dispatchers.io) {
            val t0 = SystemClock.elapsedRealtime()
            val label = text ?: resourceId ?: elementId?.let { "#$it" } ?: "(${x ?: 0},${y ?: 0})"
            checkAgentAdmitted("tap")?.let {
                return@withContext recordMetric("tap", label, t0, false, "fence", it)
            }
            val displayId = resolveTargetDisplayId(displayTarget)
            val display = if (displayId > 0) activeDisplay?.takeIf { !it.released } else null
            setCurrentAiAction("Tap $label")

            var targetEl: VScreenUiElement? = null
            var tx = x
            var ty = y
            if (tx == null || ty == null) {
                val snap = inspectScreen(displayTarget, forceRefresh = false).getOrNull()
                targetEl = snap?.let {
                    VScreenUiHierarchyParser.matchElement(it, elementId = elementId, query = text, resourceId = resourceId)
                }
                if (targetEl == null) {
                    // Retry once with forced fresh tree before giving up
                    val freshSnap = inspectScreen(displayTarget, forceRefresh = true).getOrNull()
                    targetEl = freshSnap?.let {
                        VScreenUiHierarchyParser.matchElement(it, elementId = elementId, query = text, resourceId = resourceId)
                    }
                }
                if (targetEl == null) {
                    return@withContext recordMetric("tap", label, t0, false, "match", "Element '$label' not visible on screen.")
                }
                tx = targetEl.bounds.centerX
                ty = targetEl.bounds.centerY
            }

            val holdMs = when {
                longPressMs > 0 -> longPressMs.coerceIn(250, 8_000)
                else -> _state.value.config.speedProfile.tapHoldMs
            }
            val changeBefore = captureChangeAnchor(displayId, display)

            // Try fast direct Accessibility click when targeting a non-coordinate element & no longPress/doubleTap
            if (targetEl != null && !doubleTap && longPressMs <= 0) {
                val a11yOk = NeuronAccessibilityService.getInstance()?.performTapOnDisplay(displayId, targetEl) == true
                if (a11yOk) {
                    val changed = awaitUiChange(displayId, display, changeBefore)
                    cachedSnapshot = null
                    return@withContext recordMetric(
                        "tap",
                        targetEl.primaryLabel.ifBlank { label },
                        t0,
                        true,
                        "a11y_click",
                        "Clicked '${targetEl.primaryLabel.ifBlank { label }}' via Accessibility (${SystemClock.elapsedRealtime() - t0}ms).",
                        uiChanged = changed
                    )
                }
            }

            val sendOnce = suspend {
                sendDragInternal(displayId, display, tx, ty, tx, ty, 0, holdMs)
            }
            var (ok, path, detail) = sendOnce()
            if (ok && doubleTap) {
                delay(45L)
                val second = sendOnce()
                ok = second.first
                detail = second.third
            }
            var changed = if (ok) awaitUiChange(displayId, display, changeBefore) else false
            if (ok && retryIfUnchanged && !changed) {
                cachedSnapshot = null
                val anchor2 = captureChangeAnchor(displayId, display)
                val retryRes = sendOnce()
                ok = retryRes.first
                detail = retryRes.third
                changed = if (ok) awaitUiChange(displayId, display, anchor2) else false
            }
            cachedSnapshot = null
            recordMetric(
                action = if (longPressMs > 0) "long_press" else if (doubleTap) "double_tap" else "tap",
                target = "$label @($tx,$ty)",
                startedMs = t0,
                ok = ok,
                backend = path,
                detail = if (ok) "Tapped ($tx,$ty)${if (changed) " [UI updated]" else ""} in ${SystemClock.elapsedRealtime() - t0}ms." else detail,
                uiChanged = changed
            )
        }
    }

    suspend fun swipe(
        displayTarget: String = "auto",
        direction: String? = null,
        percent: Int = 55,
        x1: Int? = null,
        y1: Int? = null,
        x2: Int? = null,
        y2: Int? = null,
        durationMs: Int = 0,
        dragHold: Boolean = false
    ): ActionExecutionResult = actionMutex.withLock {
        withContext(dispatchers.io) {
            val t0 = SystemClock.elapsedRealtime()
            val label = direction ?: "(${x1 ?: 0},${y1 ?: 0})->(${x2 ?: 0},${y2 ?: 0})"
            checkAgentAdmitted("swipe")?.let {
                return@withContext recordMetric("swipe", label, t0, false, "fence", it)
            }
            val displayId = resolveTargetDisplayId(displayTarget)
            val display = if (displayId > 0) activeDisplay?.takeIf { !it.released } else null
            val (w, h) = display?.let { it.width to it.height } ?: mainScreenDimensions()
            setCurrentAiAction("Swipe $label")

            val pct = percent.coerceIn(10, 95) / 100f
            val coords = if (x1 != null && y1 != null && x2 != null && y2 != null) {
                listOf(x1, y1, x2, y2)
            } else {
                val cx = w / 2
                val cy = h / 2
                val spanY = (h * pct * 0.5f).roundToInt()
                val spanX = (w * pct * 0.5f).roundToInt()
                when (direction?.lowercase()) {
                    "down", "scroll_down" -> listOf(cx, cy + spanY, cx, cy - spanY)
                    "up", "scroll_up" -> listOf(cx, cy - spanY, cx, cy + spanY)
                    "left", "scroll_left" -> listOf(cx + spanX, cy, cx - spanX, cy)
                    "right", "scroll_right" -> listOf(cx - spanX, cy, cx + spanX, cy)
                    else -> listOf(cx, cy + spanY, cx, cy - spanY)
                }
            }

            val dur = if (durationMs > 0) durationMs.coerceIn(40, 4_000) else _state.value.config.speedProfile.swipeDurationMs
            val hold = if (dragHold) 180 else -1
            val anchor = captureChangeAnchor(displayId, display)
            val (ok, path, detail) = sendDragInternal(
                displayId = displayId,
                display = display,
                x1 = coords[0],
                y1 = coords[1],
                x2 = coords[2],
                y2 = coords[3],
                durationMs = dur,
                holdMs = hold
            )
            val changed = if (ok) awaitUiChange(displayId, display, anchor) else false
            cachedSnapshot = null
            recordMetric(
                action = if (dragHold) "drag" else "swipe",
                target = label,
                startedMs = t0,
                ok = ok,
                backend = path,
                detail = if (ok) "${if (dragHold) "Dragged" else "Swiped"} (${coords[0]},${coords[1]})->(${coords[2]},${coords[3]}) in ${SystemClock.elapsedRealtime() - t0}ms." else detail,
                uiChanged = changed
            )
        }
    }

    suspend fun typeText(
        text: String,
        displayTarget: String = "auto",
        elementId: Int? = null,
        targetQuery: String? = null,
        clearFirst: Boolean = false,
        submit: Boolean = false
    ): ActionExecutionResult = actionMutex.withLock {
        withContext(dispatchers.io) {
            val t0 = SystemClock.elapsedRealtime()
            val label = targetQuery ?: elementId?.let { "#$it" } ?: "focused"
            checkAgentAdmitted("type_text")?.let {
                return@withContext recordMetric("type_text", label, t0, false, "fence", it)
            }
            val displayId = resolveTargetDisplayId(displayTarget)
            val display = if (displayId > 0) activeDisplay?.takeIf { !it.released } else null
            setCurrentAiAction("Typing into $label")

            var targetEl: VScreenUiElement? = null
            if (elementId != null || !targetQuery.isNullOrBlank()) {
                val snap = inspectScreen(displayTarget, forceRefresh = false).getOrNull()
                targetEl = snap?.let {
                    VScreenUiHierarchyParser.matchElement(it, elementId = elementId, query = targetQuery, editableOnly = true)
                }
                if (targetEl != null) {
                    // Focus field by tapping it cleanly
                    sendDragInternal(
                        displayId, display,
                        targetEl.bounds.centerX, targetEl.bounds.centerY,
                        targetEl.bounds.centerX, targetEl.bounds.centerY,
                        0, _state.value.config.speedProfile.tapHoldMs
                    )
                    delay(45L)
                }
            }

            // Tier 1: Direct Accessibility ACTION_SET_TEXT (instant, handles Unicode/Hindi/emoji natively!)
            val a11yService = NeuronAccessibilityService.getInstance()
            if (a11yService != null) {
                val a11yTyped = a11yService.performSetTextOnDisplay(displayId, targetEl, text)
                if (a11yTyped) {
                    if (submit) {
                        sendKeyInternal(displayId, KeyEvent.KEYCODE_ENTER, false)
                    }
                    cachedSnapshot = null
                    return@withContext recordMetric(
                        "type_text",
                        label,
                        t0,
                        true,
                        "a11y_set_text",
                        "Entered ${text.length} char(s) via Accessibility in ${SystemClock.elapsedRealtime() - t0}ms."
                    )
                }
            }

            if (clearFirst && remote.isConnected() && displayId > 0) {
                remote.injectCombo(displayId, KeyEvent.KEYCODE_A, listOf(KeyEvent.KEYCODE_CTRL_LEFT))
                remote.injectKey(displayId, KeyEvent.KEYCODE_DEL, false)
            }

            val isPureAscii = text.all { it.code in 32..126 }
            var ok = false
            var backend = "none"
            var detail = ""

            if (isPureAscii && display != null && remote.isConnected()) {
                val report = remote.injectText(displayId, text, remote.currentEpoch())
                ok = report.delivery == VScreenDelivery.SENT
                backend = "binder_key_map"
                detail = if (ok) "Typed ${text.length} ASCII chars via Binder InputManager." else (report.error?.message ?: "Key injection failed")
            }

            if (!ok && remote.isConnected() && displayId > 0) {
                // Unicode paste fallback via ShellClip + Ctrl+V / KEYCODE_PASTE!
                remote.clipPut(text)
                val pasteReport = remote.injectKey(displayId, KeyEvent.KEYCODE_PASTE, false, remote.currentEpoch())
                delay(50L)
                remote.clipRestore()
                ok = pasteReport.delivery == VScreenDelivery.SENT
                backend = "shell_clipboard_paste"
                detail = if (ok) "Pasted ${text.length} Unicode chars via ShellClipboard." else "Clipboard paste failed."
            }

            if (!ok) {
                val escaped = text.replace("'", "'\"'\"'")
                val displayFlag = if (displayId > 0) "-d $displayId " else ""
                val (code, out) = if (isPureAscii) {
                    val safeShellText = text.replace(" ", "%s").replace("'", "'\"'\"'")
                    runShellCommand("input ${displayFlag}text ${shellQuote(safeShellText)}")
                } else {
                    1 to "Non-ASCII text requires Accessibility service enabled ($escaped)."
                }
                ok = code == 0
                backend = "shell_input"
                detail = if (ok) "Typed ${text.length} chars via shell input." else out
            }

            if (ok && submit) {
                delay(40L)
                sendKeyInternal(displayId, KeyEvent.KEYCODE_ENTER, false)
            }
            cachedSnapshot = null
            recordMetric("type_text", label, t0, ok, backend, detail)
        }
    }

    suspend fun pressKey(
        keyName: String,
        displayTarget: String = "auto",
        longPress: Boolean = false
    ): ActionExecutionResult = actionMutex.withLock {
        withContext(dispatchers.io) {
            val t0 = SystemClock.elapsedRealtime()
            checkAgentAdmitted("key_press")?.let {
                return@withContext recordMetric("key_press", keyName, t0, false, "fence", it)
            }
            val displayId = resolveTargetDisplayId(displayTarget)
            setCurrentAiAction("Key $keyName")

            val keyNorm = keyName.trim().lowercase()
            if (displayId > 0 && (keyNorm == "home" || keyNorm == "recents" || keyNorm == "app_switch")) {
                // Virtual displays don't host the launcher/recents without contaminating display 0!
                // Handle safely by surfacing task info or normalizing focus on virtual display.
                return@withContext recordMetric(
                    "key_press",
                    keyName,
                    t0,
                    false,
                    "vscreen_guard",
                    "Use `device.apps_and_tasks` (`switch_task`/`close_task`) or `device.launch_app` to switch/exit apps on Virtual Display #$displayId without triggering display-0 Home/Recents."
                )
            }

            val anchor = captureChangeAnchor(displayId, activeDisplay)
            val (ok, backend, msg) = if (keyNorm.contains('+')) {
                val parts = keyNorm.split('+').map { it.trim() }
                val code = resolveKeyCode(parts.last())
                val mods = parts.dropLast(1).mapNotNull { resolveModifierKeyCode(it) }
                if (code != null && mods.isNotEmpty() && displayId > 0 && remote.isConnected()) {
                    val rep = remote.injectCombo(displayId, code, mods, remote.currentEpoch())
                    Triple(rep.delivery == VScreenDelivery.SENT, "binder_combo", "Pressed $keyName")
                } else {
                    Triple(false, "invalid_combo", "Unsupported key combo '$keyName'")
                }
            } else {
                val code = resolveKeyCode(keyNorm)
                if (code == null) {
                    Triple(false, "invalid_key", "Unknown Android key '$keyName'.")
                } else {
                    sendKeyInternal(displayId, code, longPress)
                }
            }
            val changed = if (ok) awaitUiChange(displayId, activeDisplay, anchor) else false
            cachedSnapshot = null
            recordMetric("key_press", keyName, t0, ok, backend, msg, uiChanged = changed)
        }
    }

    // =========================================================================
    // Multi-Step Conditional Batch Runner (Up to 25 Steps, Zero AI Round-Trips)
    // =========================================================================

    suspend fun runBatch(
        steps: List<JsonObject>,
        displayTarget: String = "auto"
    ): String = withContext(dispatchers.io) {
        val batchStart = SystemClock.elapsedRealtime()
        val capped = steps.take(25)
        val logLines = ArrayList<String>(capped.size + 4)
        var succeeded = 0

        for ((idx, step) in capped.withIndex()) {
            val action = step["action"]?.asStr()?.lowercase()?.trim().orEmpty()
            val optional = step["optional"]?.asBool() == true
            val stepDisplay = step["display"]?.asStr() ?: displayTarget
            val delayBefore = (step["delayBeforeMs"]?.asInt() ?: 0).coerceIn(0, 5_000).toLong()
            val delayAfter = (step["delayAfterMs"]?.asInt() ?: 0).coerceIn(0, 5_000).toLong()
            val waitText = step["waitForText"]?.asStr()
            val waitTextGone = step["waitForTextGone"]?.asStr()
            val waitTimeout = (step["timeoutMs"]?.asInt() ?: 2_500).coerceIn(200, 12_000).toLong()

            checkAgentAdmitted("batch:$action")?.let { refused ->
                logLines += "${idx + 1}. [$action] STOPPED: $refused"
                return@withContext formatBatchOutput(succeeded, capped.size, batchStart, logLines, stepDisplay)
            }

            if (delayBefore > 0) delay(delayBefore)

            val stepRes: ActionExecutionResult = when (action) {
                "launch_app", "open_app", "switch_app" -> {
                    val app = step["app"]?.asStr() ?: step["packageName"]?.asStr().orEmpty()
                    launchApp(app, stepDisplay, step["mode"]?.asStr() ?: "root")
                }

                "tap", "click", "double_tap", "long_press" -> {
                    tap(
                        displayTarget = stepDisplay,
                        x = step["x"]?.asInt(),
                        y = step["y"]?.asInt(),
                        elementId = step["elementId"]?.asInt() ?: step["id"]?.asInt(),
                        text = step["text"]?.asStr() ?: step["query"]?.asStr(),
                        resourceId = step["resourceId"]?.asStr(),
                        doubleTap = action == "double_tap" || step["doubleTap"]?.asBool() == true,
                        longPressMs = if (action == "long_press") (step["holdMs"]?.asInt() ?: 650) else 0,
                        retryIfUnchanged = step["retryIfUnchanged"]?.asBool() == true
                    )
                }

                "swipe", "scroll", "drag" -> {
                    swipe(
                        displayTarget = stepDisplay,
                        direction = step["direction"]?.asStr(),
                        percent = step["percent"]?.asInt() ?: 55,
                        x1 = step["x1"]?.asInt(),
                        y1 = step["y1"]?.asInt(),
                        x2 = step["x2"]?.asInt(),
                        y2 = step["y2"]?.asInt(),
                        durationMs = step["durationMs"]?.asInt() ?: 0,
                        dragHold = action == "drag" || step["drag"]?.asBool() == true
                    )
                }

                "type", "fill" -> {
                    typeText(
                        text = step["text"]?.asStr() ?: step["value"]?.asStr().orEmpty(),
                        displayTarget = stepDisplay,
                        elementId = step["elementId"]?.asInt() ?: step["id"]?.asInt(),
                        targetQuery = step["target"]?.asStr(),
                        clearFirst = step["clear"]?.asBool() == true,
                        submit = step["submit"]?.asBool() == true
                    )
                }

                "key", "back", "enter" -> {
                    val keyName = when (action) {
                        "back" -> "back"
                        "enter" -> "enter"
                        else -> step["key"]?.asStr().orEmpty()
                    }
                    pressKey(keyName, stepDisplay, step["longPress"]?.asBool() == true)
                }

                "wait" -> {
                    val t0 = SystemClock.elapsedRealtime()
                    val ms = (step["ms"]?.asInt() ?: 250).coerceIn(20, 10_000).toLong()
                    delay(ms)
                    ActionExecutionResult(true, "Waited ${ms}ms", SystemClock.elapsedRealtime() - t0, "timer")
                }

                "wait_for_text", "wait_text" -> {
                    val t0 = SystemClock.elapsedRealtime()
                    val q = step["text"]?.asStr().orEmpty()
                    val found = waitForCondition(waitTimeout, 80L) {
                        val snap = inspectScreen(stepDisplay, forceRefresh = true).getOrNull() ?: return@waitForCondition false
                        VScreenUiHierarchyParser.matchElement(snap, query = q) != null
                    }
                    ActionExecutionResult(
                        ok = found,
                        message = if (found) "Text '$q' appeared." else "Timed out waiting for '$q'.",
                        durationMs = SystemClock.elapsedRealtime() - t0,
                        backend = "event_wait"
                    )
                }

                else -> ActionExecutionResult(false, "Unknown batch action '$action'", 0L, "invalid")
            }

            var finalOk = stepRes.ok
            var extraNote = ""
            if (finalOk && !waitText.isNullOrBlank()) {
                val appeared = waitForCondition(waitTimeout, 80L) {
                    val snap = inspectScreen(stepDisplay, forceRefresh = true).getOrNull() ?: return@waitForCondition false
                    VScreenUiHierarchyParser.matchElement(snap, query = waitText) != null
                }
                if (!appeared) {
                    finalOk = false
                    extraNote = " (waitForText '$waitText' timed out)"
                }
            }
            if (finalOk && !waitTextGone.isNullOrBlank()) {
                val gone = waitForCondition(waitTimeout, 80L) {
                    val snap = inspectScreen(stepDisplay, forceRefresh = true).getOrNull() ?: return@waitForCondition false
                    VScreenUiHierarchyParser.matchElement(snap, query = waitTextGone) == null
                }
                if (!gone) {
                    finalOk = false
                    extraNote = " (waitForTextGone '$waitTextGone' timed out)"
                }
            }

            if (delayAfter > 0) delay(delayAfter)

            if (finalOk) succeeded++
            logLines += "${idx + 1}. [$action] ${if (finalOk) "OK" else "FAIL"} (${stepRes.durationMs}ms via ${stepRes.backend}): ${stepRes.message}$extraNote"
            if (!finalOk && !optional) {
                logLines += "Aborted batch at step ${idx + 1} (set optional=true to continue past failures)."
                break
            }
        }
        formatBatchOutput(succeeded, capped.size, batchStart, logLines, displayTarget)
    }

    private suspend fun formatBatchOutput(
        succeeded: Int,
        total: Int,
        batchStartMs: Long,
        lines: List<String>,
        displayTarget: String
    ): String {
        val elapsed = SystemClock.elapsedRealtime() - batchStartMs
        val targetId = resolveTargetDisplayId(displayTarget)
        val snap = inspectScreen(displayTarget, forceRefresh = true).getOrNull()
        return buildString {
            appendLine("Phone Automation Batch: $succeeded/$total steps succeeded in ${elapsed}ms (display=${if (targetId == 0) "main:0" else "virtual:$targetId"}).")
            lines.forEach { appendLine(it) }
            if (snap != null) {
                appendLine()
                append(snap.renderForAi(maxElements = 40))
            }
        }.trim()
    }

    // =========================================================================
    // Real Latency Benchmark
    // =========================================================================

    suspend fun runLatencyBenchmark(): String = withContext(dispatchers.io) {
        val results = mutableListOf<String>()
        val ensureStart = SystemClock.elapsedRealtime()
        val ensureRes = ensureStarted()
        val createMs = SystemClock.elapsedRealtime() - ensureStart
        if (ensureRes.isFailure) {
            return@withContext "Benchmark aborted: ${ensureRes.exceptionOrNull()?.message}"
        }
        val d = ensureRes.getOrThrow()
        results += "VirtualDisplay ensure/create (#${d.displayId}, ${d.width}x${d.height}, shellOwned=${d.shellOwned}): ${createMs}ms"

        val tTasks0 = SystemClock.elapsedRealtime()
        val tasks = if (d.shellOwned) remote.listTasks(d.displayId).getOrNull() else null
        results += "Binder LIST_TASKS IPC: ${SystemClock.elapsedRealtime() - tTasks0}ms (${tasks?.size ?: 0} task(s))"

        val tInspect0 = SystemClock.elapsedRealtime()
        val snap = inspectScreen("virtual", forceRefresh = true).getOrNull()
        results += "UI Hierarchy Inspect (${snap?.source ?: "none"}): ${SystemClock.elapsedRealtime() - tInspect0}ms (${snap?.elements?.size ?: 0} nodes)"

        val tCache0 = SystemClock.elapsedRealtime()
        inspectScreen("virtual", forceRefresh = false)
        results += "Cached UI Snapshot hit: ${SystemClock.elapsedRealtime() - tCache0}ms"

        val tShot0 = SystemClock.elapsedRealtime()
        val shot = captureScreenshotFile("virtual", fresh = true)
        results += "In-Memory PNG Screenshot Capture: ${SystemClock.elapsedRealtime() - tShot0}ms (${if (shot.isSuccess) "OK" else shot.exceptionOrNull()?.message})"

        // Measure benign key NOOP / Wake-keepalive Binder IPC latency
        if (d.shellOwned) {
            val samples = (1..5).map {
                val s = SystemClock.elapsedRealtime()
                remote.touchKeepAlive(d.displayId)
                SystemClock.elapsedRealtime() - s
            }
            results += "5x Binder KeepAlive IPC avg=${samples.average().roundToInt()}ms (min=${samples.min()}, max=${samples.max()})"
        }
        results.joinToString("\n")
    }

    // =========================================================================
    // Low-Level Helpers, Settle Waits & App/System Queries
    // =========================================================================

    fun listInstalledApps(query: String? = null, limit: Int = 50): List<Pair<String, String>> {
        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val q = query?.trim()?.lowercase().orEmpty()
        return pm.queryIntentActivities(mainIntent, 0)
            .map { info -> info.loadLabel(pm).toString() to info.activityInfo.packageName }
            .distinctBy { it.second }
            .filter { (label, pkg) ->
                q.isEmpty() || label.lowercase().contains(q) || pkg.lowercase().contains(q)
            }
            .sortedBy { it.first.lowercase() }
            .take(limit)
    }

    suspend fun listTasks(displayTarget: String = "auto"): Result<List<VScreenDisplayTask>> =
        withContext(dispatchers.io) {
            val id = resolveTargetDisplayId(displayTarget)
            if (remote.isConnected()) remote.listTasks(id)
            else Result.failure(IllegalStateException("Privileged Virtual Screen daemon not connected."))
        }

    suspend fun switchTask(taskId: Int, displayTarget: String = "auto"): Boolean =
        withContext(dispatchers.io) {
            val id = resolveTargetDisplayId(displayTarget)
            remote.focusTask(taskId, id).getOrDefault(false)
        }

    suspend fun closeTask(taskId: Int, displayTarget: String = "auto"): Boolean =
        withContext(dispatchers.io) {
            val id = resolveTargetDisplayId(displayTarget)
            if (id <= Display.DEFAULT_DISPLAY) return@withContext false
            remote.removeTask(taskId, id).getOrDefault(false)
        }

    suspend fun moveTaskToVirtual(taskId: Int): Pair<Boolean, String> = withContext(dispatchers.io) {
        val d = ensureStarted().getOrElse { return@withContext false to (it.message ?: "Virtual Display unavailable") }
        val res = remote.moveTask(taskId, d.displayId).getOrElse { return@withContext false to (it.message ?: "moveTask failed") }
        if (res.first) remote.normalizeWindows(d.displayId)
        res
    }

    suspend fun runPrivilegedShell(command: String, timeoutMs: Long = 20_000L): Pair<Int, String> =
        withContext(dispatchers.io) { runShellCommand(command, timeoutMs) }

    private fun resolveTargetDisplayId(target: String): Int = when (target.lowercase().trim()) {
        "main", "0" -> Display.DEFAULT_DISPLAY
        "virtual" -> activeDisplay?.takeIf { !it.released }?.displayId ?: Display.DEFAULT_DISPLAY
        else -> {
            target.toIntOrNull()?.takeIf { it >= 0 }
                ?: activeDisplay?.takeIf { !it.released }?.displayId
                ?: Display.DEFAULT_DISPLAY
        }
    }

    private fun checkAgentAdmitted(op: String): String? {
        val st = _state.value
        return when {
            st.agentPaused -> "Virtual Screen AI automation is paused by the user ($op refused)."
            st.userTakeover -> "User takeover is active on Virtual Screen ($op refused until released)."
            else -> null
        }
    }

    private fun captureChangeAnchor(displayId: Int, display: VScreenDisplay?): Pair<Long, Long> {
        val frameVer = display?.version ?: -1L
        val a11yAt = NeuronAccessibilityService.contentChangedAt(displayId)
        return frameVer to a11yAt
    }

    private suspend fun awaitUiChange(
        displayId: Int,
        display: VScreenDisplay?,
        anchor: Pair<Long, Long>
    ): Boolean {
        val cfg = _state.value.config.speedProfile
        val deadline = SystemClock.elapsedRealtime() + cfg.settleMaxMs
        val (prevFrame, prevA11y) = anchor
        while (SystemClock.elapsedRealtime() < deadline) {
            val a11yNow = NeuronAccessibilityService.contentChangedAt(displayId)
            val frameNow = display?.version ?: -1L
            if (a11yNow > prevA11y || (prevFrame >= 0L && frameNow > prevFrame)) {
                delay(cfg.pollIntervalMs)
                return true
            }
            delay(cfg.pollIntervalMs)
        }
        return false
    }

    private suspend fun waitForCondition(timeoutMs: Long, stepMs: Long, predicate: suspend () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(50L)
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return true
            delay(stepMs.coerceIn(15L, 250L))
        }
        return predicate()
    }

    private suspend fun sendDragInternal(
        displayId: Int,
        display: VScreenDisplay?,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
        holdMs: Int
    ): Triple<Boolean, String, String> {
        val mapped1 = display?.toInput(x1.toFloat(), y1.toFloat()) ?: (x1.toFloat() to y1.toFloat())
        val mapped2 = display?.toInput(x2.toFloat(), y2.toFloat()) ?: (x2.toFloat() to y2.toFloat())
        val ix1 = mapped1.first.roundToInt()
        val iy1 = mapped1.second.roundToInt()
        val ix2 = mapped2.first.roundToInt()
        val iy2 = mapped2.second.roundToInt()

        if (remote.isConnected() && (displayId == Display.DEFAULT_DISPLAY && activeModeProvider() != DeviceControlMode.ADB || displayId > 0 && display?.shellOwned == true)) {
            if (displayId > 0) {
                val report = remote.injectDrag(displayId, ix1, iy1, ix2, iy2, durationMs, holdMs, remote.currentEpoch())
                if (report.delivery == VScreenDelivery.SENT) {
                    display?.boost(1_200L)
                    return Triple(true, "binder_ipc", "Delivered (${report.sent}/${report.of}, slowest=${report.slowMs}ms)")
                }
                if (report.delivery == VScreenDelivery.UNKNOWN) {
                    return Triple(false, "binder_ipc", "Input partially delivered or dropped (screen locked/busy).")
                }
            }
        }

        // Main screen or fallback shell `input`
        val dFlag = if (displayId > 0) "-d $displayId " else ""
        val cmd = if (ix1 == ix2 && iy1 == iy2) {
            if (holdMs >= 300) {
                "input ${dFlag}swipe $ix1 $iy1 $ix1 $iy1 $holdMs"
            } else {
                "input ${dFlag}tap $ix1 $iy1"
            }
        } else {
            val dur = durationMs.coerceAtLeast(80)
            "input ${dFlag}swipe $ix1 $iy1 $ix2 $iy2 $dur"
        }
        val (code, out) = runShellCommand(cmd, 8_000L)
        if (code == 0) display?.boost(1_200L)
        return Triple(code == 0, "shell_input", if (code == 0) "Executed shell input" else out)
    }

    private suspend fun sendKeyInternal(
        displayId: Int,
        keyCode: Int,
        longPress: Boolean
    ): Triple<Boolean, String, String> {
        if (displayId > 0 && remote.isConnected()) {
            val rep = remote.injectKey(displayId, keyCode, longPress, remote.currentEpoch())
            if (rep.delivery == VScreenDelivery.SENT) {
                activeDisplay?.boost(1_000L)
                return Triple(true, "binder_ipc", "Key $keyCode sent via Binder IPC.")
            }
        }
        val dFlag = if (displayId > 0) "-d $displayId " else ""
        val lp = if (longPress) "--longpress " else ""
        val (code, out) = runShellCommand("input ${dFlag}keyevent $lp$keyCode", 6_000L)
        return Triple(code == 0, "shell_keyevent", if (code == 0) "Key $keyCode sent." else out)
    }

    private suspend fun runShellCommand(cmd: String, timeoutMs: Long = 15_000L): Pair<Int, String> {
        if (remote.isConnected()) {
            val (code, out, err) = remote.exec(arrayOf("/system/bin/sh", "-c", cmd), timeoutMs)
            val combined = listOf(out, err).filter { it.isNotBlank() }.joinToString("\n").trim()
            return code to combined
        }
        return shellExecutor(activeModeProvider(), cmd, timeoutMs)
    }

    private fun mainScreenDimensions(): Pair<Int, Int> {
        val dm = appContext.resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(360) to dm.heightPixels.coerceAtLeast(640)
    }

    private fun setCurrentAiAction(label: String?) {
        updateRuntime { it.copy(currentAiAction = label) }
    }

    private fun recordMetric(
        action: String,
        target: String,
        startedMs: Long,
        ok: Boolean,
        backend: String,
        detail: String,
        uiChanged: Boolean = false
    ): ActionExecutionResult {
        val dur = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
        val metric = AutomationActionMetric(
            timestampMs = System.currentTimeMillis(),
            action = action,
            target = target.take(60),
            durationMs = dur,
            success = ok,
            path = backend,
            detail = detail.take(180)
        )
        synchronized(latencySamples) {
            if (latencySamples.size >= 40) latencySamples.removeFirst()
            latencySamples.addLast(dur)
            if (recentMetrics.size >= 24) recentMetrics.removeFirst()
            recentMetrics.addLast(metric)
            val avg = if (latencySamples.isEmpty()) dur else latencySamples.average().roundToInt().toLong()
            val p95 = computePercentileMs(latencySamples.toList(), 95)
            val traceList = recentMetrics.reversed().toList()
            updateRuntime { st ->
                st.copy(
                    completedActions = st.completedActions + if (ok) 1 else 0,
                    failedActions = st.failedActions + if (!ok) 1 else 0,
                    lastActionLatencyMs = dur,
                    avgActionLatencyMs = avg,
                    p95ActionLatencyMs = p95,
                    currentAiAction = null,
                    lastError = if (ok) st.lastError else detail,
                    recentActions = traceList
                )
            }
        }
        if (!ok) logSink("[vscreen][$action] FAIL ($dur ms via $backend): $detail")
        return ActionExecutionResult(ok, detail, dur, backend, uiChanged)
    }

    private inline fun updateRuntime(transform: (VirtualScreenRuntimeSnapshot) -> VirtualScreenRuntimeSnapshot) {
        synchronized(this) {
            _state.value = transform(_state.value)
        }
    }

    companion object {
        private const val PREFS_NAME = "neuron_vscreen_prefs"
        private val SAFE_PKG_REGEX = Regex("""^[A-Za-z0-9._-]+$""")

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

        fun resolveKeyCode(raw: String): Int? {
            val k = raw.trim().lowercase()
            return KEY_MAP[k] ?: when {
                k.length == 1 && k[0] in 'a'..'z' -> KeyEvent.KEYCODE_A + (k[0] - 'a')
                k.length == 1 && k[0] in '0'..'9' -> KeyEvent.KEYCODE_0 + (k[0] - '0')
                else -> k.toIntOrNull()?.takeIf { it in 1..320 }
            }
        }

        private fun resolveModifierKeyCode(raw: String): Int? = when (raw.trim().lowercase()) {
            "ctrl", "control" -> KeyEvent.KEYCODE_CTRL_LEFT
            "shift" -> KeyEvent.KEYCODE_SHIFT_LEFT
            "alt" -> KeyEvent.KEYCODE_ALT_LEFT
            else -> null
        }

        private val KEY_MAP = mapOf(
            "back" to KeyEvent.KEYCODE_BACK,
            "home" to KeyEvent.KEYCODE_HOME,
            "recents" to KeyEvent.KEYCODE_APP_SWITCH,
            "app_switch" to KeyEvent.KEYCODE_APP_SWITCH,
            "enter" to KeyEvent.KEYCODE_ENTER,
            "return" to KeyEvent.KEYCODE_ENTER,
            "tab" to KeyEvent.KEYCODE_TAB,
            "space" to KeyEvent.KEYCODE_SPACE,
            "del" to KeyEvent.KEYCODE_DEL,
            "backspace" to KeyEvent.KEYCODE_DEL,
            "delete" to KeyEvent.KEYCODE_FORWARD_DEL,
            "esc" to KeyEvent.KEYCODE_ESCAPE,
            "escape" to KeyEvent.KEYCODE_ESCAPE,
            "up" to KeyEvent.KEYCODE_DPAD_UP,
            "down" to KeyEvent.KEYCODE_DPAD_DOWN,
            "left" to KeyEvent.KEYCODE_DPAD_LEFT,
            "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "center" to KeyEvent.KEYCODE_DPAD_CENTER,
            "search" to KeyEvent.KEYCODE_SEARCH,
            "menu" to KeyEvent.KEYCODE_MENU,
            "volume_up" to KeyEvent.KEYCODE_VOLUME_UP,
            "volume_down" to KeyEvent.KEYCODE_VOLUME_DOWN,
            "mute" to KeyEvent.KEYCODE_VOLUME_MUTE,
            "media_play_pause" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "media_next" to KeyEvent.KEYCODE_MEDIA_NEXT,
            "media_prev" to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            "paste" to KeyEvent.KEYCODE_PASTE,
            "copy" to KeyEvent.KEYCODE_COPY
        )

        private fun kotlinx.serialization.json.JsonElement.asStr(): String? =
            (this as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

        private fun kotlinx.serialization.json.JsonElement.asInt(): Int? =
            (this as? JsonPrimitive)?.let { it.intOrNull ?: it.floatOrNull?.roundToInt() }

        private fun kotlinx.serialization.json.JsonElement.asBool(): Boolean? =
            (this as? JsonPrimitive)?.booleanOrNull
    }
}
