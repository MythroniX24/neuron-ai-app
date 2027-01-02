package com.neuron.ai.data.tool

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.device.DeviceControlManager
import com.neuron.ai.data.device.vscreen.AutomationSpeedProfile
import com.neuron.ai.data.device.vscreen.DevicePlaybookEngine
import com.neuron.ai.data.device.vscreen.VirtualScreenEngine
import com.neuron.ai.data.device.vscreen.VirtualScreenOrientation
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToInt

/**
 * Full Android Virtual Screen & ultra-fast device automation tool suite registered
 * cleanly inside [DeviceTools.all] and backed by [VirtualScreenEngine].
 */
object VirtualScreenTools {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val safePkgRegex = Regex("""^[A-Za-z0-9._-]+$""")

    fun all(
        context: Context,
        dispatchers: DispatcherProvider,
        engineProvider: () -> VirtualScreenEngine?,
        controlManagerProvider: (() -> DeviceControlManager?)? = null
    ): List<Tool> = listOf(
        RunPlaybookTool(context, engineProvider),
        VScreenControlTool(engineProvider),
        ScreenInspectTool(engineProvider),
        ScreenshotTool(engineProvider),
        TapTool(engineProvider),
        SwipeTool(engineProvider),
        TypeTextTool(engineProvider),
        KeyPressTool(engineProvider),
        BatchWorkflowTool(engineProvider),
        AppsAndTasksTool(context, dispatchers, engineProvider),
        SystemControlTool(context, dispatchers, engineProvider, controlManagerProvider)
    )

    class RunPlaybookTool(
        private val context: Context,
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.run_playbook"
        override val title = "Running device playbook"
        override val description =
            "Fastest single-call end-to-end Android workflow on the isolated Virtual Screen (3.5-5.5s, zero extra round-trips). " +
                "Resolves contacts locally with disambiguation guard, launches chooser-free deep links into the Virtual Display, " +
                "waits via Accessibility events, clicks Send via ACTION_CLICK, and verifies send completion. " +
                "Supports: send_whatsapp, send_sms, send_telegram, dial_call, open_maps, open_youtube."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 45_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "action": { "type": "string", "enum": ["send_whatsapp", "send_sms", "send_telegram", "dial_call", "open_maps", "open_youtube"] },
                "recipient": { "type": "string", "description": "Contact name, @username, or phone number" },
                "message": { "type": "string", "description": "Message text for messaging actions" },
                "query": { "type": "string", "description": "Search query or destination for open_maps / open_youtube" },
                "packageName": { "type": "string", "description": "Optional package override (e.g. com.whatsapp.w4b)" },
                "confirmBeforeSend": { "type": "boolean", "description": "Open and draft message without clicking final Send button (default false)" }
              },
              "required": ["action"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val action = obj.str("action") ?: return ToolResult.Failure("Missing required 'action'.")
            val playbook = DevicePlaybookEngine(context, engine)
            val res = playbook.runPlaybook(
                action = action,
                recipient = obj.str("recipient"),
                message = obj.str("message"),
                query = obj.str("query"),
                packageOverride = obj.str("packageName"),
                confirmBeforeSend = obj.boolVal("confirmBeforeSend") ?: false
            )
            return if (res.ok) {
                ToolResult.Success("${res.summary} [${res.durationMs}ms · ${res.path}]")
            } else {
                ToolResult.Failure("${res.summary} [${res.durationMs}ms · ${res.path}]")
            }
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

    private fun JsonObject.intVal(key: String): Int? =
        (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }

    private fun JsonObject.boolVal(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    private fun parseObj(raw: String): JsonObject =
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: JsonObject(emptyMap())

    class VScreenControlTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.vscreen_control"
        override val title = "Managing virtual screen"
        override val description =
            "Controls Neuron's isolated Android Virtual Screen: 'create'/'start', 'status', 'configure' " +
                "(width, height, dpi, orientation, targetFps, speedProfile, hideSoftKeyboard, muteAudio, keepMainFocus), " +
                "'park', 'resume', 'stop', 'move_task' (move taskId to virtual screen), or 'benchmark' (measure live latency)."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "action": { "type": "string", "enum": ["create", "start", "status", "configure", "park", "resume", "stop", "move_task", "benchmark"] },
                "width": { "type": "integer", "description": "Display width px (360..1440)" },
                "height": { "type": "integer", "description": "Display height px (480..3200)" },
                "dpi": { "type": "integer", "description": "Display density DPI (160..640)" },
                "orientation": { "type": "string", "enum": ["portrait", "landscape", "auto"] },
                "targetFps": { "type": "integer", "description": "Preview target FPS (5..60)" },
                "speedProfile": { "type": "string", "enum": ["ultra_fast", "balanced", "conservative"] },
                "hideSoftKeyboard": { "type": "boolean" },
                "muteAudio": { "type": "boolean" },
                "keepMainFocus": { "type": "boolean" },
                "taskId": { "type": "integer", "description": "Task ID for action='move_task'" }
              },
              "required": ["action"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val action = obj.str("action")?.lowercase()
                ?: return ToolResult.Failure("Missing 'action'.")

            fun applyConfigFromArgs() {
                engine.updateConfig { cur ->
                    cur.copy(
                        width = obj.intVal("width")?.coerceIn(360, 1440) ?: cur.width,
                        height = obj.intVal("height")?.coerceIn(480, 3200) ?: cur.height,
                        dpi = obj.intVal("dpi")?.coerceIn(160, 640) ?: cur.dpi,
                        orientation = obj.str("orientation")?.let { VirtualScreenOrientation.fromId(it) } ?: cur.orientation,
                        targetFps = obj.intVal("targetFps")?.coerceIn(5, 60) ?: cur.targetFps,
                        speedProfile = obj.str("speedProfile")?.let { AutomationSpeedProfile.fromId(it) } ?: cur.speedProfile,
                        hideSoftKeyboard = obj.boolVal("hideSoftKeyboard") ?: cur.hideSoftKeyboard,
                        muteAudio = obj.boolVal("muteAudio") ?: cur.muteAudio,
                        keepMainFocus = obj.boolVal("keepMainFocus") ?: cur.keepMainFocus
                    )
                }
            }

            return when (action) {
                "create", "start" -> {
                    applyConfigFromArgs()
                    val res = engine.ensureStarted()
                    res.fold(
                        onSuccess = { d ->
                            val st = engine.state.value
                            ToolResult.Success(
                                "Virtual Display #${d.displayId} ready (${d.width}x${d.height}@${d.dpi}dpi, " +
                                    "shellOwned=${d.shellOwned}, trusted=${d.trusted}, path=${st.daemonPath}, " +
                                    "a11y=${st.accessibilityConnected}, speed=${st.config.speedProfile.label})."
                            )
                        },
                        onFailure = { err -> ToolResult.Failure(err.message ?: "Virtual Display failed to start.") }
                    )
                }
                "configure" -> {
                    val hadDimensionChange = obj.intVal("width") != null || obj.intVal("height") != null ||
                        obj.intVal("dpi") != null || obj.str("orientation") != null
                    applyConfigFromArgs()
                    if (hadDimensionChange && engine.isVirtualDisplayActive()) {
                        engine.stop(shutdownDaemon = false)
                        engine.ensureStarted()
                    }
                    val cfg = engine.state.value.config
                    ToolResult.Success(
                        "Updated Virtual Screen config: ${cfg.width}x${cfg.height}@${cfg.dpi}dpi, " +
                            "orientation=${cfg.orientation.id}, fps=${cfg.targetFps}, speed=${cfg.speedProfile.id}."
                    )
                }
                "park" -> {
                    val ok = engine.park()
                    if (ok) ToolResult.Success("Virtual Display parked to save battery.")
                    else ToolResult.Failure("No active Virtual Display to park.")
                }
                "resume" -> {
                    val ok = engine.resumeFromPark()
                    if (ok) ToolResult.Success("Virtual Display resumed.")
                    else ToolResult.Failure("Could not resume Virtual Display.")
                }
                "stop" -> {
                    val stopped = engine.stop(shutdownDaemon = false)
                    ToolResult.Success(if (stopped) "Virtual Display stopped." else "Virtual Display was already stopped.")
                }
                "move_task" -> {
                    val tid = obj.intVal("taskId") ?: return ToolResult.Failure("taskId is required for move_task.")
                    val (ok, msg) = engine.moveTaskToVirtual(tid)
                    if (ok) ToolResult.Success("Moved task $tid to Virtual Display.") else ToolResult.Failure(msg)
                }
                "benchmark" -> ToolResult.Success(engine.runLatencyBenchmark())
                "status" -> {
                    val st = engine.refreshStatus()
                    ToolResult.Success(
                        buildString {
                            appendLine("Virtual Screen Status: ${st.lifecycle.label}")
                            appendLine("Display ID: ${st.displayId ?: "none"} (${st.width}x${st.height}@${st.dpi}dpi)")
                            appendLine("Backend: ${st.daemonPath} (uid=${st.daemonUid ?: "?"}) | shellOwned=${st.shellOwned} | trusted=${st.trusted}")
                            appendLine("Accessibility Bridge: ${if (st.accessibilityConnected) "Connected (~5-15ms UI tree)" else "Not connected (using uiautomator XML + image capture)"}")
                            appendLine("Active App: ${st.activePackage ?: "(none)"} (${st.activeActivity ?: "-"})")
                            appendLine("Speed: ${st.config.speedProfile.label} | FPS=${String.format("%.1f", st.measuredFps)} | Overall Avg=${st.avgActionLatencyMs}ms | P95=${st.p95ActionLatencyMs}ms")
                            appendLine("Latency Breakdown: a11y_ipc=${st.a11yAvgMs}ms (p95 ${st.a11yP95Ms}ms) | binder_ipc=${st.binderAvgMs}ms (p95 ${st.binderP95Ms}ms) | xml_shell=${st.xmlAvgMs}ms (p95 ${st.xmlP95Ms}ms)")
                            append("Completed=${st.completedActions} | Failed=${st.failedActions} | Paused=${st.agentPaused} | UserTakeover=${st.userTakeover}")
                        }
                    )
                }
                else -> ToolResult.Failure("Unknown action '$action'.")
            }
        }
    }

    class ScreenInspectTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.screen_inspect"
        override val title = "Inspecting Android screen"
        override val description =
            "Reads live interactive UI elements [1..N] (text, desc, resourceId, bounds, center coords, clickable/editable/scrollable), " +
                "foreground app, diff from previous inspect, and recent Toasts. Automatically targets active Virtual Display " +
                "(or pass display='main'). Set includeScreenshot=true to also attach the live PNG frame."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "display": { "type": "string", "description": "'auto' (virtual if active, else main), 'virtual', or 'main'" },
                "forceRefresh": { "type": "boolean", "description": "Bypass snapshot reuse cache (default false)" },
                "includeScreenshot": { "type": "boolean", "description": "Also attach a live screenshot PNG for vision inspection (default false)" },
                "maxElements": { "type": "integer", "description": "Max UI elements to print (default 65)" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val display = obj.str("display") ?: "auto"
            val force = obj.boolVal("forceRefresh") ?: false
            val includeShot = obj.boolVal("includeScreenshot") ?: false
            val maxEls = (obj.intVal("maxElements") ?: 65).coerceIn(10, 150)

            val snap = engine.inspectScreen(displayTarget = display, forceRefresh = force)
                .getOrElse { return ToolResult.Failure(it.message ?: "Screen inspection failed.") }
            val text = snap.renderForAi(maxElements = maxEls, previous = engine.previousSnapshot(display))
            if (!includeShot) {
                return ToolResult.Success(text)
            }
            val shot = engine.captureVisionAttachment(displayTarget = display, fresh = true).getOrNull()
            return if (shot != null) {
                ToolResult.Success("$text\n\nScreenshot: ${shot.second}", attachments = listOf(shot.first))
            } else {
                ToolResult.Success(text)
            }
        }
    }

    class ScreenshotTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.screenshot"
        override val title = "Capturing screen"
        override val description =
            "Captures a live PNG screenshot of the Virtual Screen (in-memory ImageReader buffer, ~20ms) or Main Screen " +
                "and attaches it to vision context so you can inspect visual layout directly."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "display": { "type": "string", "description": "'auto', 'virtual', or 'main'" },
                "fresh": { "type": "boolean", "description": "Request latest compositor frame before capture (default true)" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val display = obj.str("display") ?: "auto"
            val fresh = obj.boolVal("fresh") ?: true
            val res = engine.captureVisionAttachment(displayTarget = display, fresh = fresh)
            return res.fold(
                onSuccess = { (att, summary) -> ToolResult.Success(summary, attachments = listOf(att)) },
                onFailure = { err -> ToolResult.Failure(err.message ?: "Screenshot failed.") }
            )
        }
    }

    class TapTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.tap"
        override val title = "Tapping Android element"
        override val description =
            "Taps an Android UI target by elementId (from device.screen_inspect), text/label, resourceId, or exact (x,y) coordinates. " +
                "Supports doubleTap, longPressMs, and retryIfUnchanged. Automatically targets active Virtual Display."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "elementId": { "type": "integer", "description": "Element index [N] from device.screen_inspect" },
                "text": { "type": "string", "description": "Visible text or content-description substring" },
                "resourceId": { "type": "string", "description": "Android view resourceId" },
                "x": { "type": "integer", "description": "Explicit pixel X coordinate" },
                "y": { "type": "integer", "description": "Explicit pixel Y coordinate" },
                "doubleTap": { "type": "boolean" },
                "longPressMs": { "type": "integer", "description": "Hold duration in ms for long press (e.g. 600)" },
                "retryIfUnchanged": { "type": "boolean", "description": "Retry once if screen did not change" },
                "display": { "type": "string", "description": "'auto', 'virtual', or 'main'" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val res = engine.tap(
                displayTarget = obj.str("display") ?: "auto",
                x = obj.intVal("x"),
                y = obj.intVal("y"),
                elementId = obj.intVal("elementId") ?: obj.intVal("id"),
                text = obj.str("text") ?: obj.str("query"),
                resourceId = obj.str("resourceId"),
                doubleTap = obj.boolVal("doubleTap") ?: false,
                longPressMs = obj.intVal("longPressMs") ?: 0,
                retryIfUnchanged = obj.boolVal("retryIfUnchanged") ?: false
            )
            return if (res.ok) ToolResult.Success("${res.message} [${res.durationMs}ms · ${res.backend}]")
            else ToolResult.Failure(res.message)
        }
    }

    class SwipeTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.swipe"
        override val title = "Swiping Android screen"
        override val description =
            "Scrolls or swipes on the Virtual/Main Display by direction ('up','down','left','right') + percent (10..95), " +
                "or drags precisely between (x1,y1) and (x2,y2). Set drag=true for drag-and-drop with zero end fling."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "direction": { "type": "string", "enum": ["up", "down", "left", "right"] },
                "percent": { "type": "integer", "description": "Travel percentage (10..95, default 55)" },
                "x1": { "type": "integer" },
                "y1": { "type": "integer" },
                "x2": { "type": "integer" },
                "y2": { "type": "integer" },
                "durationMs": { "type": "integer" },
                "drag": { "type": "boolean", "description": "True for drag-and-drop (holds still before lifting)" },
                "display": { "type": "string" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val res = engine.swipe(
                displayTarget = obj.str("display") ?: "auto",
                direction = obj.str("direction"),
                percent = obj.intVal("percent") ?: 55,
                x1 = obj.intVal("x1"),
                y1 = obj.intVal("y1"),
                x2 = obj.intVal("x2"),
                y2 = obj.intVal("y2"),
                durationMs = obj.intVal("durationMs") ?: 0,
                dragHold = obj.boolVal("drag") ?: false
            )
            return if (res.ok) ToolResult.Success("${res.message} [${res.durationMs}ms · ${res.backend}]")
            else ToolResult.Failure(res.message)
        }
    }

    class TypeTextTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.type_text"
        override val title = "Typing text on Android"
        override val description =
            "Types text into the focused field or matching elementId/target input box on the Virtual/Main Display. " +
                "Supports full Unicode, Hindi, and emojis via Accessibility or ShellClipboard paste."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "text": { "type": "string", "description": "Text to enter" },
                "elementId": { "type": "integer", "description": "Optional input element [N]" },
                "target": { "type": "string", "description": "Optional hint/label/id of input field" },
                "clearFirst": { "type": "boolean", "description": "Clear existing text before entering (default false)" },
                "submit": { "type": "boolean", "description": "Send Enter key after typing (default false)" },
                "display": { "type": "string" }
              },
              "required": ["text"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull
                ?: return ToolResult.Failure("Missing 'text' parameter.")
            val res = engine.typeText(
                text = text,
                displayTarget = obj.str("display") ?: "auto",
                elementId = obj.intVal("elementId") ?: obj.intVal("id"),
                targetQuery = obj.str("target"),
                clearFirst = obj.boolVal("clearFirst") ?: false,
                submit = obj.boolVal("submit") ?: false
            )
            return if (res.ok) ToolResult.Success("${res.message} [${res.durationMs}ms · ${res.backend}]")
            else ToolResult.Failure(res.message)
        }
    }

    class KeyPressTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.key_press"
        override val title = "Pressing Android key"
        override val description =
            "Sends an Android keyevent or shortcut combo (e.g. 'back', 'enter', 'del', 'tab', 'escape', 'volume_up', " +
                "'volume_down', 'media_play_pause', 'ctrl+a', 'ctrl+c', 'ctrl+v')."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "key": { "type": "string", "description": "Key name, keycode, or combo like 'ctrl+a'" },
                "longPress": { "type": "boolean" },
                "display": { "type": "string" }
              },
              "required": ["key"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val key = obj.str("key") ?: return ToolResult.Failure("Missing 'key'.")
            val res = engine.pressKey(
                keyName = key,
                displayTarget = obj.str("display") ?: "auto",
                longPress = obj.boolVal("longPress") ?: false
            )
            return if (res.ok) ToolResult.Success("${res.message} [${res.durationMs}ms · ${res.backend}]")
            else ToolResult.Failure(res.message)
        }
    }

    class BatchWorkflowTool(
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.batch"
        override val title = "Running Android automation batch"
        override val description =
            "Executes up to 25 phone automation steps in ONE ultra-fast turn with zero AI round-trips. " +
                "Supported actions: launch_app, switch_app, tap, double_tap, long_press, swipe, scroll, drag, " +
                "type, key, back, enter, wait, wait_for_text. Any step supports waitForText, waitForTextGone, " +
                "delayBeforeMs, delayAfterMs, retryIfUnchanged, and optional=true."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 90_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "display": { "type": "string", "description": "'auto', 'virtual', or 'main'" },
                "steps": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "action": { "type": "string", "enum": ["launch_app", "switch_app", "tap", "double_tap", "long_press", "swipe", "scroll", "drag", "type", "key", "back", "enter", "wait", "wait_for_text", "wait_for_node"] },
                      "app": { "type": "string" },
                      "elementId": { "type": "integer" },
                      "text": { "type": "string" },
                      "target": { "type": "string" },
                      "resourceId": { "type": "string" },
                      "gone": { "type": "boolean", "description": "For wait_for_node: wait until matching node disappears" },
                      "x": { "type": "integer" },
                      "y": { "type": "integer" },
                      "direction": { "type": "string" },
                      "percent": { "type": "integer" },
                      "x1": { "type": "integer" },
                      "y1": { "type": "integer" },
                      "x2": { "type": "integer" },
                      "y2": { "type": "integer" },
                      "key": { "type": "string" },
                      "clear": { "type": "boolean" },
                      "submit": { "type": "boolean" },
                      "ms": { "type": "integer" },
                      "waitForText": { "type": "string" },
                      "waitForTextGone": { "type": "string" },
                      "waitForNode": { "type": "string", "description": "Wait for Accessibility resourceId to appear after step" },
                      "waitForNodeGone": { "type": "string", "description": "Wait for Accessibility resourceId to disappear after step" },
                      "waitForTransition": { "type": "boolean", "description": "Wait for window/Activity transition completion after this step" },
                      "timeoutMs": { "type": "integer" },
                      "delayBeforeMs": { "type": "integer" },
                      "delayAfterMs": { "type": "integer" },
                      "retryIfUnchanged": { "type": "boolean" },
                      "optional": { "type": "boolean" }
                    },
                    "required": ["action"]
                  }
                }
              },
              "required": ["steps"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val arr = (obj["steps"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            if (arr.isEmpty()) return ToolResult.Failure("Missing non-empty 'steps' array.")
            val display = obj.str("display") ?: "auto"
            val summary = engine.runBatch(arr, displayTarget = display)
            return ToolResult.Success(summary)
        }
    }

    class AppsAndTasksTool(
        private val context: Context,
        private val dispatchers: DispatcherProvider,
        private val engineProvider: () -> VirtualScreenEngine?
    ) : Tool {
        override val id = "device.apps_and_tasks"
        override val title = "Managing Android apps & tasks"
        override val description =
            "Lists installed apps, inspects running tasks on Virtual/Main display, switches task ('switch_task'), " +
                "closes task ('close_task'), force-stops a package ('force_stop'), or opens system settings panels."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "action": { "type": "string", "enum": ["list_installed", "list_tasks", "switch_task", "close_task", "force_stop", "open_settings"] },
                "query": { "type": "string", "description": "Filter string for list_installed" },
                "taskId": { "type": "integer" },
                "packageName": { "type": "string" },
                "panel": { "type": "string", "enum": ["main", "wifi", "bluetooth", "display", "sound", "apps", "accessibility", "notifications", "storage", "wireless_debugging"] },
                "display": { "type": "string" }
              },
              "required": ["action"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val engine = engineProvider() ?: return ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val action = obj.str("action")?.lowercase() ?: return ToolResult.Failure("Missing 'action'.")
            val display = obj.str("display") ?: "auto"

            return when (action) {
                "list_installed" -> {
                    val q = obj.str("query")
                    val apps = withContext(dispatchers.io) { engine.listInstalledApps(q, limit = 60) }
                    if (apps.isEmpty()) ToolResult.Success("No installed launcher apps matched '${q.orEmpty()}'.")
                    else ToolResult.Success(
                        "Installed Apps (${apps.size}):\n" +
                            apps.joinToString("\n") { (name, pkg) -> "- $name ($pkg)" }
                    )
                }

                "list_tasks" -> {
                    val tasks = engine.listTasks(display).getOrElse {
                        return ToolResult.Failure(it.message ?: "Failed to list tasks.")
                    }
                    if (tasks.isEmpty()) ToolResult.Success("No active tasks on target display.")
                    else ToolResult.Success(
                        tasks.joinToString("\n") { t ->
                            val vis = if (t.visible) "VISIBLE" else "hidden"
                            "- taskId=${t.taskId} [$vis] ${t.rootTop ?: t.component ?: t.pkg ?: "unknown"}"
                        }
                    )
                }

                "switch_task" -> {
                    val tid = obj.intVal("taskId") ?: return ToolResult.Failure("taskId is required.")
                    if (engine.switchTask(tid, display)) ToolResult.Success("Switched focus to task $tid.")
                    else ToolResult.Failure("Could not focus task $tid.")
                }

                "close_task" -> {
                    val tid = obj.intVal("taskId") ?: return ToolResult.Failure("taskId is required.")
                    if (engine.closeTask(tid, display)) ToolResult.Success("Closed task $tid on virtual display.")
                    else ToolResult.Failure("Could not remove task $tid.")
                }

                "force_stop" -> {
                    val pkg = obj.str("packageName")?.takeIf { safePkgRegex.matches(it) }
                        ?: return ToolResult.Failure("Valid packageName is required.")
                    val (code, out) = engine.runPrivilegedShell("am force-stop '$pkg'", 8_000L)
                    if (code == 0) ToolResult.Success("Force-stopped $pkg.")
                    else ToolResult.Failure("Failed to force-stop $pkg: $out")
                }

                "open_settings" -> {
                    val panel = obj.str("panel")?.lowercase() ?: "main"
                    val settingsAction = when (panel) {
                        "wifi" -> Settings.ACTION_WIFI_SETTINGS
                        "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                        "display" -> Settings.ACTION_DISPLAY_SETTINGS
                        "sound" -> Settings.ACTION_SOUND_SETTINGS
                        "apps" -> Settings.ACTION_APPLICATION_SETTINGS
                        "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                        "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                        "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                        "wireless_debugging" -> "android.settings.WIRELESS_DEBUGGING_SETTINGS"
                        else -> Settings.ACTION_SETTINGS
                    }
                    val targetDisplayId = if (display == "main") 0 else engine.activeDisplayIdOrMain()
                    if (targetDisplayId > 0) {
                        val (code, out) = engine.runPrivilegedShell(
                            "am start -W --display $targetDisplayId --windowingMode 1 -f 0x18000000 -a $settingsAction",
                            10_000L
                        )
                        if (code == 0) return ToolResult.Success("Opened Settings ($panel) on Virtual Display #$targetDisplayId.")
                        return ToolResult.Failure("Could not open Settings ($panel) on virtual display: $out")
                    }
                    withContext(dispatchers.main) {
                        runCatching {
                            context.startActivity(Intent(settingsAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            ToolResult.Success("Opened Settings ($panel) on main screen.")
                        }.getOrElse { ToolResult.Failure("Could not open Settings ($panel): ${it.message}") }
                    }
                }

                else -> ToolResult.Failure("Unknown action '$action'.")
            }
        }
    }

    class SystemControlTool(
        private val context: Context,
        private val dispatchers: DispatcherProvider,
        private val engineProvider: () -> VirtualScreenEngine?,
        private val controlManagerProvider: (() -> DeviceControlManager?)?
    ) : Tool {
        override val id = "device.system_control"
        override val title = "Controlling Android system"
        override val description =
            "Controls Android system state: volume ('get_volume','set_volume'), screen brightness ('get_brightness','set_brightness'), " +
                "connectivity/quick settings ('wifi','bluetooth','dnd','airplane'), active notifications ('list_notifications','clear_notifications'), " +
                "or shared-storage quick browse ('list_files')."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "action": { "type": "string", "enum": ["get_volume", "set_volume", "get_brightness", "set_brightness", "wifi", "bluetooth", "dnd", "list_notifications", "clear_notifications", "list_files"] },
                "stream": { "type": "string", "enum": ["music", "ring", "alarm", "notification"], "description": "Volume stream (default music)" },
                "percent": { "type": "integer", "description": "Level 0..100 for set_volume or set_brightness" },
                "enabled": { "type": "boolean", "description": "Enable/disable toggle state for wifi/bluetooth/dnd or auto brightness" },
                "path": { "type": "string", "description": "Directory path for list_files (default /sdcard/Download)" }
              },
              "required": ["action"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val engine = engineProvider() ?: return@withContext ToolResult.Failure("Virtual Screen engine unavailable.")
            val obj = parseObj(argumentsJson)
            val action = obj.str("action")?.lowercase()
                ?: return@withContext ToolResult.Failure("Missing 'action'.")
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

            when (action) {
                "get_volume" -> {
                    if (audio == null) return@withContext ToolResult.Failure("AudioManager unavailable.")
                    fun pct(streamType: Int): Int {
                        val max = audio.getStreamMaxVolume(streamType).coerceAtLeast(1)
                        val cur = audio.getStreamVolume(streamType)
                        return ((cur * 100f) / max).roundToInt()
                    }
                    ToolResult.Success(
                        "Audio Volumes: Media=${pct(AudioManager.STREAM_MUSIC)}% | " +
                            "Ring=${pct(AudioManager.STREAM_RING)}% | " +
                            "Alarm=${pct(AudioManager.STREAM_ALARM)}% | " +
                            "Notification=${pct(AudioManager.STREAM_NOTIFICATION)}%"
                    )
                }

                "set_volume" -> {
                    if (audio == null) return@withContext ToolResult.Failure("AudioManager unavailable.")
                    val pct = (obj.intVal("percent") ?: return@withContext ToolResult.Failure("percent (0..100) is required.")).coerceIn(0, 100)
                    val streamName = obj.str("stream")?.lowercase() ?: "music"
                    val streamType = when (streamName) {
                        "ring" -> AudioManager.STREAM_RING
                        "alarm" -> AudioManager.STREAM_ALARM
                        "notification" -> AudioManager.STREAM_NOTIFICATION
                        else -> AudioManager.STREAM_MUSIC
                    }
                    val max = audio.getStreamMaxVolume(streamType).coerceAtLeast(1)
                    val target = ((pct / 100f) * max).roundToInt().coerceIn(0, max)
                    runCatching {
                        audio.setStreamVolume(streamType, target, 0)
                        ToolResult.Success("Set $streamName volume to $pct% ($target/$max).")
                    }.getOrElse { err ->
                        ToolResult.Failure("Volume change refused by system policy: ${err.message}")
                    }
                }

                "get_brightness" -> {
                    val cur = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()
                    val mode = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) }.getOrNull()
                    if (cur == null) ToolResult.Failure("Could not read system brightness.")
                    else ToolResult.Success("Screen Brightness: ${((cur * 100f) / 255f).roundToInt()}% (raw=$cur/255, auto=${mode == 1})")
                }

                "set_brightness" -> {
                    val pct = (obj.intVal("percent") ?: return@withContext ToolResult.Failure("percent (0..100) is required.")).coerceIn(1, 100)
                    val rawVal = ((pct / 100f) * 255f).roundToInt().coerceIn(1, 255)
                    val autoMode = if (obj.boolVal("enabled") == true) 1 else 0
                    val (code, out) = engine.runPrivilegedShell(
                        "settings put system screen_brightness_mode $autoMode && settings put system screen_brightness $rawVal",
                        6_000L
                    )
                    if (code == 0) ToolResult.Success("Set screen brightness to $pct% (auto=${autoMode == 1}).")
                    else ToolResult.Failure("Could not set brightness: $out")
                }

                "wifi" -> {
                    val enable = obj.boolVal("enabled")
                    if (enable == null) {
                        val (_, out) = engine.runPrivilegedShell("cmd wifi status | head -n 12", 5_000L)
                        return@withContext ToolResult.Success(out.ifBlank { "Wi-Fi status unavailable." })
                    }
                    val (code, out) = engine.runPrivilegedShell("svc wifi ${if (enable) "enable" else "disable"}", 6_000L)
                    if (code == 0) ToolResult.Success("Wi-Fi ${if (enable) "enabled" else "disabled"}.")
                    else ToolResult.Failure("Wi-Fi toggle failed: $out")
                }

                "bluetooth" -> {
                    val enable = obj.boolVal("enabled")
                    if (enable == null) {
                        val (_, out) = engine.runPrivilegedShell("settings get global bluetooth_on", 5_000L)
                        return@withContext ToolResult.Success("Bluetooth state (global bluetooth_on): ${out.trim()}")
                    }
                    val (code, out) = engine.runPrivilegedShell("cmd bluetooth_manager ${if (enable) "enable" else "disable"} || svc bluetooth ${if (enable) "enable" else "disable"}", 6_000L)
                    if (code == 0) ToolResult.Success("Bluetooth ${if (enable) "enabled" else "disabled"}.")
                    else ToolResult.Failure("Bluetooth toggle failed: $out")
                }

                "dnd" -> {
                    val enable = obj.boolVal("enabled") ?: true
                    val (code, out) = engine.runPrivilegedShell("cmd notification set_dnd ${if (enable) "priority" else "off"}", 6_000L)
                    if (code == 0) ToolResult.Success("Do Not Disturb ${if (enable) "enabled" else "disabled"}.")
                    else ToolResult.Failure("DND toggle failed: $out")
                }

                "list_notifications" -> {
                    val (code, out) = engine.runPrivilegedShell("cmd statusbar list-notifications 2>/dev/null || dumpsys notification --noredact | grep -E 'NotificationRecord|android\\.title=|android\\.text=' | head -n 40", 8_000L)
                    if (code == 0 && out.isNotBlank()) ToolResult.Success(out.take(4_000))
                    else ToolResult.Failure("Could not query notifications: $out")
                }

                "clear_notifications" -> {
                    val (code, out) = engine.runPrivilegedShell("service call notification 1", 6_000L)
                    if (code == 0) ToolResult.Success("Cleared dismissible notifications.")
                    else ToolResult.Failure("Could not clear notifications: $out")
                }

                "list_files" -> {
                    val path = obj.str("path") ?: "/sdcard/Download"
                    val safe = "'" + path.replace("'", "'\"'\"'") + "'"
                    val (code, out) = engine.runPrivilegedShell("ls -la $safe | head -n 60", 8_000L)
                    if (code == 0) ToolResult.Success(out.ifBlank { "(empty directory)" })
                    else ToolResult.Failure("Could not list $path: $out")
                }

                else -> ToolResult.Failure("Unknown action '$action'.")
            }
        }
    }
}
