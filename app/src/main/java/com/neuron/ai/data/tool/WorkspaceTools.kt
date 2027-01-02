package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runtime environment the workspace tools resolve at execution time: the
 * conversation's active workspace, its terminal capability and its terminal
 * session key. Keeps tools stateless and conversation-scoped.
 */
interface WorkspaceToolEnv {
    /** Workspace context of the current conversation, or null when none attached. */
    suspend fun activeWorkspace(): WorkspaceContext?
    /** Resolves workspace or external storage for a path enforcing outside-workspace toggles. */
    suspend fun resolveWorkspaceForPath(
        targetPath: String?,
        isWrite: Boolean = false
    ): Pair<WorkspaceContext?, String?> = activeWorkspace() to null
    /** Whether AI may access files outside a bound workspace (true in No Workspace mode). */
    suspend fun isOutsideWorkspaceAllowed(): Boolean = true
    /** Bound workspace root directory when a workspace is attached, or null in No Workspace mode. */
    suspend fun boundWorkspaceRoot(): java.io.File? = null
    /** Whether AI Terminal access is enabled for the current conversation. */
    suspend fun terminalEnabled(): Boolean
    /** Whether AI Browser access is enabled for the current conversation (Milestone 3). */
    suspend fun browserEnabled(): Boolean = false
    /** Stable session key (conversation id) for terminal session binding. */
    suspend fun terminalSessionKey(): String?
    /** Optional Tier-2 native compiler syntax check when Linux runtime binaries are installed. */
    suspend fun runRuntimeSyntaxCheck(hostFile: java.io.File, workingDir: java.io.File?): String? = null
    /** Optional bounded cache for paging giant spilled tool results (`neuron://cache/...`). */
    val spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? get() = null
    /** Optional per-turn checkpoint manager for atomic workspace rollback. */
    val checkpointManager: com.neuron.ai.data.workspace.WorkspaceCheckpointManager? get() = null
    /** Optional encrypted Global Secrets Vault for blind injection and redaction. */
    val globalSecretsVault: com.neuron.ai.core.security.GlobalSecretsVault? get() = null
    /** Current conversation + turn identifier for checkpoint tagging. */
    suspend fun activeCheckpointContext(): Pair<String, String>? = null
    /** Active operating mode (PLAN disables mutations and enforces read-only shell guard). */
    fun activeAgentMode(): com.neuron.ai.core.agent.AgentMode = com.neuron.ai.core.agent.AgentMode.ACT
    /** Records that a file path was read or written during the current session. */
    fun recordFileRead(path: String) {}
    /** Returns true if this normalized path was already read or written in the current session. */
    fun wasFileRead(path: String): Boolean = false
    /** Optional Android application context for resolving Termux/LSP runtime binaries. */
    val appContext: android.content.Context? get() = null
    /** Active project ID when the current conversation is inside a Project (null outside). */
    suspend fun activeProjectId(): String? = null
}

/**
 * Milestone 2 filesystem tools. Every tool validates arguments, resolves the
 * workspace, canonicalizes the path and stays inside the workspace boundary
 * before touching the filesystem. Errors are ToolResult values.
 */
object WorkspaceTools {

    internal val json = Json { ignoreUnknownKeys = true }

    internal fun arg(args: String, key: String): String? = runCatching {
        json.parseToJsonElement(args).jsonObject[key]?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    internal fun firstArg(args: String, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { arg(args, it) }

    internal fun intArg(args: String, vararg keys: String): Int? = runCatching {
        val obj = json.parseToJsonElement(args).jsonObject
        keys.firstNotNullOfOrNull { k ->
            obj[k]?.jsonPrimitive?.contentOrNull?.trim()?.toIntOrNull()
        }
    }.getOrNull()

    internal fun boolArg(args: String, vararg keys: String): Boolean? = runCatching {
        val obj = json.parseToJsonElement(args).jsonObject
        keys.firstNotNullOfOrNull { k ->
            obj[k]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.let { raw ->
                when (raw) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> null
                }
            }
        }
    }.getOrNull()

    internal fun opt(args: String, key: String): String? =
        arg(args, key)?.takeIf { it.isNotBlank() }

    internal fun stringList(args: String, key: String): List<String> = runCatching {
        val element = json.parseToJsonElement(args).jsonObject[key]
        element?.let { el ->
            (el as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { item ->
                    runCatching { item.jsonPrimitive.contentOrNull }.getOrNull()
                }
        }
    }.getOrNull() ?: emptyList()

    internal fun canonicalPathArg(ws: WorkspaceContext, rawPath: String): String {
        val trim = rawPath.trim()
        if (trim.isEmpty()) return trim
        val extRoot = if (ws.workspace.id == "device") ws.root else null
        val publicFixed = if (!trim.startsWith("/") && !trim.startsWith("~/") &&
            com.neuron.ai.data.workspace.StoragePathResolver.isPublicShortcut(trim) &&
            ws.resolve(trim) == null
        ) {
            com.neuron.ai.data.workspace.StoragePathResolver.normalizePublicShortcut(trim)
        } else trim
        return com.neuron.ai.data.workspace.StoragePathResolver.normalizeAbsoluteAlias(publicFixed, extRoot)
            ?: publicFixed
    }

    internal fun canonicalTrackingKey(ws: WorkspaceContext, path: String): String {
        val norm = canonicalPathArg(ws, path)
        return ws.resolve(norm)?.canonicalPath ?: norm.replace('\\', '/')
    }

    // helper used by all tools
    internal suspend fun withWorkspace(
        env: WorkspaceToolEnv,
        targetPath: String? = null,
        isWrite: Boolean = false,
        block: suspend (WorkspaceContext) -> ToolResult
    ): ToolResult {
        val (workspace, error) = env.resolveWorkspaceForPath(targetPath, isWrite)
        if (error != null) return ToolResult.Failure(error)
        val resolved = workspace ?: env.activeWorkspace()
            ?: return ToolResult.Failure(
                "No file access. Ask the user to grant \"All files access\" in " +
                    "Neuron AI → Settings → Storage Access, or pick App Workspace."
            )
        return block(resolved)
    }

    // ---- ListDirectory -----------------------------------------------------------------
    class ListDir(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.list"
        override val title = "Listing directory"
        override val description =
            "Lists entries of a folder on the device (default: the storage root). " +
                "Relative paths such as \"Download\" or absolute \"/storage/emulated/0/Download\" both work."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = opt(argumentsJson, "path") ?: "."
            return withWorkspace(env, targetPath = if (path == ".") null else path, isWrite = false) { ws ->
                val resolvedArg = canonicalPathArg(ws, path)
                val entries = ws.list(resolvedArg)
                    ?: return@withWorkspace ToolResult.Failure("Directory not found: $path (resolved=${ws.resolve(resolvedArg)?.path ?: "outside root"})")
                if (entries.isEmpty()) {
                    ToolResult.Success("(empty)")
                } else {
                    ToolResult.Success(
                        entries.take(200).joinToString("\n") {
                            (if (it.isDirectory) "📁 " else "📄 ") + it.relativePath +
                                (it.sizeBytes?.let { s -> " (${s}B)" } ?: "")
                        } + if (entries.size > 200) "\n… and ${entries.size - 200} more" else ""
                    )
                }
            }
        }
    }

    // ---- ReadFile ------------------------------------------------------------------------
    class ReadFile(
        private val env: WorkspaceToolEnv,
        override val id: String = "fs.readfile"
    ) : Tool {
        override val title = "Reading file"
        override val description =
            "Reads a text file from device storage, /workspace, or a `neuron://cache/...` spilled output URI. " +
                "Supports optional 1-based `start_line` and `end_line` for paging large files or cached tool results."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"start_line":{"type":"integer"},"end_line":{"type":"integer"},"numbered":{"type":"boolean"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = firstArg(argumentsJson, "path", "file", "filePath")
                ?: return ToolResult.Failure("Missing required argument: path")
            val offset = intArg(argumentsJson, "offset")
            val limit = intArg(argumentsJson, "limit")
            val startLine = intArg(argumentsJson, "start_line", "startLine") ?: offset
            val endLine = intArg(argumentsJson, "end_line", "endLine")
                ?: if (limit != null) ((startLine ?: 1) + limit.coerceAtLeast(1) - 1) else null
            val numbered = boolArg(argumentsJson, "numbered") == true

            if (com.neuron.ai.context.compression.SpilloverResultStore.isCacheUri(path)) {
                val store = env.spilloverStore
                    ?: return ToolResult.Failure("Cached tool output store unavailable for $path")
                val safeStart = (startLine ?: 1).coerceAtLeast(1)
                val page = store.readPage(path, startLine = safeStart, endLine = endLine)
                    ?: return ToolResult.Failure(
                        "Cached output expired or missing ($path). Do not repeat side-effecting actions unnecessarily; summarize from earlier context."
                    )
                com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordSpilloverPageRead(
                    uri = page.uri,
                    startLine = page.startLine,
                    endLine = page.endLine
                )
                return ToolResult.Success(page.render())
            }

            return withWorkspace(env, targetPath = path, isWrite = false) { ws ->
                val resolvedArg = canonicalPathArg(ws, path)
                val content = ws.readText(resolvedArg)
                    ?: return@withWorkspace ToolResult.Failure("File not found or unreadable: $path")
                env.recordFileRead(canonicalTrackingKey(ws, resolvedArg))
                if (numbered || startLine != null || endLine != null) {
                    val lines = content.lines()
                    val total = lines.size.coerceAtLeast(1)
                    val s = (startLine ?: 1).coerceIn(1, total)
                    val e = (endLine ?: (s + 249).coerceAtMost(total)).coerceIn(s, total)
                    val slice = if (lines.isEmpty()) {
                        ""
                    } else if (numbered) {
                        (s..e).joinToString("\n") { ln -> "$ln: ${lines[ln - 1]}" }
                    } else {
                        lines.subList(s - 1, e).joinToString("\n")
                    }
                    ToolResult.Success("[File $path · lines $s-$e of ${lines.size}]\n$slice")
                } else {
                    ToolResult.Success(content)
                }
            }
        }
    }

    /**
     * Runs Tier-1 (< 2 ms polyglot static check) and optional Tier-2 (native PRoot compiler check)
     * immediately after any file write/edit tool succeeds. Returns an empty string when clean.
     */
    internal suspend fun buildWriteSyntaxSuffix(
        env: WorkspaceToolEnv,
        ws: WorkspaceContext,
        path: String,
        content: String
    ): String {
        val staticIssues = com.neuron.ai.core.editor.UniversalCodeSyntaxChecker
            .analyzeFile(path, content)
            .filter { it.severity == "ERROR" }
        val runtimeErr = runCatching {
            val hostFile = ws.resolve(path)
            if (hostFile != null) env.runRuntimeSyntaxCheck(hostFile, ws.root) else null
        }.getOrNull()

        if (staticIssues.isEmpty() && runtimeErr.isNullOrBlank()) return ""
        return buildString {
            append("\n\n[Auto Syntax Check: SYNTAX ERROR(S) detected in $path — fix before finishing]")
            staticIssues.take(6).forEach { d ->
                append("\n- Line ${d.lineNumber}: ${d.message}")
            }
            if (!runtimeErr.isNullOrBlank()) {
                append("\n- Runtime check: ${runtimeErr.replace('\n', ' ').take(400)}")
            }
        }
    }

    // ---- WriteFile -------------------------------------------------------------------------
    class WriteFile(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.writefile"
        override val title = "Writing file"
        override val description =
            "Creates a new text file or replaces a previously read file in device storage. " +
                "For editing existing source files, prefer surgical code.edit or code.patch instead of rewriting the whole file."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"},"overwrite":{"type":"boolean","description":"Set true to intentionally replace an existing large file"},"validateSyntax":{"type":"boolean","description":"Validate syntax before writing (default true)"},"format":{"type":"boolean","description":"Auto-format after writing (default true)"}},"required":["path","content"]}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> =
            arg(argumentsJson, "path")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = firstArg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required argument: path")
            val content = arg(argumentsJson, "content")
                ?: return ToolResult.Failure("Missing required argument: content")
            val forceOverwrite = boolArg(argumentsJson, "overwrite", "force") == true
            val validateSyntax = boolArg(argumentsJson, "validateSyntax") != false
            val doFormat = boolArg(argumentsJson, "format") != false
            return withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                val resolvedArg = canonicalPathArg(ws, path)
                val resolvedTarget = ws.resolve(resolvedArg)
                val existedBefore = resolvedTarget?.exists() == true
                val trackKey = canonicalTrackingKey(ws, resolvedArg)
                val existing = if (existedBefore) ws.readText(resolvedArg, maxBytes = 2_000_000) else null
                if (existedBefore && !forceOverwrite) {
                    val existingLines = if (existing.isNullOrEmpty()) 0 else existing.count { it == '\n' } + 1
                    if (existing != null && (existingLines > 60 || existing.length > 2_500) && !env.wasFileRead(trackKey)) {
                        com.neuron.ai.core.diagnostics.CodingEngineTelemetry.recordBlindOverwriteBlocked(resolvedArg)
                        return@withWorkspace ToolResult.Failure(
                            "Refusing blind overwrite of existing file $path ($existingLines lines, ${existing.length} chars) " +
                                "before reading it. Read it with code.read / fs.read first and use code.edit or code.patch " +
                                "for surgical changes (or pass \"overwrite\": true if full replacement is intentional)."
                        )
                    }
                }
                val preCheck = PreSaveSyntaxGuard.validateBeforeSave(env, ws, resolvedArg, content, existing, validateSyntax)
                if (preCheck is PreSaveSyntaxGuard.ValidationResult.Invalid) {
                    return@withWorkspace ToolResult.Failure(preCheck.errorSummary)
                }
                if (resolvedTarget != null) {
                    env.activeCheckpointContext()?.let { (convId, turnId) ->
                        env.checkpointManager?.captureBeforeMutation(convId, turnId, resolvedArg, resolvedTarget, ws.root)
                    }
                }
                if (ws.writeText(resolvedArg, content)) {
                    env.recordFileRead(trackKey)
                    val fmtRes = PostEditFormatter.formatAfterSave(ws, resolvedArg, doFormat)
                    runCatching { com.neuron.ai.data.workspace.RepoMapIndexer.notifyFileMutated(ws, resolvedArg) }
                    val verb = if (existedBefore) "Edited" else "Created"
                    val writtenPath = resolvedTarget?.canonicalPath ?: resolvedArg
                    val fmtNote = fmtRes.formatterUsed?.let { " [formatted: $it]" }.orEmpty()
                    ToolResult.Success("$verb: $writtenPath (${content.length} chars)$fmtNote")
                } else {
                    ToolResult.Failure("Could not write: $path")
                }
            }
        }
    }

    // ---- CreateDirectory ----------------------------------------------------------------------
    class MakeDir(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.mkdir"
        override val title = "Creating directory"
        override val description = "Creates a directory (and parents) inside the workspace."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path")
                ?: return ToolResult.Failure("Missing required argument: path")
            return withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                val resolvedPath = canonicalPathArg(ws, path)
                if (ws.mkdirs(resolvedPath)) ToolResult.Success("Created directory: ${ws.resolve(resolvedPath)?.canonicalPath ?: resolvedPath}")
                else ToolResult.Failure("Could not create directory: $path")
            }
        }
    }

    // ---- RenameFile -----------------------------------------------------------------------------
    class Rename(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.rename"
        override val title = "Renaming"
        override val description = "Renames a file or directory within its parent folder."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"newName":{"type":"string"}},"required":["path","newName"]}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> =
            arg(argumentsJson, "path")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path")
                ?: return ToolResult.Failure("Missing required argument: path")
            val newName = arg(argumentsJson, "newName")
                ?: return ToolResult.Failure("Missing required argument: newName")
            return withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                val resolvedPath = canonicalPathArg(ws, path)
                ws.resolve(resolvedPath)?.let { target ->
                    env.activeCheckpointContext()?.let { (convId, turnId) ->
                        env.checkpointManager?.captureBeforeMutation(convId, turnId, resolvedPath, target, ws.root)
                    }
                }
                if (ws.rename(resolvedPath, newName)) ToolResult.Success("Renamed $resolvedPath → $newName")
                else ToolResult.Failure("Could not rename $path to $newName")
            }
        }
    }

    // ---- MoveFile / CopyFile ----------------------------------------------------------------------
    class Move(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.move"
        override val title = "Moving file"
        override val description = "Moves a file into another workspace directory."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"from":{"type":"string"},"toDir":{"type":"string"}},"required":["from","toDir"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val from = arg(argumentsJson, "from")
                ?: return ToolResult.Failure("Missing required argument: from")
            val toDir = arg(argumentsJson, "toDir")
                ?: return ToolResult.Failure("Missing required argument: toDir")
            val (fromWs, fromErr) = env.resolveWorkspaceForPath(from, isWrite = true)
            if (fromErr != null) return ToolResult.Failure(fromErr)
            val (toWs, toErr) = env.resolveWorkspaceForPath(toDir, isWrite = true)
            if (toErr != null) return ToolResult.Failure(toErr)
            val wsFrom = fromWs ?: env.activeWorkspace()
                ?: return ToolResult.Failure("No file access available.")
            val wsTo = toWs ?: wsFrom
            return if (wsFrom == wsTo) {
                val rFrom = canonicalPathArg(wsFrom, from)
                val rToDir = canonicalPathArg(wsTo, toDir)
                if (wsFrom.move(rFrom, rToDir)) ToolResult.Success("Moved $rFrom → $rToDir/")
                else ToolResult.Failure("Could not move $from to $toDir")
            } else {
                val rFrom = canonicalPathArg(wsFrom, from)
                val rToDir = canonicalPathArg(wsTo, toDir)
                val src = wsFrom.resolve(rFrom) ?: return ToolResult.Failure("Source not found: $from")
                val dstDir = wsTo.resolve(rToDir) ?: return ToolResult.Failure("Destination folder not found: $toDir")
                if (!dstDir.isDirectory) return ToolResult.Failure("Destination is not a directory: $toDir")
                val dst = java.io.File(dstDir, src.name)
                if (runCatching { src.renameTo(dst) }.getOrDefault(false) || runCatching { src.copyRecursively(dst, overwrite = true); src.deleteRecursively() }.getOrDefault(false)) {
                    ToolResult.Success("Moved $from → $toDir/")
                } else {
                    ToolResult.Failure("Could not move $from to $toDir")
                }
            }
        }
    }

    class Copy(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.copy"
        override val title = "Copying file"
        override val description = "Copies a file into another workspace directory."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"from":{"type":"string"},"toDir":{"type":"string"}},"required":["from","toDir"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val from = arg(argumentsJson, "from")
                ?: return ToolResult.Failure("Missing required argument: from")
            val toDir = arg(argumentsJson, "toDir")
                ?: return ToolResult.Failure("Missing required argument: toDir")
            val (fromWs, fromErr) = env.resolveWorkspaceForPath(from, isWrite = false)
            if (fromErr != null) return ToolResult.Failure(fromErr)
            val (toWs, toErr) = env.resolveWorkspaceForPath(toDir, isWrite = true)
            if (toErr != null) return ToolResult.Failure(toErr)
            val wsFrom = fromWs ?: env.activeWorkspace()
                ?: return ToolResult.Failure("No file access available.")
            val wsTo = toWs ?: wsFrom
            return if (wsFrom == wsTo) {
                val rFrom = canonicalPathArg(wsFrom, from)
                val rToDir = canonicalPathArg(wsTo, toDir)
                if (wsFrom.copy(rFrom, rToDir)) ToolResult.Success("Copied $rFrom → $rToDir/")
                else ToolResult.Failure("Could not copy $from to $toDir")
            } else {
                val rFrom = canonicalPathArg(wsFrom, from)
                val rToDir = canonicalPathArg(wsTo, toDir)
                val src = wsFrom.resolve(rFrom) ?: return ToolResult.Failure("Source not found: $from")
                val dstDir = wsTo.resolve(rToDir) ?: return ToolResult.Failure("Destination folder not found: $toDir")
                if (!dstDir.isDirectory) return ToolResult.Failure("Destination is not a directory: $toDir")
                val dst = java.io.File(dstDir, src.name)
                if (runCatching { src.copyRecursively(dst, overwrite = true) }.getOrDefault(false)) {
                    ToolResult.Success("Copied $from → $toDir/")
                } else {
                    ToolResult.Failure("Could not copy $from to $toDir")
                }
            }
        }
    }

    // ---- DeleteFile ---------------------------------------------------------------------------------
    class Delete(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.delete"
        override val title = "Deleting"
        override val description = "Deletes a file or directory from the workspace. Always asks for confirmation."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_DELETE)
        override val riskLevel = RiskLevel.DESTRUCTIVE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""

        override fun resourceLockKeys(argumentsJson: String): Set<String> =
            arg(argumentsJson, "path")?.trim()?.lowercase()?.let { setOf("file:$it") }
                ?: setOf("file:mutation")

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path")
                ?: return ToolResult.Failure("Missing required argument: path")
            return withWorkspace(env, targetPath = path, isWrite = true) { ws ->
                val resolvedPath = canonicalPathArg(ws, path)
                ws.resolve(resolvedPath)?.let { target ->
                    env.activeCheckpointContext()?.let { (convId, turnId) ->
                        env.checkpointManager?.captureBeforeMutation(convId, turnId, resolvedPath, target, ws.root)
                    }
                }
                if (ws.delete(resolvedPath)) ToolResult.Success("Deleted: $resolvedPath")
                else ToolResult.Failure("Could not delete: $path")
            }
        }
    }

    // ---- SearchFiles ---------------------------------------------------------------------------------
    class Search(
        private val env: WorkspaceToolEnv,
        override val id: String = "fs.searchfiles"
    ) : Tool {
        override val title = "Searching files"
        override val description =
            "Searches workspace file names and contents. Optional extensions filter like [\"kt\",\"java\"]."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val timeoutMs = 30_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"query":{"type":"string"},"extensions":{"type":"array","items":{"type":"string"}}},"required":["query"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult = withWorkspace(env) { ws ->
            val query = arg(argumentsJson, "query")
                ?: return@withWorkspace ToolResult.Failure("Missing required argument: query")
            val extensions = stringList(argumentsJson, "extensions")

            val hits = ws.search(query, extensions)
            if (hits.isEmpty()) {
                ToolResult.Success("No matches for \"$query\".")
            } else {
                ToolResult.Success(
                    hits.joinToString("\n") {
                        (if (it.kind == WorkspaceContext.SearchHit.Kind.NAME) "name: " else "content: ") + it.relativePath
                    }
                )
            }
        }
    }

    // ---- GetFileMetadata ---------------------------------------------------------------------------------
    class Metadata(private val env: WorkspaceToolEnv) : Tool {
        override val id = "fs.metadata"
        override val title = "Inspecting file"
        override val description = "Returns size, type and modification info of a workspace path."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path")
                ?: return ToolResult.Failure("Missing required argument: path")
            return withWorkspace(env, targetPath = path, isWrite = false) { ws ->
                val resolvedPath = canonicalPathArg(ws, path)
                val meta = ws.metadata(resolvedPath)
                    ?: return@withWorkspace ToolResult.Failure("Path not found: $path")
                ToolResult.Success(
                    "${meta.relativePath}: " +
                        (if (meta.isDirectory) "directory" else "file") +
                        (meta.sizeBytes?.let { ", ${it}B" } ?: "") +
                        ", modified ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(meta.lastModifiedEpochMs))}" +
                        (if (!meta.canWrite) ", read-only" else "")
                )
            }
        }
    }
}
