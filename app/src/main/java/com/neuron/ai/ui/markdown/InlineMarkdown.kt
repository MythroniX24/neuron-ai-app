package com.neuron.ai.ui.markdown

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle

/**
 * Inline Markdown → [AnnotatedString]: **bold**, *italic*, `code`,
 * [links](url), and inline math (with recursive math parsing inside bold/italic/highlight).
 */
object InlineMarkdown {

    const val MATH_ID = "inline-math"

    private val MARK_REGEX = Regex("""==(.+?)==|(?i)<mark>(.+?)</mark>""")
    private val BOLD_REGEX = Regex("""\*\*(.+?)\*\*""")
    private val ITALIC_REGEX = Regex("""(?<!\*)\*([^*\n]+)\*(?!\*)""")
    private val CODE_REGEX = Regex("""`([^`\n]+)`""")
    private val LINK_REGEX = Regex("""(?<!!)\[([^\]]+)]\(([^)\s]+)\)""")
    private val BARE_URL_REGEX = Regex("""(?<![\w\(])https?://[^\s<>()"']+[^\s<>()"'.,;:!?\]]""")
    private val MATH_PARENS_REGEX = Regex("""\\\(\s*([^\n]+?)\s*\\\)""")
    private val MATH_BRACKETS_REGEX = Regex("""\\\[\s*([^\n]+?)\s*\\\]""")
    private val MATH_REGEX = Regex("""(?<!\\)\$(?!\s)([^\$\n]+?)(?<!\s)\$""")
    // Fallback for expressions like "$ \mathbf{u} $" where backslash command is present
    private val MATH_TEX_DOLLAR_REGEX = Regex("""(?<!\\)\$\s*([^$\n]*\\[^$\n]+?)\s*\$""")
    // Bare TeX snippet detector when LLM omits $...$ around commands like \frac{a}{b}, r\cos\theta, \sqrt{x}
    private val BARE_TEX_SNIPPET_REGEX = Regex(
        """\\(?:d?frac|sqrt|text|mathrm|mathbf|vec|hat|bar|left|right|lewis|electron|alpha|beta|gamma|delta|epsilon|theta|lambda|mu|pi|sigma|omega|Delta|Sigma|Omega|cdot|cdots|times|div|pm|mp|approx|neq|ne|leq|le|geq|ge|rightarrow|to|odot|oplus|otimes|ast|star|simeq|cong|hbar|ell|aleph|angle|triangle|perp|parallel|therefore|because|implies|iff|sin|cos|tan|log|ln)(?![A-Za-z])|\\(?:cdot|times|div|pm|mp|approx|odot|oplus|otimes)"""
    )

    private val SUP_BRACE_REGEX = Regex("""\^\{([^{}]+)\}""")
    private val SUP_CHAR_REGEX = Regex("""\^([A-Za-z0-9+\-])""")
    private val SUB_BRACE_REGEX = Regex("""_\{([^{}]+)\}""")
    private val SUB_CHAR_REGEX = Regex("""_([A-Za-z0-9+\-])""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    // Operators/symbols that are NOT strict prefixes of any remaining shorter command can match
    // even when immediately followed by a unit/variable letter (e.g. `N\cdotm^2` -> `N·m²`).
    private val SAFE_PREFIX_EXACT_COMMANDS = setOf(
        "\\cdots", "\\ldots", "\\vdots", "\\cdotp", "\\cdot", "\\times", "\\div", "\\pm", "\\mp",
        "\\approx", "\\simeq", "\\cong", "\\equiv", "\\odot", "\\oplus", "\\otimes",
        "\\propto", "\\therefore", "\\because", "\\implies", "\\infty", "\\partial", "\\nabla",
        "\\angle", "\\triangle", "\\perp", "\\parallel", "\\degree", "\\hbar", "\\ell", "\\aleph"
    )

    // Ordered longest-first with non-letter lookahead on alphabetic commands so `\le` never corrupts `\left`.
    private val TEX_SYMBOL_ENTRIES: List<Pair<Regex, String>> = listOf(
        "\\Leftrightarrow" to "⇔",
        "\\Rightarrow" to "⇒",
        "\\Leftarrow" to "⇐",
        "\\leftrightarrow" to "↔",
        "\\rightarrow" to "→",
        "\\leftarrow" to "←",
        "\\varepsilon" to "ε",
        "\\vartheta" to "ϑ",
        "\\therefore" to "∴",
        "\\subseteq" to "⊆",
        "\\emptyset" to "∅",
        "\\parallel" to "∥",
        "\\triangle" to "△",
        "\\because" to "∵",
        "\\implies" to "⇒",
        "\\partial" to "∂",
        "\\approx" to "≈",
        "\\propto" to "∝",
        "\\forall" to "∀",
        "\\exists" to "∃",
        "\\lambda" to "λ",
        "\\varphi" to "φ",
        "\\degree" to "°",
        "\\upsilon" to "υ",
        "\\arcsin" to "arcsin",
        "\\arccos" to "arccos",
        "\\arctan" to "arctan",
        "\\otimes" to "⊗",
        "\\subset" to "⊂",
        "\\notin" to "∉",
        "\\infty" to "∞",
        "\\times" to "×",
        "\\equiv" to "≡",
        "\\simeq" to "≃",
        "\\oplus" to "⊕",
        "\\cdots" to "⋯",
        "\\ldots" to "…",
        "\\vdots" to "⋮",
        "\\cdotp" to "·",
        "\\angle" to "∠",
        "\\alpha" to "α",
        "\\gamma" to "γ",
        "\\delta" to "δ",
        "\\theta" to "θ",
        "\\kappa" to "κ",
        "\\sigma" to "σ",
        "\\omega" to "ω",
        "\\Gamma" to "Γ",
        "\\Delta" to "Δ",
        "\\Theta" to "Θ",
        "\\Lambda" to "Λ",
        "\\Sigma" to "Σ",
        "\\Omega" to "Ω",
        "\\nabla" to "∇",
        "\\prime" to "′",
        "\\aleph" to "ℵ",
        "\\cong" to "≅",
        "\\hbar" to "ℏ",
        "\\odot" to "⊙",
        "\\perp" to "⊥",
        "\\star" to "★",
        "\\cdot" to "·",
        "\\beta" to "β",
        "\\zeta" to "ζ",
        "\\iota" to "ι",
        "\\circ" to "°",
        "\\land" to "∧",
        "\\quad" to "  ",
        "\\sinh" to "sinh",
        "\\cosh" to "cosh",
        "\\tanh" to "tanh",
        "\\prod" to "∏",
        "\\oint" to "∮",
        "\\neq" to "≠",
        "\\leq" to "≤",
        "\\geq" to "≥",
        "\\sim" to "∼",
        "\\cup" to "∪",
        "\\cap" to "∩",
        "\\lor" to "∨",
        "\\neg" to "¬",
        "\\div" to "÷",
        "\\eta" to "η",
        "\\phi" to "φ",
        "\\chi" to "χ",
        "\\psi" to "ψ",
        "\\rho" to "ρ",
        "\\tau" to "τ",
        "\\sum" to "∑",
        "\\int" to "∫",
        "\\sin" to "sin",
        "\\cos" to "cos",
        "\\tan" to "tan",
        "\\cot" to "cot",
        "\\sec" to "sec",
        "\\csc" to "csc",
        "\\log" to "log",
        "\\exp" to "exp",
        "\\lim" to "lim",
        "\\max" to "max",
        "\\min" to "min",
        "\\det" to "det",
        "\\ell" to "ℓ",
        "\\iff" to "⇔",
        "\\ast" to "∗",
        "\\pm" to "±",
        "\\mp" to "∓",
        "\\ne" to "≠",
        "\\le" to "≤",
        "\\ge" to "≥",
        "\\in" to "∈",
        "\\to" to "→",
        "\\mu" to "μ",
        "\\nu" to "ν",
        "\\xi" to "ξ",
        "\\pi" to "π",
        "\\Xi" to "Ξ",
        "\\Pi" to "Π",
        "\\Phi" to "Φ",
        "\\Psi" to "Ψ",
        "\\ln" to "ln"
    ).sortedByDescending { it.first.length }
        .map { (cmd, uni) ->
            val pattern = if (cmd == "\\cdot") {
                """\\cdot(?!(?:s|p)(?![A-Za-z]))"""
            } else if (cmd in SAFE_PREFIX_EXACT_COMMANDS) {
                Regex.escape(cmd)
            } else {
                Regex.escape(cmd) + "(?![A-Za-z])"
            }
            Regex(pattern) to uni
        }

    private data class Token(
        val range: IntRange,
        val contentType: ContentType,
        val payload: String,
        val label: String? = null
    )

    private enum class ContentType { BOLD, ITALIC, CODE, LINK, MATH, HIGHLIGHT }

    private data class InlineCacheKey(
        val text: String,
        val codeBg: ULong,
        val highlightBg: ULong,
        val highlightColor: ULong,
        val linkColor: ULong
    )

    private const val MAX_INLINE_CACHE_ENTRIES = 600
    private const val MAX_CACHED_TEXT_LENGTH = 4_000

    private val tokenCache: MutableMap<String, List<Token>> =
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<String, List<Token>>(256, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Token>>): Boolean =
                    size > MAX_INLINE_CACHE_ENTRIES
            }
        )

    private val annotatedCache: MutableMap<InlineCacheKey, AnnotatedString> =
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<InlineCacheKey, AnnotatedString>(256, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<InlineCacheKey, AnnotatedString>
                ): Boolean = size > MAX_INLINE_CACHE_ENTRIES
            }
        )

    @Composable
    fun toAnnotatedString(
        text: String,
        mathContent: Map<String, InlineTextContent> = emptyMap(),
        highlightWord: String? = null,
        highlightOccurrence: Int = 0
    ): AnnotatedString {
        val codeBackground = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
        val highlightBackground = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        val highlightColor = MaterialTheme.colorScheme.primary
        val linkColor = MaterialTheme.colorScheme.primary
        val uriHandler = LocalUriHandler.current

        val safeLinkListener = remember(uriHandler) {
            LinkInteractionListener { link ->
                if (link is LinkAnnotation.Url) {
                    runCatching { uriHandler.openUri(link.url) }
                }
            }
        }

        val canUseGlobalCache = highlightWord == null &&
            mathContent.isEmpty() &&
            text.length <= MAX_CACHED_TEXT_LENGTH &&
            !text.contains("](")

        val cacheKey = if (canUseGlobalCache) {
            InlineCacheKey(
                text = text,
                codeBg = codeBackground.value,
                highlightBg = highlightBackground.value,
                highlightColor = highlightColor.value,
                linkColor = linkColor.value
            )
        } else {
            null
        }

        return remember(
            text,
            highlightWord,
            highlightOccurrence,
            codeBackground,
            highlightBackground,
            highlightColor,
            linkColor,
            safeLinkListener
        ) {
            if (cacheKey != null) {
                annotatedCache[cacheKey]?.let { return@remember it }
            }
            buildFormattedAnnotatedString(
                text = text,
                codeBackground = codeBackground,
                highlightBackground = highlightBackground,
                highlightColor = highlightColor,
                linkColor = linkColor,
                safeLinkListener = safeLinkListener,
                mathContent = mathContent,
                highlightWord = highlightWord,
                highlightOccurrence = highlightOccurrence
            ).also { built ->
                if (cacheKey != null && !text.contains("http")) {
                    annotatedCache[cacheKey] = built
                }
            }
        }
    }

    internal fun buildFormattedAnnotatedString(
        text: String,
        codeBackground: Color = Color.Gray.copy(alpha = 0.12f),
        highlightBackground: Color = Color.Blue.copy(alpha = 0.15f),
        highlightColor: Color = Color.Blue,
        linkColor: Color = Color.Blue,
        safeLinkListener: LinkInteractionListener = LinkInteractionListener { },
        mathContent: Map<String, InlineTextContent> = emptyMap(),
        highlightWord: String? = null,
        highlightOccurrence: Int = 0
    ): AnnotatedString {
        val speechMatchRange = findSpeechMatchRange(text, highlightWord, highlightOccurrence)
        val highlightStyle = SpanStyle(
            background = highlightBackground,
            color = highlightColor,
            fontWeight = FontWeight.SemiBold
        )
        return buildAnnotatedString {
            appendFormattedSegment(
                segment = text,
                baseOffset = 0,
                speechMatchRange = speechMatchRange,
                highlightStyle = highlightStyle,
                codeBackground = codeBackground,
                linkColor = linkColor,
                safeLinkListener = safeLinkListener,
                mathContent = mathContent,
                depth = 0
            )
        }
    }

    private fun AnnotatedString.Builder.appendFormattedSegment(
        segment: String,
        baseOffset: Int,
        speechMatchRange: IntRange?,
        highlightStyle: SpanStyle,
        codeBackground: Color,
        linkColor: Color,
        safeLinkListener: LinkInteractionListener,
        mathContent: Map<String, InlineTextContent>,
        depth: Int
    ) {
        if (segment.isEmpty()) return
        if (depth >= 4) {
            append(cleanBareLatexIfPresent(segment))
            return
        }

        val tokens = if (segment.length <= MAX_CACHED_TEXT_LENGTH) {
            tokenCache[segment] ?: collectTokens(segment).also { tokenCache[segment] = it }
        } else {
            collectTokens(segment)
        }

        fun appendPlainWithSpeechHighlight(localStart: Int, localEndExclusive: Int, content: String) {
            val cleaned = unescapeMarkdownPunctuation(cleanBareLatexIfPresent(content))
            val absStart = baseOffset + localStart
            val absEnd = baseOffset + localEndExclusive
            if (speechMatchRange != null &&
                speechMatchRange.first >= absStart &&
                speechMatchRange.last < absEnd &&
                cleaned == content
            ) {
                val relStart = speechMatchRange.first - absStart
                val relEnd = speechMatchRange.last - absStart + 1
                append(cleaned.substring(0, relStart))
                withStyle(highlightStyle) {
                    append(cleaned.substring(relStart, relEnd))
                }
                append(cleaned.substring(relEnd))
            } else {
                append(cleaned)
            }
        }

        var cursor = 0
        for (token in tokens.sortedBy { it.range.first }) {
            if (token.range.first < cursor) continue
            if (token.range.first > cursor) {
                appendPlainWithSpeechHighlight(cursor, token.range.first, segment.substring(cursor, token.range.first))
            }

            val absTokenStart = baseOffset + token.range.first
            val absTokenEnd = baseOffset + token.range.last
            val highlightInsideToken = speechMatchRange != null &&
                speechMatchRange.first >= absTokenStart &&
                speechMatchRange.last <= absTokenEnd

            when (token.contentType) {
                ContentType.BOLD -> withStyle(
                    if (highlightInsideToken) highlightStyle else SpanStyle(fontWeight = FontWeight.SemiBold)
                ) {
                    appendFormattedSegment(
                        segment = token.payload,
                        baseOffset = absTokenStart + 2,
                        speechMatchRange = speechMatchRange,
                        highlightStyle = highlightStyle,
                        codeBackground = codeBackground,
                        linkColor = linkColor,
                        safeLinkListener = safeLinkListener,
                        mathContent = mathContent,
                        depth = depth + 1
                    )
                }

                ContentType.ITALIC -> withStyle(
                    if (highlightInsideToken) highlightStyle else SpanStyle(fontStyle = FontStyle.Italic)
                ) {
                    appendFormattedSegment(
                        segment = token.payload,
                        baseOffset = absTokenStart + 1,
                        speechMatchRange = speechMatchRange,
                        highlightStyle = highlightStyle,
                        codeBackground = codeBackground,
                        linkColor = linkColor,
                        safeLinkListener = safeLinkListener,
                        mathContent = mathContent,
                        depth = depth + 1
                    )
                }

                ContentType.HIGHLIGHT -> withStyle(highlightStyle) {
                    appendFormattedSegment(
                        segment = token.payload,
                        baseOffset = absTokenStart,
                        speechMatchRange = speechMatchRange,
                        highlightStyle = highlightStyle,
                        codeBackground = codeBackground,
                        linkColor = linkColor,
                        safeLinkListener = safeLinkListener,
                        mathContent = mathContent,
                        depth = depth + 1
                    )
                }

                ContentType.CODE -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = if (highlightInsideToken) highlightBackgroundOrFallback(highlightStyle, codeBackground) else codeBackground,
                        color = if (highlightInsideToken) highlightStyle.color else Color.Unspecified
                    )
                ) {
                    append(token.payload)
                }

                ContentType.LINK -> withLink(
                    LinkAnnotation.Url(
                        url = token.payload,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline,
                                background = if (highlightInsideToken) highlightStyle.background else Color.Unspecified
                            )
                        ),
                        linkInteractionListener = safeLinkListener
                    )
                ) {
                    append(token.label ?: token.payload)
                }

                ContentType.MATH -> {
                    val renderedMath = formatInlineLatex(token.payload)
                    if (mathContent.isNotEmpty()) {
                        appendInlineContent(MATH_ID, renderedMath)
                    } else {
                        withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Serif,
                                fontStyle = FontStyle.Italic,
                                fontWeight = FontWeight.Medium
                            )
                        ) {
                            append(renderedMath)
                        }
                    }
                }
            }
            cursor = token.range.last + 1
        }
        if (cursor < segment.length) {
            appendPlainWithSpeechHighlight(cursor, segment.length, segment.substring(cursor))
        }
    }

    private fun highlightBackgroundOrFallback(highlightStyle: SpanStyle, fallback: Color): Color =
        if (highlightStyle.background != Color.Unspecified) highlightStyle.background else fallback

    private fun findSpeechMatchRange(
        text: String,
        highlightWord: String?,
        highlightOccurrence: Int
    ): IntRange? {
        if (highlightWord.isNullOrBlank()) return null
        return runCatching {
            val matches = Regex("""(?i)\b${Regex.escape(highlightWord.trim())}\b""").findAll(text).toList()
            val targetMatch = matches.getOrNull(highlightOccurrence) ?: matches.firstOrNull()
            targetMatch?.range
        }.getOrNull()
    }

    private fun collectTokens(text: String): List<Token> {
        val tokens = mutableListOf<Token>()

        fun add(range: IntRange, type: ContentType, payload: String, label: String? = null) {
            if (range.first >= 0 && range.last < text.length) {
                tokens += Token(range, type, payload, label)
            }
        }

        // Backtick code & explicit math spans take precedence over italic `*` / `$` scanning
        CODE_REGEX.findAll(text).forEach {
            add(it.range, ContentType.CODE, it.groupValues[1])
        }
        MATH_PARENS_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }
        MATH_BRACKETS_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }
        MATH_TEX_DOLLAR_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }
        MATH_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }
        MARK_REGEX.findAll(text).forEach {
            val payload = it.groupValues[1].ifEmpty { it.groupValues[2] }
            add(it.range, ContentType.HIGHLIGHT, payload)
        }
        BOLD_REGEX.findAll(text).forEach {
            add(it.range, ContentType.BOLD, it.groupValues[1])
        }
        ITALIC_REGEX.findAll(text).forEach { m ->
            val insideCodeOrMath = tokens.any { t ->
                (t.contentType == ContentType.CODE || t.contentType == ContentType.MATH) &&
                    t.range.first <= m.range.last && m.range.first <= t.range.last
            }
            if (!insideCodeOrMath) add(m.range, ContentType.ITALIC, m.groupValues[1])
        }
        LINK_REGEX.findAll(text).forEach {
            add(it.range, ContentType.LINK, it.groupValues[2], it.groupValues[1])
        }
        BARE_URL_REGEX.findAll(text).forEach { m ->
            val overlaps = tokens.any { t -> t.range.first <= m.range.last && m.range.first <= t.range.last }
            if (!overlaps) add(m.range, ContentType.LINK, m.value, m.value)
        }

        return tokens
    }

    private fun unescapeMarkdownPunctuation(text: String): String {
        if (!text.contains('\\')) return text
        return text
            .replace("\\*", "*")
            .replace("\\_", "_")
            .replace("\\#", "#")
            .replace("\\[", "[")
            .replace("\\]", "]")
            .replace("\\+", "+")
            .replace("\\-", "-")
            .replace("\\!", "!")
    }

    private fun cleanBareLatexIfPresent(text: String): String {
        val unescapedDollar = text.replace("\\$", "$")
        return if (BARE_TEX_SNIPPET_REGEX.containsMatchIn(unescapedDollar)) {
            formatInlineLatex(unescapedDollar)
        } else {
            unescapedDollar
        }
    }

    private fun readBalancedGroup(s: String, openBraceIdx: Int): Pair<String, Int>? {
        if (openBraceIdx >= s.length || s[openBraceIdx] != '{') return null
        var depth = 0
        var i = openBraceIdx
        while (i < s.length) {
            val c = s[i]
            if (c == '{' && (i == 0 || s[i - 1] != '\\')) {
                depth++
            } else if (c == '}' && (i == 0 || s[i - 1] != '\\')) {
                depth--
                if (depth == 0) {
                    return s.substring(openBraceIdx + 1, i) to (i + 1)
                }
            }
            i++
        }
        return null
    }

    private fun replaceSingleArgCommand(input: String, command: String, transform: (String) -> String): String {
        var s = input
        val marker = "$command{"
        var idx = s.indexOf(marker)
        var guard = 0
        while (idx >= 0 && guard++ < 32) {
            val openIdx = idx + command.length
            val parsed = readBalancedGroup(s, openIdx) ?: break
            val inner = parsed.first
            val endIdx = parsed.second
            s = s.substring(0, idx) + transform(inner) + s.substring(endIdx)
            idx = s.indexOf(marker)
        }
        return s
    }

    private fun replaceFractions(input: String): String {
        var s = input
        var guard = 0
        while (guard++ < 16) {
            val idx = listOf(s.indexOf("\\dfrac{"), s.indexOf("\\frac{"))
                .filter { it >= 0 }
                .minOrNull() ?: break
            val cmdLen = if (s.startsWith("\\dfrac{", idx)) 6 else 5
            val numParsed = readBalancedGroup(s, idx + cmdLen) ?: break
            var nextIdx = numParsed.second
            while (nextIdx < s.length && s[nextIdx].isWhitespace()) nextIdx++
            val denParsed = readBalancedGroup(s, nextIdx) ?: break
            val numClean = formatInlineLatex(numParsed.first).trim()
            val denClean = formatInlineLatex(denParsed.first).trim()
            val numFmt = if (numClean.length > 1 && !numClean.startsWith("(") && !numClean.endsWith(")")) "($numClean)" else numClean
            val denFmt = if (denClean.length > 1 && !denClean.startsWith("(") && !denClean.endsWith(")")) "($denClean)" else denClean
            s = s.substring(0, idx) + "$numFmt/$denFmt" + s.substring(denParsed.second)
        }
        return s
    }

    internal fun formatInlineLatex(raw: String): String {
        var s = raw.trim()
        // Handle \left / \right delimiters BEFORE symbol pass so `\le` can never corrupt `\left`
        s = s.replace("\\left(", "(")
            .replace("\\right)", ")")
            .replace("\\left[", "[")
            .replace("\\right]", "]")
            .replace("\\left|", "|")
            .replace("\\right|", "|")
            .replace("\\left\\{", "{")
            .replace("\\right\\}", "}")
            .replace("\\left.", "")
            .replace("\\right.", "")
            .replace(Regex("""\\(?:left|right)\b"""), "")

        // Escaped punctuation literals and control spaces
        s = s.replace("\\%", "%")
            .replace("\\$", "$")
            .replace("\\_", "_")
            .replace("\\{", "\uE001")
            .replace("\\}", "\uE002")
            .replace("\\ ", " ")
            .replace("\\,", " ")
            .replace("\\;", " ")
            .replace("\\:", " ")
            .replace("\\!", "")

        // Balanced nested fractions, sqrt, lewis, and styled text wrappers
        s = replaceSingleArgCommand(s, "\\lewis") { inner ->
            inner.replace("d", "•").replace("x", "×").replace("->", "→").trim()
        }
        s = replaceSingleArgCommand(s, "\\electron") { inner ->
            inner.replace("d", "•").replace("x", "×").replace("->", "→").trim()
        }
        s = replaceFractions(s)
        s = replaceSingleArgCommand(s, "\\sqrt") { "√(${formatInlineLatex(it).trim()})" }
        s = replaceSingleArgCommand(s, "\\mathbf") { inner ->
            if (inner.length == 1) toMathBold(inner) else formatInlineLatex(inner)
        }
        s = replaceSingleArgCommand(s, "\\vec") { "${formatInlineLatex(it).trim()}\u20D7" }
        s = replaceSingleArgCommand(s, "\\hat") { "${formatInlineLatex(it).trim()}\u0302" }
        s = replaceSingleArgCommand(s, "\\bar") { "${formatInlineLatex(it).trim()}\u0304" }
        s = replaceSingleArgCommand(s, "\\overline") { "${formatInlineLatex(it).trim()}\u0304" }
        listOf("\\text", "\\mathrm", "\\textit", "\\textbf", "\\mathit", "\\operatorname", "\\boldsymbol", "\\displaystyle").forEach { cmd ->
            s = replaceSingleArgCommand(s, cmd) { it }
        }
        s = s.replace("\\displaystyle", "")

        for ((pattern, uni) in TEX_SYMBOL_ENTRIES) {
            s = pattern.replace(s, uni)
        }

        // Superscripts & subscripts (now supports multi-char braced expressions via balanced replacement too)
        s = SUP_BRACE_REGEX.replace(s) { toSuperscript(it.groupValues[1]) }
        s = SUP_CHAR_REGEX.replace(s) { toSuperscript(it.groupValues[1]) }
        s = SUB_BRACE_REGEX.replace(s) { toSubscript(it.groupValues[1]) }
        s = SUB_CHAR_REGEX.replace(s) { toSubscript(it.groupValues[1]) }

        s = s.replace("{", "")
            .replace("}", "")
            .replace("\uE001", "{")
            .replace("\uE002", "}")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return s
    }

    private fun toMathBold(ch: String): String = when (val c = ch.firstOrNull()) {
        in 'a'..'z' -> String(Character.toChars(0x1D41A + (c!! - 'a')))
        in 'A'..'Z' -> String(Character.toChars(0x1D400 + (c!! - 'A')))
        in '0'..'9' -> String(Character.toChars(0x1D7CE + (c!! - '0')))
        else -> ch
    }

    private fun toSuperscript(raw: String): String {
        val map = mapOf(
            '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
            '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
            '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
            'n' to 'ⁿ', 'i' to 'ⁱ'
        )
        return if (raw.all { it in map }) raw.map { map[it] }.joinToString("") else "^$raw"
    }

    private fun toSubscript(raw: String): String {
        val map = mapOf(
            '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
            '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
            '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
            'a' to 'ₐ', 'e' to 'ₑ', 'o' to 'ₒ', 'x' to 'ₓ', 'i' to 'ᵢ', 'n' to 'ₙ'
        )
        return if (raw.all { it in map }) raw.map { map[it] }.joinToString("") else "_$raw"
    }
}
