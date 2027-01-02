package com.neuron.ai.data.tool

import com.neuron.ai.core.editor.UniversalCodeSyntaxChecker
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/**
 * WS3 Stage-1 Pre-Save Syntax Guard: validates staged buffers BEFORE writing
 * to disk so malformed edits abort cleanly without corrupting workspace files.
 */
object PreSaveSyntaxGuard {

    sealed class ValidationResult {
        data object Ok : ValidationResult()
        data class Invalid(val errorSummary: String) : ValidationResult()
    }

    suspend fun validateBeforeSave(
        env: WorkspaceToolEnv,
        ws: WorkspaceContext,
        path: String,
        candidateContent: String,
        originalContent: String? = null,
        validateSyntax: Boolean = true
    ): ValidationResult {
        if (!validateSyntax) return ValidationResult.Ok

        val ext = File(path).extension.lowercase()
        val staticIssues = UniversalCodeSyntaxChecker.analyzeFile(path, candidateContent)
            .filter { it.severity == "ERROR" }

        // Extra native XML structural check
        val xmlError = if (ext == "xml" && candidateContent.isNotBlank()) {
            validateXmlWellFormed(candidateContent)
        } else null

        if (staticIssues.isNotEmpty() || xmlError != null) {
            val origErrCount = originalContent?.let {
                UniversalCodeSyntaxChecker.analyzeFile(path, it).count { d -> d.severity == "ERROR" }
            } ?: 0
            // Allow saving fixes on a previously broken file only when new errors are absent or strictly reduced;
            // if editing introduces or retains errors, reject cleanly with exact line/col details.
            val newErrCount = staticIssues.size + if (xmlError != null) 1 else 0
            if (originalContent == null || origErrCount == 0 || newErrCount >= origErrCount) {
                val details = buildString {
                    appendLine("Pre-save syntax validation aborted write to '$path' (original file kept intact on disk):")
                    staticIssues.take(8).forEach { d ->
                        appendLine("- Line ${d.lineNumber}, Col ${d.column}: ${d.message}")
                    }
                    if (xmlError != null) appendLine("- XML parse error: $xmlError")
                    append("Fix the syntax error and retry (or pass \"validateSyntax\": false to override intentionally).")
                }.trim()
                return ValidationResult.Invalid(details)
            }
        }

        // Stage 2: Native runtime staged-file syntax compile check (e.g., py_compile, node --check, bash -n)
        val runtimeErr = runCatching {
            val tmpDir = File(File(ws.root, ".neuron"), "tmp_syntax").apply { mkdirs() }
            val safeName = File(path).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val stagedFile = File(tmpDir, "${System.nanoTime()}_$safeName")
            try {
                stagedFile.writeText(candidateContent, Charsets.UTF_8)
                env.runRuntimeSyntaxCheck(stagedFile, ws.root)
            } finally {
                runCatching { stagedFile.delete() }
            }
        }.getOrNull()

        if (!runtimeErr.isNullOrBlank()) {
            return ValidationResult.Invalid(
                "Pre-save runtime compiler check failed for '$path' (file NOT written to disk):\n" +
                    runtimeErr.trim().take(600) +
                    "\nFix the syntax error and retry."
            )
        }

        return ValidationResult.Ok
    }

    private fun validateXmlWellFormed(xmlContent: String): String? = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isExpandEntityReferences = false
        }
        factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlContent.toByteArray(Charsets.UTF_8)))
        null
    }.exceptionOrNull()?.message
}

/**
 * WS3 Stage-2 Post-Edit Auto-Formatter Hook:
 * - Applies lightweight `.editorconfig` hygiene in <1 ms on pure JVM.
 * - Optionally triggers detected project formatters (`ruff`, `prettier`, `ktlint`) with a strict 3s cap.
 */
object PostEditFormatter {

    data class FormatOutcome(
        val formatted: Boolean,
        val formatterUsed: String? = null
    )

    suspend fun formatAfterSave(
        ws: WorkspaceContext,
        relativePath: String,
        enabled: Boolean = true
    ): FormatOutcome = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext FormatOutcome(false)
        val targetFile = ws.resolve(relativePath) ?: return@withContext FormatOutcome(false)
        if (!targetFile.isFile || targetFile.length() > 512_000L) return@withContext FormatOutcome(false)

        var used: String? = null
        // 1. Respect .editorconfig in pure JVM (< 1 ms, zero dependencies)
        val editorCfg = findEditorConfig(ws.root)
        if (editorCfg != null) {
            val rules = parseEditorConfigRules(editorCfg)
            if (rules.trimTrailingWhitespace || rules.insertFinalNewline) {
                val orig = runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
                if (orig != null) {
                    var updated = orig
                    if (rules.trimTrailingWhitespace) {
                        updated = updated.lines().joinToString("\n") { it.trimEnd(' ', '\t') }
                    }
                    if (rules.insertFinalNewline && updated.isNotEmpty() && !updated.endsWith("\n")) {
                        updated += "\n"
                    }
                    if (updated != orig) {
                        runCatching { targetFile.writeText(updated, Charsets.UTF_8) }
                        used = "editorconfig"
                    }
                }
            }
        }

        // 2. Detect project formatter binary with strict 3s cap (graceful no-op if absent)
        val ext = targetFile.extension.lowercase()
        val extToolCmd: List<String>? = when {
            ext == "py" && (ws.resolve("pyproject.toml")?.isFile == true || ws.resolve("ruff.toml")?.isFile == true) ->
                findBinary("ruff")?.let { listOf(it, "format", "--quiet", targetFile.absolutePath) }
            ext in setOf("ts", "tsx", "js", "jsx", "mjs", "json", "css", "html", "md") &&
                hasPrettierConfig(ws) ->
                findBinary("prettier")?.let { listOf(it, "--write", "--loglevel", "error", targetFile.absolutePath) }
            ext in setOf("kt", "kts") && ws.resolve(".editorconfig")?.isFile == true ->
                findBinary("ktlint")?.let { listOf(it, "-F", targetFile.absolutePath) }
            else -> null
        }

        if (extToolCmd != null) {
            val ok = runCatching {
                val proc = ProcessBuilder(extToolCmd)
                    .directory(ws.root)
                    .redirectErrorStream(true)
                    .start()
                val done = proc.waitFor(3_000L, TimeUnit.MILLISECONDS)
                if (!done) {
                    proc.destroyForcibly()
                    false
                } else {
                    proc.exitValue() == 0
                }
            }.getOrDefault(false)
            if (ok) used = File(extToolCmd[0]).name
        }

        FormatOutcome(formatted = used != null, formatterUsed = used)
    }

    private data class EditorConfigRules(
        val trimTrailingWhitespace: Boolean,
        val insertFinalNewline: Boolean
    )

    private fun findEditorConfig(wsRoot: File): File? =
        File(wsRoot, ".editorconfig").takeIf { it.isFile }

    private fun parseEditorConfigRules(file: File): EditorConfigRules {
        val text = runCatching { file.readText() }.getOrDefault("")
        val trimWs = Regex("""(?im)^\s*trim_trailing_whitespace\s*=\s*true\b""").containsMatchIn(text)
        val finalNl = Regex("""(?im)^\s*insert_final_newline\s*=\s*true\b""").containsMatchIn(text)
        return EditorConfigRules(trimWs, finalNl)
    }

    private fun hasPrettierConfig(ws: WorkspaceContext): Boolean =
        listOf(".prettierrc", ".prettierrc.json", ".prettierrc.yml", ".prettierrc.yaml", "prettier.config.js")
            .any { ws.resolve(it)?.isFile == true }

    private fun findBinary(name: String): String? {
        val candidates = listOf(
            "/data/data/com.neuron.ai/files/usr/bin/$name",
            "/data/data/com.termux/files/usr/bin/$name",
            "/usr/local/bin/$name",
            "/usr/bin/$name"
        )
        candidates.firstOrNull { File(it).let { f -> f.exists() && f.canExecute() } }?.let { return it }
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val f = File(dir, name)
            if (f.exists() && f.canExecute()) return f.absolutePath
        }
        return null
    }
}
