package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.AgentMode
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.editor.UniversalCodeSyntaxChecker
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.terminal.LspAcquireOutcome
import com.neuron.ai.data.terminal.LspClientManager
import com.neuron.ai.data.terminal.LspDiagnosticItem
import com.neuron.ai.data.terminal.LspLocationItem
import com.neuron.ai.data.terminal.LspTextEditItem
import com.neuron.ai.data.workspace.RepoMapIndexer
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Pure-JVM helpers for symbol extraction, LSP text-edit application, and graceful
 * fallback when language server binaries are absent on Android/Termux.
 */
object LspFallbackEngine {

    private val IGNORED_DIRS = setOf(".git", ".neuron", "build", ".gradle", "node_modules", "__pycache__", ".venv", "dist", "target")
    private val SOURCE_EXTS = setOf("kt", "kts", "java", "py", "ts", "tsx", "js", "jsx", "mjs", "cjs", "rs", "go", "c", "cpp", "h", "hpp")

    /**
     * Extracts the identifier under 1-based `(line, character)` from [content].
     */
    fun extractSymbolAt(content: String, lineOneBased: Int, charOneBased: Int): String? {
        val lines = content.lines()
        val lineIdx = (lineOneBased - 1).coerceIn(0, (lines.size - 1).coerceAtLeast(0))
        val lineText = lines.getOrNull(lineIdx) ?: return null
        if (lineText.isEmpty()) return null
        val col = (charOneBased - 1).coerceIn(0, (lineText.length - 1).coerceAtLeast(0))

        fun isIdentChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'

        var anchor = col
        if (!isIdentChar(lineText[anchor])) {
            if (anchor > 0 && isIdentChar(lineText[anchor - 1])) {
                anchor -= 1
            } else if (anchor + 1 < lineText.length && isIdentChar(lineText[anchor + 1])) {
                anchor += 1
            } else {
                return null
            }
        }
        var start = anchor
        while (start > 0 && isIdentChar(lineText[start - 1])) start--
        var end = anchor + 1
        while (end < lineText.length && isIdentChar(lineText[end])) end++
        val token = lineText.substring(start, end)
        return token.takeIf { it.isNotBlank() && !it.first().isDigit() }
    }

    /**
     * Fallback workspace search for definitions matching [symbol].
     */
    fun findFallbackDefinitions(wsRoot: File, symbol: String, maxResults: Int = 20): List<LspLocationItem> {
        if (symbol.isBlank()) return emptyList()
        val escaped = Regex.escape(symbol)
        val defPattern = Regex(
            """^\s*(?:public|private|protected|internal|open|abstract|override|suspend|inline|export|async|static|const)?\s*""" +
                """(?:fun|class|interface|object|enum\s+class|data\s+class|sealed\s+class|def|function|const|let|var|type|interface|struct|enum|fn|func)\s+""" +
                """(?:<[^>]+>\s*)?$escaped\b"""
        )
        val results = mutableListOf<LspLocationItem>()
        walkSourceFiles(wsRoot, maxFiles = 250).forEach { file ->
            if (results.size >= maxResults) return results
            val rel = relativePath(wsRoot, file)
            val lines = runCatching { file.readLines() }.getOrElse { return@forEach }
            lines.forEachIndexed { idx, lineText ->
                if (defPattern.containsMatchIn(lineText)) {
                    val col = lineText.indexOf(symbol).coerceAtLeast(0) + 1
                    results += LspLocationItem(rel, idx + 1, col)
                    if (results.size >= maxResults) return results
                }
            }
        }
        return results
    }

    /**
     * Fallback whole-word identifier search across workspace source files.
     */
    fun findFallbackReferences(wsRoot: File, symbol: String, maxResults: Int = 60): List<Pair<LspLocationItem, String>> {
        if (symbol.isBlank()) return emptyList()
        val wordPattern = Regex("""\b${Regex.escape(symbol)}\b""")
        val results = mutableListOf<Pair<LspLocationItem, String>>()
        walkSourceFiles(wsRoot, maxFiles = 250).forEach { file ->
            if (results.size >= maxResults) return results
            val rel = relativePath(wsRoot, file)
            val lines = runCatching { file.readLines() }.getOrElse { return@forEach }
            lines.forEachIndexed { idx, lineText ->
                val m = wordPattern.find(lineText)
                if (m != null) {
                    results += LspLocationItem(rel, idx + 1, m.range.first + 1) to lineText.trim().take(120)
                    if (results.size >= maxResults) return results
                }
            }
        }
        return results
    }

    /**
     * Applies LSP 0-based `TextEdit` ranges cleanly in reverse document order so offsets stay valid.
     */
    fun applyLspEdits(original: String, edits: List<LspTextEditItem>): String {
        if (edits.isEmpty()) return original
        val lineStarts = mutableListOf(0)
        original.forEachIndexed { idx, c ->
            if (c == '\n') lineStarts += idx + 1
        }
        fun offsetOf(lineZero: Int, charZero: Int): Int {
            val l = lineZero.coerceIn(0, (lineStarts.size - 1).coerceAtLeast(0))
            val start = lineStarts[l]
            val lineEnd = if (l + 1 < lineStarts.size) lineStarts[l + 1] - 1 else original.length
            return (start + charZero.coerceAtLeast(0)).coerceIn(start, lineEnd)
        }
        val sorted = edits.sortedWith(
            compareByDescending<LspTextEditItem> { it.startLine }.thenByDescending { it.startChar }
        )
        val sb = StringBuilder(original)
        for (e in sorted) {
            val startOff = offsetOf(e.startLine, e.startChar)
            val endOff = offsetOf(e.endLine, e.endChar).coerceAtLeast(startOff)
            sb.replace(startOff, endOff, e.newText)
        }
        return sb.toString()
    }

    fun walkSourceFiles(wsRoot: File, maxFiles: Int = 200): List<File> {
        val out = mutableListOf<File>()
        if (!wsRoot.isDirectory) return out
        fun visit(dir: File) {
            if (out.size >= maxFiles) return
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (c in children) {
                if (out.size >= maxFiles) return
                if (c.isDirectory) {
                    if (c.name !in IGNORED_DIRS && !c.name.startsWith(".")) visit(c)
                } else if (c.isFile && c.length() <= 512_000L && c.extension.lowercase() in SOURCE_EXTS) {
                    out += c
                }
            }
        }
        visit(wsRoot)
        return out
    }

    fun relativePath(wsRoot: File, file: File): String {
        val wsPath = runCatching { wsRoot.canonicalPath }.getOrDefault(wsRoot.absolutePath)
        val fPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return if (fPath.startsWith("$wsPath${File.separator}")) {
            fPath.removePrefix("$wsPath${File.separator}").replace('\\', '/')
        } else {
            fPath
        }
    }
}

/**
 * WS5 Semantic Language Server Tools:
 * - `code.diagnostics`
 * - `code.definition`
 * - `code.references`
 * - `code.rename`
 */
object CodingLspTools {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun all(env: WorkspaceToolEnv): List<Tool> = listOf(
        Diagnostics(env),
        Definition(env),
        References(env),
        Rename(env)
    )

    private fun arg(args: String, vararg keys: String): String? = runCatching {
        val obj = json.parseToJsonElement(args).jsonObject
        keys.firstNotNullOfOrNull { k -> (obj[k] as? JsonPrimitive)?.contentOrNull?.trim() }
    }.getOrNull()

    private fun intArg(args: String, vararg keys: String): Int? = runCatching {
        val obj = json.parseToJsonElement(args).jsonObject
        keys.firstNotNullOfOrNull { k -> (obj[k] as? JsonPrimitive)?.intOrNull }
    }.getOrNull()

    private suspend fun resolveReadableTarget(
        env: WorkspaceToolEnv,
        rawPath: String
    ): Triple<WorkspaceContext, File, String>? {
        val (ws, err) = env.resolveWorkspaceForPath(rawPath, isWrite = false)
        if (err != null || ws == null) return null
        val file = ws.resolve(rawPath) ?: return null
        if (!file.isFile) return null
        val content = ws.readText(rawPath, maxBytes = 2_000_000) ?: return null
        return Triple(ws, file, content)
    }

    class Diagnostics(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.diagnostics"
        override val title = "Checking diagnostics"
        override val description =
            "Runs semantic compiler/LSP diagnostics on a file or workspace sample. " +
                "Uses the active Termux language server when installed and gracefully falls back to static + runtime syntax checking."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string","description":"Optional workspace-relative file path; omit to check workspace source files"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val pathArg = arg(argumentsJson, "path", "filePath", "file")?.takeIf { it.isNotBlank() }
            if (pathArg != null) {
                val (ws, err) = env.resolveWorkspaceForPath(pathArg, isWrite = false)
                if (err != null) return ToolResult.Failure(err)
                ws ?: return ToolResult.Failure("No workspace open.")
                val file = ws.resolve(pathArg) ?: return ToolResult.Failure("Invalid path: $pathArg")
                if (!file.isFile) return ToolResult.Failure("File not found: $pathArg")
                val text = ws.readText(pathArg, maxBytes = 2_000_000) ?: return ToolResult.Failure("Cannot read: $pathArg")
                return inspectSingleFile(ws, file, pathArg, text)
            }

            val ws = env.activeWorkspace() ?: return ToolResult.Failure("No workspace open.")
            val sampleFiles = LspFallbackEngine.walkSourceFiles(ws.root, maxFiles = 30)
            if (sampleFiles.isEmpty()) {
                return ToolResult.Success("No source files found in workspace.")
            }
            val findings = mutableListOf<String>()
            var checked = 0
            for (f in sampleFiles) {
                checked++
                val rel = LspFallbackEngine.relativePath(ws.root, f)
                val content = runCatching { f.readText() }.getOrNull() ?: continue
                val issues = UniversalCodeSyntaxChecker.analyzeFile(rel, content)
                    .filter { it.severity == "ERROR" || it.severity == "WARNING" }
                if (issues.isNotEmpty()) {
                    findings += "$rel (${issues.size} issue(s)):"
                    issues.take(5).forEach { d -> findings += "  Line ${d.lineNumber} [${d.severity}]: ${d.message}" }
                }
            }
            return if (findings.isEmpty()) {
                ToolResult.Success("Diagnostics PASS: $checked workspace source file(s) checked with 0 errors/warnings.")
            } else {
                ToolResult.Success("Workspace diagnostics ($checked files checked):\n" + findings.joinToString("\n"))
            }
        }

        private suspend fun inspectSingleFile(
            ws: WorkspaceContext,
            file: File,
            relPath: String,
            text: String
        ): ToolResult {
            val lang = LspClientManager.detectLanguage(relPath)
            var lspNote: String? = null
            val lspDiags = mutableListOf<LspDiagnosticItem>()

            if (lang != null) {
                when (val acquired = LspClientManager.acquireSession(env.appContext, ws.root, lang)) {
                    is LspAcquireOutcome.Ready -> {
                        val items = acquired.session.requestDiagnostics(file, text, waitMs = 1_800L)
                        lspDiags += items
                        lspNote = "LSP (${acquired.session.binaryName})"
                    }
                    is LspAcquireOutcome.Unavailable -> {
                        lspNote = "Fallback check (${acquired.reason}${if (acquired.installHint.isNotBlank()) " — install: ${acquired.installHint}" else ""})"
                    }
                }
            }

            if (lspDiags.isNotEmpty()) {
                val lines = lspDiags.take(40).map { d ->
                    "- ${relPath}:${d.line}:${d.character} [${d.severityLabel}] ${d.message}" +
                        (d.code?.let { " ($it)" } ?: "")
                }
                return ToolResult.Success(
                    "${lspNote ?: "LSP"} diagnostics for $relPath (${lspDiags.size} item(s)):\n" +
                        lines.joinToString("\n")
                )
            }

            val staticIssues = UniversalCodeSyntaxChecker.analyzeFile(relPath, text)
            val runtimeErr = env.runRuntimeSyntaxCheck(file, ws.root)
            return if (staticIssues.isEmpty() && runtimeErr.isNullOrBlank()) {
                ToolResult.Success("${lspNote ?: "Static/runtime check"}: 0 diagnostics in $relPath.")
            } else {
                ToolResult.Success(
                    buildString {
                        appendLine("${lspNote ?: "Static/runtime check"} diagnostics for $relPath:")
                        staticIssues.take(25).forEach { d ->
                            appendLine("- Line ${d.lineNumber} [${d.severity}]: ${d.message}")
                        }
                        if (!runtimeErr.isNullOrBlank()) {
                            appendLine("- Runtime compiler: ${runtimeErr.trim().take(500)}")
                        }
                    }.trim()
                )
            }
        }
    }

    class Definition(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.definition"
        override val title = "Finding definition"
        override val description =
            "Resolves symbol definition location for (path, line, character). " +
                "Uses LSP textDocument/definition when available and falls back to workspace symbol declaration scan."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"line":{"type":"integer","description":"1-based line number"},"character":{"type":"integer","description":"1-based column number"}},"required":["path","line","character"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val rawPath = arg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required parameter: path")
            val line = intArg(argumentsJson, "line") ?: return ToolResult.Failure("Missing required parameter: line")
            val ch = intArg(argumentsJson, "character", "column", "col") ?: 1

            val target = resolveReadableTarget(env, rawPath)
                ?: return ToolResult.Failure("Cannot read file: $rawPath")
            val (ws, file, content) = target
            val lang = LspClientManager.detectLanguage(rawPath)
            var fallbackReason = ""

            if (lang != null) {
                when (val acquired = LspClientManager.acquireSession(env.appContext, ws.root, lang)) {
                    is LspAcquireOutcome.Ready -> {
                        val locs = acquired.session.definition(file, content, line - 1, ch - 1)
                        if (locs.isNotEmpty()) {
                            return ToolResult.Success(
                                "Definition(s) via LSP (${acquired.session.binaryName}):\n" +
                                    locs.joinToString("\n") { "- ${it.path}:${it.line}:${it.character}" }
                            )
                        }
                        fallbackReason = "LSP (${acquired.session.binaryName}) returned no symbol definition at $rawPath:$line:$ch"
                    }
                    is LspAcquireOutcome.Unavailable -> {
                        fallbackReason = "LSP unavailable (${acquired.reason})"
                    }
                }
            }

            val symbol = LspFallbackEngine.extractSymbolAt(content, line, ch)
                ?: return ToolResult.Failure("No identifier found at $rawPath:$line:$ch${if (fallbackReason.isNotBlank()) " ($fallbackReason)" else ""}")
            val defs = LspFallbackEngine.findFallbackDefinitions(ws.root, symbol)
            return if (defs.isNotEmpty()) {
                ToolResult.Success(
                    "Definition candidates for '$symbol' [fallback symbol scan${if (fallbackReason.isNotBlank()) "; $fallbackReason" else ""}]:\n" +
                        defs.joinToString("\n") { "- ${it.path}:${it.line}:${it.character}" }
                )
            } else {
                ToolResult.Success("No definition found for '$symbol' in workspace${if (fallbackReason.isNotBlank()) " ($fallbackReason)" else ""}.")
            }
        }
    }

    class References(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.references"
        override val title = "Finding references"
        override val description =
            "Finds references to the symbol at (path, line, character) across the workspace."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"line":{"type":"integer","description":"1-based line number"},"character":{"type":"integer","description":"1-based column number"}},"required":["path","line","character"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val rawPath = arg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required parameter: path")
            val line = intArg(argumentsJson, "line") ?: return ToolResult.Failure("Missing required parameter: line")
            val ch = intArg(argumentsJson, "character", "column", "col") ?: 1

            val target = resolveReadableTarget(env, rawPath)
                ?: return ToolResult.Failure("Cannot read file: $rawPath")
            val (ws, file, content) = target
            val lang = LspClientManager.detectLanguage(rawPath)
            var fallbackReason = ""

            if (lang != null) {
                when (val acquired = LspClientManager.acquireSession(env.appContext, ws.root, lang)) {
                    is LspAcquireOutcome.Ready -> {
                        val refs = acquired.session.references(file, content, line - 1, ch - 1)
                        if (refs.isNotEmpty()) {
                            return ToolResult.Success(
                                "References (${refs.size}) via LSP (${acquired.session.binaryName}):\n" +
                                    refs.take(60).joinToString("\n") { "- ${it.path}:${it.line}:${it.character}" }
                            )
                        }
                        fallbackReason = "LSP (${acquired.session.binaryName}) returned 0 references"
                    }
                    is LspAcquireOutcome.Unavailable -> {
                        fallbackReason = "LSP unavailable (${acquired.reason})"
                    }
                }
            }

            val symbol = LspFallbackEngine.extractSymbolAt(content, line, ch)
                ?: return ToolResult.Failure("No identifier found at $rawPath:$line:$ch")
            val refs = LspFallbackEngine.findFallbackReferences(ws.root, symbol)
            return if (refs.isNotEmpty()) {
                ToolResult.Success(
                    "References to '$symbol' (${refs.size} hit(s)) [fallback identifier scan${if (fallbackReason.isNotBlank()) "; $fallbackReason" else ""}]:\n" +
                        refs.joinToString("\n") { (loc, snippet) -> "- ${loc.path}:${loc.line}:${loc.character} | $snippet" }
                )
            } else {
                ToolResult.Success("No workspace references found for '$symbol'.")
            }
        }
    }

    class Rename(private val env: WorkspaceToolEnv) : Tool {
        override val id = "code.rename"
        override val title = "Renaming symbol"
        override val description =
            "Semantically renames a symbol across all affected files using LSP textDocument/rename, " +
                "capturing a rollback checkpoint and running PreSaveSyntaxGuard before committing. Set dryRun=true to preview."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"},"line":{"type":"integer"},"character":{"type":"integer"},"newName":{"type":"string"},"dryRun":{"type":"boolean","description":"Preview affected files without editing disk (default false)"}},"required":["path","line","character","newName"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val dryRun = WorkspaceTools.boolArg(argumentsJson, "dryRun") == true
            if (!dryRun && env.activeAgentMode() == AgentMode.PLAN) {
                return ToolResult.Denied("Blocked in PLAN mode: code.rename cannot mutate files unless dryRun=true.")
            }
            val rawPath = arg(argumentsJson, "path", "filePath", "file")
                ?: return ToolResult.Failure("Missing required parameter: path")
            val line = intArg(argumentsJson, "line") ?: return ToolResult.Failure("Missing required parameter: line")
            val ch = intArg(argumentsJson, "character", "column", "col") ?: 1
            val newName = arg(argumentsJson, "newName", "name")
                ?.takeIf { it.isNotBlank() && Regex("""^[A-Za-z_$][A-Za-z0-9_$]*$""").matches(it) }
                ?: return ToolResult.Failure("Invalid or missing 'newName' identifier.")

            val (ws, err) = env.resolveWorkspaceForPath(rawPath, isWrite = !dryRun)
            if (err != null) return ToolResult.Failure(err)
            ws ?: return ToolResult.Failure("No workspace open.")
            val file = ws.resolve(rawPath) ?: return ToolResult.Failure("Invalid path: $rawPath")
            if (!file.isFile) return ToolResult.Failure("File not found: $rawPath")
            val content = ws.readText(rawPath, maxBytes = 2_000_000) ?: return ToolResult.Failure("Cannot read: $rawPath")
            val lang = LspClientManager.detectLanguage(rawPath)
                ?: return ToolResult.Failure("Unsupported language for semantic rename: $rawPath")

            when (val acquired = LspClientManager.acquireSession(env.appContext, ws.root, lang)) {
                is LspAcquireOutcome.Unavailable -> {
                    val sym = LspFallbackEngine.extractSymbolAt(content, line, ch)
                    val hits = if (sym != null) LspFallbackEngine.findFallbackReferences(ws.root, sym, maxResults = 30) else emptyList()
                    val previewNote = if (hits.isNotEmpty()) {
                        "\nLexical occurrences of '$sym' (${hits.size}) for manual `code.patch` review:\n" +
                            hits.joinToString("\n") { (loc, snip) -> "- ${loc.path}:${loc.line} | $snip" }
                    } else ""
                    return ToolResult.Failure(
                        "Semantic `code.rename` requires an installed LSP server (${acquired.reason}). " +
                            (if (acquired.installHint.isNotBlank()) "Install via: ${acquired.installHint}." else "") +
                            " Refusing blind global regex replace to protect code integrity.$previewNote"
                    )
                }
                is LspAcquireOutcome.Ready -> {
                    val edits = acquired.session.rename(file, content, line - 1, ch - 1, newName)
                    if (edits.isEmpty()) {
                        return ToolResult.Failure("LSP (${acquired.session.binaryName}) returned no edits for rename at $rawPath:$line:$ch.")
                    }
                    val byFile = edits.groupBy { it.path }
                    val prepared = mutableListOf<Triple<String, String, String>>()
                    for ((rel, fileEdits) in byFile) {
                        val orig = ws.readText(rel, maxBytes = 2_000_000)
                            ?: return ToolResult.Failure("Cannot read referenced file during rename: $rel")
                        val updated = LspFallbackEngine.applyLspEdits(orig, fileEdits)
                        prepared += Triple(rel, orig, updated)
                    }

                    if (dryRun) {
                        return ToolResult.Success(
                            "Rename preview (`$newName`, ${edits.size} edit(s) across ${prepared.size} file(s)):\n" +
                                byFile.entries.joinToString("\n") { (rel, list) -> "- $rel (${list.size} edit(s))" }
                        )
                    }

                    // Validate all updated files BEFORE touching disk
                    for ((rel, orig, updated) in prepared) {
                        val check = PreSaveSyntaxGuard.validateBeforeSave(env, ws, rel, updated, orig, validateSyntax = true)
                        if (check is PreSaveSyntaxGuard.ValidationResult.Invalid) {
                            return ToolResult.Failure("Semantic rename aborted cleanly (0 files written):\n${check.errorSummary}")
                        }
                    }

                    val checkpointCtx = env.activeCheckpointContext()
                    for ((rel, orig, updated) in prepared) {
                        ws.resolve(rel)?.let { targetFile ->
                            checkpointCtx?.let { (convId, turnId) ->
                                env.checkpointManager?.captureBeforeMutation(convId, turnId, rel, targetFile, ws.root)
                            }
                        }
                        if (!ws.writeText(rel, updated)) {
                            // Best-effort rollback of prior writes in this call
                            for ((prevRel, prevOrig, _) in prepared) {
                                if (prevRel == rel) break
                                ws.writeText(prevRel, prevOrig)
                            }
                            return ToolResult.Failure("Failed writing renamed file: $rel")
                        }
                        PostEditFormatter.formatAfterSave(ws, rel, enabled = true)
                        runCatching { RepoMapIndexer.notifyFileMutated(ws, rel) }
                    }

                    return ToolResult.Success(
                        "Renamed symbol to '$newName' (${edits.size} edit(s) across ${prepared.size} file(s)):\n" +
                            byFile.entries.joinToString("\n") { (rel, list) -> "- $rel (${list.size} replacement(s))" }
                    )
                }
            }
        }
    }
}
