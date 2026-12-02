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
    private val MATH_REGEX = Regex("""(?<!\\)\$(?!\s)([^\$\n]+?)(?<!\s)\$""")

    private data class Token(
        val range: IntRange,
        val contentType: ContentType,
        val payload: String,
        val label: String? = null
    )

    private enum class ContentType { BOLD, ITALIC, CODE, LINK, MATH, HIGHLIGHT }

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
            val tokens = collectTokens(text)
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
                            if (mathContent.isNotEmpty()) {
                                appendInlineContent(MATH_ID, token.payload)
                            } else {
                                withStyle(SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic)) {
                                    append(token.payload)
                                }
                            }
                        }
                    }
                    cursor = token.range.last + 1
                }
                if (cursor < text.length) {
                    appendPlainWithSpeechHighlight(cursor, text.length, text.substring(cursor))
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
        MATH_REGEX.findAll(text).forEach {
            add(it.range, ContentType.MATH, it.groupValues[1])
        }

        return tokens
    }
}
