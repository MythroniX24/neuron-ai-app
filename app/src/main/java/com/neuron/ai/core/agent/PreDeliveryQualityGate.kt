package com.neuron.ai.core.agent

import com.neuron.ai.core.editor.UniversalCodeSyntaxChecker

/**
 * Pure JVM pre-delivery quality, completeness & self-verification guard.
 *
 * Ensures code, scripts, HTML apps, and workspace edits are genuinely finished,
 * free of lazy placeholders/stubs, and verified after mutations before finishing.
 */
object PreDeliveryQualityGate {

    data class CompletenessIssue(
        val kind: String,
        val detail: String
    )

    private val fenceRegex = Regex("""(?ms)^[ \t]{0,3}```([^\n`]*)\n(.*?)^[ \t]{0,3}```[ \t]*$""")

    private val htmlAppFences = setOf("html_app", "html-app", "widget", "webwidget", "interactive_html")
    private val htmlAnyFences = htmlAppFences + setOf("html", "htm")

    private val codeFileExtensions = setOf(
        "kt", "kts", "java", "py", "pyw", "js", "mjs", "cjs", "jsx", "ts", "tsx",
        "html", "htm", "css", "scss", "rs", "go", "c", "h", "cpp", "hpp", "cc",
        "sh", "bash", "zsh", "sql", "json", "yaml", "yml", "xml", "toml", "gradle",
        "rb", "php", "dart", "swift", "cs"
    )

    private val stubCommentRegex = Regex(
        """(?im)(?://|#|/\*|<!--)\s*(?:TODO\b|FIXME\b|\.\.\.\s*(?:rest of|existing code|implement|add more)|your code here\b|placeholder implementation\b|implement me\b)"""
    )
    private val notImplementedRegex = Regex(
        """(?i)\b(?:throw\s+NotImplementedError|TODO\(\s*\)|pass\s*#\s*TODO|raise\s+NotImplementedError)\b"""
    )

    private val buildRequestRegex = Regex(
        """(?i)\b(build|create|develop|make|design|website|webpage|app|game|dashboard|calculator|tracker|simulation|banao|bana do|tayyar)\b"""
    )

    private val mutatingToolIds = setOf(
        "fs.writefile", "code.edit", "code.patch", "multi_file_patch", "code.write"
    )

    private val verificationToolIds = setOf(
        "code.build", "code.test", "terminal.run", "python.run",
        "code.read", "fs.readfile", "fs.read", "code.diff", "web.serve", "browser.open"
    )

    fun isMutatingWorkspaceTool(toolId: String): Boolean = toolId in mutatingToolIds

    fun isVerificationTool(toolId: String): Boolean = toolId in verificationToolIds

    fun isVerifiableCodePath(path: String?): Boolean {
        val ext = path?.trim()?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return ext in codeFileExtensions
    }

    /**
     * Checks whether any mutated code files lack a subsequent verification tool run.
     */
    fun shouldRequirePostEditVerification(
        mutatedCodeFiles: Set<String>,
        verifiedAfterLastMutation: Boolean
    ): Boolean = mutatedCodeFiles.isNotEmpty() && !verifiedAfterLastMutation

    /**
     * Inspects fenced code blocks and HTML apps in the final answer for obvious
     * placeholder stubs, incomplete truncation, or hollow skeleton apps.
     */
    fun inspectCompleteness(
        responseText: String,
        userInstruction: String
    ): List<CompletenessIssue> {
        if (!responseText.contains("```")) return emptyList()
        val issues = mutableListOf<CompletenessIssue>()
        val isBuildPrompt = buildRequestRegex.containsMatchIn(userInstruction)

        fenceRegex.findAll(responseText).forEachIndexed { idx, match ->
            val rawInfo = match.groupValues[1].trim()
            val langPart = rawInfo.substringBefore(':').trim().lowercase()
            val filePart = rawInfo.substringAfter(':', "").trim().takeIf { it.isNotBlank() }
            val body = match.groupValues[2].trim()
            if (body.length < 12) return@forEachIndexed

            if (langPart in htmlAnyFences ||
                filePart?.endsWith(".html", ignoreCase = true) == true ||
                filePart?.endsWith(".htm", ignoreCase = true) == true
            ) {
                val lower = body.lowercase()
                if ((lower.contains("<html") || lower.contains("<!doctype")) && !lower.contains("</html>")) {
                    issues += CompletenessIssue(
                        kind = "TRUNCATED_HTML",
                        detail = "HTML block #${idx + 1} appears truncated (missing closing `</html>`)."
                    )
                }
                if (lower.contains("<script") && !lower.contains("</script>")) {
                    issues += CompletenessIssue(
                        kind = "UNCLOSED_SCRIPT",
                        detail = "HTML block #${idx + 1} has an unclosed `<script>` tag."
                    )
                }
                val stubMatch = stubCommentRegex.find(body)
                if (stubMatch != null) {
                    issues += CompletenessIssue(
                        kind = "HTML_PLACEHOLDER_STUB",
                        detail = "HTML block #${idx + 1} contains unfinished placeholder `${stubMatch.value.trim()}`."
                    )
                }
                if (isBuildPrompt && langPart in htmlAppFences && body.length < 340 &&
                    (!lower.contains("<script") || !lower.contains("<style"))
                ) {
                    issues += CompletenessIssue(
                        kind = "HOLLOW_HTML_APP",
                        detail = "HTML app #${idx + 1} is too bare/hollow (${body.length} chars) — include full responsive styling, complete interactive logic, and polished layout."
                    )
                }
                return@forEachIndexed
            }

            val normLang = UniversalCodeSyntaxChecker.normalizeLanguageTag(langPart, filePart)
            if (normLang in setOf("text", "txt", "markdown", "md", "diff", "patch", "log", "json", "generic")) {
                return@forEachIndexed
            }

            val stubMatch = stubCommentRegex.find(body) ?: notImplementedRegex.find(body)
            if (stubMatch != null && body.length > 80) {
                issues += CompletenessIssue(
                    kind = "CODE_PLACEHOLDER_STUB",
                    detail = "Code block #${idx + 1} ($normLang) still contains incomplete stub `${stubMatch.value.trim()}`."
                )
            }
        }
        return issues
    }
}
