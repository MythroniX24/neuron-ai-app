package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.integration.BrowserManager
import com.neuron.ai.core.integration.BrowserPage
import com.neuron.ai.core.integration.BrowserResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.data.device.DeviceControlManager
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Pure-JVM diagnostic evaluation engine for WS8 Closed-Loop UI Verification.
 */
object UiVerificationEngine {

    data class VerificationReport(
        val target: String,
        val passed: Boolean,
        val summary: String,
        val issues: List<String>,
        val details: List<String>
    ) {
        fun render(): String = buildString {
            appendLine("UI Verification [${target.uppercase()}]: ${if (passed) "PASS" else "FAIL"}")
            appendLine("Summary: $summary")
            if (issues.isNotEmpty()) {
                appendLine("Issues (${issues.size}):")
                issues.forEach { appendLine("- $it") }
            }
            if (details.isNotEmpty()) {
                appendLine("Telemetry:")
                details.forEach { appendLine("- $it") }
            }
        }.trim()
    }

    fun evaluateWebSnapshot(page: BrowserPage): VerificationReport {
        val issues = mutableListOf<String>()
        val fatalErrors = page.consoleErrors.filter {
            it.startsWith("[LOAD ") || it.startsWith("[ERROR]") || it.startsWith("[JS_ERROR]") || it.startsWith("[PROMISE_REJECTION]")
        }
        if (fatalErrors.isNotEmpty()) {
            issues += "${fatalErrors.size} JS/load error(s): ${fatalErrors.first()}"
        }
        if (page.failedRequests.isNotEmpty()) {
            issues += "${page.failedRequests.size} failed HTTP request(s) (>=400): ${page.failedRequests.first()}"
        }
        if (page.readableText.isBlank() && page.elements.isEmpty()) {
            issues += "Blank render: empty visible DOM text and zero interactive elements"
        }
        if (page.horizontalOverflowPx > 12) {
            issues += "Horizontal layout overflow detected (${page.horizontalOverflowPx}px wider than viewport)"
        }
        val details = buildList {
            add("URL: ${page.url}")
            add("Title: ${page.title ?: "(untitled)"}")
            add("Interactive elements: ${page.elements.size}, visible text chars: ${page.readableText.length}")
            add("Horizontal overflow: ${page.horizontalOverflowPx}px")
            if (page.consoleErrors.isNotEmpty()) {
                add("Console entries (${page.consoleErrors.size}): ${page.consoleErrors.takeLast(5).joinToString(" | ")}")
            }
            if (page.failedRequests.isNotEmpty()) {
                add("HTTP failures (${page.failedRequests.size}): ${page.failedRequests.takeLast(5).joinToString(" | ")}")
            }
        }
        val passed = issues.isEmpty()
        val summary = if (passed) {
            "Page loaded with ${page.elements.size} interactive elements, 0 runtime/HTTP errors, and no overflow."
        } else {
            "${issues.size} web UI defect(s) detected on ${page.url}."
        }
        return VerificationReport("web", passed, summary, issues, details)
    }

    fun evaluateAndroidLogsAndHierarchy(
        packageName: String,
        pidOutput: String?,
        logcatOutput: String,
        uiXml: String?
    ): VerificationReport {
        val issues = mutableListOf<String>()
        val pids = pidOutput?.trim()?.split(Regex("""\s+"""))?.filter { it.all(Char::isDigit) && it.isNotEmpty() }.orEmpty()
        if (pids.isEmpty()) {
            issues += "Process for `$packageName` is not running (`pidof` returned empty)"
        }

        val logLines = logcatOutput.lines()
        val crashLines = mutableListOf<String>()
        var inMatchingCrash = false
        for (ln in logLines) {
            if (ln.contains("FATAL EXCEPTION") || ln.contains("ANR in $packageName") ||
                (ln.contains("Process: $packageName") && ln.contains("PID:"))
            ) {
                if (ln.contains(packageName) || ln.contains("FATAL EXCEPTION")) {
                    inMatchingCrash = ln.contains(packageName)
                }
            }
            if (ln.contains("FATAL EXCEPTION") && logLines.any { it.contains("Process: $packageName") }) {
                crashLines += ln.trim()
            } else if (ln.contains("ANR in $packageName")) {
                crashLines += ln.trim()
            } else if (inMatchingCrash && (ln.contains("Exception") || ln.contains("Error:") || ln.trimStart().startsWith("Caused by:"))) {
                crashLines += ln.trim()
                if (crashLines.size >= 8) inMatchingCrash = false
            }
        }
        if (crashLines.isNotEmpty()) {
            issues += "Crash/ANR trace in logcat: ${crashLines.first().take(180)}"
        }

        val xml = uiXml.orEmpty()
        val nodeCount = Regex("""<node\b""").findAll(xml).count()
        val lowerXml = xml.lowercase()
        val hasCrashDialog = lowerXml.contains("keeps stopping") ||
            lowerXml.contains("isn't responding") ||
            lowerXml.contains("has stopped")
        if (hasCrashDialog) {
            issues += "Android system crash/ANR dialog visible in UIAutomator hierarchy"
        }
        if (xml.isNotBlank() && nodeCount == 0) {
            issues += "Empty UIAutomator view hierarchy (0 <node> elements rendered)"
        }

        val details = buildList {
            add("Package: $packageName")
            add("Running PID(s): ${if (pids.isEmpty()) "(none)" else pids.joinToString(", ")}")
            add("UIAutomator nodes captured: $nodeCount")
            if (crashLines.isNotEmpty()) {
                add("Logcat excerpt: ${crashLines.take(4).joinToString(" | ")}")
            }
        }
        val passed = issues.isEmpty()
        val summary = if (passed) {
            "App `$packageName` is alive (PID ${pids.first()}), 0 crash/ANR dialogs, $nodeCount UI nodes rendered."
        } else {
            "${issues.size} Android verification failure(s) for `$packageName`."
        }
        return VerificationReport("android", passed, summary, issues, details)
    }
}

/**
 * WS8 Closed-Loop UI Auto-Verification Tool (`verify.ui`):
 * Runs post-edit web checks (HTTP >= 400, JS console/uncaught errors, overflow, blank DOM)
 * or Android APK launch + logcat crash/ANR + `uiautomator` hierarchy verification.
 */
class VerifyUiTool(
    private val env: WorkspaceToolEnv,
    private val browserManager: BrowserManager,
    private val contextKey: String,
    private val terminalManager: TerminalManager,
    private val permissions: PermissionManager,
    private val deviceControlManager: DeviceControlManager? = null
) : Tool {
    override val id = "verify.ui"
    override val title = "Verifying UI"
    override val description =
        "Closed-loop post-edit UI verification. For target='web', navigates/inspects URL for HTTP >=400 failures, " +
            "JS errors, blank DOM, and horizontal overflow. For target='android', launches the app via ADB/Shizuku/Root " +
            "and checks pidof, logcat FATAL/ANR traces, and uiautomator hierarchy."
    override val requiredCapabilities = setOf(Capability.NETWORK)
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 45_000L
    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "target": { "type": "string", "enum": ["web", "android"], "description": "Verification target" },
            "url": { "type": "string", "description": "For target='web': URL to open or verify current tab if omitted" },
            "packageName": { "type": "string", "description": "For target='android': Android package ID" },
            "activity": { "type": "string", "description": "Optional activity component for am start" },
            "launch": { "type": "boolean", "description": "Whether to launch Android app before inspecting (default true)" },
            "waitMs": { "type": "integer", "description": "Settle wait after load/launch in ms (default 2000)" },
            "serial": { "type": "string", "description": "Optional ADB device serial" }
          },
          "required": ["target"]
        }
    """.trimIndent()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val pkgRegex = Regex("""^[A-Za-z0-9._\-]+$""")
    private val actRegex = Regex("""^[A-Za-z0-9._/$]+$""")

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments.")
        val target = (obj["target"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
            ?: return ToolResult.Failure("Missing required parameter: target ('web' or 'android')")
        val waitMs = ((obj["waitMs"] as? JsonPrimitive)?.longOrNull ?: 2_000L).coerceIn(0L, 10_000L)

        return when (target) {
            "web" -> verifyWeb(
                url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim(),
                waitMs = waitMs
            )
            "android" -> verifyAndroid(
                packageName = (obj["packageName"] as? JsonPrimitive)?.contentOrNull?.trim(),
                activity = (obj["activity"] as? JsonPrimitive)?.contentOrNull?.trim(),
                launch = (obj["launch"] as? JsonPrimitive)?.booleanOrNull ?: true,
                waitMs = waitMs,
                serial = (obj["serial"] as? JsonPrimitive)?.contentOrNull?.trim()
            )
            else -> ToolResult.Failure("Unsupported target '$target'. Use 'web' or 'android'.")
        }
    }

    private suspend fun verifyWeb(url: String?, waitMs: Long): ToolResult {
        if (!env.browserEnabled()) {
            return ToolResult.Failure("Live Browser access is disabled for this chat. Enable it via + -> Browser.")
        }
        if (!permissions.isGranted(Capability.BROWSER)) {
            val ok = permissions.request(
                capability = Capability.BROWSER,
                reason = "Allow Neuron AI to run automated UI verification in the Live Browser?",
                requestedBy = title,
                riskLevel = RiskLevel.SAFE
            )
            if (!ok) return ToolResult.Denied("Browser access was not granted.")
        }

        val session = browserManager.sessionFor(contextKey)
        val navResult = if (!url.isNullOrBlank()) {
            session.navigate(url)
        } else {
            session.readPage()
        }
        if (navResult is BrowserResult.Failure) {
            return ToolResult.Failure("UI Verification [WEB] FAIL: navigation failed (${navResult.message})")
        }
        if (waitMs > 0L) delay(waitMs.coerceAtMost(6_000L))
        val snapResult = session.readPage(maxChars = 8_000)
        val page = when (snapResult) {
            is BrowserResult.Success -> snapResult.page
            is BrowserResult.Failure -> return ToolResult.Failure("UI Verification [WEB] FAIL: ${snapResult.message}")
        } ?: return ToolResult.Failure("UI Verification [WEB] FAIL: no active browser page snapshot.")

        val report = UiVerificationEngine.evaluateWebSnapshot(page)
        return if (report.passed) {
            ToolResult.Success(report.render())
        } else {
            ToolResult.Failure(report.render())
        }
    }

    private suspend fun verifyAndroid(
        packageName: String?,
        activity: String?,
        launch: Boolean,
        waitMs: Long,
        serial: String?
    ): ToolResult {
        val pkg = packageName?.takeIf { it.isNotBlank() && pkgRegex.matches(it) }
            ?: return ToolResult.Failure("Valid 'packageName' is required for target='android'.")

        if (launch) {
            val vscreen = deviceControlManager?.virtualScreen
            if (vscreen != null && vscreen.isVirtualDisplayActive()) {
                val res = vscreen.launchApp(pkg, target = "virtual", explicitActivity = activity)
                if (!res.ok) {
                    return ToolResult.Failure("UI Verification [ANDROID/VIRTUAL] FAIL during launch:\n${res.message}")
                }
            } else {
                val launchCmd = if (!activity.isNullOrBlank() && actRegex.matches(activity)) {
                    "am start -n '$pkg/$activity'"
                } else {
                    "monkey -p '$pkg' -c android.intent.category.LAUNCHER 1"
                }
                val launchRes = AdbTools.runDeviceCommand(
                    env = env,
                    terminalManager = terminalManager,
                    permissions = permissions,
                    deviceControlManager = deviceControlManager,
                    toolTitle = title,
                    androidShellCommand = launchCmd,
                    serial = serial,
                    timeoutSec = 20L
                )
                if (launchRes is ToolResult.Failure) {
                    return ToolResult.Failure("UI Verification [ANDROID] FAIL during launch:\n${launchRes.message}")
                }
                if (launchRes is ToolResult.TimedOut) {
                    return ToolResult.Failure("UI Verification [ANDROID] FAIL during launch:\n${launchRes.message}")
                }
                if (launchRes is ToolResult.Denied) return launchRes
            }
        }

        if (waitMs > 0L) delay(waitMs)

        val probeCmd = buildString {
            append("echo '===PID==='; pidof '$pkg' || true; ")
            append("echo '===LOGCAT==='; logcat -d -t 120 AndroidRuntime:E ActivityManager:E *:F 2>/dev/null || true; ")
            append("echo '===UIXML==='; rm -f /data/local/tmp/neuron_ui_verify.xml && uiautomator dump /data/local/tmp/neuron_ui_verify.xml >/dev/null 2>&1 && cat /data/local/tmp/neuron_ui_verify.xml && rm -f /data/local/tmp/neuron_ui_verify.xml || true")
        }
        val probeRes = AdbTools.runDeviceCommand(
            env = env,
            terminalManager = terminalManager,
            permissions = permissions,
            deviceControlManager = deviceControlManager,
            toolTitle = title,
            androidShellCommand = probeCmd,
            serial = serial,
            timeoutSec = 25L
        )
        val raw = when (probeRes) {
            is ToolResult.Success -> probeRes.output
            is ToolResult.Failure -> return ToolResult.Failure("UI Verification [ANDROID] FAIL during telemetry probe:\n${probeRes.message}")
            is ToolResult.TimedOut -> return ToolResult.Failure("UI Verification [ANDROID] FAIL during telemetry probe:\n${probeRes.message}")
            is ToolResult.Denied -> return probeRes
        }

        val pidSection = raw.substringAfter("===PID===", "").substringBefore("===LOGCAT===").trim()
        val logSection = raw.substringAfter("===LOGCAT===", "").substringBefore("===UIXML===").trim()
        val xmlSection = raw.substringAfter("===UIXML===", "").trim()

        val report = UiVerificationEngine.evaluateAndroidLogsAndHierarchy(
            packageName = pkg,
            pidOutput = pidSection,
            logcatOutput = logSection,
            uiXml = xmlSection
        )
        return if (report.passed) {
            ToolResult.Success(report.render())
        } else {
            ToolResult.Failure(report.render())
        }
    }
}
