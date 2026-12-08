package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Android ADB & Wireless Debugging helper tools (#10).
 * Executes real `adb` CLI commands inside the conversation's Termux/Linux
 * terminal runtime (permission-gated identically to TerminalTool).
 */
object AdbTools {

    private val HOST_PORT_REGEX = Regex("^[a-zA-Z0-9._\\-:\\[\\]]+:\\d{2,5}$")
    private val SERIAL_REGEX = Regex("^[a-zA-Z0-9._:\\-]+$")
    private val PKG_REGEX = Regex("^[a-zA-Z0-9._\\-]+$")

    fun all(
        env: WorkspaceToolEnv,
        terminalManager: TerminalManager,
        permissions: PermissionManager
    ): List<Tool> = listOf(
        Devices(env, terminalManager, permissions),
        Connect(env, terminalManager, permissions),
        Logcat(env, terminalManager, permissions),
        AppInspect(env, terminalManager, permissions)
    )

    internal suspend fun runAdbShell(
        env: WorkspaceToolEnv,
        terminalManager: TerminalManager,
        permissions: PermissionManager,
        toolTitle: String,
        commandBody: String,
        timeoutSec: Long = 20L
    ): ToolResult {
        if (!env.terminalEnabled()) {
            val granted = permissions.request(
                capability = Capability.TERMINAL,
                reason = "Terminal access is off for this chat. Allow \"$toolTitle\" to run ADB?",
                requestedBy = toolTitle,
                riskLevel = RiskLevel.ELEVATED
            )
            if (!granted) {
                return ToolResult.Failure(
                    "Terminal permission not granted. Enable Terminal in + -> Terminal or approve the prompt."
                )
            }
        }
        val contextKey = env.terminalSessionKey()
            ?: return ToolResult.Failure("No active conversation context for ADB session.")
        val workspace = env.activeWorkspace()
        val session = terminalManager.sessionFor(contextKey, workspace?.workspace?.id, workspace?.root)
        val wrapped = """
            if ! command -v adb >/dev/null 2>&1; then
              echo "__ADB_MISSING__"
              exit 127
            fi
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
                    "Install it with `pkg install android-tools` (Termux) or `apk add android-tools` (Alpine), " +
                    "then enable Wireless Debugging in Android Developer Options and pair via `adb.connect`."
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
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "adb.devices"
        override val title = "Checking ADB devices"
        override val description = "Lists connected USB/wireless ADB devices (`adb devices -l`)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult =
            runAdbShell(env, terminalManager, permissions, title, "adb devices -l")
    }

    class Connect(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "adb.connect"
        override val title = "Connecting ADB device"
        override val description =
            "Connects (and optionally pairs first) to an Android device over Wireless Debugging (`adb pair` + `adb connect`)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "hostPort": { "type": "string", "description": "Connect endpoint from Wireless Debugging screen, e.g. 192.168.1.50:38491" },
                "pairHostPort": { "type": "string", "description": "Optional pairing endpoint if not paired yet, e.g. 192.168.1.50:42105" },
                "pairCode": { "type": "string", "description": "6-digit Wireless Debugging pairing code" }
              },
              "required": ["hostPort"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid JSON arguments.")
            val hostPort = obj["hostPort"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }.orEmpty()
            if (!HOST_PORT_REGEX.matches(hostPort)) {
                return ToolResult.Failure("Invalid hostPort '$hostPort'. Expected format host:port (e.g. 192.168.1.50:38491).")
            }
            val pairHostPort = obj["pairHostPort"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
            val pairCode = obj["pairCode"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
            val cmd = buildString {
                if (!pairHostPort.isNullOrBlank() && !pairCode.isNullOrBlank()) {
                    if (!HOST_PORT_REGEX.matches(pairHostPort) || !pairCode.all { it.isDigit() }) {
                        return ToolResult.Failure("Invalid pairHostPort or numeric pairCode.")
                    }
                    append("adb pair '$pairHostPort' '$pairCode' && ")
                }
                append("adb connect '$hostPort'")
            }
            return runAdbShell(env, terminalManager, permissions, title, cmd, timeoutSec = 25L)
        }
    }

    class Logcat(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "adb.logcat"
        override val title = "Reading Android logcat"
        override val description = "Captures recent logcat lines from a connected ADB device, optionally filtered by tag/package/level."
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
                ?: kotlinx.serialization.json.JsonObject(emptyMap())
            val linesCount = (obj["lines"]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() } ?: 80).coerceIn(10, 300)
            val level = obj["level"]?.let { runCatching { it.jsonPrimitive.content.trim().uppercase() }.getOrNull() }
                ?.takeIf { it in setOf("V", "D", "I", "W", "E") } ?: "W"
            val serial = obj["serial"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                ?.takeIf { SERIAL_REGEX.matches(it) }
            val filter = obj["filter"]?.let { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                ?.takeIf { it.isNotBlank() }?.replace("'", "")

            val target = if (serial != null) "-s '$serial'" else ""
            val grepPipe = if (filter != null) " | grep -iF '$filter' | tail -n $linesCount" else ""
            val cmd = "adb $target logcat -d -t ${if (filter != null) linesCount * 4 else linesCount} '*:$level'$grepPipe"
            return runAdbShell(env, terminalManager, permissions, title, cmd, timeoutSec = 25L)
        }
    }

    class AppInspect(
        private val env: WorkspaceToolEnv,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "adb.app_inspect"
        override val title = "Inspecting Android app"
        override val description = "Checks versionName, versionCode, PID, and key package metadata of an installed Android app via ADB."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "packageName": { "type": "string", "description": "Android applicationId, e.g. com.neuron.ai" },
                "serial": { "type": "string", "description": "Optional device serial" }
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
            val target = if (serial != null) "-s '$serial'" else ""
            val cmd = """
                echo "=== PID ==="
                adb $target shell pidof '$pkg' || echo "(not running)"
                echo "=== PACKAGE ==="
                adb $target shell dumpsys package '$pkg' | grep -E "versionCode|versionName|firstInstallTime|lastUpdateTime|userId|dataDir" | head -n 20
            """.trimIndent()
            return runAdbShell(env, terminalManager, permissions, title, cmd, timeoutSec = 25L)
        }
    }
}
