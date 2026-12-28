package com.neuron.ai.ui.workspace

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.neuron.ai.core.editor.EditorLanguage
import com.neuron.ai.core.editor.EditorThemePreset

@Immutable
data class EditorColorScheme(
    val outerBg: Color,
    val surfaceBg: Color,
    val border: Color,
    val gutterBg: Color,
    val gutterText: Color,
    val indentGuide: Color,
    val text: Color,
    val keyword: Color,
    val typeOrTag: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val annotationOrKey: Color,
    val activeTabBg: Color,
    val activeRowBg: Color,
    val findHighlightBg: Color
)

object EditorColorSchemes {
    fun forPreset(preset: EditorThemePreset): EditorColorScheme = when (preset) {
        EditorThemePreset.LIGHT_DEFAULT -> EditorColorScheme(
            outerBg = Color(0xFFF4F7FC),
            surfaceBg = Color(0xFFFFFFFF),
            border = Color(0xFFDCE5F3),
            gutterBg = Color(0xFFFFFFFF),
            gutterText = Color(0xFF94A3B8),
            indentGuide = Color(0xFFE6ECF5),
            text = Color(0xFF0F172A),
            keyword = Color(0xFF2563EB),
            typeOrTag = Color(0xFF0284C7),
            string = Color(0xFF15803D),
            number = Color(0xFFD97706),
            comment = Color(0xFF64748B),
            annotationOrKey = Color(0xFF7C3AED),
            activeTabBg = Color(0xFFFFFFFF),
            activeRowBg = Color(0xFFE0ECFF),
            findHighlightBg = Color(0xFFFEF08A)
        )
        EditorThemePreset.SOFT_BLUE -> EditorColorScheme(
            outerBg = Color(0xFFEAF1FB),
            surfaceBg = Color(0xFFF8FBFF),
            border = Color(0xFFCADBF2),
            gutterBg = Color(0xFFF1F6FD),
            gutterText = Color(0xFF64748B),
            indentGuide = Color(0xFFD7E4F5),
            text = Color(0xFF0F172A),
            keyword = Color(0xFF1D4ED8),
            typeOrTag = Color(0xFF0F766E),
            string = Color(0xFF166534),
            number = Color(0xFFB45309),
            comment = Color(0xFF64748B),
            annotationOrKey = Color(0xFF6D28D9),
            activeTabBg = Color(0xFFFFFFFF),
            activeRowBg = Color(0xFFD8E8FF),
            findHighlightBg = Color(0xFFFDE047)
        )
        EditorThemePreset.DARK -> EditorColorScheme(
            outerBg = Color(0xFF0B1120),
            surfaceBg = Color(0xFF0F172A),
            border = Color(0xFF1E293B),
            gutterBg = Color(0xFF0F172A),
            gutterText = Color(0xFF64748B),
            indentGuide = Color(0xFF1E293B),
            text = Color(0xFFE2E8F0),
            keyword = Color(0xFF60A5FA),
            typeOrTag = Color(0xFF2DD4BF),
            string = Color(0xFF4ADE80),
            number = Color(0xFFFBBF24),
            comment = Color(0xFF94A3B8),
            annotationOrKey = Color(0xFFA78BFA),
            activeTabBg = Color(0xFF1E293B),
            activeRowBg = Color(0xFF1E3A5F),
            findHighlightBg = Color(0xFF854D0E)
        )
    }
}

/**
 * Multi-language lexical syntax highlighter implementing Compose [VisualTransformation]
 * with identity [OffsetMapping] so cursor placement and selection are always exact.
 */
object CodeSyntaxHighlighter {

    private val COMMON_KEYWORDS = setOf(
        "package", "import", "class", "interface", "object", "enum", "struct", "data",
        "sealed", "open", "abstract", "override", "fun", "fn", "function", "def", "async",
        "await", "val", "var", "let", "const", "return", "if", "else", "elif", "when",
        "switch", "case", "default", "for", "while", "do", "in", "is", "as", "break",
        "continue", "try", "catch", "finally", "throw", "throws", "new", "public",
        "private", "protected", "internal", "static", "final", "void", "boolean", "int",
        "long", "float", "double", "string", "true", "false", "null", "nil", "None",
        "True", "False", "self", "this", "super", "export", "from", "extends", "implements",
        "plugins", "dependencies", "implementation", "testImplementation", "android",
        "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE",
        "CREATE", "TABLE", "ALTER", "DROP", "JOIN", "LEFT", "RIGHT", "INNER", "GROUP", "BY",
        "ORDER", "LIMIT", "select", "from", "where", "insert", "update", "create", "table",
        "match", "mut", "pub", "use", "mod", "impl", "trait", "go", "func", "defer", "chan",
        "echo", "export", "local", "then", "fi", "done", "elif", "esac", "include", "define",
        "future", "widget", "late", "required", "final", "php"
    )

    private val STRING_REGEX = Regex("""\"\"\"[\s\S]*?\"\"\"|\"(?:\\.|[^\"\\\n])*\"|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\\n])*`""")
    private val COMMENT_SLASH_REGEX = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
    private val COMMENT_HASH_REGEX = Regex("""#[^\n]*""")
    private val COMMENT_XML_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val ANNOTATION_REGEX = Regex("""@[A-Za-z_][A-Za-z0-9_]*""")
    private val WORD_REGEX = Regex("""\b[A-Za-z_][A-Za-z0-9_]*\b""")
    private val NUMBER_REGEX = Regex("""\b(?:0x[0-9a-fA-F_]+|[0-9]+(?:\.[0-9]+)?[fFdDlL]?)\b""")
    private val XML_TAG_REGEX = Regex("""</?[A-Za-z0-9_:\-]+|/?\>""")
    private val JSON_KEY_REGEX = Regex("""\"(?:\\.|[^\"\\])*\"\s*:""")
    private val YAML_KEY_REGEX = Regex("""(?m)^\s*[A-Za-z0-9_.\-]+:""")
    private val MD_HEADING_REGEX = Regex("""(?m)^#{1,6}\s+[^\n]*""")

    private const val MAX_HIGHLIGHT_CACHE_ENTRIES = 32
    private const val MAX_CACHED_HIGHLIGHT_CHARS = 120_000
    private const val MAX_FULL_HIGHLIGHT_CHARS = 150_000

    private data class HighlightCacheKey(
        val text: String,
        val language: EditorLanguage,
        val enabled: Boolean,
        val palette: EditorColorScheme,
        val findQuery: String
    )

    private val highlightCache = object : LinkedHashMap<HighlightCacheKey, AnnotatedString>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<HighlightCacheKey, AnnotatedString>
        ): Boolean = size > MAX_HIGHLIGHT_CACHE_ENTRIES
    }

    fun visualTransformation(
        language: EditorLanguage,
        enabled: Boolean,
        palette: EditorColorScheme,
        findQuery: String = ""
    ): VisualTransformation = VisualTransformation { original ->
        val highlighted = highlight(
            text = original.text,
            language = language,
            enabled = enabled,
            palette = palette,
            findQuery = findQuery
        )
        TransformedText(highlighted, OffsetMapping.Identity)
    }

    fun highlight(
        text: String,
        language: EditorLanguage,
        enabled: Boolean,
        palette: EditorColorScheme,
        findQuery: String = ""
    ): AnnotatedString {
        if ((!enabled && findQuery.isBlank()) || text.isEmpty()) {
            return AnnotatedString(text)
        }
        val cacheKey = if (text.length <= MAX_CACHED_HIGHLIGHT_CHARS) {
            HighlightCacheKey(text, language, enabled, palette, findQuery)
        } else null
        if (cacheKey != null) {
            synchronized(highlightCache) { highlightCache[cacheKey] }?.let { return it }
        }
        val shouldSyntaxHighlight = enabled && text.length <= MAX_FULL_HIGHLIGHT_CHARS
        val built = buildAnnotatedString {
            append(text)
            if (shouldSyntaxHighlight) {
                when (language) {
                    EditorLanguage.JSON -> highlightJson(text, palette)
                    EditorLanguage.XML, EditorLanguage.HTML -> highlightMarkup(text, palette)
                    EditorLanguage.YAML, EditorLanguage.TOML -> highlightYaml(text, palette)
                    EditorLanguage.MARKDOWN -> highlightMarkdown(text, palette)
                    EditorLanguage.PYTHON, EditorLanguage.SHELL -> highlightCode(text, palette, hashComments = true)
                    EditorLanguage.CSS -> highlightCss(text, palette)
                    EditorLanguage.SQL -> highlightCode(text, palette, hashComments = false)
                    EditorLanguage.KOTLIN, EditorLanguage.JAVA, EditorLanguage.JAVASCRIPT,
                    EditorLanguage.TYPESCRIPT, EditorLanguage.GRADLE,
                    EditorLanguage.RUST, EditorLanguage.GO, EditorLanguage.C_CPP,
                    EditorLanguage.DART, EditorLanguage.PHP -> highlightCode(text, palette, hashComments = false)
                    EditorLanguage.TEXT -> Unit
                }
            }
            if (findQuery.isNotBlank()) {
                Regex(Regex.escape(findQuery), RegexOption.IGNORE_CASE).findAll(text).forEach { m ->
                    addStyle(
                        SpanStyle(background = palette.findHighlightBg, fontWeight = FontWeight.Bold),
                        m.range.first,
                        m.range.last + 1
                    )
                }
            }
        }
        if (cacheKey != null) {
            synchronized(highlightCache) { highlightCache[cacheKey] = built }
        }
        return built
    }

    private fun AnnotatedString.Builder.highlightCode(
        text: String,
        p: EditorColorScheme,
        hashComments: Boolean
    ) {
        WORD_REGEX.findAll(text).forEach { m ->
            val w = m.value
            when {
                w in COMMON_KEYWORDS -> addStyle(SpanStyle(color = p.keyword), m.range.first, m.range.last + 1)
                w.first().isUpperCase() -> addStyle(SpanStyle(color = p.typeOrTag), m.range.first, m.range.last + 1)
            }
        }
        NUMBER_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.number), m.range.first, m.range.last + 1)
        }
        if (text.contains('@')) {
            ANNOTATION_REGEX.findAll(text).forEach { m ->
                addStyle(SpanStyle(color = p.annotationOrKey), m.range.first, m.range.last + 1)
            }
        }
        if (text.contains('"') || text.contains('\'') || text.contains('`')) {
            STRING_REGEX.findAll(text).forEach { m ->
                addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
            }
        }
        if (hashComments) {
            if (text.contains('#')) {
                COMMENT_HASH_REGEX.findAll(text).forEach { m ->
                    addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
                }
            }
        } else if (text.contains("//") || text.contains("/*")) {
            COMMENT_SLASH_REGEX.findAll(text).forEach { m ->
                addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
            }
        }
    }

    private fun AnnotatedString.Builder.highlightJson(text: String, p: EditorColorScheme) {
        WORD_REGEX.findAll(text).forEach { m ->
            if (m.value in setOf("true", "false", "null")) {
                addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.Medium), m.range.first, m.range.last + 1)
            }
        }
        NUMBER_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.number), m.range.first, m.range.last + 1)
        }
        STRING_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
        }
        JSON_KEY_REGEX.findAll(text).forEach { m ->
            val colonIdx = m.value.lastIndexOf(':')
            if (colonIdx > 0) {
                addStyle(SpanStyle(color = p.keyword), m.range.first, m.range.first + colonIdx)
            }
        }
    }

    private fun AnnotatedString.Builder.highlightMarkup(text: String, p: EditorColorScheme) {
        XML_TAG_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.keyword), m.range.first, m.range.last + 1)
        }
        STRING_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
        }
        COMMENT_XML_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
        }
    }

    private fun AnnotatedString.Builder.highlightCss(text: String, p: EditorColorScheme) {
        WORD_REGEX.findAll(text).forEach { m ->
            if (m.value in COMMON_KEYWORDS) {
                addStyle(SpanStyle(color = p.keyword), m.range.first, m.range.last + 1)
            }
        }
        NUMBER_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.number), m.range.first, m.range.last + 1)
        }
        STRING_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
        }
        COMMENT_SLASH_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
        }
    }

    private fun AnnotatedString.Builder.highlightYaml(text: String, p: EditorColorScheme) {
        YAML_KEY_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.keyword), m.range.first, m.range.last)
        }
        NUMBER_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.number), m.range.first, m.range.last + 1)
        }
        STRING_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
        }
        COMMENT_HASH_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
        }
    }

    private fun AnnotatedString.Builder.highlightMarkdown(text: String, p: EditorColorScheme) {
        MD_HEADING_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.Bold), m.range.first, m.range.last + 1)
        }
        STRING_REGEX.findAll(text).forEach { m ->
            addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
        }
    }
}
