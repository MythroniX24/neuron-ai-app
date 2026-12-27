package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.data.device.DeviceControlManager
import com.neuron.ai.data.device.DeviceControlMode
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Android Device Control & ADB tools (#10).
 * Supports Wireless/USB ADB, Shizuku privileged shell, and Root (`su`) backends
 * configured in Settings -> Device Control (ADB / Shizuku / Root).
 */
object AdbTools {

    private val HOST_PORT_REGEX = Regex("^[a-zA-Z0-9._\\-:\\[\\]]+:\\d{2,5}$")
    private val SERIAL_REGEX = Regex("^[a-zA-Z0-9._:\\-\\[\\]]+$")
    private val PKG_REGEX = Regex("^[a-zA-Z0-9._\\-]+$")

    fun all(
        env: WorkspaceToolEnv,
        terminalManager: TerminalManager,
        permissions: PermissionManager,
        deviceControlManager: DeviceControlManager? = null
    ): List<Tool> = listOf(
        Devices(env, terminalManager, permissions, deviceControlManager),
        Connect(env, terminalManager, permissions, deviceControlManager),
        Logcat(env, terminalManager, permissions, deviceControlManager),
        AppInspect(env, terminalManager, permissions, deviceControlManager),
        Shell(env, terminalManager, permissions, deviceControlManager)
    )

    private suspend fun ensurePermission(
        env: WorkspaceToolEnv,
        permissions: PermissionManager,
        toolTitle: String
    ): ToolResult.Failure? {
        if (env.terminalEnabled()) return null
        val granted = permissions.request(
            capability = Capability.TERMINAL,
            reason = "Allow \"$toolTitle\" to access Android device control?",
            requestedBy = toolTitle,
            riskLevel = RiskLevel.ELEVATED
        )
        return if (granted) null else ToolResult.Failure(
            "Device control permission not granted. Enable Terminal in + -> Terminal or approve the prompt."
        )
    }

    internal suspend fun runDeviceCommand(
        env: WorkspaceToolEnv,
        terminalManager: TerminalManager,
        permissions: PermissionManager,
        deviceControlManager: DeviceControlManager?,
        toolTitle: String,
        androidShellCommand: String,
        serial: String? = null,
        timeoutSec: Long = 25L
    ): ToolResult {
        ensurePermission(env, permissions, toolTitle)?.let { return it }

        if (deviceControlManager != null) {
            val mode = deviceControlManager.state.value.selectedMode
            val (exit, out) = deviceControlManager.executeDeviceShell(
                command = androidShellCommand,
                serial = serial,
                timeoutMs = timeoutSec.coerceIn(5, 120) * 1_000L
            )
            if (mode == DeviceControlMode.ADB && (exit == 127 || out.contains("__ADB_MISSING__"))) {
                return ToolResult.Failure(
                    "ADB (`android-tools`) is not installed yet. " +
                        "Open Settings → Device Control (ADB / Shizuku / Root) and tap 'Install ADB' first, " +
                        "or switch the backend to Shizuku or Root."
                )
            }
            return if (exit == 0) {
                ToolResult.Success(out.ifBlank { "(device command completed with no output)" })
            } else {
                ToolResult.Failure("${mode.label} exited with $exit:\n$out")
            }
        }

        // Legacy fallback when no DeviceControlManager injected (e.g. standalone unit tests)
        val target = serial?.takeIf { SERIAL_REGEX.matches(it) }?.let { "-s '$it'" }.orEmpty()
        val escaped = "'" + androidShellCommand.replace("'", "'\"'\"'") + "'"
        return runAdbShell(env, terminalManager, permissions, toolTitle, "adb $target shell $escaped", timeoutSec)
    }

    internal suspend fun runAdbShell(
        env: WorkspaceToolEnv,
        terminalManager: TerminalManager,
        permissions: PermissionManager,
        toolTitle: String,
        commandBody: String,
        timeoutSec: Long = 20L
    ): ToolResult {
        ensurePermission(env, permissions, toolTitle)?.let { return it }
        val contextKey = env.terminalSessionKey()
            ?: return ToolResult.Failure("No active conversation context for ADB session.")
        val workspace = env.activeWorkspace()
        val session = terminalManager.sessionFor(contextKey, workspace?.workspace?.id, workspace?.root)
        val wrapped = """
            mkdir -p "${'$'}{HOME:-/data/data/com.termux/files/home}/.android" "${'$'}{TMPDIR:-/tmp}" 2>/dev/null || true
            export ADB_MDNS=0
            if ! command -v adb >/dev/null 2>&1; then
              echo "__ADB_MISSING__"
              exit 127
            fi
            adb start-server >/dev/null 2>&1 || true
            $commandBody
        """.trimIndent()
        val lastSeqBefore = session.output.first().lastOrNull()?.seq ?: 0L
        val exitCode = session.execute(
            command = wrapped,
            timeoutMs = timeoutSec.coerceIn(5, 120) * 1_000,
            workingDir = workspace?.root
        )
        val lines = session.output.first().filter { it.seq > lastSeqBefore }
        val output = lines.takeLast(160).joinToString("\n") { line ->
            if (line.stream == TerminalLine.Stream.STDERR) "[err] ${line.text}" else line.text
        }.trim()

        if (exitCode == 127 || output.contains("__ADB_MISSING__")) {
            return ToolResult.Failure(
                "adb binary is not installed in the Linux/Termux shell yet. " +
                    "Open Settings → Device Control and tap 'Install ADB' first, " +
                    "then pair/connect under ADB Wireless (or use Shizuku / Root)."
            )
        }
        return if (exitCode == 0) {
            ToolResult.Success(output.ifBlank { "(adb command completed with no output)" })
        } else {
            ToolResult.Failure("adb exited with $exitCode:\n$output")
        }
    }

    class Devices(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager,
        private val deviceControlManager: DeviceControlManager? = null
    ) : Tool {
        override val id = "adb.devices"
        override val title = "Checking connected device control targets"
        override val description =
            "Checks the active Device Control backend (ADB / Shizuku / Root) and lists connected Android devices."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            if (deviceControlManager != null) {
                ensurePermission(env, permissions, title)?.let { return it }
                val st = deviceControlManager.state.value
                when (st.selectedMode) {
                    DeviceControlMode.SHIZUKU -> {
                        deviceControlManager.refreshShizuku()
                        val (code, out) = deviceControlManager.runShizukuShell("id")
                        return if (code == 0) {
                            ToolResult.Success("Active backend: Shizuku (ready)\n$out")
                        } else {
                            ToolResult.Failure("Active backend: Shizuku (not ready)\n$out")
                        }
                    }
                    DeviceControlMode.ROOT -> {
                        val (ok, out) = deviceControlManager.checkRoot(requestGrant = true)
                        return if (ok) {
                            ToolResult.Success("Active backend: Root (ready)\n$out")
                        } else {
                            ToolResult.Failure("Active backend: Root (unavailable)\n$out")
                        }
                    }
                    DeviceControlMode.ADB -> {
                        deviceControlManager.refreshAdb()
                        val refreshed = deviceControlManager.state.value
                        if (!refreshed.adbInstalled) {
                            return ToolResult.Failure(
                                "Active backend: ADB — adb binary is not installed. " +
                                    "Open Settings → Device Control and tap 'Install ADB'."
                            )
                        }
                        return ToolResult.Success(
                            refreshed.adbDevicesOutput.ifBlank { "(no ADB devices connected)" }
                        )
                    }
                }
            }
            return runAdbShell(env, terminalManager, permissions, title, "adb devices -l")
        }
    }

    class Connect(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager,
        private val deviceControlManager: DeviceControlManager? = null
    ) : Tool {
        override val id = "adb.connect"
        override val title = "Connecting ADB device"
        override val description =
            "Pairs and/or connects to an Android device over Wireless Debugging (`adb pair` + `adb connect`)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "hostPort": { "type": "string", "description": "Connect endpoint from Wireless Debugging screen, e.g. 192.168.1.50:38491" },
                "pairHostPort": { "type": "string", "description": "Optional pairing endpoint if not paired yet, e.g. 192.168.1.50:42105" },
                "pairCode": { "type": "string", "description": "6-digit Wireless Debugging pairing code" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid JSON arguments.")
            val hostPort = obj["hostPort"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }.orEmpty()
            val pairHostPort = obj["pairHostPort"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }.orEmpty()
            val pairCode = obj["pairCode"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }.orEmpty()

            if (hostPort.isBlank() && pairHostPort.isBlank()) {
                return ToolResult.Failure("Provide at least hostPort or pairHostPort + pairCode.")
            }
            if (hostPort.isNotBlank() && !HOST_PORT_REGEX.matches(hostPort)) {
                return ToolResult.Failure("Invalid hostPort '$hostPort'. Expected host:port.")
            }
            if (pairHostPort.isNotBlank() && (!HOST_PORT_REGEX.matches(pairHostPort) || !pairCode.all { it.isDigit() } || pairCode.length < 4)) {
                return ToolResult.Failure("Invalid pairHostPort or numeric pairCode.")
            }

            if (deviceControlManager != null) {
                ensurePermission(env, permissions, title)?.let { return it }
                val (ok, msg) = deviceControlManager.pairAndConnect(pairHostPort, pairCode, hostPort)
                val out = deviceControlManager.state.value.adbDevicesOutput
                return if (ok) {
                    ToolResult.Success("$msg\n$out".trim())
                } else {
                    ToolResult.Failure(msg)
                }
            }

            val cmd = buildString {
                if (pairHostPort.isNotBlank() && pairCode.isNotBlank()) {
                    append("adb pair '$pairHostPort' '$pairCode'")
                    if (hostPort.isNotBlank()) append(" && ")
                }
                if (hostPort.isNotBlank()) {
                    append("adb connect '$hostPort'")
                }
            }
            return runAdbShell(env, terminalManager, permissions, title, cmd, timeoutSec = 25L)
        }
    }

    class Logcat(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager,
        private val deviceControlManager: DeviceControlManager? = null
    ) : Tool {
        override val id = "adb.logcat"
        override val title = "Reading Android logcat"
        override val description = "Captures recent logcat lines from Android using active Device Control (ADB / Shizuku / Root)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "filter": { "type": "string", "description": "Optional grep filter (tag, package, exception)" },
                "level": { "type": "string", "enum": ["V","D","I","W","E"], "description": "Minimum log priority (default W)" },
                "lines": { "type": "integer", "description": "Recent lines to inspect (default 80, max 300)" },
                "serial": { "type": "string", "description": "Optional ADB device serial when multiple devices exist" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: JsonObject(emptyMap())
            val linesCount = (obj["lines"]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() } ?: 80).coerceIn(10, 300)
            val level = obj["level"]?.let { runCatching { it.jsonPrimitive.content.trim().uppercase() }.getOrNull() }
                ?.takeIf { it in setOf("V", "D", "I", "W", "E") } ?: "W"
            val serial = obj["serial"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                ?.takeIf { SERIAL_REGEX.matches(it) }
            val filter = obj["filter"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                ?.takeIf { it.isNotBlank() }?.replace("'", "")

            val grepPipe = if (filter != null) " | grep -iF '$filter' | tail -n $linesCount" else ""
            val deviceCmd = "logcat -d -t ${if (filter != null) linesCount * 4 else linesCount} '*:$level'$grepPipe"
            return runDeviceCommand(env, terminalManager, permissions, deviceControlManager, title, deviceCmd, serial)
        }
    }

    class AppInspect(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager,
        private val deviceControlManager: DeviceControlManager? = null
    ) : Tool {
        override val id = "adb.app_inspect"
        override val title = "Inspecting Android app"
        override val description = "Checks versionName, versionCode, PID, and key package metadata of an installed Android app via ADB, Shizuku, or Root."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "packageName": { "type": "string", "description": "Android applicationId, e.g. com.neuron.ai" },
                "serial": { "type": "string", "description": "Optional device serial (ADB mode)" }
              },
              "required": ["packageName"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid JSON arguments.")
            val pkg = obj["packageName"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }.orEmpty()
            if (!PKG_REGEX.matches(pkg)) {
                return ToolResult.Failure("Invalid packageName '$pkg'.")
            }
            val serial = obj["serial"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                ?.takeIf { SERIAL_REGEX.matches(it) }
            val cmd = """
                echo "=== PID ==="
                pidof '$pkg' || echo "(not running)"
                echo "=== PACKAGE ==="
                dumpsys package '$pkg' | grep -E "versionCode|versionName|firstInstallTime|lastUpdateTime|userId|dataDir" | head -n 20
            """.trimIndent()
            return runDeviceCommand(env, terminalManager, permissions, deviceControlManager, title, cmd, serial)
        }
    }

    class Shell(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager,
        private val deviceControlManager: DeviceControlManager? = null
    ) : Tool {
        override val id = "adb.shell"
        override val title = "Running Android device command"
        override val description =
            "Runs a privileged Android shell command (`pm`, `am`, `settings`, `dumpsys`, `getprop`, `wm`, etc.) over the active Device Control backend (ADB, Shizuku, or Root)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 125_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "command": { "type": "string", "description": "Shell command to execute on the Android device" },
                "serial": { "type": "string", "description": "Optional ADB serial (ADB mode)" },
                "timeoutSec": { "type": "integer", "description": "Optional command timeout in seconds (5..120, default 25)" }
              },
              "required": ["command"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid JSON arguments.")
            val cmd = obj["command"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }.orEmpty()
            if (cmd.isBlank()) return ToolResult.Failure("command is required.")
            val serial = obj["serial"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                ?.takeIf { SERIAL_REGEX.matches(it) }
            val timeoutSec = obj["timeoutSec"]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }?.toLong() ?: 25L
            return runDeviceCommand(env, terminalManager, permissions, deviceControlManager, title, cmd, serial, timeoutSec)
        }
    }
}
