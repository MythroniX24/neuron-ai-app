package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Last-resort guard for obviously catastrophic commands coming from the model.
 * The REAL authority remains the permission system (ELEVATED risk + user
 * approval); sh is not statically analyzable, so this is defense-in-depth
 * against device-bricking patterns only — not a general sandbox.
 */
object CommandGuard {
    private val catastrophic = listOf(
        Regex("\\brm\\s+(-\\S+\\s+)+/\\s*$"),                     // rm -rf / (any flags)
        Regex("\\brm\\s+(-\\S+\\s+)+/\\*\\s*$"),                 // rm -rf /*
        Regex("\\bmkfs\\b"),                                     // format filesystem (incl. mkfs.ext4)
        Regex("\\bdd\\b[^|;&]*\\bof=/dev/(block|mmcblk|sd[a-z])"),  // raw device write
        Regex(":\\(\\)\\s*\\{\\s*:\\|:&\\s*\\};:"),                  // fork bomb
        Regex("\\bchmod\\s+(-\\S+\\s+)*0?0?0\\s+/\\s*$")                   // chmod 000 /
    )

    fun isCatastrophic(command: String): Boolean =
        catastrophic.any { it.containsMatchIn(command) }

    private val externalRootPattern = Regex(
        """(?<![A-Za-z0-9_.-])(/sdcard\b|/storage/emulated\b|/storage/self\b|/mnt/sdcard\b|/data/data/com\.neuron\.ai/files/home\b|/data/user/\d+|~/|${'$'}HOME/)"""
    )

    /**
     * Checks whether a shell command or script appears to reference paths outside [workspaceRoot].
     */
    fun findDisallowedExternalReference(text: String, workspaceRoot: java.io.File): String? {
        val canonicalRoot = runCatching { workspaceRoot.canonicalPath }.getOrDefault(workspaceRoot.absolutePath)
        val match = externalRootPattern.find(text)
        if (match != null) {
            val token = match.value
            if (!canonicalRoot.startsWith(token.trimEnd('/'))) {
                return token
            }
        }
        // Reject explicit /sdcard or parent directory escapes cleanly
        val normalized = text.replace('\n', ' ')
        val absTokenRegex = Regex("""(?<!\S)(/sdcard(?:/\S*)?|/storage/\S+|/mnt/\S+)""")
        for (m in absTokenRegex.findAll(normalized)) {
            val candidate = m.value.trimEnd('"', '\'', ';', ')', '}')
            if (!candidate.startsWith(canonicalRoot)) {
                return candidate
            }
        }
        return null
    }
}

/**
 * AI Terminal tool — uses the SAME TerminalManager/session as the user's
 * terminal panel. Gated by the per-conversation Terminal capability:
 * - ENABLED  → the user's toggle IS the standing consent; commands run
 *   directly without another prompt (guard checks still apply).
 * - DISABLED → the tool raises a real permission request (popup); only an
 *   explicit grant executes the command. It is never silently enabled.
 */
class TerminalTool(
    private val env: WorkspaceToolEnv,
    private val terminalManager: TerminalManager,
    private val permissions: com.neuron.ai.core.permissions.PermissionManager
) : Tool {

    override val id = "terminal.run"
    override val title = "Running command"
    override val description =
        "Executes a shell command directly in the app's real Termux/Linux/BusyBox terminal session " +
            "(handles permission automatically if Terminal toggle isn't active yet). " +
            "Your active workspace is mounted at /workspace (and is also the current working directory '.'). " +
            "Installed packages like python3, git, node, npm, curl, and jq are available on PATH."
    // Permission flow is handled INSIDE execute() so the per-conversation
    // toggle can act as standing consent; an empty set means the executor
    // never prompts ahead of the capability check.
    override val requiredCapabilities = emptySet<com.neuron.ai.core.permissions.Capability>()
    override val riskLevel = RiskLevel.ELEVATED
    override val timeoutMs = 180_000L
    override val parametersSchemaJson =
        """{"type":"object","properties":{"command":{"type":"string"},"timeoutSec":{"type":"integer"}},"required":["command"]}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
            return ToolResult.Denied("Blocked in PLAN mode: python.run is disabled while planning.")
        }
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments for terminal.run")
        fun strArg(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
            (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.let {
                com.neuron.ai.data.agent.TextToolCallParser.stripProtocolValueTags(it)
            }?.takeIf { it.isNotBlank() }
        }
        val command = strArg("command", "cmd", "shell", "script")
            ?: strArg("code")?.let { rawCode ->
                // Some models mistakenly invoke terminal.run with {"code": "import re..."}.
                // Execute Python-like payloads transparently via python3 instead of failing.
                val looksPython = Regex(
                    """(?m)^\s*(import\s+\w+|from\s+\w+\s+import|def\s+\w+\(|print\s*\(|with\s+open\s*\()"""
                ).containsMatchIn(rawCode) || rawCode.contains("open(") || rawCode.contains("json.loads")
                if (looksPython) {
                    val b64 = android.util.Base64.encodeToString(rawCode.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
                    """export PATH="/data/data/com.termux/files/usr/bin:/usr/local/bin:/usr/bin:/bin:${'$'}PATH"; PY=$(command -v python3 || command -v python || true); if [ -z "${'$'}PY" ]; then echo "[err] python3 not found. Install Environment Setup packages in Settings."; exit 127; fi; "${'$'}PY" -c "import base64; exec(compile(base64.b64decode('$b64').decode('utf-8'), '<neuron_terminal_py>', 'exec'))" """
                } else {
                    rawCode
                }
            }
            ?: return ToolResult.Failure("Missing required argument: command (pass {\"command\": \"...\"} to terminal.run)")
        // Model may send the timeout as JSON integer or string — accept both.
        val timeoutSec = runCatching {
            val el = obj["timeoutSec"]
            when {
                el == null -> null
                el is kotlinx.serialization.json.JsonPrimitive && el.isString -> el.content.toLong()
                else -> (el as kotlinx.serialization.json.JsonPrimitive).content.toLong()
            }
        }.getOrNull() ?: 120L
        return runCommand(command, timeoutSec)
    }

    /** Shared execution path for the AI tool and build/test tools. */
    suspend fun runCommand(rawCommand: String, timeoutSec: Long): ToolResult {
        val command = com.neuron.ai.data.agent.TextToolCallParser.stripProtocolValueTags(rawCommand)
        if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
            val verdict = com.neuron.ai.core.agent.PlanShellCommandGuard.evaluate(command)
            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordPlanShellDecision(
                allowed = verdict.allowed,
                command = command,
                reason = verdict.reason
            )
            if (!verdict.allowed) {
                return ToolResult.Denied(
                    "Blocked in PLAN mode: ${verdict.reason ?: "mutating commands are disabled"}. " +
                        "Only read-only inspection (git status/diff/log, ls, cat, rg, find, ./gradlew tasks) is permitted while planning; " +
                        "use `plan.write` to write your plan and `plan.submit` to request execution."
                )
            }
        }
        // Last-resort guard: refuse obviously device-destroying commands outright.
        if (CommandGuard.isCatastrophic(command)) {
            return ToolResult.Failure(
                "Command refused: this pattern can destroy the device's filesystem. " +
                    "Run it manually if you truly intend it."
            )
        }
        // Capability gate: the per-conversation toggle is the user's standing
        // consent (no second prompt). When OFF, ask the user now — a popup,
        // never a silent enable and never a silent execution.
        if (!env.terminalEnabled()) {
            val granted = permissions.request(
                capability = Capability.TERMINAL,
                reason = "Terminal access is off for this chat. Allow \"$title\" to run this command once?",
                requestedBy = title,
                riskLevel = RiskLevel.ELEVATED
            )
            if (!granted) {
                return ToolResult.Failure(
                    "Terminal access was not granted. Tell the user to enable it via + → Terminal " +
                        "if they want terminal commands in this chat."
                )
            }
        }
        val contextKey = env.terminalSessionKey()
            ?: return ToolResult.Failure("No conversation context for a terminal session.")
        val workspace = env.activeWorkspace()
        val allowOutside = env.isOutsideWorkspaceAllowed()
        val boundRoot = env.boundWorkspaceRoot()
        if (!allowOutside && boundRoot != null) {
            val disallowed = CommandGuard.findDisallowedExternalReference(command, boundRoot)
            if (disallowed != null) {
                return ToolResult.Failure(
                    "Access blocked: Command references external path '$disallowed' outside bound workspace " +
                        "'${workspace?.workspace?.name ?: boundRoot.name}'. Enable 'Allow AI outside workspace' " +
                        "in Workspace Settings if you want AI to access external files."
                )
            }
        }

        val session = terminalManager.sessionFor(contextKey, workspace?.workspace?.id, workspace?.root)
        // Snapshot the sequence cursor before running so the model only sees
        // output produced by THIS command, even when the ring buffer is full.
        val lastSeqBefore = session.output.first().lastOrNull()?.seq ?: 0L
        val exitCode = session.execute(
            command = command,
            timeoutMs = timeoutSec.coerceIn(5, 600) * 1_000,
            // AI runs are pinned to the workspace root: the user panel's `cd`
            // must never redirect where the agent executes commands.
            workingDir = workspace?.root,
            allowExternalStorageMount = allowOutside
        )
        val output = session.output.first()
            .filter { it.seq > lastSeqBefore }
            .takeLast(100)
            .joinToString("\n") { line ->
                when (line.stream) {
                    TerminalLine.Stream.STDERR -> "[err] " + line.text
                    else -> line.text
                }
            }

        return if (exitCode == 0) {
            ToolResult.Success("exit=$exitCode\n$output")
        } else {
            // Structured failure so the model can read the output and react
            // (read the error, fix code, retry) instead of dead-ending.
            ToolResult.Failure("exit=$exitCode\n$output\n(command failed — inspect [err] lines above)")
        }
    }
}

/**
 * Dedicated Python execution tool (`python.run`): runs inline Python scripts or workspace `.py`
 * files inside the active Termux / Alpine Linux runtime while enforcing terminal permissions and
 * workspace boundary policies (`allowOutsideWorkspace`).
 */
class PythonTool(
    private val env: WorkspaceToolEnv,
    private val terminalManager: TerminalManager,
    private val permissions: com.neuron.ai.core.permissions.PermissionManager
) : Tool {

    override val id = "python.run"
    override val title = "Running Python"
    override val description =
        "Executes Python 3 code directly in the Linux/Termux runtime (data analysis, math, scripting, file processing). " +
            "Active workspace is mounted at /workspace and set as current working directory '.'. " +
            "Pass either inline 'code' or a workspace 'scriptPath' plus optional 'args' and 'timeoutSec'."
    override val requiredCapabilities = emptySet<Capability>()
    override val riskLevel = RiskLevel.ELEVATED
    override val timeoutMs = 180_000L
    override val parametersSchemaJson =
        """{"type":"object","properties":{"code":{"type":"string"},"scriptPath":{"type":"string"},"args":{"type":"string"},"timeoutSec":{"type":"integer"}}}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
            return ToolResult.Denied("Blocked in PLAN mode: python.run is disabled while planning.")
        }
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments for python.run")
        fun strArg(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
            (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.let {
                com.neuron.ai.data.agent.TextToolCallParser.stripProtocolValueTags(it)
            }?.takeIf { it.isNotBlank() }
        }
        val rawCode = strArg("code", "script", "source", "command")
        val scriptPath = strArg("scriptPath", "path", "file")
        val args = strArg("args")?.trim().orEmpty()
        val timeoutSec = runCatching {
            (obj["timeoutSec"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
        }.getOrNull() ?: 120L

        if (rawCode == null && scriptPath == null) {
            return ToolResult.Failure("Provide either 'code' or 'scriptPath' to python.run.")
        }

        if (!env.terminalEnabled()) {
            val granted = permissions.request(
                capability = Capability.TERMINAL,
                reason = "Allow Neuron AI to run this Python script in the Linux terminal runtime?",
                requestedBy = title,
                riskLevel = RiskLevel.ELEVATED
            )
            if (!granted) {
                return ToolResult.Failure(
                    "Python/Terminal execution was not granted. Enable Terminal toggle or approve the permission prompt."
                )
            }
        }

        val allowOutside = env.isOutsideWorkspaceAllowed()
        val boundRoot = env.boundWorkspaceRoot()
        if (!allowOutside && boundRoot != null && rawCode != null) {
            val disallowed = CommandGuard.findDisallowedExternalReference(rawCode, boundRoot)
            if (disallowed != null) {
                return ToolResult.Failure(
                    "Access blocked: Python code references external path '$disallowed' outside bound workspace " +
                        "'${boundRoot.name}'. Enable 'Allow AI outside workspace' in Workspace Settings if needed."
                )
            }
        }

        var resolvedWorkDir = env.activeWorkspace()?.root
        val pathPrefix = """export PATH="/data/data/com.termux/files/usr/bin:/usr/local/bin:/usr/bin:/bin:${'$'}PATH"; """
        val pyFinder = """PY=$(command -v python3 || command -v python || ([ -x /data/data/com.termux/files/usr/bin/python3 ] && echo /data/data/com.termux/files/usr/bin/python3) || true); if [ -z "${'$'}PY" ]; then echo "[err] Python is not installed. Install Termux or Alpine in Settings -> Environment Setup."; exit 127; fi; """
        val shellCommand = if (scriptPath != null) {
            val (ws, err) = env.resolveWorkspaceForPath(scriptPath, isWrite = false)
            if (err != null) return ToolResult.Failure(err)
            val resolvedFile = ws?.resolve(scriptPath)
                ?: return ToolResult.Failure("Python script not found: $scriptPath")
            resolvedWorkDir = ws.root
            // When running inside PRoot, prefer /workspace/<rel> so paths match the active workspace mount.
            val rel = ws.relativePathOf(resolvedFile)
            val execTarget = if (rel != null) {
                if (rel.isBlank()) "/workspace" else "/workspace/$rel"
            } else {
                resolvedFile.absolutePath
            }
            val safePath = execTarget.replace("'", "'\\''")
            val safeArgs = if (args.isNotBlank()) " $args" else ""
            """$pathPrefix$pyFinder"${'$'}PY" '$safePath'$safeArgs"""
        } else {
            val b64 = android.util.Base64.encodeToString(rawCode!!.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
            """$pathPrefix$pyFinder"${'$'}PY" -c "import base64; exec(compile(base64.b64decode('$b64').decode('utf-8'), '<neuron_python>', 'exec'))" """
        }

        val contextKey = env.terminalSessionKey()
            ?: return ToolResult.Failure("No conversation context for a Python session.")
        val workspace = env.activeWorkspace()
        val session = terminalManager.sessionFor(contextKey, workspace?.workspace?.id, resolvedWorkDir ?: workspace?.root)
        val lastSeqBefore = session.output.first().lastOrNull()?.seq ?: 0L
        val exitCode = session.execute(
            command = shellCommand,
            timeoutMs = timeoutSec.coerceIn(5, 600) * 1_000,
            workingDir = resolvedWorkDir ?: workspace?.root,
            allowExternalStorageMount = allowOutside
        )
        val output = session.output.first()
            .filter { it.seq > lastSeqBefore }
            .takeLast(120)
            .joinToString("\n") { line ->
                if (line.stream == TerminalLine.Stream.STDERR) "[err] ${line.text}" else line.text
            }

        return if (exitCode == 0) {
            ToolResult.Success("exit=0\n$output")
        } else {
            ToolResult.Failure("exit=$exitCode\n$output")
        }
    }
}

/**
 * Coding tools: edit, patch, diff, and build/test via the shared terminal.
 * All operate only inside the attached workspace boundary.
 */
object CodingTools {

    private val json = Json { ignoreUnknownKeys = true }

    private fun arg(args: String, key: String): String? = runCatching {
        json.parseToJsonElement(args).jsonObject[key]?.jsonPrimitive?.content
    }.getOrNull()

    // ---- EditCode ------------------------------------------------------------------------
    class EditCode(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.edit"
        override val title = "Updating code"
        override val description =
            "Replaces an exact old snippet with new text in a workspace file. " +
                "The old snippet must match exactly and uniquely."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"oldText":{"type":"string"},"newText":{"type":"string"}},"required":["path","oldText","newText"]}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> =
            arg(argumentsJson, "path")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")

        override suspend fun execute(argumentsJson: String): ToolResult {
            if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
                return ToolResult.Denied("Blocked in PLAN mode: code.edit cannot modify files while planning.")
            }
            val path = arg(argumentsJson, "path")
                ?: return ToolResult.Failure("Missing required argument: path")
            val oldText = arg(argumentsJson, "oldText")
                ?: return ToolResult.Failure("Missing required argument: oldText")
            val newText = arg(argumentsJson, "newText")
                ?: return ToolResult.Failure("Missing required argument: newText")

            return WorkspaceTools.withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                // Refuse to edit oversized files: a truncated read followed by a
                // write would silently corrupt the tail of the file.
                if (ws.isOversized(path)) {
                    return@withWorkspace ToolResult.Failure(
                        "$path is too large to edit safely (limit 2 MB). Edit it in smaller parts."
                    )
                }
                val original = ws.readText(path, maxBytes = 2_000_000)
                    ?: return@withWorkspace ToolResult.Failure("File not found: $path")
                val matches = countOccurrences(original, oldText)
                when {
                    matches == 0 -> ToolResult.Failure(
                        "oldText not found in $path — read the file first and match exactly (whitespace matters)."
                    )
                    matches > 1 -> ToolResult.Failure(
                        "oldText matches $matches places in $path — add more surrounding context to make it unique."
                    )
                    else -> {
                        ws.resolve(path)?.let { target ->
                            env.activeCheckpointContext()?.let { (convId, turnId) ->
                                env.checkpointManager?.captureBeforeMutation(convId, turnId, path, target)
                            }
                        }
                        val updated = original.replace(oldText, newText)
                        if (ws.writeText(path, updated)) {
                            val syntaxSuffix = WorkspaceTools.buildWriteSyntaxSuffix(env, ws, path, updated)
                            ToolResult.Success(
                                "Edited $path.\n" + DiffEngine.unifiedDiff(path, original, updated).take(4_000) + syntaxSuffix
                            )
                        } else {
                            ToolResult.Failure("Could not write: $path")
                        }
                    }
                }
            }
        }
    }

    // ---- ApplyPatch -------------------------------------------------------------------------
    class ApplyPatch(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.patch"
        override val title = "Applying patch"
        override val description =
            "Applies a change to a workspace file with conflict detection: if the file's current " +
                "content no longer contains expectedText, the patch is rejected — no blind overwrites."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"expectedText":{"type":"string"},"replacement":{"type":"string"}},"required":["path","expectedText","replacement"]}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> =
            arg(argumentsJson, "path")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")

        override suspend fun execute(argumentsJson: String): ToolResult {
            if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
                return ToolResult.Denied("Blocked in PLAN mode: code.patch cannot modify files while planning.")
            }
            val path = arg(argumentsJson, "path")
                ?: return ToolResult.Failure("Missing required argument: path")
            val expectedText = arg(argumentsJson, "expectedText")
                ?: return ToolResult.Failure("Missing required argument: expectedText")
            val replacement = arg(argumentsJson, "replacement")
                ?: return ToolResult.Failure("Missing required argument: replacement")

            return WorkspaceTools.withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                if (ws.isOversized(path)) {
                    return@withWorkspace ToolResult.Failure(
                        "$path is too large to edit safely (limit 2 MB). Edit it in smaller parts."
                    )
                }
                val original = ws.readText(path, maxBytes = 2_000_000)
                    ?: return@withWorkspace ToolResult.Failure("File not found: $path")
                // Conflict detection: the expected anchor must exist EXACTLY once —
                // 0 matches means the file changed since it was read (never blind-
                // overwrite), >1 means the anchor is ambiguous. An empty anchor is
                // always rejected: replaceFirst("") would prepend and corrupt the file.
                val anchorCount = countOccurrences(original, expectedText)
                when {
                    anchorCount == 0 -> return@withWorkspace ToolResult.Failure(
                        "Conflict: $path changed since it was read — expectedText not found. " +
                            "Re-read the file and retry."
                    )
                    anchorCount > 1 -> return@withWorkspace ToolResult.Failure(
                        "expectedText matches $anchorCount places in $path — add more surrounding context to make it unique."
                    )
                }
                ws.resolve(path)?.let { target ->
                    env.activeCheckpointContext()?.let { (convId, turnId) ->
                        env.checkpointManager?.captureBeforeMutation(convId, turnId, path, target)
                    }
                }
                val updated = original.replaceFirst(expectedText, replacement)
                if (ws.writeText(path, updated)) {
                    val syntaxSuffix = WorkspaceTools.buildWriteSyntaxSuffix(env, ws, path, updated)
                    ToolResult.Success(
                        "Patched $path.\n" + DiffEngine.unifiedDiff(path, original, updated).take(4_000) + syntaxSuffix
                    )
                } else {
                    ToolResult.Failure("Could not write: $path")
                }
            }
        }
    }

    // ---- GenerateDiff -------------------------------------------------------------------------
    class Diff(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.diff"
        override val title = "Generating diff"
        override val description =
            "Shows a unified diff between expected (old) and replacement (new) text for review."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"oldText":{"type":"string"},"newText":{"type":"string"}},"required":["path","oldText","newText"]}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> =
            arg(argumentsJson, "path")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")

        override suspend fun execute(argumentsJson: String): ToolResult {
            if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
                return ToolResult.Denied("Blocked in PLAN mode: code.edit cannot modify files while planning.")
            }
            val path = arg(argumentsJson, "path") ?: return ToolResult.Failure("Missing required argument: path")
            val oldText = arg(argumentsJson, "oldText") ?: return ToolResult.Failure("Missing required argument: oldText")
            val newText = arg(argumentsJson, "newText") ?: return ToolResult.Failure("Missing required argument: newText")
            return ToolResult.Success(DiffEngine.unifiedDiff(path, oldText, newText))
        }
    }

    // ---- RunBuild / RunTests (via shared terminal) ---------------------------------------------
    // Like terminal.run, these rely on the per-conversation Terminal toggle as
    // standing consent; with the toggle off, runCommand's popup flow asks.
    class RunBuild(private val env: WorkspaceToolEnv, terminalManager: TerminalManager, permissions: com.neuron.ai.core.permissions.PermissionManager) : Tool {
        private val terminal = TerminalTool(env, terminalManager, permissions)

        override val id = "code.build"
        override val title = "Building project"
        override val description =
            "Detects the project type and runs its build in the workspace terminal."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 300_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val workspace = env.activeWorkspace()
                ?: return ToolResult.Failure("No workspace attached to this chat.")
            val command = BuildDetector.buildCommand(workspace)
                ?: return ToolResult.Failure(
                    "No recognized build system found (gradle, maven, npm, make, cargo, pip)."
                )
            return terminal.runCommand(command, 300)
        }
    }

    class RunTests(private val env: WorkspaceToolEnv, terminalManager: TerminalManager, permissions: com.neuron.ai.core.permissions.PermissionManager) : Tool {
        private val terminal = TerminalTool(env, terminalManager, permissions)

        override val id = "code.test"
        override val title = "Running tests"
        override val description =
            "Detects the project type and runs its test suite in the workspace terminal."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 300_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val workspace = env.activeWorkspace()
                ?: return ToolResult.Failure("No workspace attached to this chat.")
            val command = BuildDetector.testCommand(workspace)
                ?: return ToolResult.Failure("No recognized build system with tests found.")
            return terminal.runCommand(command, 300)
        }
    }

    internal fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var index = haystack.indexOf(needle)
        while (index >= 0) {
            count++
            index = haystack.indexOf(needle, index + needle.length)
        }
        return count
    }
}

/** Builds unified diffs: −old / +new with context headers. */
object DiffEngine {

    /** Line-based unified diff (LCS-free, sequential per changed hunk). */
    fun unifiedDiff(path: String, oldText: String, newText: String): String {
        val oldLines = oldText.lines()
        val newLines = newText.lines()
        val out = StringBuilder("--- $path\n+++ $path\n")
        var i = 0
        var j = 0
        var changes = 0
        while (i < oldLines.size || j < newLines.size) {
            if (i < oldLines.size && j < newLines.size && oldLines[i] == newLines[j]) {
                i++; j++; continue
            }
            if (i >= oldLines.size) {
                while (j < newLines.size) {
                    out.appendLine("+" + newLines[j++])
                    changes++
                }
                break
            }
            if (j >= newLines.size) {
                while (i < oldLines.size) {
                    out.appendLine("-" + oldLines[i++])
                    changes++
                }
                break
            }
            // Find the next alignment point.
            var lookahead = 1
            while (lookahead <= 50) {
                if (i + lookahead < oldLines.size && j + lookahead < newLines.size &&
                    oldLines[i + lookahead] == newLines[j + lookahead]
                ) {
                    // Lines were modified.
                    repeat(lookahead) { k -> out.appendLine("-" + oldLines[i + k]) }
                    repeat(lookahead) { k -> out.appendLine("+" + newLines[j + k]) }
                    i += lookahead
                    j += lookahead
                    changes++
                    break
                }
                if (i + lookahead < oldLines.size && oldLines[i + lookahead] == newLines[j]) {
                    // Lines were removed.
                    repeat(lookahead) { k ->
                        out.appendLine("-" + oldLines[i + k])
                    }
                    i += lookahead
                    changes++
                    break
                }
                if (j + lookahead < newLines.size && oldLines[i] == newLines[j + lookahead]) {
                    // Lines were added.
                    repeat(lookahead) { k ->
                        out.appendLine("+" + newLines[j + k])
                    }
                    j += lookahead
                    changes++
                    break
                }
                lookahead++
            }
            if (lookahead > 50) {
                // Diverged — emit remaining as one changed hunk and stop.
                out.appendLine("@@ remainder @@")
                oldLines.drop(i).take(50).forEach { out.appendLine("-$it") }
                newLines.drop(j).take(50).forEach { out.appendLine("+$it") }
                changes++
                break
            }
        }
        if (changes == 0) out.appendLine("(no changes)")
        return out.toString()
    }
}

/** Detects build systems present in the workspace root (no hardcoding one). */
object BuildDetector {

    fun buildCommand(workspace: com.neuron.ai.data.workspace.WorkspaceContext): String? =
        when {
            workspace.resolve("gradlew")?.isFile == true -> "./gradlew assembleDebug -q"
            workspace.resolve("pom.xml")?.isFile == true -> "mvn -q package"
            workspace.resolve("package.json")?.isFile == true -> "npm run build"
            workspace.resolve("Makefile")?.isFile == true -> "make -j2"
            workspace.resolve("Cargo.toml")?.isFile == true -> "cargo build"
            workspace.resolve("requirements.txt")?.isFile == true -> "pip install -r requirements.txt"
            else -> null
        }

    fun testCommand(workspace: com.neuron.ai.data.workspace.WorkspaceContext): String? =
        when {
            workspace.resolve("gradlew")?.isFile == true -> "./gradlew testDebugUnitTest -q"
            workspace.resolve("pom.xml")?.isFile == true -> "mvn -q test"
            workspace.resolve("package.json")?.isFile == true -> "npm test"
            workspace.resolve("Cargo.toml")?.isFile == true -> "cargo test"
            workspace.resolve("Makefile")?.isFile == true -> "make test"
            else -> null
        }
}
