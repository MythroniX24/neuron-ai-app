package com.neuron.ai.core.editor

import kotlinx.serialization.json.Json

/**
 * Lightweight, universal polyglot syntax & structural error detector covering 80+ language
 * families plus a comment/string-aware generic validator for any language.
 * Runs in < 2 ms per check on pure JVM/Android with zero native binary bloat.
 */
object UniversalCodeSyntaxChecker {

    private val strictJson = Json { isLenient = false }
    private val lenientJson = Json { isLenient = true; ignoreUnknownKeys = true }

    enum class CommentFlavor {
        NONE,
        C_STYLE,          // // and /* */
        NESTED_C_STYLE,   // // and nested /* /* */ */ (Kotlin, Rust, Swift)
        HASH,             // #
        DASH,             // -- (SQL, Lua, Haskell, Ada, VHDL)
        SEMICOLON,        // ; (Lisp, Scheme, Clojure, INI, Assembly)
        PERCENT,          // % (LaTeX, MATLAB, Erlang, Prolog)
        HTML_XML          // <!-- -->
    }

    data class SyntaxBlockReport(
        val blockIndex: Int,
        val languageTag: String,
        val issues: List<CodeDiagnostic>
    )

    private val fenceRegex = Regex("""(?ms)^[ \t]{0,3}```([^\n`]*)\n(.*?)^[ \t]{0,3}```[ \t]*$""")

    private val uiNonCodeFences = setOf(
        "text", "txt", "plain", "plaintext", "markdown", "md",
        "diff", "patch", "log", "console", "output",
        "a2ui", "a2ui-json", "ui", "card", "neuron-card", "neuron-ui", "custom-card",
        "rich_items", "rich-items", "neuron-rich-items", "ui.rich_items",
        "question", "ask_question", "ui.ask_question", "interactive_question",
        "collage", "photo_collage", "photo-collage", "carousel", "slider", "image_slider", "gallery", "media", "ui.show_images",
        "geometry", "diagram", "tree", "shapes", "shape", "3d", "3d_shape", "solid", "solid3d",
        "chart", "charts", "barchart", "linechart", "piechart", "donut", "areachart", "radarchart", "scatterchart",
        "mindmap", "mind-map", "mind_map", "flashcards", "flashcard", "study_deck", "study-deck",
        "timeline", "chronology", "history_timeline", "milestones",
        "quiz", "mock_test", "mock-test", "mcq", "exam",
        "electron_dot", "electron-dot", "electrondot", "lewis", "lewis_dot", "lewis-dot", "dot_structure",
        "chem_structure", "chem-structure", "chemistry", "chemfig", "molecule", "organic", "reaction", "structural",
        "atom", "atomic_structure", "atomic-structure", "bohr", "atom_structure", "electron_shell",
        "svg", "svg_diagram", "vector", "canvas", "latex", "math", "mermaid", "mmd", "flowchart", "sequence", "csv", "tsv"
    )

    private val htmlVoidTags = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr"
    )

    private val htmlAppFences = setOf("html_app", "html-app", "widget", "webwidget", "interactive_html")

    fun normalizeLanguageTag(rawTag: String?, fileName: String? = null): String {
        val fromFile = fileName?.trim()?.lowercase()?.let { f ->
            when {
                f == "dockerfile" || f.endsWith(".dockerfile") -> "dockerfile"
                f == "makefile" || f.endsWith(".mk") -> "makefile"
                f.endsWith("cmakelists.txt") || f.endsWith(".cmake") -> "cmake"
                f.endsWith(".gradle") -> "groovy"
                f.endsWith(".gradle.kts") -> "kotlin"
                else -> f.substringAfterLast('.', "")
            }
        }.orEmpty()
        val tag = rawTag?.trim()?.substringBefore(':')?.lowercase()?.takeIf { it.isNotBlank() } ?: fromFile
        return when (tag) {
            "kt", "kts" -> "kotlin"
            "js", "mjs", "cjs" -> "javascript"
            "ts" -> "typescript"
            "py", "pyw", "python3" -> "python"
            "c", "h" -> "c"
            "cpp", "cc", "cxx", "hpp", "hh", "hxx", "c++" -> "cpp"
            "cs", "csharp" -> "csharp"
            "rs" -> "rust"
            "golang" -> "go"
            "rb" -> "ruby"
            "pl", "pm" -> "perl"
            "sh", "zsh", "fish", "shell", "shellscript", "console" -> "bash"
            "ps1", "pwsh" -> "powershell"
            "yml" -> "yaml"
            "htm" -> "html"
            "xhtml", "svg", "plist", "xaml" -> "xml"
            "json5" -> "jsonc"
            "ex", "exs" -> "elixir"
            "erl" -> "erlang"
            "hs" -> "haskell"
            "ml", "mli" -> "ocaml"
            "fs", "fsx" -> "fsharp"
            "clj", "cljs", "cljc", "el", "scm", "lisp", "rkt" -> "lisp"
            "tex" -> "latex"
            "tf", "tfvars" -> "hcl"
            "sol" -> "solidity"
            "ps", "pgsql", "mysql", "sqlite" -> "sql"
            else -> tag.ifBlank { "generic" }
        }
    }

    /**
     * Bridges [CodeIdeIntelligence.analyzeDiagnostics] so Workspace IDE and Agent checks share one engine.
     */
    fun analyze(content: String, language: EditorLanguage): List<CodeDiagnostic> {
        val tag = when (language) {
            EditorLanguage.KOTLIN -> "kotlin"
            EditorLanguage.JAVA -> "java"
            EditorLanguage.JAVASCRIPT -> "javascript"
            EditorLanguage.TYPESCRIPT -> "typescript"
            EditorLanguage.PYTHON -> "python"
            EditorLanguage.HTML -> "html"
            EditorLanguage.CSS -> "css"
            EditorLanguage.JSON -> "json"
            EditorLanguage.XML -> "xml"
            EditorLanguage.MARKDOWN -> "markdown"
            EditorLanguage.YAML -> "yaml"
            EditorLanguage.GRADLE -> "kotlin"
            EditorLanguage.SQL -> "sql"
            EditorLanguage.SHELL -> "bash"
            EditorLanguage.RUST -> "rust"
            EditorLanguage.GO -> "go"
            EditorLanguage.C_CPP -> "cpp"
            EditorLanguage.DART -> "dart"
            EditorLanguage.PHP -> "php"
            EditorLanguage.TOML -> "toml"
            EditorLanguage.TEXT -> "text"
        }
        return checkCode(content, rawLanguageTag = tag)
    }

    fun analyzeFile(path: String, content: String): List<CodeDiagnostic> {
        return checkCode(content, rawLanguageTag = null, fileName = path)
    }

    /**
     * Inspects all fenced code blocks in an assistant response, returning only blocks
     * containing high-confidence syntax errors (`ERROR`).
     */
    fun inspectFencedCodeBlocks(markdown: String): List<SyntaxBlockReport> {
        if (!markdown.contains("```")) return emptyList()
        val reports = mutableListOf<SyntaxBlockReport>()
        fenceRegex.findAll(markdown).forEachIndexed { idx, match ->
            val rawInfo = match.groupValues[1].trim()
            val langPart = rawInfo.substringBefore(':').trim().lowercase()
            val filePart = rawInfo.substringAfter(':', "").trim().takeIf { it.isNotBlank() }
            val body = match.groupValues[2].trim()
            if (body.length < 4) return@forEachIndexed

            if (langPart in htmlAppFences || filePart?.endsWith(".html", ignoreCase = true) == true) {
                val htmlIssues = checkCode(body, rawLanguageTag = "html").filter { it.severity == "ERROR" }
                if (htmlIssues.isNotEmpty()) {
                    reports += SyntaxBlockReport(idx + 1, langPart.ifBlank { "html" }, htmlIssues)
                }
                return@forEachIndexed
            }

            if (langPart in uiNonCodeFences) return@forEachIndexed
            if (langPart.isBlank() && filePart == null) {
                // Skip unlabeled prose blocks unless clearly code-like with unmatched conflicts/delimiters
                if (!looksLikeCode(body)) return@forEachIndexed
            }

            val issues = checkCode(body, rawLanguageTag = langPart, fileName = filePart)
                .filter { it.severity == "ERROR" }
            if (issues.isNotEmpty()) {
                reports += SyntaxBlockReport(idx + 1, langPart.ifBlank { filePart ?: "code" }, issues)
            }
        }
        return reports
    }

    fun checkCode(
        content: String,
        rawLanguageTag: String? = null,
        fileName: String? = null
    ): List<CodeDiagnostic> {
        if (content.isBlank()) return emptyList()
        val lang = normalizeLanguageTag(rawLanguageTag, fileName)
        if (lang in setOf("text", "txt", "markdown", "md", "diff", "patch", "log")) {
            return emptyList()
        }

        val issues = mutableListOf<CodeDiagnostic>()

        // Always detect stray Git merge conflict markers in any language
        content.lines().forEachIndexed { idx, ln ->
            val trimmed = ln.trimStart()
            if (trimmed.startsWith("<<<<<<<") || trimmed.startsWith(">>>>>>>") || trimmed == "=======") {
                issues += CodeDiagnostic(idx + 1, "ERROR", "Unresolved merge conflict marker '${trimmed.take(7)}'")
            }
        }

        when (lang) {
            "json" -> {
                runCatching { strictJson.parseToJsonElement(content) }.onFailure { err ->
                    val line = extractJsonErrorLine(err.message) ?: 1
                    issues += CodeDiagnostic(line, "ERROR", err.message?.substringBefore('\n') ?: "Invalid JSON syntax")
                }
                return issues.take(25)
            }
            "jsonc" -> {
                runCatching { lenientJson.parseToJsonElement(content) }.onFailure { err ->
                    issues += CodeDiagnostic(1, "ERROR", err.message?.substringBefore('\n') ?: "Invalid JSONC syntax")
                }
                return issues.take(25)
            }
            "yaml" -> {
                issues += checkYaml(content)
                return issues.take(25)
            }
            "xml", "svg" -> {
                issues += checkMarkupTags(content, isHtml = false)
                return issues.take(25)
            }
            "html" -> {
                issues += checkMarkupTags(content, isHtml = true)
                issues += checkEmbeddedHtmlScriptsAndStyles(content)
                return issues.take(25)
            }
        }

        // Universal lexical + delimiter scan tuned for the language family
        val commentFlavor = commentFlavorFor(lang)
        val allowMultilineQuotes = lang in setOf(
            "kotlin", "python", "groovy", "scala", "dart", "rust", "go",
            "php", "javascript", "typescript", "jsx", "tsx", "sql", "bash", "powershell"
        )
        val supportTripleQuotes = lang in setOf("python", "kotlin", "groovy", "scala", "dart", "toml")
        val supportBackticks = lang in setOf("javascript", "typescript", "jsx", "tsx", "go", "bash", "sql", "php")
        val hasBashCaseParens = lang == "bash"

        data class BracketEntry(val ch: Char, val line: Int)
        val stack = ArrayDeque<BracketEntry>()
        var line = 1
        var i = 0
        val n = content.length
        var inBashCasePattern = false

        while (i < n) {
            val c = content[i]
            val next = if (i + 1 < n) content[i + 1] else '\u0000'

            if (c == '\n') {
                line++
                inBashCasePattern = false
                i++
                continue
            }

            // Skip line comments
            if ((commentFlavor == CommentFlavor.C_STYLE || commentFlavor == CommentFlavor.NESTED_C_STYLE) &&
                c == '/' && next == '/'
            ) {
                while (i < n && content[i] != '\n') i++
                continue
            }
            if (commentFlavor == CommentFlavor.HASH && c == '#') {
                while (i < n && content[i] != '\n') i++
                continue
            }
            if (commentFlavor == CommentFlavor.DASH && c == '-' && next == '-') {
                if (lang == "lua" && content.startsWith("--[[", i)) {
                    val startLn = line
                    i += 4
                    var closed = false
                    while (i + 1 < n) {
                        if (content[i] == '\n') line++
                        if (content[i] == ']' && content[i + 1] == ']') {
                            i += 2
                            closed = true
                            break
                        }
                        i++
                    }
                    if (!closed) issues += CodeDiagnostic(startLn, "ERROR", "Unclosed Lua block comment starting on line $startLn")
                    continue
                }
                while (i < n && content[i] != '\n') i++
                continue
            }
            if (commentFlavor == CommentFlavor.SEMICOLON && c == ';') {
                while (i < n && content[i] != '\n') i++
                continue
            }
            if (commentFlavor == CommentFlavor.PERCENT && c == '%') {
                while (i < n && content[i] != '\n') i++
                continue
            }

            // Block comments /* ... */
            if ((commentFlavor == CommentFlavor.C_STYLE || commentFlavor == CommentFlavor.NESTED_C_STYLE) &&
                c == '/' && next == '*'
            ) {
                val startLn = line
                i += 2
                var depth = 1
                while (i + 1 < n && depth > 0) {
                    if (content[i] == '\n') line++
                    if (commentFlavor == CommentFlavor.NESTED_C_STYLE && content[i] == '/' && content[i + 1] == '*') {
                        depth++
                        i += 2
                    } else if (content[i] == '*' && content[i + 1] == '/') {
                        depth--
                        i += 2
                    } else {
                        i++
                    }
                }
                if (depth > 0) {
                    issues += CodeDiagnostic(startLn, "ERROR", "Unclosed block comment /* starting on line $startLn")
                    break
                }
                continue
            }

            // Triple-quoted strings """...""" or '''...'''
            if (supportTripleQuotes && (content.startsWith("\"\"\"", i) || content.startsWith("'''", i))) {
                val delim = content.substring(i, i + 3)
                val startLn = line
                i += 3
                var closed = false
                while (i < n) {
                    if (content[i] == '\n') line++
                    if (content[i] == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    if (content.startsWith(delim, i)) {
                        i += 3
                        closed = true
                        break
                    }
                    i++
                }
                if (!closed) {
                    issues += CodeDiagnostic(startLn, "ERROR", "Unclosed $delim string literal starting on line $startLn")
                    break
                }
                continue
            }

            // Single/double quotes (skip Rust lifetime `'a`, Haskell/OCaml char/prime, Lisp `'quoted`)
            val isLifetimeOrPrime = (lang == "rust" && c == '\'' && next.isLetter() && content.getOrNull(i + 2) != '\'') ||
                (lang == "lisp" && c == '\'') ||
                ((lang == "haskell" || lang == "ocaml") && c == '\'' && (i > 0 && content[i - 1].isLetterOrDigit()))

            if (!isLifetimeOrPrime && (c == '"' || c == '\'' || (supportBackticks && c == '`'))) {
                val quote = c
                val startLn = line
                i++
                var escaped = false
                var closed = false
                while (i < n) {
                    val ch = content[i]
                    if (ch == '\n') {
                        if (!allowMultilineQuotes && quote != '`') break
                        line++
                    }
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\' && !(lang == "sql" && quote == '\'')) {
                        escaped = true
                    } else if (lang == "sql" && quote == '\'' && ch == '\'' && content.getOrNull(i + 1) == '\'') {
                        i += 2
                        continue
                    } else if (ch == quote) {
                        closed = true
                        i++
                        break
                    }
                    i++
                }
                if (!closed) {
                    issues += CodeDiagnostic(startLn, "ERROR", "Unclosed string literal ($quote) starting on line $startLn")
                }
                continue
            }

            // Bash case pattern guard (`pattern)`) doesn't have an opening `(`
            if (hasBashCaseParens && stack.none { it.ch == '(' } && c == ')') {
                val linePrefix = content.substring(content.lastIndexOf('\n', (i - 1).coerceAtLeast(0)) + 1, i).trimStart()
                if (!linePrefix.startsWith("(") && !linePrefix.contains("$(")) {
                    i++
                    continue
                }
            }

            when (c) {
                '{', '(', '[' -> stack.addLast(BracketEntry(c, line))
                '}', ')', ']' -> {
                    val expectedOpen = when (c) {
                        '}' -> '{'
                        ')' -> '('
                        else -> '['
                    }
                    val top = stack.lastOrNull()
                    if (top == null) {
                        issues += CodeDiagnostic(line, "ERROR", "Unexpected closing '$c'")
                    } else if (top.ch != expectedOpen) {
                        issues += CodeDiagnostic(
                            line,
                            "ERROR",
                            "Mismatched delimiter: expected closing for '${top.ch}' (opened line ${top.line}) before '$c'"
                        )
                        stack.removeLast()
                    } else {
                        stack.removeLast()
                    }
                }
            }
            i++
        }

        for (unclosed in stack) {
            issues += CodeDiagnostic(unclosed.line, "ERROR", "Unclosed '${unclosed.ch}' opened on line ${unclosed.line}")
        }

        // Language-specific structural & syntax passes
        when (lang) {
            "python" -> issues += checkPythonSpecific(content)
            "bash" -> issues += checkBashBlocks(content)
            "ruby", "lua", "elixir" -> issues += checkKeywordEndBlocks(content, lang)
            "sql" -> issues += checkSqlSpecific(content)
            "css", "scss", "less" -> issues += checkCssSpecific(content)
        }

        return issues.distinctBy { it.lineNumber to it.message }.take(25)
    }

    private fun commentFlavorFor(lang: String): CommentFlavor = when (lang) {
        "kotlin", "rust", "swift" -> CommentFlavor.NESTED_C_STYLE
        "java", "javascript", "typescript", "jsx", "tsx", "c", "cpp", "csharp", "go",
        "dart", "php", "scala", "groovy", "css", "scss", "less", "solidity", "glsl",
        "hlsl", "wgsl", "zig", "v", "protobuf", "graphql" -> CommentFlavor.C_STYLE
        "python", "ruby", "perl", "r", "julia", "bash", "powershell", "yaml", "toml",
        "dockerfile", "makefile", "cmake", "nim", "crystal", "hcl", "elixir" -> CommentFlavor.HASH
        "sql", "lua", "haskell", "ada", "vhdl" -> CommentFlavor.DASH
        "lisp", "ini", "assembly", "asm" -> CommentFlavor.SEMICOLON
        "latex", "matlab", "octave", "erlang", "prolog" -> CommentFlavor.PERCENT
        "html", "xml", "svg", "vue", "svelte" -> CommentFlavor.HTML_XML
        else -> CommentFlavor.C_STYLE
    }

    private fun checkYaml(content: String): List<CodeDiagnostic> {
        val issues = mutableListOf<CodeDiagnostic>()
        content.lines().forEachIndexed { idx, ln ->
            val lineNo = idx + 1
            if (ln.startsWith("\t") || ln.takeWhile { it == ' ' || it == '\t' }.contains('\t')) {
                issues += CodeDiagnostic(lineNo, "ERROR", "YAML forbids tabs for indentation (use spaces)")
            }
            val stripped = ln.trim()
            if (stripped.isEmpty() || stripped.startsWith("#") || stripped.startsWith("---")) return@forEachIndexed
            val colonIdx = stripped.indexOf(':')
            if (colonIdx > 0 && colonIdx < stripped.length - 1) {
                val after = stripped[colonIdx + 1]
                // Catch `key:value` without space (excluding URLs `http://` or quoted strings or time `12:30`)
                val keyPart = stripped.substring(0, colonIdx)
                if (!after.isWhitespace() && !keyPart.startsWith("\"") && !keyPart.startsWith("'") &&
                    !stripped.contains("://") && keyPart.all { it.isLetterOrDigit() || it == '_' || it == '-' }
                ) {
                    issues += CodeDiagnostic(lineNo, "ERROR", "Missing space after ':' in YAML mapping '$keyPart:'")
                }
            }
        }
        return issues
    }

    private fun checkMarkupTags(content: String, isHtml: Boolean): List<CodeDiagnostic> {
        val issues = mutableListOf<CodeDiagnostic>()
        data class TagEntry(val name: String, val line: Int)
        val stack = ArrayDeque<TagEntry>()
        var line = 1
        var i = 0
        val n = content.length

        while (i < n) {
            if (content[i] == '\n') {
                line++
                i++
                continue
            }
            if (content.startsWith("<!--", i)) {
                val startLn = line
                val endIdx = content.indexOf("-->", i + 4)
                if (endIdx < 0) {
                    issues += CodeDiagnostic(startLn, "ERROR", "Unclosed HTML/XML comment starting on line $startLn")
                    break
                }
                line += content.substring(i, endIdx).count { it == '\n' }
                i = endIdx + 3
                continue
            }
            if (content[i] == '<') {
                // Skip <!DOCTYPE ...>, <?xml ...?>, <![CDATA[...]]>
                if (content.startsWith("<!", i) || content.startsWith("<?", i)) {
                    val gt = content.indexOf('>', i + 2)
                    if (gt < 0) {
                        issues += CodeDiagnostic(line, "ERROR", "Unclosed directive tag on line $line")
                        break
                    }
                    line += content.substring(i, gt).count { it == '\n' }
                    i = gt + 1
                    continue
                }
                val startLn = line
                var j = i + 1
                var inQuote: Char? = null
                var gt = -1
                while (j < n) {
                    val ch = content[j]
                    if (ch == '\n') line++
                    if (inQuote != null) {
                        if (ch == inQuote && content.getOrNull(j - 1) != '\\') inQuote = null
                    } else {
                        if (ch == '"' || ch == '\'') inQuote = ch
                        else if (ch == '>') {
                            gt = j
                            break
                        }
                    }
                    j++
                }
                if (gt < 0) {
                    issues += CodeDiagnostic(startLn, "ERROR", "Unclosed '<' tag starting on line $startLn")
                    break
                }
                val rawTag = content.substring(i + 1, gt).trim()
                val isClosing = rawTag.startsWith("/")
                val isSelfClosing = rawTag.endsWith("/")
                val rawName = rawTag.removePrefix("/").removeSuffix("/")
                    .takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' || it == ':' }
                val tagName = if (isHtml) rawName.lowercase() else rawName

                if (tagName.isNotBlank()) {
                    if (isClosing) {
                        val top = stack.lastOrNull()
                        if (top == null) {
                            issues += CodeDiagnostic(startLn, "ERROR", "Unexpected closing tag </$tagName>")
                        } else if (top.name != tagName) {
                            val matchIdx = stack.indexOfLast { it.name == tagName }
                            if (matchIdx >= 0) {
                                val unclosed = stack.removeLast()
                                issues += CodeDiagnostic(
                                    startLn,
                                    "ERROR",
                                    "Missing closing </${unclosed.name}> (opened on line ${unclosed.line}) before </$tagName>"
                                )
                                while (stack.size > matchIdx) stack.removeLast()
                            } else {
                                issues += CodeDiagnostic(startLn, "ERROR", "Unexpected closing tag </$tagName> (expected </${top.name}>)")
                            }
                        } else {
                            stack.removeLast()
                        }
                    } else if (!isSelfClosing && !(isHtml && tagName in htmlVoidTags)) {
                        stack.addLast(TagEntry(tagName, startLn))
                        // Jump to matching </script> or </style> so JS comparisons (`a < b`) inside raw tags aren't parsed as HTML tags
                        if (isHtml && (tagName == "script" || tagName == "style")) {
                            val closeRe = Regex("""</\s*$tagName\s*>""", RegexOption.IGNORE_CASE)
                            val closeMatch = closeRe.find(content, gt + 1)
                            if (closeMatch != null) {
                                line += content.substring(gt + 1, closeMatch.range.first).count { it == '\n' }
                                i = closeMatch.range.first
                                continue
                            }
                        }
                    }
                }
                i = gt + 1
                continue
            }
            i++
        }
        for (unclosed in stack) {
            issues += CodeDiagnostic(unclosed.line, "ERROR", "Unclosed <${unclosed.name}> tag opened on line ${unclosed.line}")
        }
        return issues
    }

    private fun checkEmbeddedHtmlScriptsAndStyles(html: String): List<CodeDiagnostic> {
        val issues = mutableListOf<CodeDiagnostic>()
        val scriptRe = Regex("""(?is)<script\b[^>]*>(.*?)</script>""")
        scriptRe.findAll(html).forEach { m ->
            val js = m.groupValues[1]
            if (js.isNotBlank()) {
                val baseLine = html.substring(0, m.range.first).count { it == '\n' }
                checkCode(js, "javascript").forEach { d ->
                    issues += d.copy(lineNumber = d.lineNumber + baseLine, message = "[script] ${d.message}")
                }
            }
        }
        val styleRe = Regex("""(?is)<style\b[^>]*>(.*?)</style>""")
        styleRe.findAll(html).forEach { m ->
            val css = m.groupValues[1]
            if (css.isNotBlank()) {
                val baseLine = html.substring(0, m.range.first).count { it == '\n' }
                checkCode(css, "css").forEach { d ->
                    issues += d.copy(lineNumber = d.lineNumber + baseLine, message = "[style] ${d.message}")
                }
            }
        }
        return issues
    }

    private fun checkPythonSpecific(content: String): List<CodeDiagnostic> {
        val issues = mutableListOf<CodeDiagnostic>()
        val lines = content.lines()
        val headerRegex = Regex("""^\s*(?:async\s+def|def|class|elif|else|try|except|finally|with|if|for|while)\b.*$""")
        var sawSpaceIndent = false
        var sawTabIndent = false
        var parenBalance = 0

        lines.forEachIndexed { idx, raw ->
            val ln = idx + 1
            val leading = raw.takeWhile { it == ' ' || it == '\t' }
            if (leading.contains('\t') && leading.contains(' ')) {
                issues += CodeDiagnostic(ln, "ERROR", "Python IndentationError: mixed tabs and spaces on line $ln")
            }
            if (leading.contains(' ')) sawSpaceIndent = true
            if (leading.contains('\t')) sawTabIndent = true

            val codeOnly = stripHashCommentOutsideStrings(raw).trim()
            if (codeOnly.isEmpty()) return@forEachIndexed

            // Track multi-line paren/bracket continuation so multiline `def foo(\n a,\n b):` doesn't false-positive
            val netDelta = countNetBracketsOutsideStrings(codeOnly)
            if (parenBalance == 0 && netDelta >= 0 && parenBalance + netDelta == 0) {
                if (headerRegex.matches(codeOnly) &&
                    !codeOnly.endsWith(":") &&
                    !codeOnly.endsWith("\\") &&
                    !codeOnly.contains(" lambda ") &&
                    // Exclude inline ternary `x = a if cond else b` or comprehension `[x for x in y]`
                    Regex("""^(?:async\s+def|def|class|elif|else|try|except|finally|with|if|for|while)\b""").containsMatchIn(codeOnly)
                ) {
                    issues += CodeDiagnostic(ln, "ERROR", "Python SyntaxError: expected ':' at end of header on line $ln")
                }
                if (Regex("""^print\s+["']""").containsMatchIn(codeOnly)) {
                    issues += CodeDiagnostic(ln, "ERROR", "Python 3 SyntaxError: missing parentheses in call to 'print'")
                }
            }
            parenBalance = (parenBalance + netDelta).coerceAtLeast(0)
        }
        if (sawSpaceIndent && sawTabIndent) {
            issues += CodeDiagnostic(1, "ERROR", "Python TabError: file mixes tab and space indentation")
        }
        return issues
    }

    private fun checkBashBlocks(content: String): List<CodeDiagnostic> {
        val issues = mutableListOf<CodeDiagnostic>()
        val tokens = mutableListOf<Pair<String, Int>>()
        content.lines().forEachIndexed { idx, raw ->
            val stripped = stripHashCommentOutsideStrings(raw).trim()
            if (stripped.isEmpty()) return@forEachIndexed
            val parts = stripped.split(Regex("""[\s;|&]+""")).filter { it.isNotBlank() }
            for (p in parts) {
                when (p) {
                    "if", "case", "do", "fi", "esac", "done" -> tokens += p to (idx + 1)
                }
            }
        }
        val stack = ArrayDeque<Pair<String, Int>>()
        for ((tok, ln) in tokens) {
            when (tok) {
                "if", "case", "do" -> stack.addLast(tok to ln)
                "fi" -> if (stack.lastOrNull()?.first == "if") stack.removeLast() else issues += CodeDiagnostic(ln, "ERROR", "Unexpected 'fi' on line $ln")
                "esac" -> if (stack.lastOrNull()?.first == "case") stack.removeLast() else issues += CodeDiagnostic(ln, "ERROR", "Unexpected 'esac' on line $ln")
                "done" -> if (stack.lastOrNull()?.first == "do") stack.removeLast() else issues += CodeDiagnostic(ln, "ERROR", "Unexpected 'done' on line $ln")
            }
        }
        for ((open, ln) in stack) {
            val expected = when (open) {
                "if" -> "fi"
                "case" -> "esac"
                else -> "done"
            }
            issues += CodeDiagnostic(ln, "ERROR", "Unclosed Bash '$open' (opened line $ln, missing '$expected')")
        }
        return issues
    }

    private fun checkKeywordEndBlocks(content: String, lang: String): List<CodeDiagnostic> {
        var depth = 0
        var lastUnclosedLine = 1
        val openerRe = when (lang) {
            "lua" -> Regex("""\b(function|if|for|while|repeat)\b""")
            "elixir" -> Regex("""\b(do)\b""")
            else -> Regex("""\b(def|class|module|if|unless|case|while|until|for|begin|do)\b""")
        }
        val lines = content.lines()
        lines.forEachIndexed { idx, raw ->
            val clean = if (lang == "lua") raw.substringBefore("--") else raw.substringBefore("#")
            val trimmed = clean.trim()
            if (trimmed.isEmpty()) return@forEachIndexed
            // Inline single-line modifiers in Ruby (`return if cond`) do not require `end`
            val lineStartsWithOpener = Regex("""^(def|class|module|if|unless|case|while|until|for|begin|function|repeat)\b""").containsMatchIn(trimmed)
            if (lang == "ruby" && !lineStartsWithOpener && !trimmed.contains(" do")) {
                // ignore postfix `if`/`unless`
            } else {
                openerRe.findAll(trimmed).forEach { _ ->
                    depth++
                    lastUnclosedLine = idx + 1
                }
            }
            Regex("""\bend\b""").findAll(trimmed).forEach { _ ->
                depth--
                if (depth < 0) return listOf(CodeDiagnostic(idx + 1, "ERROR", "Unexpected 'end' on line ${idx + 1}"))
            }
        }
        return if (depth > 0) listOf(CodeDiagnostic(lastUnclosedLine, "ERROR", "Missing 'end' for block opened around line $lastUnclosedLine")) else emptyList()
    }

    private fun checkSqlSpecific(content: String): List<CodeDiagnostic> {
        val issues = mutableListOf<CodeDiagnostic>()
        if (Regex("""(?i),\s*(?:FROM|WHERE|GROUP\s+BY|ORDER\s+BY|HAVING|LIMIT|\))""").containsMatchIn(content)) {
            val match = Regex("""(?i),\s*(?:FROM|WHERE|GROUP\s+BY|ORDER\s+BY|HAVING|LIMIT|\))""").find(content)!!
            val ln = content.substring(0, match.range.first).count { it == '\n' } + 1
            issues += CodeDiagnostic(ln, "ERROR", "Trailing comma in SQL clause before '${match.value.trim().removePrefix(",").trim()}'")
        }
        return issues
    }

    private fun checkCssSpecific(content: String): List<CodeDiagnostic> {
        // Basic CSS `{}` balance is already checked by the universal scanner; add semicolon check inside blocks if clearly broken
        val issues = mutableListOf<CodeDiagnostic>()
        var inRule = false
        content.lines().forEachIndexed { idx, raw ->
            val clean = raw.substringBefore("/*").trim()
            if (clean.contains('{')) { inRule = true; return@forEachIndexed }
            if (clean.contains('}')) { inRule = false; return@forEachIndexed }
            if (inRule && clean.isNotEmpty() && !clean.endsWith(";") && !clean.endsWith(",") &&
                !clean.contains(":") && !clean.startsWith("@")
            ) {
                issues += CodeDiagnostic(idx + 1, "ERROR", "Invalid CSS declaration on line ${idx + 1} (missing ':')")
            }
        }
        return issues
    }

    private fun stripHashCommentOutsideStrings(line: String): String {
        var inQuote: Char? = null
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuote != null) {
                if (ch == '\\') { i += 2; continue }
                if (ch == inQuote) inQuote = null
            } else {
                if (ch == '"' || ch == '\'') inQuote = ch
                else if (ch == '#') return line.substring(0, i)
            }
            i++
        }
        return line
    }

    private fun countNetBracketsOutsideStrings(line: String): Int {
        var inQuote: Char? = null
        var delta = 0
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuote != null) {
                if (ch == '\\') { i += 2; continue }
                if (ch == inQuote) inQuote = null
            } else {
                when (ch) {
                    '"', '\'' -> inQuote = ch
                    '(', '[', '{' -> delta++
                    ')', ']', '}' -> delta--
                }
            }
            i++
        }
        return delta
    }

    private fun extractJsonErrorLine(message: String?): Int? {
        if (message.isNullOrBlank()) return null
        return Regex("""(?i)\bline\s+(\d+)\b""").find(message)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun looksLikeCode(body: String): Boolean {
        val codeHints = listOf("fun ", "function ", "def ", "class ", "import ", "const ", "let ", "var ", "return ", "public ", "SELECT ", "{", "=>")
        return codeHints.any { body.contains(it) }
    }
}
