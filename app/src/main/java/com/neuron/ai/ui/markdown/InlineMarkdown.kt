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
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em

/**
 * Inline Markdown → [AnnotatedString]: **bold**, *italic*, `code`,
 * [links](url), and inline math + chemistry (`$...$`, `\(...\)`, `\[...\]`,
 * `\ce{...}`, `\pu{...}`) rendered with real Compose `BaselineShift` subscripts,
 * superscripts, upright roman/text runs, bold vectors, and full KaTeX symbol coverage.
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
    // Spaced `$ ... $` fallback when it clearly contains TeX syntax (`\`, `^`, `_`, `{`, `}`) so prices like `$10 to $20` stay untouched
    private val MATH_TEX_DOLLAR_REGEX = Regex("""(?<!\\)\$\s*([^$\n]*(?:\\|[\^_{}])[^$\n]*?)\s*\$""")

    // Bare TeX snippet detector when an LLM omits `$...$` around commands like `\frac{a}{b}`, `1.39 \AA`, `120^\circ`, `\ce{H2O}`, `\sqrt{x}`
    private val BARE_TEX_SNIPPET_REGEX = Regex(
        """\\(?:d?frac|tfrac|cfrac|sqrt|binom|dbinom|tbinom|ce|pu|text|textrm|textit|textbf|mathrm|mathbf|mathit|mathsf|mathtt|mathbb|mathcal|mathfrak|operatorname|boldsymbol|bm|vec|hat|widehat|bar|overline|underline|tilde|widetilde|dot|ddot|overset|underset|stackrel|xrightarrow|xleftarrow|left|right|lewis|electron|chemfig|atom|AA|angstrom|ohm|celsius|degree|micro|perthousand|alpha|beta|gamma|delta|epsilon|varepsilon|zeta|eta|theta|vartheta|iota|kappa|lambda|mu|nu|xi|pi|rho|sigma|tau|upsilon|phi|varphi|chi|psi|omega|Gamma|Delta|Theta|Lambda|Xi|Pi|Sigma|Upsilon|Phi|Psi|Omega|cdot|cdots|ldots|vdots|ddots|times|div|pm|mp|approx|equiv|simeq|cong|neq|ne|leq|le|geq|ge|ll|gg|rightarrow|leftarrow|leftrightarrow|Rightarrow|Leftarrow|Leftrightarrow|rightleftharpoons|longleftrightarrow|longrightarrow|to|gets|mapsto|odot|oplus|otimes|ast|star|hbar|ell|aleph|angle|triangle|perp|parallel|therefore|because|implies|impliedby|iff|subset|subseteq|supset|supseteq|in|notin|cup|cap|emptyset|varnothing|forall|exists|nexists|neg|lnot|land|lor|nabla|partial|infty|sin|cos|tan|cot|sec|csc|arcsin|arccos|arctan|sinh|cosh|tanh|log|ln|exp|lim|sup|inf|max|min|det|gcd|deg)(?![A-Za-z])|\\(?:cdot|times|div|pm|mp|approx|odot|oplus|otimes|AA)|\^\s*(?:\{\\circ\}|\\circ|\\degree|\{\\degree\}|\\prime)"""
    )

    private val SUP_BRACE_REGEX = Regex("""\^\{([^{}]+)\}""")
    private val SUP_CHAR_REGEX = Regex("""\^([A-Za-z0-9+\-°′″\*†]+)""")
    private val SUB_BRACE_REGEX = Regex("""_\{([^{}]+)\}""")
    private val SUB_CHAR_REGEX = Regex("""_([A-Za-z0-9+\-])""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val CHEM_REV_ARROW_REGEX = Regex("""(?:<=>|<->)\s*(?:\[([^\]]*)\])?(?:\[([^\]]*)\])?""")
    private val CHEM_SINGLE_ARROW_REGEX = Regex("""->\s*(?:\[([^\]]*)\])?(?:\[([^\]]*)\])?""")
    private val CHEM_SUP_BRACE_REGEX = Regex("""\^\{([^{}]+)\}""")
    private val CHEM_SUP_CHARGE_REGEX = Regex("""\^(\d*[+-])""")
    private val CHEM_SUB_COUNT_REGEX = Regex("""([A-Za-z)\]])(\d+)""")
    private val PU_SCI_REGEX = Regex("""(?i)(\d)\s*e\s*([+-]?\d+)""")
    private val TEX_LEFT_RIGHT_REGEX = Regex("""\\(?:left|right|[Bb]igg?[lr]?)\b""")
    private val TEX_CIRC_BRACE_REGEX = Regex("""\^\s*\{\s*\\(?:circ|degree)\s*\}""")
    private val TEX_CIRC_BARE_REGEX = Regex("""\^\s*\\(?:circ|degree)(?![A-Za-z])""")
    private val TEX_DOUBLE_PRIME_REGEX = Regex("""\^\s*\{\s*\\prime\s*\\prime\s*\}""")
    private val TEX_PRIME_BRACE_REGEX = Regex("""\^\s*\{\s*\\prime\s*\}""")
    private val TEX_PRIME_BARE_REGEX = Regex("""\^\s*\\prime(?![A-Za-z])""")

    private val REACTION_ARROW_CMDS = listOf("\\xrightarrow" to "→", "\\xleftarrow" to "←")
    private val FRAC_CMDS = listOf("\\dfrac", "\\tfrac", "\\cfrac", "\\frac")
    private val BINOM_CMDS = listOf("\\binom", "\\dbinom", "\\tbinom")
    private val OVERSET_CMDS = listOf("\\overset", "\\stackrel")
    private val UNDERSET_CMDS = listOf("\\underset")
    private val COLOR_CMDS = listOf("\\color", "\\textcolor")
    private val TEXT_WRAPPER_CMDS = listOf("\\text", "\\textrm", "\\mathrm", "\\mathsf", "\\operatorname", "\\mbox", "\\hbox")
    private val STYLE_STRIP_CMDS = listOf("\\textit", "\\mathit", "\\displaystyle", "\\textstyle", "\\scriptstyle")
    @Volatile
    private var cachedSpeechWordRegex: Pair<String, Regex>? = null

    // Operators/symbols that can safely match even when immediately followed by a unit letter (e.g. `N\cdotm^2`)
    private val SAFE_PREFIX_EXACT_COMMANDS = setOf(
        "\\cdots", "\\ldots", "\\vdots", "\\ddots", "\\cdotp", "\\cdot", "\\times", "\\div", "\\pm", "\\mp",
        "\\approx", "\\approxeq", "\\simeq", "\\cong", "\\equiv", "\\odot", "\\oplus", "\\otimes", "\\ominus", "\\oslash",
        "\\propto", "\\therefore", "\\because", "\\implies", "\\impliedby", "\\infty", "\\partial", "\\nabla",
        "\\angle", "\\measuredangle", "\\sphericalangle", "\\triangle", "\\perp", "\\parallel",
        "\\degree", "\\celsius", "\\ohm", "\\angstrom", "\\AA", "\\hbar", "\\hslash", "\\ell", "\\aleph"
    )

    // Complete KaTeX symbol table, ordered longest-first with non-letter lookahead on alphabetic commands
    private val TEX_SYMBOL_PAIRS: List<Pair<String, String>> = listOf(
        "\\Longleftrightarrow" to "⟺",
        "\\longleftrightarrow" to "⟷",
        "\\rightleftharpoons" to "⇌",
        "\\Longrightarrow" to "⟹",
        "\\Longleftarrow" to "⟸",
        "\\longrightarrow" to "⟶",
        "\\longleftarrow" to "⟵",
        "\\sphericalangle" to "∢",
        "\\Leftrightarrow" to "⇔",
        "\\updownarrow" to "↕",
        "\\Updownarrow" to "⇕",
        "\\measuredangle" to "∡",
        "\\hookrightarrow" to "↪",
        "\\hookleftarrow" to "↩",
        "\\rightharpoonup" to "⇀",
        "\\rightharpoondown" to "⇁",
        "\\leftharpoonup" to "↼",
        "\\leftrightarrow" to "↔",
        "\\perthousand" to "‰",
        "\\blacksquare" to "■",
        "\\varepsilon" to "ε",
        "\\varnothing" to "∅",
        "\\Rightarrow" to "⇒",
        "\\Leftarrow" to "⇐",
        "\\rightarrow" to "→",
        "\\leftarrow" to "←",
        "\\longmapsto" to "⟼",
        "\\subseteq" to "⊆",
        "\\supseteq" to "⊇",
        "\\subsetneq" to "⊊",
        "\\supsetneq" to "⊋",
        "\\therefore" to "∴",
        "\\vartheta" to "ϑ",
        "\\varsigma" to "ς",
        "\\angstrom" to "Å",
        "\\approxeq" to "≊",
        "\\downarrow" to "↓",
        "\\Downarrow" to "⇓",
        "\\emptyset" to "∅",
        "\\impliedby" to "⇐",
        "\\parallel" to "∥",
        "\\triangle" to "△",
        "\\nparallel" to "∦",
        "\\bigoplus" to "⨁",
        "\\bigotimes" to "⨂",
        "\\bigcup" to "⋃",
        "\\bigcap" to "⋂",
        "\\bigvee" to "⋁",
        "\\bigwedge" to "⋀",
        "\\because" to "∵",
        "\\celsius" to "℃",
        "\\diamond" to "◇",
        "\\lozenge" to "◊",
        "\\implies" to "⇒",
        "\\partial" to "∂",
        "\\uparrow" to "↑",
        "\\Uparrow" to "⇑",
        "\\nearrow" to "↗",
        "\\searrow" to "↘",
        "\\swarrow" to "↙",
        "\\nwarrow" to "↖",
        "\\upsilon" to "υ",
        "\\Upsilon" to "Υ",
        "\\approx" to "≈",
        "\\propto" to "∝",
        "\\forall" to "∀",
        "\\exists" to "∃",
        "\\nexists" to "∄",
        "\\lambda" to "λ",
        "\\Lambda" to "Λ",
        "\\varphi" to "φ",
        "\\degree" to "°",
        "\\arcsin" to "arcsin",
        "\\arccos" to "arccos",
        "\\arctan" to "arctan",
        "\\limsup" to "lim sup",
        "\\liminf" to "lim inf",
        "\\setminus" to "∖",
        "\\otimes" to "⊗",
        "\\ominus" to "⊖",
        "\\oslash" to "⊘",
        "\\subset" to "⊂",
        "\\supset" to "⊃",
        "\\notin" to "∉",
        "\\infty" to "∞",
        "\\times" to "×",
        "\\equiv" to "≡",
        "\\simeq" to "≃",
        "\\ncong" to "≇",
        "\\oplus" to "⊕",
        "\\cdots" to "⋯",
        "\\ldots" to "…",
        "\\vdots" to "⋮",
        "\\ddots" to "⋱",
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
        "\\Sigma" to "Σ",
        "\\Omega" to "Ω",
        "\\nabla" to "∇",
        "\\prime" to "′",
        "\\aleph" to "ℵ",
        "\\beth" to "ℶ",
        "\\gimel" to "ℷ",
        "\\hslash" to "ℏ",
        "\\hbar" to "ℏ",
        "\\imath" to "ı",
        "\\jmath" to "ȷ",
        "\\micro" to "μ",
        "\\cong" to "≅",
        "\\asymp" to "≍",
        "\\doteq" to "≐",
        "\\preceq" to "⪯",
        "\\succeq" to "⪰",
        "\\models" to "⊨",
        "\\vdash" to "⊢",
        "\\dashv" to "⊣",
        "\\bowtie" to "⋈",
        "\\dagger" to "†",
        "\\ddagger" to "‡",
        "\\lfloor" to "⌊",
        "\\rfloor" to "⌋",
        "\\lceil" to "⌈",
        "\\rceil" to "⌉",
        "\\langle" to "⟨",
        "\\rangle" to "⟩",
        "\\backslash" to "\\",
        "\\square" to "□",
        "\\bullet" to "•",
        "\\coprod" to "∐",
        "\\iiiint" to "⨌",
        "\\iiint" to "∭",
        "\\oiint" to "∯",
        "\\iint" to "∬",
        "\\odot" to "⊙",
        "\\perp" to "⊥",
        "\\star" to "★",
        "\\cdot" to "·",
        "\\beta" to "β",
        "\\zeta" to "ζ",
        "\\iota" to "ι",
        "\\circ" to "°",
        "\\land" to "∧",
        "\\wedge" to "∧",
        "\\lnot" to "¬",
        "\\quad" to "  ",
        "\\qquad" to "    ",
        "\\enspace" to " ",
        "\\thinspace" to " ",
        "\\sinh" to "sinh",
        "\\cosh" to "cosh",
        "\\tanh" to "tanh",
        "\\coth" to "coth",
        "\\prod" to "∏",
        "\\oint" to "∮",
        "\\dots" to "…",
        "\\neq" to "≠",
        "\\leq" to "≤",
        "\\geq" to "≥",
        "\\nsim" to "≁",
        "\\nmid" to "∤",
        "\\sim" to "∼",
        "\\cup" to "∪",
        "\\cap" to "∩",
        "\\lor" to "∨",
        "\\vee" to "∨",
        "\\neg" to "¬",
        "\\div" to "÷",
        "\\ohm" to "Ω",
        "\\prec" to "≺",
        "\\succ" to "≻",
        "\\Vert" to "‖",
        "\\vert" to "|",
        "\\mapsto" to "↦",
        "\\gets" to "←",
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
        "\\sup" to "sup",
        "\\inf" to "inf",
        "\\max" to "max",
        "\\min" to "min",
        "\\det" to "det",
        "\\dim" to "dim",
        "\\gcd" to "gcd",
        "\\hom" to "hom",
        "\\ker" to "ker",
        "\\arg" to "arg",
        "\\deg" to "deg",
        "\\Pr" to "Pr",
        "\\bmod" to " mod ",
        "\\ell" to "ℓ",
        "\\top" to "⊤",
        "\\bot" to "⊥",
        "\\mid" to "∣",
        "\\iff" to "⇔",
        "\\ast" to "∗",
        "\\Re" to "ℜ",
        "\\Im" to "ℑ",
        "\\wp" to "℘",
        "\\AA" to "Å",
        "\\pm" to "±",
        "\\mp" to "∓",
        "\\ne" to "≠",
        "\\le" to "≤",
        "\\ge" to "≥",
        "\\ll" to "≪",
        "\\gg" to "≫",
        "\\in" to "∈",
        "\\ni" to "∋",
        "\\to" to "→",
        "\\mu" to "μ",
        "\\nu" to "ν",
        "\\xi" to "ξ",
        "\\pi" to "π",
        "\\Xi" to "Ξ",
        "\\Pi" to "Π",
        "\\Phi" to "Φ",
        "\\Psi" to "Ψ",
        "\\ln" to "ln",
        "\\lg" to "lg",
        "\\wr" to "≀"
    )

    private class TexTrieNode {
        val children = HashMap<Char, TexTrieNode>(4)
        var replacement: String? = null
        var allowSuffixLetter: Boolean = false
    }

    private val texTrieRoot: TexTrieNode = TexTrieNode().also { root ->
        for ((cmd, uni) in TEX_SYMBOL_PAIRS) {
            var node = root
            for (ch in cmd) {
                node = node.children.getOrPut(ch) { TexTrieNode() }
            }
            node.replacement = uni
            node.allowSuffixLetter = cmd in SAFE_PREFIX_EXACT_COMMANDS
        }
    }

    private fun expandTexSymbolsFast(input: String): String {
        if (!input.contains('\\')) return input
        val len = input.length
        var i = 0
        var sb: StringBuilder? = null
        while (i < len) {
            if (input[i] == '\\') {
                var node: TexTrieNode? = texTrieRoot
                var bestEnd = -1
                var bestRepl: String? = null
                var j = i
                while (j < len && node != null) {
                    node = node.children[input[j]]
                    j++
                    val repl = node?.replacement
                    if (repl != null) {
                        val valid = node!!.allowSuffixLetter ||
                            j >= len ||
                            (input[j] !in 'a'..'z' && input[j] !in 'A'..'Z')
                        if (valid) {
                            bestEnd = j
                            bestRepl = repl
                        }
                    }
                }
                if (bestRepl != null) {
                    if (sb == null) {
                        sb = StringBuilder(len)
                        sb.append(input, 0, i)
                    }
                    sb.append(bestRepl)
                    i = bestEnd
                    continue
                }
            }
            sb?.append(input[i])
            i++
        }
        return sb?.toString() ?: input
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
            !text.contains("](") &&
            !text.contains("http")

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
                synchronized(annotatedCache) { annotatedCache[cacheKey] }?.let { return@remember it }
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
                    synchronized(annotatedCache) { annotatedCache[cacheKey] = built }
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
            synchronized(tokenCache) { tokenCache[segment] }
                ?: collectTokens(segment).also { synchronized(tokenCache) { tokenCache[segment] = it } }
        } else {
            collectTokens(segment)
        }

        fun appendPlainWithSpeechHighlight(localStart: Int, localEndExclusive: Int, content: String) {
            val unescapedDollar = content.replace("\\$", "$")
            val hasBareTex = BARE_TEX_SNIPPET_REGEX.containsMatchIn(unescapedDollar)
            if (hasBareTex) {
                appendMathRichText(unescapeMarkdownPunctuation(unescapedDollar), baseItalic = false)
                return
            }
            val cleaned = unescapeMarkdownPunctuation(unescapedDollar)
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
                    if (mathContent.isNotEmpty()) {
                        appendInlineContent(MATH_ID, formatInlineLatex(token.payload))
                    } else {
                        appendMathRichText(token.payload, baseItalic = true)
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
        val key = highlightWord.trim()
        val cached = cachedSpeechWordRegex
        val pattern = cached?.takeIf { it.first == key }?.second
            ?: Regex("""(?i)\b${Regex.escape(key)}\b""").also { cachedSpeechWordRegex = key to it }
        return runCatching {
            val matches = pattern.findAll(text).toList()
            val targetMatch = matches.getOrNull(highlightOccurrence) ?: matches.firstOrNull()
            targetMatch?.range
        }.getOrNull()
    }

    private fun collectTokens(text: String): List<Token> {
        val hasBacktick = text.contains('`')
        val hasBackslash = text.contains('\\')
        val hasDollar = text.contains('$')
        val hasMark = text.contains("==") || text.contains("<mark", ignoreCase = true)
        val hasStar = text.contains('*')
        val hasLink = text.contains("](")
        val hasHttp = text.contains("http")
        if (!hasBacktick && !hasBackslash && !hasDollar && !hasMark && !hasStar && !hasLink && !hasHttp) {
            return emptyList()
        }

        val tokens = mutableListOf<Token>()

        fun add(range: IntRange, type: ContentType, payload: String, label: String? = null) {
            if (range.first >= 0 && range.last < text.length) {
                tokens += Token(range, type, payload, label)
            }
        }

        // Backtick code & explicit math spans take precedence over italic `*` / `$` scanning
        if (hasBacktick) {
            CODE_REGEX.findAll(text).forEach {
                add(it.range, ContentType.CODE, it.groupValues[1])
            }
        }
        if (hasBackslash) {
            MATH_PARENS_REGEX.findAll(text).forEach {
                add(it.range, ContentType.MATH, it.groupValues[1])
            }
            MATH_BRACKETS_REGEX.findAll(text).forEach {
                add(it.range, ContentType.MATH, it.groupValues[1])
            }
        }
        if (hasDollar) {
            MATH_TEX_DOLLAR_REGEX.findAll(text).forEach {
                add(it.range, ContentType.MATH, it.groupValues[1])
            }
            MATH_REGEX.findAll(text).forEach {
                add(it.range, ContentType.MATH, it.groupValues[1])
            }
        }
        fun endpointInsideProtected(range: IntRange): Boolean = tokens.any { t ->
            (t.contentType == ContentType.CODE || t.contentType == ContentType.MATH) &&
                (range.first in t.range || range.last in t.range)
        }
        if (hasMark) {
            MARK_REGEX.findAll(text).forEach { m ->
                if (!endpointInsideProtected(m.range)) {
                    val payload = m.groupValues[1].ifEmpty { m.groupValues[2] }
                    add(m.range, ContentType.HIGHLIGHT, payload)
                }
            }
        }
        if (hasStar) {
            if (text.contains("**")) {
                BOLD_REGEX.findAll(text).forEach { m ->
                    if (!endpointInsideProtected(m.range)) add(m.range, ContentType.BOLD, m.groupValues[1])
                }
            }
            ITALIC_REGEX.findAll(text).forEach { m ->
                if (!endpointInsideProtected(m.range)) add(m.range, ContentType.ITALIC, m.groupValues[1])
            }
        }
        if (hasLink) {
            LINK_REGEX.findAll(text).forEach { m ->
                if (!endpointInsideProtected(m.range)) add(m.range, ContentType.LINK, m.groupValues[2], m.groupValues[1])
            }
        }
        if (hasHttp) {
            BARE_URL_REGEX.findAll(text).forEach { m ->
                val overlaps = tokens.any { t -> t.range.first <= m.range.last && m.range.first <= t.range.last }
                if (!overlaps) add(m.range, ContentType.LINK, m.value, m.value)
            }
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

    private fun readOptionalBracketGroup(s: String, startIdx: Int): Pair<String, Int>? {
        var idx = startIdx
        while (idx < s.length && s[idx].isWhitespace()) idx++
        if (idx >= s.length || s[idx] != '[') return null
        var depth = 0
        var i = idx
        while (i < s.length) {
            val c = s[i]
            if (c == '[') depth++
            else if (c == ']') {
                depth--
                if (depth == 0) {
                    return s.substring(idx + 1, i) to (i + 1)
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
        while (idx >= 0 && guard++ < 48) {
            val openIdx = idx + command.length
            val parsed = readBalancedGroup(s, openIdx) ?: break
            val inner = parsed.first
            val endIdx = parsed.second
            s = s.substring(0, idx) + transform(inner) + s.substring(endIdx)
            idx = s.indexOf(marker)
        }
        return s
    }

    private fun replaceTwoArgCommand(input: String, commands: List<String>, transform: (String, String) -> String): String {
        var s = input
        var guard = 0
        while (guard++ < 32) {
            var bestIdx = Int.MAX_VALUE
            var bestCmd: String? = null
            for (cmd in commands) {
                val idx = s.indexOf("$cmd{")
                if (idx in 0 until bestIdx) {
                    bestIdx = idx
                    bestCmd = cmd
                }
            }
            val matchedCmd = bestCmd ?: break
            val first = readBalancedGroup(s, bestIdx + matchedCmd.length) ?: break
            var nextIdx = first.second
            while (nextIdx < s.length && s[nextIdx].isWhitespace()) nextIdx++
            val second = readBalancedGroup(s, nextIdx) ?: break
            s = s.substring(0, bestIdx) + transform(first.first, second.first) + s.substring(second.second)
        }
        return s
    }

    private fun expandSqrt(input: String): String {
        var s = input
        var guard = 0
        while (guard++ < 24) {
            val idx = s.indexOf("\\sqrt")
            if (idx < 0) break
            val after = idx + 5
            if (after < s.length && s[after].isLetter()) break
            val opt = readOptionalBracketGroup(s, after)
            val braceStart = opt?.second ?: run {
                var p = after
                while (p < s.length && s[p].isWhitespace()) p++
                p
            }
            val body = readBalancedGroup(s, braceStart) ?: break
            val bodyNorm = normalizeLatexCommandsForText(body.first).trim()
            val visibleLen = stripStyleMarkers(bodyNorm).length
            val wrapped = if (visibleLen == 1) bodyNorm else "($bodyNorm)"
            val replacement = when (opt?.first?.trim()) {
                null -> "√$wrapped"
                "3" -> "∛$wrapped"
                "4" -> "∜$wrapped"
                else -> "${toSuperscript(formatInlineLatex(opt.first).trim())}√$wrapped"
            }
            s = s.substring(0, idx) + replacement + s.substring(body.second)
        }
        return s
    }

    private fun expandReactionArrows(input: String): String {
        var s = input
        for ((cmd, sym) in REACTION_ARROW_CMDS) {
            var guard = 0
            while (guard++ < 16) {
                val idx = s.indexOf(cmd)
                if (idx < 0) break
                val after = idx + cmd.length
                val belowOpt = readOptionalBracketGroup(s, after)
                val bracePos = belowOpt?.second ?: run {
                    var p = after
                    while (p < s.length && s[p].isWhitespace()) p++
                    p
                }
                val above = readBalancedGroup(s, bracePos) ?: break
                val a = normalizeLatexCommandsForText(above.first).trim()
                val b = belowOpt?.first?.let { normalizeLatexCommandsForText(it).trim() }.orEmpty()
                val label = when {
                    a.isNotEmpty() && b.isNotEmpty() -> " [$a/$b] "
                    a.isNotEmpty() -> " [$a] "
                    else -> ""
                }
                s = s.substring(0, idx) + "$sym$label" + s.substring(above.second)
            }
        }
        return s
    }

    internal fun expandChemMhchemInline(rawChem: String): String {
        var chem = rawChem.trim()
        // Reversible & single arrows with optional `[above][below]`
        chem = CHEM_REV_ARROW_REGEX.replace(chem) { m ->
            val a = m.groupValues[1].trim()
            val b = m.groupValues[2].trim()
            val cond = when {
                a.isNotEmpty() && b.isNotEmpty() -> "$a/$b"
                a.isNotEmpty() -> a
                else -> b
            }
            if (cond.isNotEmpty()) " ⇌[$cond] " else " ⇌ "
        }
        chem = CHEM_SINGLE_ARROW_REGEX.replace(chem) { m ->
            val a = m.groupValues[1].trim()
            val b = m.groupValues[2].trim()
            val cond = when {
                a.isNotEmpty() && b.isNotEmpty() -> "$a/$b"
                a.isNotEmpty() -> a
                else -> b
            }
            if (cond.isNotEmpty()) " →[$cond] " else " → "
        }
        chem = chem.replace("<-", " ← ")
            .replace("*", "·")
        // Convert trailing bare charge like `SO4^2-` or `Fe^3+` or `Cl-` at end of ion before subscripting counts
        chem = CHEM_SUP_BRACE_REGEX.replace(chem) { "\uE010${it.groupValues[1]}\uE011" }
        chem = CHEM_SUP_CHARGE_REGEX.replace(chem) { "\uE010${it.groupValues[1]}\uE011" }
        // Formula digits immediately after element/group become subscripts (`H2O`, `SO4`) while preserving leading coefficients (`2H2`)
        chem = CHEM_SUB_COUNT_REGEX.replace(chem) { "${it.groupValues[1]}_{${it.groupValues[2]}}" }
        chem = chem.replace("\uE010", "^{").replace("\uE011", "}")
        return chem
    }

    internal fun expandPhysicalUnitInline(rawPu: String): String {
        return PU_SCI_REGEX.replace(rawPu.trim(), "$1 × 10^{$2}")
            .replace("*", "·")
            .replace("//", "/")
    }

    /**
     * Converts raw TeX into clean Unicode text (used for plain-string fallbacks, search, TTS, and tests).
     * Notice `^\circ`, `^{\circ}`, `\AA`, `\ce{...}`, `\pu{...}`, `\sqrt[n]{x}`, `\binom{n}{k}`, `\mathbb`,
     * and `\mathcal` are all resolved cleanly.
     */
    internal fun formatInlineLatex(raw: String): String {
        val s = normalizeLatexCommandsForText(raw)
        var out = s
        // Resolve super/subscripts to Unicode strings after stripping style markers
        out = SUP_BRACE_REGEX.replace(out) { toSuperscript(stripStyleMarkers(it.groupValues[1])) }
        out = SUP_CHAR_REGEX.replace(out) { toSuperscript(stripStyleMarkers(it.groupValues[1])) }
        out = SUB_BRACE_REGEX.replace(out) { toSubscript(stripStyleMarkers(it.groupValues[1])) }
        out = SUB_CHAR_REGEX.replace(out) { toSubscript(stripStyleMarkers(it.groupValues[1])) }
        return stripStyleMarkers(out)
            .replace("{", "")
            .replace("}", "")
            .replace("\uE001", "{")
            .replace("\uE002", "}")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Renders TeX math/chemistry directly onto [AnnotatedString.Builder] using native Compose
     * `BaselineShift.Superscript` / `BaselineShift.Subscript`, upright `\text`/`\mathrm`,
     * bold `\mathbf`, and underline `\underline` spans — so ANY subscript (`p_z`, `x_{max}`,
     * `CO_3^{2-}`) or superscript (`10^{-11}`, `120^\circ`) renders cleanly.
     */
    private fun AnnotatedString.Builder.appendMathRichText(raw: String, baseItalic: Boolean) {
        appendMathWithSubSupAndFonts(raw, baseItalic)
    }

    private fun AnnotatedString.Builder.appendMathWithSubSupAndFonts(raw: String, baseItalic: Boolean) {
        var s = normalizeLatexCommandsForText(raw)
        // Encode remaining `^{...}` / `^c` / `_{...}` / `_c` into unambiguous private-use markers BEFORE stripping literal `{` `}`
        s = SUP_BRACE_REGEX.replace(s) { "\uE030${it.groupValues[1]}\uE031" }
        s = SUP_CHAR_REGEX.replace(s) { "\uE030${it.groupValues[1]}\uE031" }
        s = SUB_BRACE_REGEX.replace(s) { "\uE032${it.groupValues[1]}\uE033" }
        s = SUB_CHAR_REGEX.replace(s) { "\uE032${it.groupValues[1]}\uE033" }
        s = s.replace("{", "")
            .replace("}", "")
            .replace("\uE001", "{")
            .replace("\uE002", "}")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        val baseStyle = if (baseItalic) {
            SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Medium)
        } else {
            SpanStyle()
        }

        var inUpright = 0
        var inBold = 0
        var inUnderline = 0
        var inMono = 0
        var i = 0
        val buf = StringBuilder()

        fun flushBuf(extra: SpanStyle? = null) {
            if (buf.isEmpty()) return
            val chunk = buf.toString()
            buf.setLength(0)
            var style = baseStyle
            if (inUpright > 0) style = style.merge(SpanStyle(fontStyle = FontStyle.Normal))
            if (inBold > 0) style = style.merge(SpanStyle(fontWeight = FontWeight.Bold))
            if (inUnderline > 0) style = style.merge(SpanStyle(textDecoration = TextDecoration.Underline))
            if (inMono > 0) style = style.merge(SpanStyle(fontFamily = FontFamily.Monospace, fontStyle = FontStyle.Normal))
            if (extra != null) style = style.merge(extra)
            withStyle(style) { append(chunk) }
        }

        while (i < s.length) {
            when (val ch = s[i]) {
                '\uE020' -> { flushBuf(); inUpright++; i++ }
                '\uE021' -> { flushBuf(); inUpright = (inUpright - 1).coerceAtLeast(0); i++ }
                '\uE022' -> { flushBuf(); inBold++; i++ }
                '\uE023' -> { flushBuf(); inBold = (inBold - 1).coerceAtLeast(0); i++ }
                '\uE024' -> { flushBuf(); inUnderline++; i++ }
                '\uE025' -> { flushBuf(); inUnderline = (inUnderline - 1).coerceAtLeast(0); i++ }
                '\uE026' -> { flushBuf(); inMono++; i++ }
                '\uE027' -> { flushBuf(); inMono = (inMono - 1).coerceAtLeast(0); i++ }
                '\uE030' -> {
                    flushBuf()
                    val end = s.indexOf('\uE031', i + 1)
                    if (end > i) {
                        val rawPayload = s.substring(i + 1, end).trim()
                        val isUprightScript = rawPayload.contains('\uE020') || inUpright > 0
                        val payload = stripStyleMarkers(rawPayload)
                        if (payload == "°" || payload == "′" || payload == "″" || payload == "†") {
                            // Degree / prime sit naturally at full height on the glyph baseline without tiny shrink
                            withStyle(baseStyle.merge(SpanStyle(fontStyle = FontStyle.Normal))) { append(payload) }
                        } else {
                            val uni = toSuperscript(payload)
                            if (!uni.startsWith("^")) {
                                withStyle(baseStyle) { append(uni) }
                            } else {
                                withStyle(
                                    baseStyle.merge(
                                        SpanStyle(
                                            baselineShift = BaselineShift.Superscript,
                                            fontSize = 0.72.em,
                                            fontStyle = if (isUprightScript) FontStyle.Normal else baseStyle.fontStyle
                                        )
                                    )
                                ) { append(payload) }
                            }
                        }
                        i = end + 1
                    } else {
                        i++
                    }
                }
                '\uE032' -> {
                    flushBuf()
                    val end = s.indexOf('\uE033', i + 1)
                    if (end > i) {
                        val rawPayload = s.substring(i + 1, end).trim()
                        val isUprightScript = rawPayload.contains('\uE020') || inUpright > 0
                        val payload = stripStyleMarkers(rawPayload)
                        val uni = toSubscript(payload)
                        if (!uni.startsWith("_")) {
                            withStyle(baseStyle) { append(uni) }
                        } else {
                            withStyle(
                                baseStyle.merge(
                                    SpanStyle(
                                        baselineShift = BaselineShift.Subscript,
                                        fontSize = 0.72.em,
                                        fontStyle = if (isUprightScript) FontStyle.Normal else baseStyle.fontStyle
                                    )
                                )
                            ) { append(payload) }
                        }
                        i = end + 1
                    } else {
                        i++
                    }
                }
                else -> {
                    buf.append(ch)
                    i++
                }
            }
        }
        flushBuf()
    }

    private fun normalizeLatexCommandsForText(raw: String): String {
        var s = raw.trim()
        // Handle \left / \right & \big / \Big sizing delimiters BEFORE symbol pass
        s = s.replace("\\left(", "(")
            .replace("\\right)", ")")
            .replace("\\left[", "[")
            .replace("\\right]", "]")
            .replace("\\left|", "|")
            .replace("\\right|", "|")
            .replace("\\left\\{", "{")
            .replace("\\right\\}", "}")
            .replace("\\left\\langle", "⟨")
            .replace("\\right\\rangle", "⟩")
            .replace("\\left\\|", "‖")
            .replace("\\right\\|", "‖")
            .replace("\\left.", "")
            .replace("\\right.", "")
            .replace(TEX_LEFT_RIGHT_REGEX, "")

        // Escaped punctuation literals and control spaces
        s = s.replace("\\%", "%")
            .replace("\\$", "$")
            .replace("\\_", "_")
            .replace("\\{", "\uE001")
            .replace("\\}", "\uE002")
            .replace("\\#", "#")
            .replace("\\&", "&")
            .replace("\\ ", " ")
            .replace("\\,", " ")
            .replace("\\;", " ")
            .replace("\\:", " ")
            .replace("\\>", " ")
            .replace("\\!", "")

        // Pre-handle `^\circ`, `^{\circ}`, `^\degree`, `\mathrm{°}` BEFORE symbol expansion so caret never leaks!
        if (s.contains('^')) {
            s = TEX_CIRC_BRACE_REGEX.replace(s, "°")
            s = TEX_CIRC_BARE_REGEX.replace(s, "°")
            s = TEX_DOUBLE_PRIME_REGEX.replace(s, "″")
            s = TEX_PRIME_BRACE_REGEX.replace(s, "′")
            s = TEX_PRIME_BARE_REGEX.replace(s, "′")
        }

        // Chemistry & Units inline wrappers
        s = replaceSingleArgCommand(s, "\\ce") { inner -> "\uE020${expandChemMhchemInline(inner)}\uE021" }
        s = replaceSingleArgCommand(s, "\\pu") { inner -> "\uE020${expandPhysicalUnitInline(inner)}\uE021" }
        s = replaceSingleArgCommand(s, "\\lewis") { inner ->
            inner.replace("d", "•").replace("x", "×").replace("->", "→").trim()
        }
        s = replaceSingleArgCommand(s, "\\electron") { inner ->
            inner.replace("d", "•").replace("x", "×").replace("->", "→").trim()
        }
        s = replaceSingleArgCommand(s, "\\chemfig") { it.replace("-", "—").replace("=", "═").trim() }

        // Reaction arrows with optional `[below]` & `{above}`
        s = expandReactionArrows(s)

        // Two-arg structural commands: fractions, binomials, stacking (keep un-flattened until final sub/sup pass)
        s = replaceTwoArgCommand(s, FRAC_CMDS) { num, den ->
            val nNorm = normalizeLatexCommandsForText(num).trim()
            val dNorm = normalizeLatexCommandsForText(den).trim()
            val nVis = stripStyleMarkers(nNorm)
            val dVis = stripStyleMarkers(dNorm)
            val nFmt = if (nVis.length > 1 && !nVis.startsWith("(") && !nVis.endsWith(")")) "($nNorm)" else nNorm
            val dFmt = if (dVis.length > 1 && !dVis.startsWith("(") && !dVis.endsWith(")")) "($dNorm)" else dNorm
            "$nFmt/$dFmt"
        }
        s = replaceTwoArgCommand(s, BINOM_CMDS) { n, k ->
            "C(${normalizeLatexCommandsForText(n).trim()}, ${normalizeLatexCommandsForText(k).trim()})"
        }
        s = replaceTwoArgCommand(s, OVERSET_CMDS) { top, base ->
            "${normalizeLatexCommandsForText(base).trim()}[${normalizeLatexCommandsForText(top).trim()}]"
        }
        s = replaceTwoArgCommand(s, UNDERSET_CMDS) { bot, base ->
            "${normalizeLatexCommandsForText(base).trim()}_{${normalizeLatexCommandsForText(bot).trim()}}"
        }
        s = replaceTwoArgCommand(s, COLOR_CMDS) { _, body -> body }

        // Roots (including nth roots `\sqrt[3]{8}`)
        s = expandSqrt(s)

        // Font & accent families
        s = replaceSingleArgCommand(s, "\\mathbb") { inner -> inner.map { toMathBlackboard(it) }.joinToString("") }
        s = replaceSingleArgCommand(s, "\\mathcal") { inner -> inner.map { toMathScript(it) }.joinToString("") }
        s = replaceSingleArgCommand(s, "\\mathfrak") { inner -> inner.map { toMathFraktur(it) }.joinToString("") }
        s = replaceSingleArgCommand(s, "\\mathbf") { "\uE022${normalizeLatexCommandsForText(it)}\uE023" }
        s = replaceSingleArgCommand(s, "\\boldsymbol") { "\uE022${normalizeLatexCommandsForText(it)}\uE023" }
        s = replaceSingleArgCommand(s, "\\bm") { "\uE022${normalizeLatexCommandsForText(it)}\uE023" }
        s = replaceSingleArgCommand(s, "\\textbf") { "\uE022\uE020$it\uE021\uE023" }
        s = replaceSingleArgCommand(s, "\\underline") { "\uE024${normalizeLatexCommandsForText(it)}\uE025" }
        s = replaceSingleArgCommand(s, "\\texttt") { "\uE026$it\uE027" }
        s = replaceSingleArgCommand(s, "\\mathtt") { "\uE026$it\uE027" }
        s = replaceSingleArgCommand(s, "\\boxed") { "[${normalizeLatexCommandsForText(it).trim()}]" }
        s = replaceSingleArgCommand(s, "\\cancel") { "\u20E0$it" }
        s = replaceSingleArgCommand(s, "\\vec") { "${normalizeLatexCommandsForText(it).trim()}\u20D7" }
        s = replaceSingleArgCommand(s, "\\overrightarrow") { "${normalizeLatexCommandsForText(it).trim()}\u20D7" }
        s = replaceSingleArgCommand(s, "\\hat") { "${normalizeLatexCommandsForText(it).trim()}\u0302" }
        s = replaceSingleArgCommand(s, "\\widehat") { "${normalizeLatexCommandsForText(it).trim()}\u0302" }
        s = replaceSingleArgCommand(s, "\\bar") { "${normalizeLatexCommandsForText(it).trim()}\u0304" }
        s = replaceSingleArgCommand(s, "\\overline") { "${normalizeLatexCommandsForText(it).trim()}\u0304" }
        s = replaceSingleArgCommand(s, "\\tilde") { "${normalizeLatexCommandsForText(it).trim()}\u0303" }
        s = replaceSingleArgCommand(s, "\\widetilde") { "${normalizeLatexCommandsForText(it).trim()}\u0303" }
        s = replaceSingleArgCommand(s, "\\dot") { "${normalizeLatexCommandsForText(it).trim()}\u0307" }
        s = replaceSingleArgCommand(s, "\\ddot") { "${normalizeLatexCommandsForText(it).trim()}\u0308" }
        s = replaceSingleArgCommand(s, "\\mathring") { "${normalizeLatexCommandsForText(it).trim()}\u030A" }
        s = replaceSingleArgCommand(s, "\\pmod") { " (mod ${normalizeLatexCommandsForText(it).trim()})" }

        TEXT_WRAPPER_CMDS.forEach { cmd ->
            s = replaceSingleArgCommand(s, cmd) { "\uE020${expandTextArg(it)}\uE021" }
        }
        STYLE_STRIP_CMDS.forEach { cmd ->
            s = replaceSingleArgCommand(s, cmd) { it }
        }
        s = s.replace("\\displaystyle", "").replace("\\textstyle", "").replace("\\limits", "")

        return expandTexSymbolsFast(s)
    }

    private fun expandTextArg(inner: String): String = expandTexSymbolsFast(inner)

    private fun toMathBlackboard(ch: Char): String = when (ch) {
        'C' -> "ℂ"; 'H' -> "ℍ"; 'N' -> "ℕ"; 'P' -> "ℙ"; 'Q' -> "ℚ"; 'R' -> "ℝ"; 'Z' -> "ℤ"
        in 'A'..'Z' -> String(Character.toChars(0x1D538 + (ch - 'A')))
        in 'a'..'z' -> String(Character.toChars(0x1D552 + (ch - 'a')))
        else -> ch.toString()
    }

    private fun toMathScript(ch: Char): String = when (ch) {
        'B' -> "ℬ"; 'E' -> "ℰ"; 'F' -> "ℱ"; 'H' -> "ℋ"; 'I' -> "ℐ"; 'L' -> "ℒ"; 'M' -> "ℳ"; 'R' -> "ℛ"
        in 'A'..'Z' -> String(Character.toChars(0x1D49C + (ch - 'A')))
        else -> ch.toString()
    }

    private fun toMathFraktur(ch: Char): String = when (ch) {
        'C' -> "ℭ"; 'H' -> "ℌ"; 'I' -> "ℑ"; 'R' -> "ℜ"; 'Z' -> "ℨ"
        in 'A'..'Z' -> String(Character.toChars(0x1D504 + (ch - 'A')))
        in 'a'..'z' -> String(Character.toChars(0x1D51E + (ch - 'a')))
        else -> ch.toString()
    }

    private fun stripStyleMarkers(input: String): String = input
        .replace("\uE020", "")
        .replace("\uE021", "")
        .replace("\uE022", "")
        .replace("\uE023", "")
        .replace("\uE024", "")
        .replace("\uE025", "")
        .replace("\uE026", "")
        .replace("\uE027", "")

    private fun toSuperscript(raw: String): String {
        if (raw == "°" || raw == "′" || raw == "″" || raw == "†") return raw
        val map = mapOf(
            '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
            '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
            '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
            'n' to 'ⁿ', 'i' to 'ⁱ', '°' to '°'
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
