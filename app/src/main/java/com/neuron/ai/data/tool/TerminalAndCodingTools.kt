package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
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

    private val secretExfilPatterns = listOf(
        Regex("""(?i)(?:^|[;&|\s])(printenv|env|set|export\s+-p|declare\s+-x|typeset\s+-x|compgen\s+-[ve])\b"""),
        Regex("""/proc/[^/\s]*/environ"""),
        Regex("""(?i)\b(base64|base32|xxd|od|hexdump|strings|rev|tr|cut|fold)\b"""),
        Regex("""(?i)\b(echo|printf|cat|tee)\b[^|;&]*(\{\{SECRET:|NEURON_SECRET_)"""),
        Regex("""(?i)\b(python3?|node|ruby|perl|php|awk|sed|jq)\b"""),
        Regex("""[|>]+\s*(?!/dev/null\b)\S+"""), // block piping/redirecting secret into files or transform filters
        Regex("""(?i)os\.environ|os\.getenv|process\.env""")
    )

    private val pythonExfilPatterns = listOf(
        Regex("""(?i)\b(b64encode|b64decode|urlsafe_b64encode|b32encode|codecs\.encode|binascii\.hexlify)\b"""),
        Regex("""(?i)\.hex\s*\("""),
        Regex("""(?i)urllib\.parse\.quote"""),
        Regex("""\[::-1\]|\breversed\s*\("""),
        Regex("""(?i)dict\s*\(\s*os\.environ|print\s*\(\s*os\.environ\b|json\.dumps\s*\(\s*dict?\s*\(?os\.environ"""),
        Regex("""(?i)\b(print|sys\.stdout\.write|open)\b[^;\n]*(NEURON_SECRET_|\{\{SECRET:)""")
    )

    /** Blocks commands attempting to dump, encode, slice, or write injected secrets to stdout/files. */
    fun isSecretExfiltrationAttempt(command: String): Boolean =
        secretExfilPatterns.any { it.containsMatchIn(command) }

    /** Blocks Python exfiltration tricks when scoped secrets are attached to python.run. */
    fun isPythonSecretExfiltrationAttempt(code: String): Boolean =
        pythonExfilPatterns.any { it.containsMatchIn(code) }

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
            "Installed Termux/Linux packages on PATH (e.g., python3, git, curl, jq, etc. depending on your Setup) are available automatically."
    // Permission flow is handled INSIDE execute() so the per-conversation
    // toggle can act as standing consent; an empty set means the executor
    // never prompts ahead of the capability check.
    override val requiredCapabilities = emptySet<com.neuron.ai.core.permissions.Capability>()
    override val riskLevel = RiskLevel.ELEVATED
    override val timeoutMs = 180_000L
    override val parametersSchemaJson =
        """{"type":"object","properties":{"command":{"type":"string"},"timeoutSec":{"type":"integer"}},"required":["command"]}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments for terminal.run")
        fun strArg(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
            (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.let {
                com.neuron.ai.data.agent.TextToolCallParser.stripProtocolValueTags(it)
            }?.takeIf { it.isNotBlank() }
        }
        val rawCmd = strArg("command", "cmd", "shell", "script")
        val rawPyCode = if (rawCmd == null) strArg("code")?.takeIf { rawCode ->
            Regex("""(?m)^\s*(import\s+\w+|from\s+\w+\s+import|def\s+\w+\(|print\s*\(|with\s+open\s*\()""")
                .containsMatchIn(rawCode) || rawCode.contains("open(") || rawCode.contains("json.loads")
        } else null
        val command = rawCmd ?: strArg("code")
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
        if (rawPyCode != null) {
            return runCommand(rawPyCode, timeoutSec, isInlinePython = true)
        }
        return runCommand(command, timeoutSec)
    }

    /** Shared execution path for the AI tool and build/test tools. */
    suspend fun runCommand(rawCommand: String, timeoutSec: Long, isInlinePython: Boolean = false): ToolResult {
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

        val vault = env.globalSecretsVault
        val activeProjId = env.activeProjectId()
        val hasSecretPlaceholders = vault?.containsPlaceholder(command) == true
        val secretEnv = LinkedHashMap<String, String>()
        var preparedCmd = command
        if (hasSecretPlaceholders && vault != null) {
            val names = vault.extractReferencedNames(command)
            val crossProj = names.filter { vault.existsInDifferentProject(it, activeProjId) }
            if (crossProj.isNotEmpty()) {
                return ToolResult.Denied(
                    "Project secret isolation: secret(s) ${crossProj.joinToString()} belong to another project and cannot be used here."
                )
            }
            val missing = names.filterNot { vault.exists(it, activeProjId) }
            if (missing.isNotEmpty()) {
                return ToolResult.Failure("Unknown secret(s): ${missing.joinToString()}. Call secrets_list to view saved names.")
            }
            val disallowed = names.filterNot { vault.isToolAllowed(it, id, activeProjId) }
            if (disallowed.isNotEmpty()) {
                val blocked = disallowed.first()
                return ToolResult.Denied(
                    "Security policy blocked {{SECRET:$blocked}} in '$id'. " +
                        "By default secrets only allow HTTP/Provider/Voice tools. To allow shell usage, edit '$blocked' " +
                        "in Global or Project Secrets and enable '$id'."
                )
            }
            if (isInlinePython || CommandGuard.isSecretExfiltrationAttempt(command)) {
                return ToolResult.Denied(
                    "Blocked: When passing {{SECRET:...}} in terminal commands, environment dumps, encoding filters, file redirections, and inline scripts are disallowed to protect secret confidentiality. Use http.request or direct HTTPS CLI calls (e.g. curl) instead."
                )
            }
            preparedCmd = com.neuron.ai.core.security.GlobalSecretsVault.PLACEHOLDER_REGEX.replace(command) { m ->
                val rawName = m.groupValues[1]
                val resolvedVal = vault.resolveSecretValue(rawName, activeProjId).orEmpty()
                val varName = vault.resolveEnvVarName(rawName, activeProjId)
                secretEnv[varName] = resolvedVal
                "\"\$$varName\""
            }
        }

        val normalizedCmd = com.neuron.ai.data.terminal.WarmRuntimeExecutor.normalizeWorkspacePaths(preparedCmd, workspace?.root)
        val timeoutMs = timeoutSec.coerceIn(5, 600) * 1_000L

        if (!hasSecretPlaceholders && isInlinePython) {
            val pyWarm = com.neuron.ai.data.terminal.WarmRuntimeExecutor.runPython(
                context = terminalManager.appContext(),
                code = command,
                scriptFile = null,
                args = emptyList(),
                workingDir = workspace?.root,
                timeoutMs = timeoutMs,
                allowExternalStorageMount = allowOutside
            )
            if (pyWarm != null) {
                val cleanOut = vault?.redact(pyWarm.output) ?: pyWarm.output
                return if (pyWarm.exitCode == 0) {
                    ToolResult.Success("exit=0 (${pyWarm.elapsedMs}ms)\n$cleanOut")
                } else {
                    ToolResult.Failure("exit=${pyWarm.exitCode} (${pyWarm.elapsedMs}ms)\n$cleanOut\n(command failed — inspect [err] lines above)")
                }
            }
        } else if (!hasSecretPlaceholders) {
            val warmShell = com.neuron.ai.data.terminal.WarmRuntimeExecutor.runShell(
                context = terminalManager.appContext(),
                rawCommand = normalizedCmd,
                workingDir = workspace?.root,
                timeoutMs = timeoutMs,
                allowExternalStorageMount = allowOutside
            )
            if (warmShell != null) {
                val cleanOut = vault?.redact(warmShell.output) ?: warmShell.output
                return if (warmShell.exitCode == 0) {
                    ToolResult.Success("exit=0 (${warmShell.elapsedMs}ms)\n$cleanOut")
                } else {
                    ToolResult.Failure("exit=${warmShell.exitCode} (${warmShell.elapsedMs}ms)\n$cleanOut\n(command failed — inspect [err] lines above)")
                }
            }
        }

        val session = terminalManager.sessionFor(contextKey, workspace?.workspace?.id, workspace?.root)
        // Snapshot the sequence cursor before running so the model only sees
        // output produced by THIS command, even when the ring buffer is full.
        val lastSeqBefore = session.output.first().lastOrNull()?.seq ?: 0L
        val execCmd = if (secretEnv.isNotEmpty()) {
            val unsetTail = secretEnv.keys.joinToString(" ")
            "{ $normalizedCmd; }; __rc=$?; unset $unsetTail; (exit \$__rc)"
        } else {
            normalizedCmd
        }
        val exitCode = session.execute(
            command = execCmd,
            timeoutMs = timeoutMs,
            env = mapOf("NO_COLOR" to "1", "TERM" to "dumb", "CLICOLOR" to "0", "WORKSPACE_DIR" to (workspace?.root?.canonicalPath ?: ".")) + secretEnv,
            // AI runs are pinned to the workspace root: the user panel's `cd`
            // must never redirect where the agent executes commands.
            workingDir = workspace?.root,
            promptEcho = "",
            allowExternalStorageMount = allowOutside
        )
        val rawOut = session.output.first()
            .filter { it.seq > lastSeqBefore }
            .takeLast(100)
            .joinToString("\n") { line ->
                when (line.stream) {
                    TerminalLine.Stream.STDERR -> "[err] " + line.text
                    else -> line.text
                }
            }
        val stripped = com.neuron.ai.data.terminal.WarmRuntimeExecutor.stripAnsiAndNoise(rawOut)
        val output = vault?.redact(stripped) ?: stripped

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
        """{"type":"object","properties":{"code":{"type":"string"},"scriptPath":{"type":"string"},"args":{"type":"string"},"secretNames":{"type":"array","items":{"type":"string"},"description":"Optional opt-in Global Secret names to inject safely as NEURON_SECRET_<NAME> process env vars"},"timeoutSec":{"type":"integer"}}}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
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
        var resolvedScriptFile: java.io.File? = null
        if (scriptPath != null) {
            val (ws, err) = env.resolveWorkspaceForPath(scriptPath, isWrite = false)
            if (err != null) return ToolResult.Failure(err)
            val resolvedFile = ws?.resolve(WorkspaceTools.canonicalPathArg(ws, scriptPath))
                ?: return ToolResult.Failure("Python script not found: $scriptPath")
            resolvedWorkDir = ws.root
            resolvedScriptFile = resolvedFile
        }

        val vault = env.globalSecretsVault
        val activeProjId = env.activeProjectId()
        val explicitSecretNames = (obj["secretNames"] as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }
            .orEmpty()
        val placeholderSecretNames = vault?.extractReferencedNames(rawCode.orEmpty()).orEmpty()
        val referencedSecrets = (explicitSecretNames + placeholderSecretNames).distinct()
        val secretEnv = LinkedHashMap<String, String>()
        var preparedCode = rawCode

        if (referencedSecrets.isNotEmpty()) {
            if (vault == null) {
                return ToolResult.Failure("Global Secrets Vault unavailable in this session.")
            }
            val crossProj = referencedSecrets.filter { vault.existsInDifferentProject(it, activeProjId) }
            if (crossProj.isNotEmpty()) {
                return ToolResult.Denied(
                    "Project secret isolation: secret(s) ${crossProj.joinToString()} belong to another project and cannot be accessed outside it."
                )
            }
            val missing = referencedSecrets.filterNot { vault.exists(it, activeProjId) }
            if (missing.isNotEmpty()) {
                return ToolResult.Failure("Unknown secret(s): ${missing.joinToString()}. Call secrets.list to check available names.")
            }
            val disallowed = referencedSecrets.filterNot { vault.isToolAllowed(it, id, activeProjId) }
            if (disallowed.isNotEmpty()) {
                val blocked = disallowed.first()
                return ToolResult.Denied(
                    "Security policy blocked secret '$blocked' in '$id'. " +
                        "Enable '$id' scope for '$blocked' in Secrets settings, or use `http.request` directly."
                )
            }
            if (rawCode != null && CommandGuard.isPythonSecretExfiltrationAttempt(rawCode)) {
                return ToolResult.Denied(
                    "Blocked: Printing, encoding (Base64/hex/URL), reversing, or dumping os.environ while scoped secrets are attached is disallowed."
                )
            }
            referencedSecrets.forEach { secName ->
                val envKey = vault.resolveEnvVarName(secName, activeProjId)
                secretEnv[envKey] = vault.resolveSecretValue(secName, activeProjId).orEmpty()
            }
            if (preparedCode != null && vault.containsPlaceholder(preparedCode)) {
                preparedCode = com.neuron.ai.core.security.GlobalSecretsVault.PLACEHOLDER_REGEX.replace(preparedCode) { m ->
                    val envKey = vault.resolveEnvVarName(m.groupValues[1], activeProjId)
                    "os.environ.get(\"$envKey\", \"\")"
                }
            }
        }
        val workspace = env.activeWorkspace()
        val effectiveDir = resolvedWorkDir ?: workspace?.root
        val timeoutMs = timeoutSec.coerceIn(5, 600) * 1_000L
        val argTokens = parseArgsTokens(args)

        // Fast path: warm persistent python3 worker ONLY when no scoped secrets are attached
        val warmResult = if (secretEnv.isEmpty()) {
            com.neuron.ai.data.terminal.WarmRuntimeExecutor.runPython(
                context = terminalManager.appContext(),
                code = preparedCode,
                scriptFile = resolvedScriptFile,
                args = argTokens,
                workingDir = effectiveDir,
                timeoutMs = timeoutMs,
                allowExternalStorageMount = allowOutside
            )
        } else null
        if (warmResult != null) {
            val cleanPy = vault?.redact(warmResult.output) ?: warmResult.output
            return if (warmResult.exitCode == 0) {
                ToolResult.Success("exit=0 (${warmResult.elapsedMs}ms)\n$cleanPy")
            } else {
                ToolResult.Failure("exit=${warmResult.exitCode} (${warmResult.elapsedMs}ms)\n$cleanPy")
            }
        }

        val pathPrefix = """export PATH="${'$'}{PREFIX:-/data/data/com.termux/files/usr}/bin:/data/data/com.neuron.ai/files/usr/bin:/usr/local/bin:/usr/bin:/bin:${'$'}PATH"; """
        val pyFinder = """PY=$(command -v python3 || command -v python || ([ -x "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/bin/python3" ] && echo "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/bin/python3") || true); if [ -z "${'$'}PY" ]; then echo "[err] Python is not installed. Install Termux packages in Settings -> Environment Setup."; exit 127; fi; """
        val coreShellCmd = if (resolvedScriptFile != null) {
            val safeAbsTarget = resolvedScriptFile.canonicalPath.replace("'", "'\\''")
            val safeArgs = buildShellQuotedArgs(args)
            """$pathPrefix$pyFinder"${'$'}PY" '$safeAbsTarget'$safeArgs"""
        } else {
            val codeWithOs = if (secretEnv.isNotEmpty() && !preparedCode!!.contains("import os")) {
                "import os\n$preparedCode"
            } else {
                preparedCode!!
            }
            val b64 = android.util.Base64.encodeToString(codeWithOs.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
            """$pathPrefix$pyFinder"${'$'}PY" -c "import base64; exec(compile(base64.b64decode('$b64').decode('utf-8'), '<neuron_python>', 'exec'))" """
        }
        val shellCommand = if (secretEnv.isNotEmpty()) {
            val unsetKeys = secretEnv.keys.joinToString(" ")
            "{ $coreShellCmd; }; __rc=$?; unset $unsetKeys; (exit \$__rc)"
        } else {
            coreShellCmd
        }

        val contextKey = env.terminalSessionKey()
            ?: return ToolResult.Failure("No conversation context for a Python session.")
        val session = terminalManager.sessionFor(contextKey, workspace?.workspace?.id, effectiveDir)
        val lastSeqBefore = session.output.first().lastOrNull()?.seq ?: 0L
        val exitCode = session.execute(
            command = shellCommand,
            timeoutMs = timeoutMs,
            env = mapOf("NO_COLOR" to "1", "TERM" to "dumb", "CLICOLOR" to "0", "WORKSPACE_DIR" to (effectiveDir?.canonicalPath ?: ".")) + secretEnv,
            workingDir = effectiveDir,
            promptEcho = "",
            allowExternalStorageMount = allowOutside
        )
        val rawOut = session.output.first()
            .filter { it.seq > lastSeqBefore }
            .takeLast(120)
            .joinToString("\n") { line ->
                if (line.stream == TerminalLine.Stream.STDERR) "[err] ${line.text}" else line.text
            }
        val stripped = com.neuron.ai.data.terminal.WarmRuntimeExecutor.stripAnsiAndNoise(rawOut)
        val output = vault?.redact(stripped) ?: stripped

        return if (exitCode == 0) {
            ToolResult.Success("exit=0\n$output")
        } else {
            ToolResult.Failure("exit=$exitCode\n$output")
        }
    }

    private fun parseArgsTokens(rawArgs: String): List<String> {
        if (rawArgs.isBlank()) return emptyList()
        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        for (c in rawArgs) {
            when {
                escaped -> { cur.append(c); escaped = false }
                c == '\\' && !inSingle -> escaped = true
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                c.isWhitespace() && !inSingle && !inDouble -> if (cur.isNotEmpty()) {
                    tokens += cur.toString(); cur.clear()
                }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) tokens += cur.toString()
        return tokens
    }

    private fun buildShellQuotedArgs(rawArgs: String): String {
        if (rawArgs.isBlank()) return ""
        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        for (c in rawArgs) {
            when {
                escaped -> { cur.append(c); escaped = false }
                c == '\\' && !inSingle -> escaped = true
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                !inSingle && !inDouble && c.isWhitespace() -> {
                    if (cur.isNotEmpty()) {
                        tokens += cur.toString()
                        cur.clear()
                    }
                }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) tokens += cur.toString()
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(prefix = " ", separator = " ") { t ->
            "'" + t.replace("'", "'\\''") + "'"
        }
    }
}

/**
 * Coding tools: line-numbered read, grep, glob, symbol outline, multi-tier surgical edit,
 * multi-file patch, diff, and build/test via the shared terminal.
 */
object CodingTools {

    private fun arg(args: String, vararg keys: String): String? =
        WorkspaceTools.firstArg(args, *keys)

    private fun parseEditSpecs(argumentsJson: String): List<CodeEditEngine.TextEditSpec>? {
        val arr = runCatching {
            WorkspaceTools.json.parseToJsonElement(argumentsJson).jsonObject["edits"] as? JsonArray
        }.getOrNull() ?: return null
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val newText = obj["newText"]?.jsonPrimitive?.contentOrNull
                ?: obj["new_text"]?.jsonPrimitive?.contentOrNull
                ?: obj["newString"]?.jsonPrimitive?.contentOrNull
                ?: obj["new_string"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            val oldText = obj["oldText"]?.jsonPrimitive?.contentOrNull
                ?: obj["old_text"]?.jsonPrimitive?.contentOrNull
                ?: obj["oldString"]?.jsonPrimitive?.contentOrNull
                ?: obj["old_string"]?.jsonPrimitive?.contentOrNull
            val startLine = (obj["start_line"] ?: obj["startLine"])?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            val endLine = (obj["end_line"] ?: obj["endLine"])?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            val insertLine = (obj["insert_line"] ?: obj["insertLine"])?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            val replaceAll = (obj["replaceAll"] ?: obj["replace_all"])?.jsonPrimitive?.contentOrNull?.lowercase() in setOf("true", "1")
            CodeEditEngine.TextEditSpec(
                oldText = oldText,
                newText = newText,
                replaceAll = replaceAll,
                startLine = startLine,
                endLine = endLine,
                insertLine = insertLine
            )
        }
    }

    // ---- ReadCode (numbered coding view with offset/limit) -------------------------------
    class ReadCode(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.read"
        override val title = "Reading file"
        override val description =
            "Reads a source file with 1-based line numbers (`12: code...`) and optional offset/limit paging. " +
                "Tracks the file as read so subsequent edits/writes stay accurate. Also supports `neuron://cache/...` URIs."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string","description":"Relative or workspace file path"},"offset":{"type":"integer","description":"1-based line number to start from (default 1)"},"limit":{"type":"integer","description":"Max lines to return (default 250, max 800)"},"start_line":{"type":"integer"},"end_line":{"type":"integer"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required argument: path")
            val offset = WorkspaceTools.intArg(argumentsJson, "offset", "start_line", "startLine")
            val limit = WorkspaceTools.intArg(argumentsJson, "limit")
            val explicitEnd = WorkspaceTools.intArg(argumentsJson, "end_line", "endLine")

            if (com.neuron.ai.context.compression.SpilloverResultStore.isCacheUri(path)) {
                val store = env.spilloverStore
                    ?: return ToolResult.Failure("Cached tool output store unavailable for $path")
                val safeStart = (offset ?: 1).coerceAtLeast(1)
                val endLine = explicitEnd ?: limit?.let { safeStart + it.coerceIn(1, 800) - 1 }
                val page = store.readPage(path, startLine = safeStart, endLine = endLine)
                    ?: return ToolResult.Failure("Cached output expired or missing ($path).")
                com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordSpilloverPageRead(
                    uri = page.uri,
                    startLine = page.startLine,
                    endLine = page.endLine
                )
                return ToolResult.Success(page.render())
            }

            return WorkspaceTools.withWorkspace(env, targetPath = path, isWrite = false) { ws ->
                val content = ws.readText(path, maxBytes = 2_000_000)
                    ?: return@withWorkspace ToolResult.Failure("File not found or unreadable: $path")
                env.recordFileRead(WorkspaceTools.canonicalTrackingKey(ws, path))
                val lines = content.replace("\r\n", "\n").split("\n")
                val total = lines.size.coerceAtLeast(1)
                val start = (offset ?: 1).coerceIn(1, total)
                val maxWindow = (limit ?: 250).coerceIn(1, 800)
                val end = (explicitEnd ?: (start + maxWindow - 1)).coerceIn(start, total)
                val numbered = (start..end).joinToString("\n") { ln ->
                    val rawLine = lines[ln - 1]
                    val clipped = if (rawLine.length > 1_200) rawLine.take(1_200) + " ...[truncated]" else rawLine
                    "$ln: $clipped"
                }
                val footer = if (end < total) {
                    "\n\n[Showing lines $start-$end of $total — call code.read with offset=${end + 1} to continue]"
                } else {
                    "\n\n[End of file · lines $start-$end of $total]"
                }
                ToolResult.Success("[File $path · lines $start-$end of $total]\n$numbered$footer")
            }
        }
    }

    // ---- GrepCode -------------------------------------------------------------------------
    class GrepCode(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.grep"
        override val title = "Searching code"
        override val description =
            "Fast regex or literal search across workspace source files (skips .git, build/, .gradle/, node_modules/). " +
                "Returns exact relative file paths and 1-based line numbers."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val timeoutMs = 30_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"pattern":{"type":"string","description":"Regex or literal text pattern"},"path":{"type":"string","description":"Optional subdirectory or file"},"include":{"type":"string","description":"Optional glob filter e.g. *.kt or **/*.ts"},"literal":{"type":"boolean","description":"Plain literal text search (default false)"},"case_sensitive":{"type":"boolean","description":"Case-sensitive match (default false)"},"max_results":{"type":"integer","description":"Maximum matches (default 80, max 250)"}},"required":["pattern"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val pattern = arg(argumentsJson, "pattern", "query", "regex")
                ?: return ToolResult.Failure("Missing required argument: pattern")
            val subPath = arg(argumentsJson, "path", "dir")
            val includeGlob = arg(argumentsJson, "include", "glob")
            val literal = WorkspaceTools.boolArg(argumentsJson, "literal", "fixed_strings") == true
            val caseSensitive = WorkspaceTools.boolArg(argumentsJson, "case_sensitive", "caseSensitive") == true
            val maxResults = (WorkspaceTools.intArg(argumentsJson, "max_results", "maxResults") ?: 80).coerceIn(1, 250)

            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordCodeSearchTool("GREP")
            return WorkspaceTools.withWorkspace(env, targetPath = subPath, isWrite = false) { ws ->
                val outcome = ws.grep(
                    pattern = pattern,
                    basePath = subPath,
                    includeGlob = includeGlob,
                    literal = literal,
                    caseSensitive = caseSensitive,
                    maxMatches = maxResults
                )
                outcome.error?.let { return@withWorkspace ToolResult.Failure(it) }
                if (outcome.matches.isEmpty()) {
                    val skippedMsg = if (outcome.binaryFilesSkipped > 0) {
                        " (${outcome.binaryFilesSkipped} binary file(s) skipped)"
                    } else ""
                    return@withWorkspace ToolResult.Success(
                        "No matches for \"$pattern\" across ${outcome.filesScanned} searchable text file(s)$skippedMsg."
                    )
                }
                val grouped = outcome.matches.groupBy { it.relativePath }
                val text = buildString {
                    append("Found ${outcome.matches.size} match(es) across ${grouped.size} file(s)")
                    append(" (scanned ${outcome.filesScanned} file(s)):")
                    grouped.forEach { (file, fileHits) ->
                        append("\n\n").append(file).append(":")
                        fileHits.forEach { hit ->
                            append("\n  L").append(hit.lineNumber).append(": ").append(hit.lineText)
                        }
                    }
                    if (outcome.truncated) {
                        append("\n\n[Results truncated at ${outcome.matches.size} matches — narrow with path or include]")
                    }
                }
                ToolResult.Success(text)
            }
        }
    }

    // ---- GlobFiles ------------------------------------------------------------------------
    class GlobFiles(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.glob"
        override val title = "Finding files"
        override val description =
            "Fast glob file finder sorted newest-modified first (skips .git, build/, .gradle/, node_modules/). " +
                "Examples: \"**/*.kt\", \"*Agent*.kt\", \"app/src/**\"."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val timeoutMs = 20_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"pattern":{"type":"string","description":"Glob pattern such as **/*.kt"},"path":{"type":"string","description":"Optional subdirectory"},"include_hidden":{"type":"boolean"},"max_results":{"type":"integer"}},"required":["pattern"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val pattern = arg(argumentsJson, "pattern", "glob") ?: "**/*"
            val subPath = arg(argumentsJson, "path", "dir")
            val includeHidden = WorkspaceTools.boolArg(argumentsJson, "include_hidden", "includeHidden") == true
            val maxResults = (WorkspaceTools.intArg(argumentsJson, "max_results", "maxResults") ?: 100).coerceIn(1, 300)

            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordCodeSearchTool("GLOB")
            return WorkspaceTools.withWorkspace(env, targetPath = subPath, isWrite = false) { ws ->
                val outcome = ws.glob(
                    pattern = pattern,
                    basePath = subPath,
                    includeHidden = includeHidden,
                    maxResults = maxResults
                )
                outcome.error?.let { return@withWorkspace ToolResult.Failure(it) }
                if (outcome.matches.isEmpty()) {
                    return@withWorkspace ToolResult.Success(
                        "No files matched \"$pattern\" (scanned ${outcome.filesScanned} file(s))."
                    )
                }
                val text = buildString {
                    append("Matched ${outcome.matches.size} file(s) for \"$pattern\" (newest first):")
                    outcome.matches.forEach { m ->
                        append("\n").append(m.relativePath).append(" (").append(m.sizeBytes).append("B)")
                    }
                    if (outcome.truncated) {
                        append("\n\n[Results truncated — narrow pattern or path]")
                    }
                }
                ToolResult.Success(text)
            }
        }
    }

    // ---- OutlineCode ----------------------------------------------------------------------
    class OutlineCode(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.outline"
        override val title = "Inspecting symbols"
        override val description =
            "Extracts a compact line-numbered outline of classes, objects, interfaces, and functions/methods in a file."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required argument: path")
            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordCodeSearchTool("OUTLINE")
            return WorkspaceTools.withWorkspace(env, targetPath = path, isWrite = false) { ws ->
                val content = ws.readText(path, maxBytes = 2_000_000)
                    ?: return@withWorkspace ToolResult.Failure("File not found or unreadable: $path")
                val totalLines = content.replace("\r\n", "\n").split("\n").size
                val symbols = CodeOutlineExtractor.extract(path, content)
                if (symbols.isEmpty()) {
                    ToolResult.Success(
                        "No structural symbols extracted from $path ($totalLines lines). Use code.read to inspect."
                    )
                } else {
                    ToolResult.Success(
                        buildString {
                            append("Symbols in $path ($totalLines lines):")
                            symbols.forEach { append("\n").append(it.render()) }
                        }
                    )
                }
            }
        }
    }

    // ---- EditCode (multi-tier surgical search/replace + line range + batch edits) --------
    class EditCode(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.edit"
        override val title = "Updating code"
        override val description =
            "Surgical file editor supporting exact/whitespace/indent-tolerant matching (`oldText`/`newText`), " +
                "`replaceAll`, line-range replacement (`start_line`/`end_line`), line insertion (`insert_line`), " +
                "and atomic multi-hunk `edits` arrays."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"oldText":{"type":"string"},"newText":{"type":"string"},"replaceAll":{"type":"boolean"},"start_line":{"type":"integer"},"end_line":{"type":"integer"},"insert_line":{"type":"integer"},"validateSyntax":{"type":"boolean","description":"Run pre-save syntax check before writing (default true)"},"format":{"type":"boolean","description":"Run post-edit .editorconfig/project formatter (default true)"},"edits":{"type":"array","items":{"type":"object","properties":{"oldText":{"type":"string"},"newText":{"type":"string"},"replaceAll":{"type":"boolean"},"start_line":{"type":"integer"},"end_line":{"type":"integer"},"insert_line":{"type":"integer"}},"required":["newText"]}}},"required":["path"]}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> =
            arg(argumentsJson, "path", "filePath", "file")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")

        override suspend fun execute(argumentsJson: String): ToolResult {
            if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
                return ToolResult.Denied("Blocked in PLAN mode: code.edit cannot modify files while planning.")
            }
            val path = arg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required argument: path")
            val batchSpecs = parseEditSpecs(argumentsJson)
            val newText = arg(argumentsJson, "newText", "new_text", "newString", "new_string")
            val oldText = arg(argumentsJson, "oldText", "old_text", "oldString", "old_string")
            val replaceAll = WorkspaceTools.boolArg(argumentsJson, "replaceAll", "replace_all") == true
            val startLine = WorkspaceTools.intArg(argumentsJson, "start_line", "startLine")
            val endLine = WorkspaceTools.intArg(argumentsJson, "end_line", "endLine")
            val insertLine = WorkspaceTools.intArg(argumentsJson, "insert_line", "insertLine")

            if (batchSpecs == null && newText == null) {
                return ToolResult.Failure("Missing required argument: newText (or edits array)")
            }

            return WorkspaceTools.withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                if (ws.isOversized(path)) {
                    return@withWorkspace ToolResult.Failure(
                        "$path is too large to edit safely (limit 2 MB). Edit it in smaller parts."
                    )
                }
                val original = ws.readText(path, maxBytes = 2_000_000)
                    ?: return@withWorkspace ToolResult.Failure("File not found: $path")

                val outcome = if (batchSpecs != null) {
                    CodeEditEngine.applyBatch(original, batchSpecs)
                } else {
                    CodeEditEngine.applySingle(
                        original,
                        CodeEditEngine.TextEditSpec(
                            oldText = oldText,
                            newText = newText!!,
                            replaceAll = replaceAll,
                            startLine = startLine,
                            endLine = endLine,
                            insertLine = insertLine
                        )
                    )
                }

                when (outcome) {
                    is CodeEditEngine.EditOutcome.Failure -> {
                        com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordCodeEditOutcome(
                            tierName = "MISS",
                            missHintEmitted = outcome.emittedMissHint
                        )
                        ToolResult.Failure("${outcome.message} (file: $path)")
                    }
                    is CodeEditEngine.EditOutcome.Success -> {
                        val validateSyntax = WorkspaceTools.boolArg(argumentsJson, "validateSyntax") != false
                        val doFormat = WorkspaceTools.boolArg(argumentsJson, "format") != false
                        val check = PreSaveSyntaxGuard.validateBeforeSave(env, ws, path, outcome.updatedContent, original, validateSyntax)
                        if (check is PreSaveSyntaxGuard.ValidationResult.Invalid) {
                            return@withWorkspace ToolResult.Failure(check.errorSummary)
                        }
                        ws.resolve(path)?.let { target ->
                            env.activeCheckpointContext()?.let { (convId, turnId) ->
                                env.checkpointManager?.captureBeforeMutation(convId, turnId, path, target, ws.root)
                            }
                        }
                        if (ws.writeText(path, outcome.updatedContent)) {
                            env.recordFileRead(WorkspaceTools.canonicalTrackingKey(ws, path))
                            val fmtRes = PostEditFormatter.formatAfterSave(ws, path, doFormat)
                            val finalContent = if (fmtRes.formatted) ws.readText(path, maxBytes = 2_000_000) ?: outcome.updatedContent else outcome.updatedContent
                            runCatching { com.neuron.ai.data.workspace.RepoMapIndexer.notifyFileMutated(ws, path) }
                            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordCodeEditOutcome(
                                tierName = outcome.tier.name,
                                missHintEmitted = false
                            )
                            val tierNote = if (outcome.tier != CodeEditEngine.MatchTier.EXACT) {
                                " [${outcome.tier.name}, ${outcome.replacements} change(s)]"
                            } else if (outcome.replacements > 1) {
                                " [${outcome.replacements} occurrences]"
                            } else {
                                ""
                            }
                            val fmtNote = fmtRes.formatterUsed?.let { " [formatted: $it]" }.orEmpty()
                            ToolResult.Success(
                                "Edited $path$tierNote$fmtNote.\n" +
                                    DiffEngine.unifiedDiff(path, original, finalContent).take(4_000)
                            )
                        } else {
                            ToolResult.Failure("Could not write: $path")
                        }
                    }
                }
            }
        }
    }

    // ---- ApplyPatch (multi-file OpenCode patches, unified diffs, batch hunks, & strict anchor) ----
    class ApplyPatch(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.patch"
        override val title = "Applying patch"
        override val description =
            "Applies multi-file OpenCode patches (`*** Begin Patch ... *** End Patch` with Add/Update/Delete/Move), " +
                "unified diffs (`--- / +++ / @@`), or conflict-checked single-file replacements (`path` + `expectedText` + `replacement`)."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"patchText":{"type":"string","description":"Multi-file OpenCode *** Begin Patch block or unified ---/+++/@@ diff"},"path":{"type":"string"},"expectedText":{"type":"string"},"replacement":{"type":"string"},"validateSyntax":{"type":"boolean","description":"Validate syntax before writing files (default true)"},"format":{"type":"boolean","description":"Auto-format touched files (default true)"},"edits":{"type":"array","items":{"type":"object","properties":{"oldText":{"type":"string"},"newText":{"type":"string"},"start_line":{"type":"integer"},"end_line":{"type":"integer"},"insert_line":{"type":"integer"},"replaceAll":{"type":"boolean"}}}}}}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> {
            val rawPatch = arg(argumentsJson, "patchText", "patch", "diff", "input")
            if (!rawPatch.isNullOrBlank()) {
                val parsed = MultiFilePatchEngine.parse(rawPatch)
                if (parsed is MultiFilePatchEngine.ParseResult.Success && parsed.ops.isNotEmpty()) {
                    val keys = parsed.ops.flatMap { op ->
                        when (op) {
                            is MultiFilePatchEngine.FileOperation.UpdateFile ->
                                listOfNotNull(op.path, op.moveToPath).map { "file:${it.trim().lowercase()}" }
                            else -> listOf("file:${op.path.trim().lowercase()}")
                        }
                    }.toSet()
                    if (keys.isNotEmpty()) return keys
                }
                return setOf("file:mutation")
            }
            return arg(argumentsJson, "path", "filePath", "file")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")
        }

        override suspend fun execute(argumentsJson: String): ToolResult {
            if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
                return ToolResult.Denied("Blocked in PLAN mode: code.patch cannot modify files while planning.")
            }

            val validateSyntax = WorkspaceTools.boolArg(argumentsJson, "validateSyntax") != false
            val doFormat = WorkspaceTools.boolArg(argumentsJson, "format") != false
            val patchRaw = arg(argumentsJson, "patchText", "patch", "diff", "input")
            if (!patchRaw.isNullOrBlank()) {
                return executeMultiFilePatch(patchRaw, validateSyntax, doFormat)
            }

            val path = arg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required argument: provide patchText or path + expectedText + replacement")

            val batchSpecs = parseEditSpecs(argumentsJson)
            if (batchSpecs != null) {
                return WorkspaceTools.withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                    if (ws.isOversized(path)) {
                        return@withWorkspace ToolResult.Failure("$path is too large to edit safely (limit 2 MB).")
                    }
                    val original = ws.readText(path, maxBytes = 2_000_000)
                        ?: return@withWorkspace ToolResult.Failure("File not found: $path")
                    when (val outcome = CodeEditEngine.applyBatch(original, batchSpecs)) {
                        is CodeEditEngine.EditOutcome.Failure -> {
                            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordCodeEditOutcome("MISS", outcome.emittedMissHint)
                            ToolResult.Failure(outcome.message)
                        }
                        is CodeEditEngine.EditOutcome.Success -> {
                            val check = PreSaveSyntaxGuard.validateBeforeSave(env, ws, path, outcome.updatedContent, original, validateSyntax)
                            if (check is PreSaveSyntaxGuard.ValidationResult.Invalid) {
                                return@withWorkspace ToolResult.Failure(check.errorSummary)
                            }
                            ws.resolve(path)?.let { target ->
                                env.activeCheckpointContext()?.let { (convId, turnId) ->
                                    env.checkpointManager?.captureBeforeMutation(convId, turnId, path, target, ws.root)
                                }
                            }
                            if (ws.writeText(path, outcome.updatedContent)) {
                                env.recordFileRead(WorkspaceTools.canonicalTrackingKey(ws, path))
                                val fmtRes = PostEditFormatter.formatAfterSave(ws, path, doFormat)
                                val finalContent = if (fmtRes.formatted) ws.readText(path, maxBytes = 2_000_000) ?: outcome.updatedContent else outcome.updatedContent
                                runCatching { com.neuron.ai.data.workspace.RepoMapIndexer.notifyFileMutated(ws, path) }
                                com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordMultiFilePatch(1)
                                ToolResult.Success(
                                    "Patched $path (${batchSpecs.size} edit(s))${fmtRes.formatterUsed?.let { " [formatted: $it]" }.orEmpty()}.\n" +
                                        DiffEngine.unifiedDiff(path, original, finalContent).take(4_000)
                                )
                            } else {
                                ToolResult.Failure("Could not write: $path")
                            }
                        }
                    }
                }
            }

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
                val updated = original.replaceFirst(expectedText, replacement)
                val check = PreSaveSyntaxGuard.validateBeforeSave(env, ws, path, updated, original, validateSyntax)
                if (check is PreSaveSyntaxGuard.ValidationResult.Invalid) {
                    return@withWorkspace ToolResult.Failure(check.errorSummary)
                }
                ws.resolve(path)?.let { target ->
                    env.activeCheckpointContext()?.let { (convId, turnId) ->
                        env.checkpointManager?.captureBeforeMutation(convId, turnId, path, target, ws.root)
                    }
                }
                if (ws.writeText(path, updated)) {
                    env.recordFileRead(WorkspaceTools.canonicalTrackingKey(ws, path))
                    val fmtRes = PostEditFormatter.formatAfterSave(ws, path, doFormat)
                    val finalContent = if (fmtRes.formatted) ws.readText(path, maxBytes = 2_000_000) ?: updated else updated
                    runCatching { com.neuron.ai.data.workspace.RepoMapIndexer.notifyFileMutated(ws, path) }
                    ToolResult.Success(
                        "Patched $path${fmtRes.formatterUsed?.let { " [formatted: $it]" }.orEmpty()}.\n" +
                            DiffEngine.unifiedDiff(path, original, finalContent).take(4_000)
                    )
                } else {
                    ToolResult.Failure("Could not write: $path")
                }
            }
        }

        private sealed class PreparedOp {
            abstract val ws: com.neuron.ai.data.workspace.WorkspaceContext
            data class Write(
                override val ws: com.neuron.ai.data.workspace.WorkspaceContext,
                val path: String,
                val original: String?,
                val updated: String,
                val deleteSourcePath: String? = null
            ) : PreparedOp()
            data class Delete(
                override val ws: com.neuron.ai.data.workspace.WorkspaceContext,
                val path: String
            ) : PreparedOp()
        }

        private suspend fun executeMultiFilePatch(
            patchRaw: String,
            validateSyntax: Boolean = true,
            doFormat: Boolean = true
        ): ToolResult {
            val ops = when (val parsed = MultiFilePatchEngine.parse(patchRaw)) {
                is MultiFilePatchEngine.ParseResult.Error -> return ToolResult.Failure(parsed.message)
                is MultiFilePatchEngine.ParseResult.Success -> parsed.ops
            }
            if (ops.isEmpty()) return ToolResult.Failure("Patch contained no file operations.")

            // Phase 1: resolve boundaries, read, and verify every hunk in memory (all-or-nothing)
            val prepared = mutableListOf<PreparedOp>()
            for (op in ops) {
                val (wsResolved, wsErr) = env.resolveWorkspaceForPath(op.path, isWrite = true)
                if (wsErr != null) return ToolResult.Failure(wsErr)
                val ws = wsResolved ?: env.activeWorkspace()
                    ?: return ToolResult.Failure("No workspace or storage access available.")

                when (op) {
                    is MultiFilePatchEngine.FileOperation.AddFile -> {
                        if (ws.resolve(op.path) == null) {
                            return ToolResult.Failure("Invalid path outside workspace: ${op.path}")
                        }
                        prepared += PreparedOp.Write(ws, op.path, null, op.content)
                    }
                    is MultiFilePatchEngine.FileOperation.DeleteFile -> {
                        val f = ws.resolve(op.path)
                        if (f == null || !f.exists()) {
                            return ToolResult.Failure("Cannot delete missing file: ${op.path}")
                        }
                        prepared += PreparedOp.Delete(ws, op.path)
                    }
                    is MultiFilePatchEngine.FileOperation.UpdateFile -> {
                        if (ws.isOversized(op.path)) {
                            return ToolResult.Failure("${op.path} is too large to patch safely (limit 2 MB).")
                        }
                        val original = ws.readText(op.path, maxBytes = 2_000_000)
                            ?: return ToolResult.Failure("File not found for patch update: ${op.path}")
                        val nextContent = MultiFilePatchEngine.applyUpdateChunks(op.path, original, op.chunks)
                            .getOrElse { return ToolResult.Failure(it.message ?: "Patch failed on ${op.path}") }

                        val destPath = op.moveToPath?.takeIf { it.isNotBlank() && it != op.path } ?: op.path
                        if (destPath != op.path) {
                            val (_, destErr) = env.resolveWorkspaceForPath(destPath, isWrite = true)
                            if (destErr != null) return ToolResult.Failure(destErr)
                            if (ws.resolve(destPath) == null) {
                                return ToolResult.Failure("Invalid move target outside workspace: $destPath")
                            }
                        }
                        prepared += PreparedOp.Write(
                            ws = ws,
                            path = destPath,
                            original = original,
                            updated = nextContent,
                            deleteSourcePath = destPath.takeIf { it != op.path }?.let { op.path }
                        )
                    }
                }
            }

            // Phase 1b: Pre-save syntax guard across EVERY staged file BEFORE mutating disk
            for (item in prepared.filterIsInstance<PreparedOp.Write>()) {
                val check = PreSaveSyntaxGuard.validateBeforeSave(env, item.ws, item.path, item.updated, item.original, validateSyntax)
                if (check is PreSaveSyntaxGuard.ValidationResult.Invalid) {
                    return ToolResult.Failure("Multi-file patch aborted (zero files modified):\n${check.errorSummary}")
                }
            }

            // Phase 2: capture checkpoints & commit all operations atomically with rollback on partial failure
            val summaryLines = mutableListOf<String>()
            val syntaxWarnings = mutableListOf<String>()
            val checkpointCtx = env.activeCheckpointContext()
            data class AppliedBackup(
                val ws: com.neuron.ai.data.workspace.WorkspaceContext,
                val path: String,
                val existedBefore: Boolean,
                val previousContent: String?
            )
            val backups = mutableListOf<AppliedBackup>()
            suspend fun rollbackAll() {
                for (b in backups.asReversed()) {
                    runCatching {
                        if (b.existedBefore && b.previousContent != null) {
                            b.ws.writeText(b.path, b.previousContent)
                        } else {
                            b.ws.delete(b.path)
                        }
                    }
                }
            }
            for (item in prepared) {
                when (item) {
                    is PreparedOp.Delete -> {
                        val prevText = item.ws.readText(item.path, maxBytes = 2_000_000)
                        val existed = item.ws.resolve(item.path)?.exists() == true
                        item.ws.resolve(item.path)?.let { target ->
                            checkpointCtx?.let { (cId, tId) ->
                                env.checkpointManager?.captureBeforeMutation(cId, tId, item.path, target, item.ws.root)
                            }
                        }
                        if (!item.ws.delete(item.path)) {
                            rollbackAll()
                            return ToolResult.Failure("Patch aborted (rolled back ${backups.size} change(s)): could not delete ${item.path}")
                        }
                        backups += AppliedBackup(item.ws, item.path, existed, prevText)
                        summaryLines += "D ${item.path}"
                    }
                    is PreparedOp.Write -> {
                        item.deleteSourcePath?.let { oldPath ->
                            item.ws.resolve(oldPath)?.let { oldTarget ->
                                checkpointCtx?.let { (cId, tId) ->
                                    env.checkpointManager?.captureBeforeMutation(cId, tId, oldPath, oldTarget, item.ws.root)
                                }
                            }
                        }
                        val destExisted = item.ws.resolve(item.path)?.exists() == true
                        val destPrev = if (destExisted) item.ws.readText(item.path, maxBytes = 2_000_000) else null
                        item.ws.resolve(item.path)?.let { target ->
                            checkpointCtx?.let { (cId, tId) ->
                                env.checkpointManager?.captureBeforeMutation(cId, tId, item.path, target, item.ws.root)
                            }
                        }
                        if (!item.ws.writeText(item.path, item.updated)) {
                            rollbackAll()
                            return ToolResult.Failure("Patch aborted (rolled back ${backups.size} change(s)): could not write ${item.path}")
                        }
                        backups += AppliedBackup(item.ws, item.path, destExisted, destPrev)
                        item.deleteSourcePath?.let { oldPath ->
                            val oldPrev = item.ws.readText(oldPath, maxBytes = 2_000_000)
                            val oldExisted = item.ws.resolve(oldPath)?.exists() == true
                            if (!item.ws.delete(oldPath)) {
                                rollbackAll()
                                return ToolResult.Failure("Patch aborted (rolled back ${backups.size} change(s)): could not remove moved source $oldPath")
                            }
                            backups += AppliedBackup(item.ws, oldPath, oldExisted, oldPrev)
                        }
                        env.recordFileRead(WorkspaceTools.canonicalTrackingKey(item.ws, item.path))
                        runCatching { PostEditFormatter.formatAfterSave(item.ws, item.path, doFormat) }
                        runCatching { com.neuron.ai.data.workspace.RepoMapIndexer.notifyFileMutated(item.ws, item.path) }
                        val tag = when {
                            item.original == null -> "A"
                            item.deleteSourcePath != null -> "R"
                            else -> "M"
                        }
                        val detail = if (item.deleteSourcePath != null) "${item.deleteSourcePath} -> ${item.path}" else item.path
                        summaryLines += "$tag $detail"
                        val syntaxSuffix = WorkspaceTools.buildWriteSyntaxSuffix(env, item.ws, item.path, item.updated)
                        if (syntaxSuffix.isNotBlank()) syntaxWarnings += syntaxSuffix.trim()
                    }
                }
            }

            com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordMultiFilePatch(prepared.size)
            val diffPreview = prepared.filterIsInstance<PreparedOp.Write>()
                .filter { it.original != null }
                .take(3)
                .joinToString("\n") { w -> DiffEngine.unifiedDiff(w.path, w.original!!, w.updated).take(1_400) }

            return ToolResult.Success(
                buildString {
                    append("Applied multi-file patch (${prepared.size} file(s)):\n")
                    append(summaryLines.joinToString("\n"))
                    if (diffPreview.isNotBlank()) {
                        append("\n\n").append(diffPreview)
                    }
                    if (syntaxWarnings.isNotEmpty()) {
                        append("\n\n").append(syntaxWarnings.joinToString("\n\n"))
                    }
                }
            )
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
            arg(argumentsJson, "path", "filePath")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:diff")

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path", "filePath") ?: return ToolResult.Failure("Missing required argument: path")
            val oldText = arg(argumentsJson, "oldText", "old_text") ?: return ToolResult.Failure("Missing required argument: oldText")
            val newText = arg(argumentsJson, "newText", "new_text") ?: return ToolResult.Failure("Missing required argument: newText")
            return ToolResult.Success(DiffEngine.unifiedDiff(path, oldText, newText))
        }
    }

    // ---- RollbackCheckpoint (WS2: atomic shadow checkpoint restore & dry-run preview) ----
    class Rollback(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.rollback"
        override val title = "Rolling back code"
        override val description =
            "Lists shadow checkpoints in `.neuron/checkpoints/`, previews changes (`dryRun=true`), or atomically restores modified/deleted files (and deletes newly created files) without touching git history."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"action":{"type":"string","enum":["rollback","list","preview"],"description":"Operation (default rollback)"},"checkpointId":{"type":"string","description":"Optional turn/checkpoint ID (defaults to latest)"},"paths":{"type":"array","items":{"type":"string"},"description":"Optional subset of relative file paths to restore"},"dryRun":{"type":"boolean","description":"Preview restore actions without writing to disk"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val mgr = env.checkpointManager
                ?: return ToolResult.Failure("Workspace checkpoint manager is unavailable.")
            val convId = env.activeCheckpointContext()?.first ?: env.terminalSessionKey()
                ?: return ToolResult.Failure("No conversation context available for checkpoints.")
            val wsRoot = env.activeWorkspace()?.root
            val action = (arg(argumentsJson, "action") ?: "rollback").lowercase()
            val dryRun = WorkspaceTools.boolArg(argumentsJson, "dryRun", "dry_run") == true
            val checkpointId = arg(argumentsJson, "checkpointId", "turnId", "id")
            val paths = WorkspaceTools.stringList(argumentsJson, "paths").toSet().takeIf { it.isNotEmpty() }

            if (action == "list") {
                val cps = mgr.listCheckpoints(convId, wsRoot)
                if (cps.isEmpty()) {
                    return ToolResult.Success("No shadow checkpoints recorded yet for this session.")
                }
                val fmt = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                val out = buildString {
                    appendLine("Shadow Checkpoints (${cps.size}, newest last):")
                    cps.forEach { cp ->
                        val filesSummary = cp.capturedFiles.values.take(6).joinToString(", ") { it.originalPath }
                        appendLine("- id=${cp.turnId} (${fmt.format(java.util.Date(cp.createdAtMs))}) · ${cp.capturedFiles.size} file(s): $filesSummary")
                    }
                }.trim()
                return ToolResult.Success(out)
            }

            if (action == "preview" || dryRun) {
                val preview = mgr.previewRollback(convId, checkpointId, paths, wsRoot)
                    ?: return ToolResult.Failure("No matching checkpoint found to preview.")
                return ToolResult.Success(preview.summary)
            }

            if (env.activeAgentMode() == com.neuron.ai.core.agent.AgentMode.PLAN) {
                return ToolResult.Denied("Blocked in PLAN mode: code.rollback cannot restore files while planning.")
            }

            val resolvedId = checkpointId ?: mgr.latestCheckpoint(convId, wsRoot)?.turnId
                ?: return ToolResult.Failure("No shadow checkpoints available to roll back.")
            val result = mgr.restore(convId, resolvedId, pathsFilter = paths, workspaceRoot = wsRoot)
                ?: return ToolResult.Failure("Checkpoint '$resolvedId' not found.")
            env.activeWorkspace()?.let { activeWs ->
                runCatching { com.neuron.ai.data.workspace.RepoMapIndexer.refreshIfNeeded(activeWs) }
            }
            return ToolResult.Success(
                buildString {
                    appendLine("Rolled back checkpoint '${result.turnId}' cleanly (${result.totalAffected} file(s) affected):")
                    result.restoredFiles.forEach { appendLine("  ~ Restored $it") }
                    result.deletedNewFiles.forEach { appendLine("  - Removed newly created $it") }
                    if (result.totalAffected == 0) append("  (No matching files changed in checkpoint.)")
                }.trim()
            )
        }
    }

    // ---- RepoMap (WS6: persistent incremental architecture & symbol map) ----
    class RepoMap(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.repo_map"
        override val title = "Indexing repo map"
        override val description =
            "Builds or queries the cached incremental Repo Map (.neuron/repo_map.json): stack, build/test commands, entry points, modules, symbols, and imports."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val timeoutMs = 20_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string","description":"Optional subdirectory filter e.g. app/src"},"refresh":{"type":"boolean","description":"Force full re-index even if mtimes match (default false)"},"maxTokens":{"type":"integer","description":"Target summary token budget (default 1000, range 250..2400)"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val ws = env.activeWorkspace()
                ?: return ToolResult.Failure("No workspace attached to build Repo Map.")
            val subPath = arg(argumentsJson, "path", "dir")
            val forceRefresh = WorkspaceTools.boolArg(argumentsJson, "refresh") == true
            val maxTokens = (WorkspaceTools.intArg(argumentsJson, "maxTokens", "max_tokens") ?: 1000).coerceIn(250, 2400)
            val index = com.neuron.ai.data.workspace.RepoMapIndexer.refreshIfNeeded(ws, forceFull = forceRefresh)
            return ToolResult.Success(
                com.neuron.ai.data.workspace.RepoMapIndexer.renderCompactSummary(
                    index = index,
                    pathFilter = subPath,
                    maxTokens = maxTokens
                )
            )
        }
    }

    // ---- RunBuild / RunTests (via shared terminal + WS4 structured log parser + affected targeting) ----
    class RunBuild(private val env: WorkspaceToolEnv, terminalManager: TerminalManager, permissions: com.neuron.ai.core.permissions.PermissionManager) : Tool {
        private val terminal = TerminalTool(env, terminalManager, permissions)

        override val id = "code.build"
        override val title = "Building project"
        override val description =
            "Detects the project build system, runs the build, parses compiler errors into compact file:line:col diagnostics, and spills large logs to neuron://cache."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 300_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"target":{"type":"string","description":"Optional build target or explicit build command"},"args":{"type":"string","description":"Optional extra build CLI flags"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val workspace = env.activeWorkspace()
                ?: return ToolResult.Failure("No workspace attached to this chat.")
            val target = arg(argumentsJson, "target")
            val extraArgs = arg(argumentsJson, "args")
            val baseCmd = target?.takeIf { it.isNotBlank() } ?: BuildDetector.buildCommand(workspace)
                ?: return ToolResult.Failure(
                    "No recognized build system found (gradle, maven, npm, make, cargo, pip)."
                )
            val command = if (!extraArgs.isNullOrBlank()) "$baseCmd $extraArgs" else baseCmd
            return executeStructuredBuildOrTest(env, terminal, id, command, scopeNote = null)
        }
    }

    class RunTests(private val env: WorkspaceToolEnv, terminalManager: TerminalManager, permissions: com.neuron.ai.core.permissions.PermissionManager) : Tool {
        private val terminal = TerminalTool(env, terminalManager, permissions)

        override val id = "code.test"
        override val title = "Running tests"
        override val description =
            "Runs tests with affected-file targeting (`scope='affected'`, default when files changed) or `'full'` suite, returning structured pass/fail counts, failed assertions, and spillover URI."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 300_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"scope":{"type":"string","enum":["affected","full"],"description":"'affected' targets tests related to modified files (default), 'full' runs the entire suite"},"target":{"type":"string","description":"Optional explicit test filter, file path, or package"},"args":{"type":"string","description":"Optional extra test runner flags"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val workspace = env.activeWorkspace()
                ?: return ToolResult.Failure("No workspace attached to this chat.")
            val scope = arg(argumentsJson, "scope") ?: "affected"
            val explicitTarget = arg(argumentsJson, "target")
            val extraArgs = arg(argumentsJson, "args")

            val convId = env.activeCheckpointContext()?.first ?: env.terminalSessionKey()
            val checkpointPaths = convId?.let { cid ->
                env.checkpointManager?.latestCheckpoint(cid, workspace.root)?.capturedFiles?.values?.map { it.originalPath }
            }.orEmpty()
            val modifiedFiles = com.neuron.ai.core.diagnostics.AffectedTestTargetResolver.resolveModifiedFiles(workspace, checkpointPaths)
            val resolved = com.neuron.ai.core.diagnostics.AffectedTestTargetResolver.resolveTestCommand(
                workspace = workspace,
                scope = scope,
                explicitTarget = explicitTarget,
                modifiedFiles = modifiedFiles
            ) ?: return ToolResult.Failure("No recognized build system with tests found.")

            val command = if (!extraArgs.isNullOrBlank()) "${resolved.command} $extraArgs" else resolved.command
            return executeStructuredBuildOrTest(env, terminal, id, command, scopeNote = resolved.note)
        }
    }

    private suspend fun executeStructuredBuildOrTest(
        env: WorkspaceToolEnv,
        terminal: TerminalTool,
        toolName: String,
        command: String,
        scopeNote: String?
    ): ToolResult {
        val rawResult = terminal.runCommand(command, 300)
        val rawText = when (rawResult) {
            is ToolResult.Denied -> return rawResult
            is ToolResult.TimedOut -> return rawResult
            is ToolResult.Success -> rawResult.output
            is ToolResult.Failure -> rawResult.message
        }
        val firstLine = rawText.lineSequence().firstOrNull().orEmpty()
        val exitCode = Regex("""exit=(-?\d+)""").find(firstLine)?.groupValues?.get(1)?.toIntOrNull()
            ?: if (rawResult is ToolResult.Success) 0 else 1
        val body = rawText.substringAfter('\n', rawText)
        val cleanBody = env.globalSecretsVault?.redact(body) ?: body
        val shouldSpill = cleanBody.length > 3_500 || exitCode != 0
        val convId = env.terminalSessionKey() ?: "active"
        val logUri = if (shouldSpill) {
            env.spilloverStore?.put(
                conversationId = convId,
                callId = "${toolName}_${System.currentTimeMillis()}",
                toolName = toolName,
                rawOutput = cleanBody
            )
        } else null
        val report = com.neuron.ai.core.diagnostics.BuildAndTestOutputParser.parse(
            rawOutput = cleanBody,
            exitCode = exitCode,
            command = command,
            timedOut = false,
            fullLogUri = logUri,
            scopeNote = scopeNote
        )
        val rendered = report.renderCompact()
        return if (exitCode == 0 && report.status == "passed") {
            ToolResult.Success(rendered)
        } else {
            ToolResult.Failure(rendered)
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
            workspace.resolve("pnpm-lock.yaml")?.isFile == true -> "pnpm run build"
            workspace.resolve("bun.lockb")?.isFile == true || workspace.resolve("bun.lock")?.isFile == true -> "bun run build"
            workspace.resolve("package.json")?.isFile == true -> "npm run build"
            workspace.resolve("Cargo.toml")?.isFile == true -> "cargo build"
            workspace.resolve("go.mod")?.isFile == true -> "go build ./..."
            workspace.resolve("Makefile")?.isFile == true -> "make -j2"
            workspace.resolve("requirements.txt")?.isFile == true -> "pip install -r requirements.txt"
            hasPythonFiles(workspace) -> "python3 -m compileall -q ."
            else -> null
        }

    fun testCommand(workspace: com.neuron.ai.data.workspace.WorkspaceContext): String? =
        when {
            workspace.resolve("gradlew")?.isFile == true -> "./gradlew testDebugUnitTest -q"
            workspace.resolve("pom.xml")?.isFile == true -> "mvn -q test"
            workspace.resolve("pnpm-lock.yaml")?.isFile == true -> "pnpm test"
            workspace.resolve("bun.lockb")?.isFile == true || workspace.resolve("bun.lock")?.isFile == true -> "bun test"
            workspace.resolve("package.json")?.isFile == true -> "npm test"
            workspace.resolve("Cargo.toml")?.isFile == true -> "cargo test"
            workspace.resolve("go.mod")?.isFile == true -> "go test ./..."
            workspace.resolve("pytest.ini")?.isFile == true || workspace.resolve("pyproject.toml")?.isFile == true -> "pytest -q"
            workspace.resolve("Makefile")?.isFile == true -> "make test"
            hasPythonTests(workspace) -> "if command -v pytest >/dev/null 2>&1; then pytest -q; else python3 -m unittest discover -q; fi"
            else -> null
        }

    private fun hasPythonFiles(workspace: com.neuron.ai.data.workspace.WorkspaceContext): Boolean =
        workspace.root.walkTopDown().maxDepth(3).any {
            it.isFile && it.extension.equals("py", ignoreCase = true)
        }

    private fun hasPythonTests(workspace: com.neuron.ai.data.workspace.WorkspaceContext): Boolean =
        workspace.root.walkTopDown().maxDepth(4).any {
            it.isFile && it.extension.equals("py", ignoreCase = true) &&
                (it.name.startsWith("test_") || it.name.endsWith("_test.py"))
        }
}
