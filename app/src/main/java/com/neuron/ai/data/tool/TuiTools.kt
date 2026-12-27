package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.core.terminal.TuiAutomationCodec
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Interactive PTY / TUI control tools backed by real Termux [com.termux.terminal.TerminalSession] +
 * [com.termux.terminal.TerminalEmulator]. Enables the AI to launch and drive full-screen or
 * interactive programs (htop, nano, vim, python3 REPL, fzf, opencode, menu CLIs), send keys/chords/mouse,
 * wait on screen patterns, resize PTYs, and inspect exact 2D screen grids.
 */
object TuiTools {

    fun all(
        env: ToolEnvironment,
        terminalManager: TerminalManager,
        permissions: PermissionManager
    ): List<Tool> = listOf(
        TuiStartTool(env, terminalManager, permissions),
        TuiSendTool(env, terminalManager, permissions),
        TuiReadTool(env, terminalManager),
        TuiResizeTool(env, terminalManager),
        TuiListTool(terminalManager),
        TuiCloseTool(terminalManager)
    )

    private suspend fun ensureTerminalConsent(
        env: ToolEnvironment,
        permissions: PermissionManager,
        toolTitle: String,
        actionDesc: String
    ): String? {
        if (env.terminalEnabled()) return null
        val granted = permissions.request(
            capability = Capability.TERMINAL,
            reason = "Terminal access is off for this chat. Allow \"$toolTitle\" ($actionDesc) once?",
            requestedBy = toolTitle,
            riskLevel = RiskLevel.ELEVATED
        )
        return if (granted) null else "Terminal access was not granted. Enable it via + → Terminal."
    }

    private fun parseObj(argumentsJson: String) =
        runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()

    private class TuiStartTool(
        private val env: ToolEnvironment,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "terminal.tui_start"
        override val title = "Starting interactive TUI"
        override val description =
            "Launches an interactive command or full-screen TUI app inside a real Termux PTY " +
                "(e.g. bash, python3, nano, vim, htop, opencode, fzf) and returns the sessionId + " +
                "initial 2D screen grid. Use terminal.tui_send to type or send arrow/Enter/Ctrl/F-keys."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 45_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"command":{"type":"string","description":"Command to launch inside the interactive PTY (default bash login shell if empty)."},"cols":{"type":"integer","description":"Terminal columns (40..240, default 100)."},"rows":{"type":"integer","description":"Terminal rows (12..100, default 32)."},"waitMs":{"type":"integer","description":"Initial settle time in ms (default 600)."},"waitForPattern":{"type":"string","description":"Optional regex to wait for on screen before returning snapshot."}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments for terminal.tui_start")
            val command = (obj["command"] as? JsonPrimitive)?.content?.let {
                com.neuron.ai.data.agent.TextToolCallParser.stripProtocolValueTags(it)
            }?.trim().orEmpty()
            if (command.isNotEmpty() && CommandGuard.isCatastrophic(command)) {
                return ToolResult.Failure("Command rejected as potentially destructive: $command")
            }
            val workspace = env.activeWorkspace()
            val allowOutside = env.isOutsideWorkspaceAllowed()
            val boundRoot = env.boundWorkspaceRoot()
            if (command.isNotEmpty() && !allowOutside && boundRoot != null) {
                val disallowed = CommandGuard.findDisallowedExternalReference(command, boundRoot)
                if (disallowed != null) {
                    return ToolResult.Failure(
                        "Access blocked: references external path '$disallowed' outside workspace '${workspace?.workspace?.name ?: boundRoot.name}'."
                    )
                }
            }
            ensureTerminalConsent(env, permissions, title, command.ifBlank { "interactive shell" })
                ?.let { return ToolResult.Failure(it) }

            val cols = (obj["cols"] as? JsonPrimitive)?.intOrNull ?: 100
            val rows = (obj["rows"] as? JsonPrimitive)?.intOrNull ?: 32
            val waitMs = (obj["waitMs"] as? JsonPrimitive)?.intOrNull?.toLong() ?: 600L
            val pattern = (obj["waitForPattern"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

            val result = terminalManager.startAiTuiSession(
                command = command,
                workingDir = workspace?.root,
                cols = cols,
                rows = rows,
                waitMs = waitMs,
                waitForPattern = pattern
            )
            return result.fold(
                onSuccess = { read -> ToolResult.Success(TuiAutomationCodec.formatSnapshot(read.state, read.previousLines)) },
                onFailure = { e -> ToolResult.Failure(e.message ?: "Failed to start TUI session") }
            )
        }
    }

    private class TuiSendTool(
        private val env: ToolEnvironment,
        private val terminalManager: TerminalManager,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "terminal.tui_send"
        override val title = "Interacting with TUI"
        override val description =
            "Sends text, named special keys/chords (ENTER, TAB, BTAB, ESC, UP, DOWN, LEFT, RIGHT, HOME, END, " +
                "PGUP, PGDN, BACKSPACE, DEL, F1..F12, CTRL+C, CTRL+D, CTRL+O, CTRL+X, ALT+X), and/or an SGR " +
                "mouse click (mouseCol, mouseRow) to a running TUI session, waits for screen settle or " +
                "waitForPattern, and returns the updated 2D screen with changed-row summary."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 45_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"sessionId":{"type":"string"},"text":{"type":"string","description":"Literal text to type before keys (optional)."},"keys":{"type":"array","items":{"type":"string"},"description":"Ordered key tokens e.g. [\"DOWN\",\"DOWN\",\"ENTER\"] or [\"CTRL+C\"]."},"mouseCol":{"type":"integer","description":"1-based screen column for SGR mouse click (optional)."},"mouseRow":{"type":"integer","description":"1-based screen row for SGR mouse click (optional)."},"mouseButton":{"type":"integer","description":"0=left, 1=middle, 2=right, 64=wheelUp, 65=wheelDown."},"waitMs":{"type":"integer","description":"Settle time in ms (default 350)."},"waitForPattern":{"type":"string","description":"Optional regex to wait for before returning."},"timeoutMs":{"type":"integer","description":"Max wait for pattern in ms (default 4000)."}},"required":["sessionId"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments for terminal.tui_send")
            val sessionId = (obj["sessionId"] as? JsonPrimitive)?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return ToolResult.Failure("Missing required argument: sessionId")

            ensureTerminalConsent(env, permissions, title, sessionId)?.let { return ToolResult.Failure(it) }

            val text = (obj["text"] as? JsonPrimitive)?.content
            val keys = (obj["keys"] as? JsonArray)?.mapNotNull { el ->
                (el as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() }
            }.orEmpty()
            val mouseCol = (obj["mouseCol"] as? JsonPrimitive)?.intOrNull
            val mouseRow = (obj["mouseRow"] as? JsonPrimitive)?.intOrNull
            val mouseButton = (obj["mouseButton"] as? JsonPrimitive)?.intOrNull ?: 0
            val waitMs = (obj["waitMs"] as? JsonPrimitive)?.intOrNull?.toLong() ?: 350L
            val waitForPattern = (obj["waitForPattern"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            val timeoutMs = (obj["timeoutMs"] as? JsonPrimitive)?.intOrNull?.toLong() ?: 4_000L

            val result = terminalManager.sendAiTuiInput(
                sessionId = sessionId,
                keys = keys,
                rawText = text,
                mouseCol = mouseCol,
                mouseRow = mouseRow,
                mouseButton = mouseButton,
                waitMs = waitMs,
                waitForPattern = waitForPattern,
                timeoutMs = timeoutMs
            )
            return result.fold(
                onSuccess = { read -> ToolResult.Success(TuiAutomationCodec.formatSnapshot(read.state, read.previousLines)) },
                onFailure = { e -> ToolResult.Failure(e.message ?: "Failed to send input to $sessionId") }
            )
        }
    }

    private class TuiReadTool(
        private val env: ToolEnvironment,
        private val terminalManager: TerminalManager
    ) : Tool {
        override val id = "terminal.tui_read"
        override val title = "Reading TUI screen"
        override val description =
            "Reads the current 2D terminal screen, cursor row/col, alternate-screen state, and changed rows " +
                "since the previous read for an active TUI session (optionally waiting for waitForPattern)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.READ_ONLY
        override val timeoutMs = 20_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"sessionId":{"type":"string"},"waitForPattern":{"type":"string"},"timeoutMs":{"type":"integer"}},"required":["sessionId"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments for terminal.tui_read")
            val sessionId = (obj["sessionId"] as? JsonPrimitive)?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return ToolResult.Failure("Missing required argument: sessionId")
            val waitForPattern = (obj["waitForPattern"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            val timeoutMs = (obj["timeoutMs"] as? JsonPrimitive)?.intOrNull?.toLong() ?: 2_000L

            return terminalManager.readAiTuiScreen(sessionId, waitForPattern, timeoutMs).fold(
                onSuccess = { read -> ToolResult.Success(TuiAutomationCodec.formatSnapshot(read.state, read.previousLines)) },
                onFailure = { e -> ToolResult.Failure(e.message ?: "Failed to read TUI session '$sessionId'") }
            )
        }
    }

    private class TuiResizeTool(
        private val env: ToolEnvironment,
        private val terminalManager: TerminalManager
    ) : Tool {
        override val id = "terminal.tui_resize"
        override val title = "Resizing TUI"
        override val description = "Resizes an interactive PTY/TUI session (TIOCSWINSZ) and returns the re-drawn screen."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.MODERATE
        override val timeoutMs = 10_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"sessionId":{"type":"string"},"cols":{"type":"integer"},"rows":{"type":"integer"}},"required":["sessionId","cols","rows"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments for terminal.tui_resize")
            val sessionId = (obj["sessionId"] as? JsonPrimitive)?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return ToolResult.Failure("Missing required argument: sessionId")
            val cols = (obj["cols"] as? JsonPrimitive)?.intOrNull ?: 100
            val rows = (obj["rows"] as? JsonPrimitive)?.intOrNull ?: 32
            return terminalManager.resizeAiTuiSession(sessionId, cols, rows).fold(
                onSuccess = { read -> ToolResult.Success(TuiAutomationCodec.formatSnapshot(read.state, read.previousLines)) },
                onFailure = { e -> ToolResult.Failure(e.message ?: "Failed to resize $sessionId") }
            )
        }
    }

    private class TuiListTool(
        private val terminalManager: TerminalManager
    ) : Tool {
        override val id = "terminal.tui_list"
        override val title = "Listing TUI sessions"
        override val description = "Lists all active Termux PTY / AI TUI sessions, PIDs, grid dimensions, and run states."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.READ_ONLY
        override val timeoutMs = 5_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val list = terminalManager.listAiTuiSessions()
            if (list.isEmpty()) return ToolResult.Success("No active Termux PTY / TUI sessions.")
            val summary = list.joinToString("\n") { item ->
                val state = if (item.running) "RUNNING (pid=${item.pid})" else "EXITED(${item.exitCode ?: 0})"
                "${item.sessionId} | ${item.cols}x${item.rows} | alt=${item.altBuffer} | $state | title=\"${item.title}\""
            }
            return ToolResult.Success(summary)
        }
    }

    private class TuiCloseTool(
        private val terminalManager: TerminalManager
    ) : Tool {
        override val id = "terminal.tui_close"
        override val title = "Closing TUI session"
        override val description = "Terminates and closes an interactive PTY/TUI session by sessionId."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.MODERATE
        override val timeoutMs = 5_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"sessionId":{"type":"string"}},"required":["sessionId"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments for terminal.tui_close")
            val sessionId = (obj["sessionId"] as? JsonPrimitive)?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return ToolResult.Failure("Missing required argument: sessionId")
            val closed = terminalManager.closeAiTuiSession(sessionId)
            return if (closed) {
                ToolResult.Success("Closed TUI session '$sessionId'.")
            } else {
                ToolResult.Failure("No TUI session found with id '$sessionId'.")
            }
        }
    }
}
