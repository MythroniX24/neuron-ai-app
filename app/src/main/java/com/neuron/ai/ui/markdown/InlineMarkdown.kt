package com.neuron.ai.ui.markdown

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
 * [links](url), and inline math placeholders rendered via inline content.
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
    private val MATH_REGEX = Regex("""(?<!\\)\$(?!\s)([^\$\n]+?)(?<!\s)\$""")
    // Fallback for expressions like "$\n..." or "$ (\mathbf{u}) $" where backslash command is present
    private val MATH_TEX_DOLLAR_REGEX = Regex("""(?<!\\)\$\s*([^$\n]*\\[^$\n]+?)\s*\$""")

    // ICU-safe precompiled LaTeX inline formatters (all literal '}' escaped as '\}')
    private val FRAC_REGEX = Regex("""\\d?frac\{([^{}]+)\}\{([^{}]+)\}""")
    private val SQRT_REGEX = Regex("""\\sqrt\{([^{}]+)\}""")
    private val MATHBF_SINGLE_REGEX = Regex("""\\mathbf\{([A-Za-z0-9])\}""")
    private val MATHBF_MULTI_REGEX = Regex("""\\mathbf\{([^{}]+)\}""")
    private val VEC_REGEX = Regex("""\\vec\{([^{}]+)\}""")
    private val HAT_REGEX = Regex("""\\hat\{([^{}]+)\}""")
    private val BAR_REGEX = Regex("""\\bar\{([^{}]+)\}""")
    private val TEX_TEXT_REGEX = Regex("""\\(?:mathrm|text|textit|textbf|mathit|operatorname|boldsymbol)\{([^{}]+)\}""")
    private val SUP_BRACE_REGEX = Regex("""\^\{([^{}]+)\}""")
    private val SUP_CHAR_REGEX = Regex("""\^([A-Za-z0-9+\-])""")
    private val SUB_BRACE_REGEX = Regex("""_\{([^{}]+)\}""")
    private val SUB_CHAR_REGEX = Regex("""_([A-Za-z0-9+\-])""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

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
            val tokens = if (text.length <= MAX_CACHED_TEXT_LENGTH) {
                tokenCache[text] ?: collectTokens(text).also { tokenCache[text] = it }
            } else {
                collectTokens(text)
            }
            val speechMatchRange = findSpeechMatchRange(text, highlightWord, highlightOccurrence)
            val highlightStyle = SpanStyle(
                background = highlightBackground,
                color = highlightColor,
                fontWeight = FontWeight.SemiBold
            )

            buildAnnotatedString {
                var cursor = 0

                fun appendPlainWithSpeechHighlight(start: Int, endExclusive: Int, content: String) {
                    if (speechMatchRange != null &&
                        speechMatchRange.first >= start &&
                        speechMatchRange.last < endExclusive
                    ) {
                        val relStart = speechMatchRange.first - start
                        val relEnd = speechMatchRange.last - start + 1
                        append(content.substring(0, relStart))
                        withStyle(highlightStyle) {
                            append(content.substring(relStart, relEnd))
                        }
                        append(content.substring(relEnd))
                    } else {
                        append(content)
                    }
                }

                for (token in tokens.sortedBy { it.range.first }) {
                    if (token.range.first < cursor) continue // overlapping earlier token wins
                    if (token.range.first > cursor) {
                        appendPlainWithSpeechHighlight(cursor, token.range.first, text.substring(cursor, token.range.first))
                    }

                    val highlightInsideToken = speechMatchRange != null &&
                        speechMatchRange.first >= token.range.first &&
                        speechMatchRange.last <= token.range.last

                    when (token.contentType) {
                        ContentType.BOLD -> withStyle(
                            if (highlightInsideToken) highlightStyle else SpanStyle(fontWeight = FontWeight.SemiBold)
                        ) {
                            append(token.payload)
                        }

                        ContentType.ITALIC -> withStyle(
                            if (highlightInsideToken) highlightStyle else SpanStyle(fontStyle = FontStyle.Italic)
                        ) {
                            append(token.payload)
                        }

                        ContentType.HIGHLIGHT -> withStyle(highlightStyle) {
                            append(token.payload)
                        }

                        ContentType.CODE -> withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                background = if (highlightInsideToken) highlightBackground else codeBackground,
                                color = if (highlightInsideToken) highlightColor else androidx.compose.ui.graphics.Color.Unspecified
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
                                        background = if (highlightInsideToken) highlightBackground else androidx.compose.ui.graphics.Color.Unspecified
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
                if (cursor < text.length) {
                    appendPlainWithSpeechHighlight(cursor, text.length, text.substring(cursor))
                }
            }.also { built ->
                if (cacheKey != null && tokens.none { it.contentType == ContentType.LINK }) {
                    annotatedCache[cacheKey] = built
                }
            }
        }
    }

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

        MARK_REGEX.findAll(text).forEach {
            val payload = it.groupValues[1].ifEmpty { it.groupValues[2] }
            add(it.range, ContentType.HIGHLIGHT, payload)
        }
        BOLD_REGEX.findAll(text).forEach {
            add(it.range, ContentType.BOLD, it.groupValues[1])
        }
        ITALIC_REGEX.findAll(text).forEach {
            add(it.range, ContentType.ITALIC, it.groupValues[1])
        }
        CODE_REGEX.findAll(text).forEach {
            add(it.range, ContentType.CODE, it.groupValues[1])
        }
        LINK_REGEX.findAll(text).forEach {
            add(it.range, ContentType.LINK, it.groupValues[2], it.groupValues[1])
        }
        // Auto-link bare URLs (only when not already inside a markdown link token).
        BARE_URL_REGEX.findAll(text).forEach { m ->
            val overlaps = tokens.any { t -> t.range.first <= m.range.last && m.range.first <= t.range.last }
            if (!overlaps) add(m.range, ContentType.LINK, m.value, m.value)
        }
        MATH_PARENS_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }
        MATH_TEX_DOLLAR_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }
        MATH_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }

        return tokens
    }

    internal fun formatInlineLatex(raw: String): String {
        var s = raw.trim()
        // Fractions: \frac{a}{b} -> (a)/(b) or a/b
        var guard = 0
        while (FRAC_REGEX.containsMatchIn(s) && guard++ < 8) {
            s = FRAC_REGEX.replace(s) { m ->
                val num = m.groupValues[1].trim()
                val den = m.groupValues[2].trim()
                val numFmt = if (num.length > 1 && !num.startsWith("(")) "($num)" else num
                val denFmt = if (den.length > 1 && !den.startsWith("(")) "($den)" else den
                "$numFmt/$denFmt"
            }
        }
        s = SQRT_REGEX.replace(s) { "√(${it.groupValues[1].trim()})" }
        // Bold vectors like \mathbf{u}, \vec{u}, \hat{u}
        s = MATHBF_SINGLE_REGEX.replace(s) { toMathBold(it.groupValues[1]) }
        s = MATHBF_MULTI_REGEX.replace(s) { it.groupValues[1] }
        s = VEC_REGEX.replace(s) { "${it.groupValues[1]}\u20D7" }
        s = HAT_REGEX.replace(s) { "${it.groupValues[1]}\u0302" }
        s = BAR_REGEX.replace(s) { "${it.groupValues[1]}\u0304" }
        s = TEX_TEXT_REGEX.replace(s) { it.groupValues[1] }

        val symbols = mapOf(
            "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ",
            "\\varepsilon" to "ε", "\\epsilon" to "ε", "\\zeta" to "ζ", "\\eta" to "η",
            "\\theta" to "θ", "\\vartheta" to "ϑ", "\\iota" to "ι", "\\kappa" to "κ",
            "\\lambda" to "λ", "\\mu" to "μ", "\\nu" to "ν", "\\xi" to "ξ",
            "\\pi" to "π", "\\rho" to "ρ", "\\sigma" to "σ", "\\tau" to "τ",
            "\\upsilon" to "υ", "\\varphi" to "φ", "\\phi" to "φ", "\\chi" to "χ",
            "\\psi" to "ψ", "\\omega" to "ω",
            "\\Gamma" to "Γ", "\\Delta" to "Δ", "\\Theta" to "Θ", "\\Lambda" to "Λ",
            "\\Xi" to "Ξ", "\\Pi" to "Π", "\\Sigma" to "Σ", "\\Phi" to "Φ",
            "\\Psi" to "Ψ", "\\Omega" to "Ω",
            "\\nabla" to "∇", "\\partial" to "∂", "\\infty" to "∞",
            "\\cdot" to "·", "\\times" to "×", "\\div" to "÷", "\\pm" to "±", "\\mp" to "∓",
            "\\approx" to "≈", "\\neq" to "≠", "\\ne" to "≠",
            "\\leq" to "≤", "\\le" to "≤", "\\geq" to "≥", "\\ge" to "≥",
            "\\equiv" to "≡", "\\propto" to "∝", "\\sim" to "~",
            "\\in" to "∈", "\\notin" to "∉", "\\subset" to "⊂", "\\subseteq" to "⊆",
            "\\cup" to "∪", "\\cap" to "∩", "\\emptyset" to "∅",
            "\\forall" to "∀", "\\exists" to "∃", "\\neg" to "¬",
            "\\land" to "∧", "\\lor" to "∨",
            "\\Rightarrow" to "⇒", "\\Leftarrow" to "⇐", "\\Leftrightarrow" to "⇔",
            "\\rightarrow" to "→", "\\to" to "→", "\\leftarrow" to "←", "\\leftrightarrow" to "↔",
            "\\sum" to "∑", "\\prod" to "∏", "\\int" to "∫", "\\oint" to "∮",
            "\\degree" to "°", "\\circ" to "°", "\\prime" to "′",
            "\\left(" to "(", "\\right)" to ")", "\\left[" to "[", "\\right]" to "]",
            "\\left|" to "|", "\\right|" to "|", "\\," to " ", "\\;" to " ", "\\quad" to "  "
        )
        for ((tex, uni) in symbols) {
            s = s.replace(tex, uni)
        }
        // Superscripts & subscripts
        s = SUP_BRACE_REGEX.replace(s) { toSuperscript(it.groupValues[1]) }
        s = SUP_CHAR_REGEX.replace(s) { toSuperscript(it.groupValues[1]) }
        s = SUB_BRACE_REGEX.replace(s) { toSubscript(it.groupValues[1]) }
        s = SUB_CHAR_REGEX.replace(s) { toSubscript(it.groupValues[1]) }
        s = s.replace("{", "").replace("}", "").replace(MULTI_SPACE_REGEX, " ").trim()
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
