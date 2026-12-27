package com.neuron.ai.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Lightweight, range-based syntax highlighting for chat code blocks.
 * Spans are applied over ranges of the appended code (no re-appending), and
 * overlapping matches are resolved by priority: comments > strings >
 * numbers > keywords > annotations. Unknown languages render plain.
 */
object SyntaxHighlighter {

    private data class Palette(
        val keyword: Color,
        val string: Color,
        val comment: Color,
        val number: Color,
        val annotation: Color
    )

    // Light-theme palette: tuned for a white/near-white code background.
    private val lightPalette = Palette(
        keyword = Color(0xFF7C3AED),
        string = Color(0xFF0F766E),
        comment = Color(0xFF94A3B8),
        number = Color(0xFFB45309),
        annotation = Color(0xFFB45309)
    )

    // Dark-theme palette: same hues, lifted luminance so every token keeps
    // readable contrast on the dark code-block surface.
    private val darkPalette = Palette(
        keyword = Color(0xFFC4B5FD),
        string = Color(0xFF5EEAD4),
        comment = Color(0xFF6B7280),
        number = Color(0xFFFCD34D),
        annotation = Color(0xFFFCD34D)
    )

    private val keywordSets: Map<String, Set<String>> = mapOf(
        "kotlin" to setOf(
            "package", "import", "class", "object", "interface", "fun", "val", "var",
            "if", "else", "when", "for", "while", "return", "is", "in", "as", "null",
            "true", "false", "this", "super", "private", "public", "internal", "protected",
            "suspend", "data", "sealed", "enum", "override", "open", "abstract", "companion",
            "lateinit", "const", "try", "catch", "finally", "throw", "do", "break", "continue"
        ),
        "java" to setOf(
            "package", "import", "class", "interface", "enum", "public", "private", "protected",
            "static", "final", "void", "int", "long", "double", "float", "boolean", "char",
            "if", "else", "for", "while", "switch", "case", "break", "continue", "return",
            "new", "this", "super", "extends", "implements", "throws", "try", "catch", "finally",
            "null", "true", "false", "abstract", "synchronized", "volatile"
        ),
        "python" to setOf(
            "def", "class", "import", "from", "as", "if", "elif", "else", "for", "while",
            "return", "yield", "in", "is", "not", "and", "or", "None", "True", "False",
            "try", "except", "finally", "raise", "with", "lambda", "pass", "break",
            "continue", "global", "async", "await"
        ),
        "javascript" to setOf(
            "const", "let", "var", "function", "class", "extends", "import", "export",
            "from", "default", "if", "else", "for", "while", "switch", "case", "break",
            "continue", "return", "try", "catch", "finally", "throw", "new", "this",
            "null", "undefined", "true", "false", "async", "await", "typeof", "instanceof"
        ),
        "go" to setOf(
            "package", "import", "func", "type", "struct", "interface", "map", "chan",
            "go", "defer", "if", "else", "for", "range", "switch", "case", "default",
            "return", "var", "const", "nil", "true", "false"
        ),
        "rust" to setOf(
            "fn", "let", "mut", "struct", "enum", "trait", "impl", "pub", "use", "mod",
            "match", "if", "else", "loop", "while", "for", "in", "return", "self",
            "Some", "None", "Ok", "Err", "true", "false", "async", "await", "move"
        ),
        "json" to setOf("true", "false", "null"),
        "sql" to setOf(
            "select", "from", "where", "insert", "into", "values", "update", "set", "delete",
            "create", "table", "alter", "drop", "index", "join", "left", "right", "inner",
            "outer", "on", "group", "by", "order", "asc", "desc", "having", "limit", "offset",
            "and", "or", "not", "null", "is", "in", "like", "between", "union", "all", "as",
            "primary", "key", "foreign", "references", "default", "distinct", "count", "sum"
        ),
        "sh" to setOf(
            "if", "then", "else", "elif", "fi", "case", "esac", "for", "while", "until", "do",
            "done", "in", "function", "return", "exit", "export", "local", "readonly", "echo",
            "cd", "pwd", "ls", "grep", "awk", "sed", "cat", "mkdir", "rm", "cp", "mv", "chmod",
            "curl", "wget", "sudo", "git", "source", "alias"
        ),
        "yaml" to setOf("true", "false", "yes", "no", "null", "on", "off")
    )

    private val aliases = mapOf(
        "kt" to "kotlin", "kts" to "kotlin",
        "js" to "javascript", "ts" to "javascript", "tsx" to "javascript", "jsx" to "javascript",
        "py" to "python", "golang" to "go", "rs" to "rust",
        "bash" to "sh", "shell" to "sh", "zsh" to "sh",
        "yml" to "yaml", "json5" to "json"
    )

    private val HASH_COMMENT_REGEX = Regex("""#[^\n]*""")
    private val SQL_COMMENT_REGEX = Regex("""--[^\n]*""")
    private val SLASH_COMMENT_REGEX = Regex("""//[^\n]*""")
    private val BLOCK_COMMENT_REGEX = Regex("""/\*[\s\S]*?\*/""")
    private val JSON_KEY_REGEX = Regex(""""([^"\\\n]+)"\s*:""")
    private val TRIPLE_STRING_REGEX = Regex("\"\"\"[\\s\\S]*?\"\"\"|'''[\\s\\S]*?'''")
    private val QUOTE_STRING_REGEX = Regex("\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'")
    private val NUMBER_REGEX = Regex("""\b\d+(?:\.\d+)?[fLdD]?\b""")
    private val ANNOTATION_REGEX = Regex("""@\w+""")
    private val keywordRegexes: Map<String, Regex> = keywordSets.mapValues { (_, words) ->
        Regex("""\b(?:${words.joinToString("|")})\b""")
    }

    private const val MAX_HIGHLIGHT_CACHE_ENTRIES = 64
    private const val MAX_CACHED_CODE_CHARS = 16_000
    private val highlightCache = object : LinkedHashMap<Triple<String, String?, Boolean>, AnnotatedString>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Triple<String, String?, Boolean>, AnnotatedString>
        ): Boolean = size > MAX_HIGHLIGHT_CACHE_ENTRIES
    }

    fun highlight(code: String, language: String?, dark: Boolean = false): AnnotatedString {
        if (code.isEmpty()) return AnnotatedString("")
        val key = aliases[language?.lowercase()] ?: language?.lowercase()
        val cacheKey = if (code.length <= MAX_CACHED_CODE_CHARS) Triple(code, key, dark) else null
        if (cacheKey != null) {
            synchronized(highlightCache) { highlightCache[cacheKey] }?.let { return it }
        }
        val palette = if (dark) darkPalette else lightPalette
        val keywordRegex = keywordRegexes[key]

        val built = buildAnnotatedString {
            append(code)

            // Priority order: comments first win their ranges. O(tokenLen) bitset check.
            val claimed = BooleanArray(code.length)

            fun claim(range: IntRange): Boolean {
                val start = range.first.coerceAtLeast(0)
                val end = range.last.coerceAtMost(claimed.lastIndex)
                for (idx in start..end) {
                    if (claimed[idx]) return false
                }
                for (idx in start..end) {
                    claimed[idx] = true
                }
                return true
            }

            fun style(start: Int, end: Int, style: SpanStyle) = addStyle(style, start, end)

            // Comments.
            val commentStyle = SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic)
            when (key) {
                "python", "sh", "yaml" -> if (code.contains('#')) {
                    allMatches(code, HASH_COMMENT_REGEX) { if (claim(it)) style(it.first, it.last + 1, commentStyle) }
                }
                "sql" -> {
                    if (code.contains("--")) {
                        allMatches(code, SQL_COMMENT_REGEX) { if (claim(it)) style(it.first, it.last + 1, commentStyle) }
                    }
                    if (code.contains("/*")) {
                        allMatches(code, BLOCK_COMMENT_REGEX) { if (claim(it)) style(it.first, it.last + 1, commentStyle) }
                    }
                }
                else -> {
                    if (code.contains("//")) {
                        allMatches(code, SLASH_COMMENT_REGEX) { if (claim(it)) style(it.first, it.last + 1, commentStyle) }
                    }
                    if (code.contains("/*")) {
                        allMatches(code, BLOCK_COMMENT_REGEX) { if (claim(it)) style(it.first, it.last + 1, commentStyle) }
                    }
                }
            }

            // JSON keys: highlight property names distinctly
            if (key == "json" && code.contains('"')) {
                val keyStyle = SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold)
                allMatches(code, JSON_KEY_REGEX) { range ->
                    val colonIdx = code.indexOf(':', range.first)
                    if (colonIdx > range.first && claim(range.first until colonIdx)) {
                        style(range.first, colonIdx, keyStyle)
                    }
                }
            }

            // Strings (multi-line triple quotes, then single-line).
            val stringStyle = SpanStyle(color = palette.string)
            if (code.contains("\"\"\"") || code.contains("'''")) {
                allMatches(code, TRIPLE_STRING_REGEX) { range ->
                    if (claim(range)) style(range.first, range.last + 1, stringStyle)
                }
            }
            if (code.contains('"') || code.contains('\'')) {
                allMatches(code, QUOTE_STRING_REGEX) { range ->
                    if (claim(range)) style(range.first, range.last + 1, stringStyle)
                }
            }

            // Numbers.
            val numberStyle = SpanStyle(color = palette.number)
            allMatches(code, NUMBER_REGEX) { range ->
                if (claim(range)) style(range.first, range.last + 1, numberStyle)
            }

            // Keywords.
            if (keywordRegex != null) {
                val keywordStyle = SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold)
                allMatches(code, keywordRegex) { range ->
                    if (claim(range)) style(range.first, range.last + 1, keywordStyle)
                }
            }

            // Annotations.
            if (key != "python" && code.contains('@')) {
                val annotationStyle = SpanStyle(color = palette.annotation)
                allMatches(code, ANNOTATION_REGEX) { range ->
                    if (claim(range)) style(range.first, range.last + 1, annotationStyle)
                }
            }
        }
        if (cacheKey != null) {
            synchronized(highlightCache) { highlightCache[cacheKey] = built }
        }
        return built
    }

    private inline fun allMatches(code: String, pattern: Regex, onMatch: (IntRange) -> Unit) {
        runCatching {
            pattern.findAll(code).forEach { onMatch(it.range) }
        }
    }
}
