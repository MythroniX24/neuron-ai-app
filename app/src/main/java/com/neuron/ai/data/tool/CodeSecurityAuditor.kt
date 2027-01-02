package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.ln

/**
 * WS7 Static Security & Diff Auditor engine.
 * Pure JVM static rules with zero external binary dependencies.
 */
object SecurityAuditorEngine {

    data class AuditFinding(
        val ruleId: String,
        val severity: String,
        val file: String,
        val line: Int,
        val message: String,
        val snippet: String
    )

    private val IGNORED_DIRS = setOf(".git", ".neuron", "build", ".gradle", "node_modules", "__pycache__", ".venv", "dist", "target", "test", "androidTest")
    private val AUDITABLE_EXTS = setOf("kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "go", "rs", "rb", "php", "sh", "env", "properties", "json", "yaml", "yml")

    private val API_KEY_PATTERNS = listOf(
        Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        Regex("""\bAIza[0-9A-Za-z\-_]{20,}\b"""),
        Regex("""\b(?:sk|pk)_(?:live|test)_[0-9A-Za-z]{16,}\b"""),
        Regex("""\bsk-[0-9A-Za-z\-_]{20,}\b"""),
        Regex("""\b(?:ghp|gho|ghu|ghs)_[0-9A-Za-z]{20,}\b"""),
        Regex("""\bxox[baprs]-[0-9A-Za-z\-]{12,}\b"""),
        Regex("""-----BEGIN (?:RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----""")
    )

    private val CRED_ASSIGN_REGEX = Regex(
        """(?i)\b(api_?key|secret_?key|auth_?token|access_?token|private_?key|client_?secret|password|passwd|jwt_?secret)\b\s*[:=]\s*["']([^"'\n]{8,})["']"""
    )
    private val SQLI_REGEX = Regex(
        """(?is)(?:\b(?:rawQuery|execSQL|executeQuery|executeUpdate)\s*\([^)]*(?:\+|\$\{)|"\s*(?:SELECT|INSERT|UPDATE|DELETE)\b[^"\n]{0,100}"\s*\+|'\s*(?:SELECT|INSERT|UPDATE|DELETE)\b[^'\n]{0,100}'\s*\+|f["']\s*(?:SELECT|INSERT|UPDATE|DELETE)\b[^"'\n]*\{|`\s*(?:SELECT|INSERT|UPDATE|DELETE)\b[^`\n]*\$\{)"""
    )
    private val CMDI_REGEX = Regex(
        """(?i)(?:Runtime\.getRuntime\(\)\.exec\s*\(|ProcessBuilder\s*\([^)]*(?:\+|\$\{)|os\.system\s*\(|subprocess\.\w+\s*\([^)]*shell\s*=\s*True|child_process\.exec(?:Sync)?\s*\([^)]*(?:\$\{|\+)|eval\s*\(\s*(?:req\.|request\.|input|user))"""
    )
    private val PATH_TRAV_REGEX = Regex(
        """(?i)(?:new\s+File\s*\([^,)]+,\s*(?:req\.|request\.|input|param|query|pathArg|user\w*)|os\.path\.join\s*\([^,)]+,\s*(?:request\.|req\.|user\w*|input)|open\s*\(\s*(?:f?["']\.\./|[^)]*\+)|sendFile\s*\([^)]*req\.(?:query|params|body))"""
    )
    private val DESER_REGEX = Regex(
        """(?:\bObjectInputStream\s*\(|\bpickle\.loads?\s*\(|\byaml\.load\s*\((?!.*SafeLoader)|\bMarshal\.load\s*\()"""
    )
    private val EMPTY_CATCH_LINE_REGEX = Regex("""\b(?:catch\s*\([^)]*\)|except(?:\s+[\w.(),\s]+)?)\s*(?:\{\s*\}|:\s*pass\b)""")

    fun scanFiles(wsRoot: File, files: List<File>): List<AuditFinding> {
        val findings = mutableListOf<AuditFinding>()
        for (file in files) {
            if (!file.isFile || file.length() > 512_000L) continue
            val rel = LspFallbackEngine.relativePath(wsRoot, file)
            if (isTestOrDocSample(rel)) continue
            val content = runCatching { file.readText() }.getOrNull() ?: continue
            findings += scanContent(rel, content)
            if (findings.size >= 120) break
        }
        return findings
    }

    fun scanContent(relativePath: String, content: String): List<AuditFinding> {
        val out = mutableListOf<AuditFinding>()
        val lines = content.lines()
        val hasCanonicalGuard = content.contains("canonicalPath", ignoreCase = true) ||
            content.contains("canonicalFile", ignoreCase = true) ||
            content.contains("os.path.commonpath", ignoreCase = true)

        lines.forEachIndexed { idx, rawLine ->
            val lineNo = idx + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith("*")) {
                return@forEachIndexed
            }

            // SEC-SECRET (known prefixes & credential assignments, masked safely)
            val keyHit = API_KEY_PATTERNS.firstOrNull { it.containsMatchIn(rawLine) }
            if (keyHit != null) {
                out += AuditFinding(
                    ruleId = "SEC-SECRET",
                    severity = "CRITICAL",
                    file = relativePath,
                    line = lineNo,
                    message = "Hardcoded credential / private key literal detected",
                    snippet = redactLineLiterals(trimmed)
                )
            } else {
                val assign = CRED_ASSIGN_REGEX.find(rawLine)
                if (assign != null) {
                    val keyName = assign.groupValues[1]
                    val secretVal = assign.groupValues[2]
                    if (!isPlaceholderSecret(secretVal) && (shannonEntropy(secretVal) >= 2.8 || secretVal.length >= 10)) {
                        out += AuditFinding(
                            ruleId = "SEC-SECRET",
                            severity = "HIGH",
                            file = relativePath,
                            line = lineNo,
                            message = "Possible hardcoded secret assigned to '$keyName'",
                            snippet = trimmed.replace(secretVal, "***REDACTED***").take(120)
                        )
                    }
                }
            }

            // SEC-SQLI
            if (SQLI_REGEX.containsMatchIn(rawLine)) {
                out += AuditFinding(
                    ruleId = "SEC-SQLI",
                    severity = "HIGH",
                    file = relativePath,
                    line = lineNo,
                    message = "Dynamic SQL concatenation or string interpolation (use parameterized queries)",
                    snippet = redactLineLiterals(trimmed).take(120)
                )
            }

            // SEC-CMDI
            if (CMDI_REGEX.containsMatchIn(rawLine)) {
                out += AuditFinding(
                    ruleId = "SEC-CMDI",
                    severity = "HIGH",
                    file = relativePath,
                    line = lineNo,
                    message = "Potential command injection / unsafe shell interpolation",
                    snippet = redactLineLiterals(trimmed).take(120)
                )
            }

            // SEC-PATH
            if (!hasCanonicalGuard && PATH_TRAV_REGEX.containsMatchIn(rawLine)) {
                out += AuditFinding(
                    ruleId = "SEC-PATH",
                    severity = "HIGH",
                    file = relativePath,
                    line = lineNo,
                    message = "Unvalidated path join without canonical containment guard",
                    snippet = redactLineLiterals(trimmed).take(120)
                )
            }

            // SEC-DESER
            if (DESER_REGEX.containsMatchIn(rawLine)) {
                out += AuditFinding(
                    ruleId = "SEC-DESER",
                    severity = "HIGH",
                    file = relativePath,
                    line = lineNo,
                    message = "Unsafe deserialization primitive detected",
                    snippet = redactLineLiterals(trimmed).take(120)
                )
            }

            // REL-SWALLOW (single-line or next-line empty catch / pass)
            if (EMPTY_CATCH_LINE_REGEX.containsMatchIn(rawLine)) {
                out += AuditFinding(
                    ruleId = "REL-SWALLOW",
                    severity = "MEDIUM",
                    file = relativePath,
                    line = lineNo,
                    message = "Silent exception swallow (`catch { }` / `except: pass`)",
                    snippet = trimmed.take(120)
                )
            } else if (trimmed.endsWith("catch") ||
                Regex("""catch\s*\([^)]*\)\s*\{$""").containsMatchIn(trimmed) ||
                Regex("""^except(?:\s+[\w.(),\s]+)?:$""").matches(trimmed)
            ) {
                val nextLine = lines.getOrNull(idx + 1)?.trim().orEmpty()
                if (nextLine == "}" || nextLine == "pass") {
                    out += AuditFinding(
                        ruleId = "REL-SWALLOW",
                        severity = "MEDIUM",
                        file = relativePath,
                        line = lineNo,
                        message = "Exception swallow block (`catch { }` / `except: pass`)",
                        snippet = "$trimmed $nextLine"
                    )
                }
            }
        }

        // REL-LEAK: lightweight check for unclosed FileInputStream / sqlite3.connect / BufferedReader without .use or .close()
        val leakRegex = Regex("""\b(FileInputStream|FileOutputStream|Socket|ServerSocket|sqlite3\.connect)\s*\(""")
        lines.forEachIndexed { idx, rawLine ->
            val m = leakRegex.find(rawLine) ?: return@forEachIndexed
            val windowText = lines.subList(idx, minOf(lines.size, idx + 12)).joinToString("\n")
            if (!windowText.contains(".use") && !windowText.contains(".close()") && !windowText.contains("with ")) {
                out += AuditFinding(
                    ruleId = "REL-LEAK",
                    severity = "LOW",
                    file = relativePath,
                    line = idx + 1,
                    message = "${m.groupValues[1]} opened without visible `.use {}`, `with`, or `.close()` in nearby scope",
                    snippet = rawLine.trim().take(120)
                )
            }
        }

        return out
    }

    fun resolveAuditableWorkspaceFiles(wsRoot: File, maxFiles: Int = 200): List<File> {
        val out = mutableListOf<File>()
        fun visit(dir: File) {
            if (out.size >= maxFiles) return
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (c in children) {
                if (out.size >= maxFiles) return
                if (c.isDirectory) {
                    if (c.name !in IGNORED_DIRS && !c.name.startsWith(".")) visit(c)
                } else if (c.isFile && c.extension.lowercase() in AUDITABLE_EXTS && c.length() <= 512_000L) {
                    out += c
                }
            }
        }
        visit(wsRoot)
        return out
    }

    private fun isTestOrDocSample(relPath: String): Boolean {
        val low = relPath.lowercase()
        return low.contains("/test/") || low.contains("/androidtest/") || low.endsWith("test.kt") ||
            low.endsWith(".example") || low.endsWith(".sample")
    }

    private fun isPlaceholderSecret(value: String): Boolean {
        val v = value.lowercase()
        return v.contains("your_") || v.contains("example") || v.contains("placeholder") ||
            v.contains("changeme") || v.contains("dummy") || v.contains("{{secret:") ||
            v.startsWith("env.") || v.startsWith("$") || v.all { it == '*' || it == 'x' }
    }

    private fun redactLineLiterals(line: String): String {
        var s = line
        for (p in API_KEY_PATTERNS) {
            s = p.replace(s) { "***REDACTED_SECRET***" }
        }
        return s.take(120)
    }

    private fun shannonEntropy(input: String): Double {
        if (input.isEmpty()) return 0.0
        val counts = HashMap<Char, Int>()
        for (c in input) counts[c] = (counts[c] ?: 0) + 1
        var h = 0.0
        val n = input.length.toDouble()
        for (cnt in counts.values) {
            val p = cnt / n
            h -= p * (ln(p) / ln(2.0))
        }
        return h
    }
}

/**
 * WS7 `code.audit` tool: runs static security & reliability checks on modified workspace files
 * (`diffOnly = true`) or explicitly specified paths.
 */
class CodeAuditTool(private val env: WorkspaceToolEnv) : Tool {
    override val id = "code.audit"
    override val title = "Auditing code security"
    override val description =
        "Scans workspace files (or git-changed diff files by default) for hardcoded secrets, SQL injection, " +
            "command injection, path traversal, unsafe deserialization, and exception/resource reliability hazards."
    override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
    override val riskLevel = RiskLevel.SAFE
    override val parametersSchemaJson =
        """{"type":"object","properties":{"paths":{"type":"array","items":{"type":"string"},"description":"Optional specific relative paths or directories"},"diffOnly":{"type":"boolean","description":"Scan changed files only when git diff/checkpoints exist (default true)"}}}"""

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun execute(argumentsJson: String): ToolResult {
        val ws = env.activeWorkspace() ?: return ToolResult.Failure("No workspace open.")
        val diffOnly = WorkspaceTools.boolArg(argumentsJson, "diffOnly") != false
        val explicitPaths = runCatching {
            val arr = json.parseToJsonElement(argumentsJson).jsonObject["paths"] as? JsonArray
            arr?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotBlank() }
        }.getOrNull().orEmpty()

        val targetFiles: List<File>
        val scopeLabel: String
        if (explicitPaths.isNotEmpty()) {
            val collected = mutableListOf<File>()
            for (p in explicitPaths) {
                val resolved = ws.resolve(p) ?: continue
                if (resolved.isFile) collected += resolved
                else if (resolved.isDirectory) collected += SecurityAuditorEngine.resolveAuditableWorkspaceFiles(resolved, maxFiles = 120)
            }
            targetFiles = collected.distinctBy { it.absolutePath }
            scopeLabel = "explicit path(s)"
        } else if (diffOnly) {
            val changed = detectChangedFiles(ws.root)
            if (changed.isNotEmpty()) {
                targetFiles = changed
                scopeLabel = "changed files (${changed.size})"
            } else {
                targetFiles = SecurityAuditorEngine.resolveAuditableWorkspaceFiles(ws.root, maxFiles = 150)
                scopeLabel = "workspace scan (${targetFiles.size} files; no git diff detected)"
            }
        } else {
            targetFiles = SecurityAuditorEngine.resolveAuditableWorkspaceFiles(ws.root, maxFiles = 200)
            scopeLabel = "full workspace (${targetFiles.size} files)"
        }

        if (targetFiles.isEmpty()) {
            return ToolResult.Success("Security audit PASS ($scopeLabel): no auditable source files found.")
        }

        val findings = SecurityAuditorEngine.scanFiles(ws.root, targetFiles)
        val rawReport = if (findings.isEmpty()) {
            "Security audit PASS ($scopeLabel, ${targetFiles.size} file(s) scanned): 0 security/reliability findings."
        } else {
            val critHigh = findings.count { it.severity == "CRITICAL" || it.severity == "HIGH" }
            val medLow = findings.size - critHigh
            buildString {
                appendLine("Security audit ($scopeLabel): ${findings.size} finding(s) ($critHigh critical/high, $medLow medium/low)")
                findings.take(40).forEach { f ->
                    appendLine("- [${f.severity}] ${f.ruleId} ${f.file}:${f.line} — ${f.message}")
                    appendLine("  ${f.snippet}")
                }
                if (findings.size > 40) appendLine("... and ${findings.size - 40} more finding(s)")
            }.trim()
        }
        val safeReport = env.globalSecretsVault?.redact(rawReport) ?: rawReport
        return ToolResult.Success(safeReport)
    }

    private fun detectChangedFiles(wsRoot: File): List<File> {
        val gitDir = File(wsRoot, ".git")
        if (!gitDir.exists()) return emptyList()
        return runCatching {
            val pb = ProcessBuilder("git", "status", "--porcelain")
                .directory(wsRoot)
                .redirectErrorStream(true)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor(2, TimeUnit.SECONDS)
            if (proc.exitValue() != 0) return emptyList()
            out.lines().mapNotNull { line ->
                if (line.length < 4) return@mapNotNull null
                val rel = line.substring(3).trim().substringAfter("-> ").trim().trim('"')
                val f = File(wsRoot, rel)
                f.takeIf { it.isFile }
            }
        }.getOrDefault(emptyList())
    }
}
