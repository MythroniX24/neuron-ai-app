package com.neuron.ai.ui.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import com.neuron.ai.ui.components.rememberHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.core.settings.ResponseSpacing
import com.neuron.ai.ui.components.FullScreenImage
import com.neuron.ai.ui.components.LocalImageOpener
import com.neuron.ai.ui.components.NeuronAsyncImage
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing

/**
 * Renders parsed markdown blocks with the Neuron design system. Code blocks
 * get language label, copy button, syntax highlighting and horizontal scroll;
 * display math renders via JLatexMath with graceful fallback.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    /** AI-selected spacing, independently for prose and lists. */
    spacing: ReplySpacingProfile = ReplySpacingProfile(),
    /** Active word to highlight for real-time karaoke read-aloud. */
    highlightWord: String? = null,
    /** Exact occurrence index of highlightWord to highlight (0-indexed). */
    highlightOccurrence: Int = 0,
    /** Keep false inside LazyColumn feed rows to avoid scroll jank & hierarchy crashes; true only in static viewers. */
    selectable: Boolean = false,
    /** When true, caches completed leading paragraphs separately so streaming deltas only re-parse the tail. */
    streaming: Boolean = false
) {
    if (streaming && highlightWord == null) {
        val (stablePrefix, activeTail) = remember(markdown) {
            com.neuron.ai.core.agent.MarkdownStreamSplitter.splitStablePrefix(markdown)
        }
        val prefixBlocks = remember(stablePrefix) {
            if (stablePrefix.isEmpty()) emptyList() else MarkdownParser.parse(stablePrefix, cacheResult = true)
        }
        val tailBlocks = remember(activeTail) {
            if (activeTail.isEmpty()) emptyList() else MarkdownParser.parse(activeTail, cacheResult = false)
        }
        val prefixStudioFiles = remember(prefixBlocks) {
            com.neuron.ai.ui.chat.ChatFeedChunker.collectStudioFiles(prefixBlocks)
        }
        val tailStudioFiles = remember(tailBlocks) {
            com.neuron.ai.ui.chat.ChatFeedChunker.collectStudioFiles(tailBlocks)
        }
        val allStudioFiles = remember(prefixStudioFiles, tailStudioFiles) {
            if (tailStudioFiles.isEmpty()) prefixStudioFiles
            else if (prefixStudioFiles.isEmpty()) tailStudioFiles
            else prefixStudioFiles + tailStudioFiles
        }
        val streamingContent: @Composable () -> Unit = {
            Column(modifier = modifier) {
                if (prefixBlocks.isNotEmpty()) {
                    MarkdownBlocksView(
                        blocks = prefixBlocks,
                        spacing = spacing,
                        selectable = false,
                        studioFiles = allStudioFiles
                    )
                }
                if (prefixBlocks.isNotEmpty() && tailBlocks.isNotEmpty()) {
                    Spacer(Modifier.height(Spacing.sm * spacing.gap.blockGapScale))
                }
                if (tailBlocks.isNotEmpty()) {
                    MarkdownBlocksView(
                        blocks = tailBlocks,
                        spacing = spacing,
                        selectable = false,
                        studioFiles = allStudioFiles,
                        streamingTail = true
                    )
                }
            }
        }
        if (selectable) {
            SelectionContainer { streamingContent() }
        } else {
            streamingContent()
        }
        return
    }

    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    val studioFiles = remember(blocks) {
        com.neuron.ai.ui.chat.ChatFeedChunker.collectStudioFiles(blocks)
    }

    MarkdownBlocksView(
        blocks = blocks,
        modifier = modifier,
        spacing = spacing,
        highlightWord = highlightWord,
        highlightOccurrence = highlightOccurrence,
        selectable = selectable,
        studioFiles = studioFiles
    )
}

/**
 * Renders an already-parsed list of [MdBlock]s cleanly inside a virtualized [LazyColumn]
 * chunk or container without re-parsing markdown or duplicating Studio file context.
 */
@Composable
fun MarkdownBlocksView(
    blocks: List<MdBlock>,
    modifier: Modifier = Modifier,
    spacing: ReplySpacingProfile = ReplySpacingProfile(),
    highlightWord: String? = null,
    highlightOccurrence: Int = 0,
    selectable: Boolean = false,
    studioFiles: List<com.neuron.ai.ui.files.StudioFile> = remember(blocks) {
        com.neuron.ai.ui.chat.ChatFeedChunker.collectStudioFiles(blocks)
    },
    streamingTail: Boolean = false
) {
    if (blocks.isEmpty()) return

    var targetBlockIndex = -1
    var occurrenceInTargetBlock = -1

    val speechPattern = remember(highlightWord) {
        highlightWord?.trim()?.takeIf { it.isNotEmpty() }?.let { word ->
            Regex("""(?i)\b${Regex.escape(word)}\b""")
        }
    }

    if (speechPattern != null) {
        var globalMatchesSeen = 0
        for (i in blocks.indices) {
            val block = blocks[i]
            val blockText = when (block) {
                is MdBlock.Paragraph -> block.text
                is MdBlock.Heading -> block.text
                is MdBlock.Quote -> block.text
                is MdBlock.ListBlock -> block.items.joinToString(" ") { it.text }
                else -> ""
            }
            val countInBlock = speechPattern.findAll(blockText).count()
            if (countInBlock > 0 && highlightOccurrence < globalMatchesSeen + countInBlock) {
                targetBlockIndex = i
                occurrenceInTargetBlock = highlightOccurrence - globalMatchesSeen
                break
            }
            globalMatchesSeen += countInBlock
        }
    }

    CompositionLocalProvider(com.neuron.ai.ui.files.LocalMessageStudioFiles provides studioFiles) {
        val contentColumn: @Composable () -> Unit = {
            Column(modifier = modifier) {
                blocks.forEachIndexed { index, block ->
                    key(index, block::class) {
                        val isTarget = index == targetBlockIndex
                        BlockView(
                            block = block,
                            spacing = spacing,
                            highlightWord = if (isTarget) highlightWord else null,
                            highlightOccurrence = if (isTarget) occurrenceInTargetBlock else 0,
                            isStreamingTailBlock = streamingTail && index == blocks.lastIndex
                        )
                        if (index != blocks.lastIndex) {
                            // The paragraph-gap choice is its own setting: it never rides
                            // along with the line-spacing choice.
                            Spacer(Modifier.height(Spacing.sm * spacing.gap.blockGapScale))
                        }
                    }
                }
            }
        }
        if (selectable) {
            SelectionContainer { contentColumn() }
        } else {
            contentColumn()
        }
    }
}

/**
 * Scales a design-system style's line height (never its font size) and pins
 * [LineHeightStyle] so the extra leading is actually visible. Without it the
 * first/last line's leading is trimmed and "line spacing" appears to do
 * nothing — which is exactly how it read before.
 */
private fun TextStyle.withResponseSpacing(spacing: ResponseSpacing): TextStyle {
    val base = lineHeight
    val scaled = if (base != TextUnit.Unspecified) {
        (base.value * spacing.lineHeightScale).sp
    } else {
        (fontSize.value * DEFAULT_LINE_HEIGHT_RATIO * spacing.lineHeightScale).sp
    }
    return copy(
        lineHeight = scaled,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None
        )
    )
}

private const val DEFAULT_LINE_HEIGHT_RATIO = 1.5f

@Composable
private fun BlockView(
    block: MdBlock,
    spacing: ReplySpacingProfile,
    highlightWord: String? = null,
    highlightOccurrence: Int = 0,
    isStreamingTailBlock: Boolean = false
) {
    val paragraph = spacing.paragraph
    val list = spacing.list
    when (block) {
        is MdBlock.Heading -> Text(
            text = InlineMarkdown.toAnnotatedString(
                block.text,
                highlightWord = highlightWord,
                highlightOccurrence = highlightOccurrence
            ),
            style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall.withResponseSpacing(paragraph)
                2 -> MaterialTheme.typography.titleLarge.withResponseSpacing(paragraph)
                else -> MaterialTheme.typography.titleMedium.withResponseSpacing(paragraph)
            },
            fontWeight = FontWeight.SemiBold
        )

        is MdBlock.Paragraph -> Text(
            text = InlineMarkdown.toAnnotatedString(
                block.text,
                highlightWord = highlightWord,
                highlightOccurrence = highlightOccurrence
            ),
            style = MaterialTheme.typography.bodyLarge.withResponseSpacing(paragraph)
        )

        // A picture from the web, user attachment, or AI generated image:
        // Ultra-fast sub-millisecond cached rendering, real aspect ratio,
        // tappable to open full-screen (cross to close, download at top right).
        is MdBlock.Image -> DisableSelection {
            val opener = LocalImageOpener.current
            NeuronAsyncImage(
                model = block.url,
                contentDescription = block.alt.ifBlank { "Image" },
                contentScale = ContentScale.Crop,
                minHeight = 160.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .clip(RoundedCornerShape(Radius.md)),
                onClick = { opener(FullScreenImage(block.url, block.alt)) }
            )
        }

        // Consecutive markdown images rendered seamlessly as Photo Collage or Horizontal Slider
        is MdBlock.ImageGroup -> DisableSelection {
            val gallery = remember(block) {
                com.neuron.ai.core.conversation.MediaGallerySet(
                    layout = block.layout,
                    items = block.images.map { img ->
                        val isUrl = img.url.startsWith("http", true) ||
                            img.url.startsWith("content:", true) ||
                            img.url.startsWith("file:", true) ||
                            img.url.startsWith("data:", true)
                        com.neuron.ai.core.conversation.MediaGalleryItem(
                            title = img.alt,
                            imageUrl = if (isUrl) img.url else null,
                            imageQuery = if (!isUrl) img.url.removePrefix("image://").removePrefix("img://") else img.alt
                        )
                    }
                )
            }
            com.neuron.ai.ui.chat.MediaGalleryCard(
                gallery = gallery,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        is MdBlock.MediaGalleryBlock -> DisableSelection {
            val parsed = remember(block.json, block.layoutHint) {
                com.neuron.ai.core.conversation.MediaGalleryParser.parse(block.json, block.layoutHint)
            }
            if (parsed != null) {
                com.neuron.ai.ui.chat.MediaGalleryCard(
                    gallery = parsed,
                    modifier = Modifier.padding(vertical = Spacing.xs)
                )
            } else {
                val isStreaming = !block.json.trim().endsWith("}") && !block.json.trim().endsWith("]")
                if (isStreaming) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(Radius.md))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                            .padding(Spacing.md)
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("Preparing visual gallery…", style = MaterialTheme.typography.labelSmall)
                    }
                } else {
                    CodeBlockView(MdBlock.CodeBlock("json", block.json))
                }
            }
        }

        is MdBlock.HtmlApp -> DisableSelection {
            com.neuron.ai.ui.chat.HtmlAppPreviewCard(
                html = block.html,
                title = block.title,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Agent-authored UI (A2UI): native cards, file lists, forms.
        is MdBlock.A2ui -> DisableSelection { com.neuron.ai.ui.a2ui.A2uiBlockView(block.json) }

        // Native rich recommendations (movies, tools, products, books, etc.)
        is MdBlock.RichItemsBlock -> DisableSelection {
            val set = remember(block.json) {
                com.neuron.ai.core.conversation.RichItemsParser.parse(block.json)
            }
            if (set != null) {
                com.neuron.ai.ui.chat.RichRecommendationSection(
                    recommendations = listOf(set),
                    responseSpacing = spacing.paragraph,
                    imageUrls = com.neuron.ai.ui.components.LocalComparisonImages.current,
                    missingQueries = com.neuron.ai.ui.components.LocalMissingImages.current,
                    onImagesNeeded = com.neuron.ai.ui.components.LocalOnImagesNeeded.current,
                    modifier = Modifier.padding(vertical = Spacing.xs)
                )
            } else {
                CodeBlockView(MdBlock.CodeBlock("json", block.json))
            }
        }

        // Native interactive question card
        is MdBlock.QuestionBlock -> DisableSelection {
            val payload = remember(block.json) {
                com.neuron.ai.core.conversation.QuestionCardParser.parse(block.json)
            }
            if (payload != null) {
                val onSubmit = com.neuron.ai.ui.chat.LocalQuestionSubmit.current
                com.neuron.ai.ui.chat.InteractiveQuestionCard(
                    payload = payload,
                    onOptionSelected = { onSubmit(it) },
                    onDismiss = {},
                    modifier = Modifier.padding(vertical = Spacing.xs)
                )
            } else {
                CodeBlockView(MdBlock.CodeBlock("json", block.json))
            }
        }

        // Native interactive math & geometry / tree diagram canvas
        is MdBlock.DiagramBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.InteractiveDiagramCard(
                typeHint = block.type,
                rawContent = block.content,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native interactive bar / line / pie / donut chart
        is MdBlock.ChartBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.InteractiveChartCard(
                typeHint = block.typeHint,
                rawJson = block.json,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native zoomable & collapsible mind-map canvas
        is MdBlock.MindMapBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.InteractiveMindMapCard(
                rawJson = block.json,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native SM-2 flip flashcard deck
        is MdBlock.FlashcardsBlock -> DisableSelection {
            val payload = remember(block.json) {
                com.neuron.ai.core.study.FlashcardParser.parse(block.json)
            }
            if (payload != null) {
                com.neuron.ai.ui.chat.FlashcardDeckCard(
                    payload = payload,
                    modifier = Modifier.padding(vertical = Spacing.xs)
                )
            } else {
                CodeBlockView(MdBlock.CodeBlock("json", block.json))
            }
        }

        // Native interactive chronological timeline card (#23)
        is MdBlock.TimelineBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.InteractiveTimelineCard(
                rawJson = block.json,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native interactive Electron Dot / Lewis chemistry diagram
        is MdBlock.ElectronDotBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.InteractiveElectronDotCard(
                rawInput = block.raw,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native interactive Organic / Bond Chemistry diagram
        is MdBlock.ChemStructureBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.InteractiveChemStructureCard(
                rawInput = block.raw,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native interactive Atomic Bohr Shell diagram
        is MdBlock.AtomStructureBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.InteractiveAtomStructureCard(
                rawInput = block.raw,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native universal SVG / Mermaid vector diagram
        is MdBlock.VectorDiagramBlock -> DisableSelection {
            com.neuron.ai.ui.chat.diagram.NativeVectorDiagramCard(
                kind = block.kind,
                rawContent = block.content,
                modifier = Modifier.padding(vertical = Spacing.xs)
            )
        }

        // Native interactive quiz & mock test card (#14)
        is MdBlock.QuizBlock -> DisableSelection {
            val spec = remember(block.json) {
                com.neuron.ai.core.study.QuizParser.parse(block.json)
            }
            if (spec != null) {
                com.neuron.ai.ui.study.InteractiveQuizCard(
                    spec = spec,
                    modifier = Modifier.padding(vertical = Spacing.xs)
                )
            } else {
                CodeBlockView(MdBlock.CodeBlock("json", block.json))
            }
        }

        is MdBlock.CodeBlock -> DisableSelection { CodeBlockView(block, isStreamingTailBlock = isStreamingTailBlock) }

        is MdBlock.LatexBlock -> LatexBlockView(block.latex)

        is MdBlock.Quote -> {
            val quoteBarColor = MaterialTheme.colorScheme.primary
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val barW = 3.dp.toPx()
                        val r = 1.5.dp.toPx()
                        drawRoundRect(
                            color = quoteBarColor,
                            topLeft = Offset.Zero,
                            size = Size(barW, size.height),
                            cornerRadius = CornerRadius(r, r)
                        )
                    }
                    .padding(start = 3.dp + Spacing.sm)
            ) {
                Text(
                    text = InlineMarkdown.toAnnotatedString(
                        block.text,
                        highlightWord = highlightWord,
                        highlightOccurrence = highlightOccurrence
                    ),
                    style = MaterialTheme.typography.bodyLarge.withResponseSpacing(paragraph),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        is MdBlock.HorizontalRule -> Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = Spacing.xs)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outline)
        ) {}

        is MdBlock.ListBlock -> Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.xs * list.blockGapScale)
        ) {
            block.items.forEachIndexed { index, item ->
                Row {
                    Text(
                        // The model's own numbers are kept: a list that gets split
                        // into several blocks (nested bullets do that) then keeps
                        // reading 1, 2, 3 instead of 1, 1, 1.
                        text = if (block.ordered) "${item.number ?: (index + 1)}." else "•",
                        style = MaterialTheme.typography.bodyLarge.withResponseSpacing(list),
                        modifier = Modifier.padding(end = Spacing.sm)
                    )
                    Text(
                        text = InlineMarkdown.toAnnotatedString(
                            item.text,
                            highlightWord = highlightWord,
                            highlightOccurrence = highlightOccurrence
                        ),
                        style = MaterialTheme.typography.bodyLarge.withResponseSpacing(list)
                    )
                }
            }
        }

        is MdBlock.Table -> DisableSelection { TableView(block) }
    }
}

@Composable
private fun CodeBlockView(
    block: MdBlock.CodeBlock,
    isStreamingTailBlock: Boolean = false
) {
    val clipboard = LocalClipboardManager.current
    val haptic = rememberHapticFeedback()
    var copied by remember { mutableStateOf(false) }
    var showHtmlPreview by remember { mutableStateOf(false) }

    val canPreviewHtml = remember(block.language, block.code) {
        val lang = block.language?.lowercase()?.trim()
        (lang == "html" || lang == "htm") && (
            block.code.contains("<html", ignoreCase = true) ||
                block.code.contains("<body", ignoreCase = true) ||
                block.code.contains("<script", ignoreCase = true) ||
                block.code.contains("<canvas", ignoreCase = true) ||
                block.code.contains("<style", ignoreCase = true)
            )
    }

    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(2000)
            copied = false
        }
    }

    val isDark = com.neuron.ai.ui.theme.LocalAppDarkMode.current
    val codeBackground = if (isDark) Color(0xFF16191E) else Color(0xFFF1F3F5)
    val headerBackground = if (isDark) Color(0xFF1E222A) else Color(0xFFE5E7EB)
    val borderColor = if (isDark) Color(0xFF2A2F37) else Color(0xFFD1D5DB)

    val lines = remember(block.code) { block.code.lines() }
    val canCollapseLongCode = lines.size > 28 && !canPreviewHtml
    var expandLongCode by remember(block.fileName, block.language) { mutableStateOf(false) }
    val displayLines = remember(lines, expandLongCode, canCollapseLongCode) {
        if (canCollapseLongCode && !expandLongCode) lines.take(22) else lines
    }
    val displayCode = remember(displayLines, block.code, expandLongCode, canCollapseLongCode) {
        if (canCollapseLongCode && !expandLongCode) displayLines.joinToString("\n") else block.code
    }
    val highlighted = if (isStreamingTailBlock && !(canCollapseLongCode && !expandLongCode)) {
        val lastNl = displayCode.lastIndexOf('\n')
        val settledPrefix = if (lastNl >= 0) displayCode.substring(0, lastNl + 1) else ""
        val partialTail = if (lastNl >= 0) displayCode.substring(lastNl + 1) else displayCode
        val settledStyled = remember(settledPrefix, block.language, isDark) {
            if (settledPrefix.isEmpty()) AnnotatedString("")
            else SyntaxHighlighter.highlight(
                code = settledPrefix,
                language = block.language,
                dark = isDark
            )
        }
        remember(settledStyled, partialTail) {
            if (partialTail.isEmpty()) settledStyled
            else androidx.compose.ui.text.buildAnnotatedString {
                append(settledStyled)
                append(partialTail)
            }
        }
    } else {
        remember(displayCode, block.language, isDark) {
            SyntaxHighlighter.highlight(
                code = displayCode,
                language = block.language,
                dark = isDark
            )
        }
    }

    val showLineNumbers = displayLines.size > 1

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.md))
            .background(codeBackground)
            .border(BorderStroke(1.dp, borderColor), RoundedCornerShape(Radius.md))
    ) {
        // Sleek Header Bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(headerBackground)
                .padding(horizontal = Spacing.md, vertical = Spacing.xs),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Language Badge / Pill
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = if (isDark) Color(0xFF2B313C) else Color(0xFFD6DAE1)
            ) {
                Text(
                    text = block.fileName
                        ?: (block.language?.takeIf { it.isNotBlank() } ?: "CODE").uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            val studioOpener = com.neuron.ai.ui.files.LocalStudioOpener.current
            val projectFiles = com.neuron.ai.ui.files.LocalMessageStudioFiles.current
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))
                        .clickable {
                            val fallbackFile = com.neuron.ai.ui.files.StudioFile(
                                name = block.fileName ?: "code.${block.language?.lowercase()?.take(6) ?: "txt"}",
                                language = block.language ?: "text",
                                content = block.code
                            )
                            val files = projectFiles.ifEmpty { listOf(fallbackFile) }
                            val matchName = block.fileName ?: files.firstOrNull { it.content == block.code }?.name
                            studioOpener(
                                com.neuron.ai.ui.files.StudioRequest(
                                    files = files,
                                    initialFileName = matchName,
                                    title = block.fileName ?: "Artifact Studio"
                                )
                            )
                            haptic.click()
                        }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Code,
                        contentDescription = "Open Studio",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Studio",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (canPreviewHtml) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .clickable {
                                showHtmlPreview = !showHtmlPreview
                                haptic.click()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (showHtmlPreview) Icons.Outlined.Code else Icons.Outlined.PlayArrow,
                            contentDescription = if (showHtmlPreview) "View code" else "Preview live",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (showHtmlPreview) "Code" else "Run",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // Copy Code Button with Animated Status & Haptic
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            clipboard.setText(AnnotatedString(block.code))
                            copied = true
                            haptic.confirmation()
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        contentDescription = if (copied) "Copied" else "Copy code",
                        tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (copied) "Copied!" else "Copy",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (showHtmlPreview && canPreviewHtml) {
            com.neuron.ai.ui.chat.HtmlAppPreviewCard(
                html = block.code,
                title = "HTML Live Preview",
                modifier = Modifier.padding(Spacing.sm)
            )
            return
        }

        // Code Body with Line Numbers (single multi-line Text avoids N composables + IntrinsicSize.Min)
        val dividerColor = borderColor.copy(alpha = 0.5f)
        val lineNumbersText = remember(displayLines.size) {
            if (!showLineNumbers) "" else buildString(displayLines.size * 4) {
                for (n in 1..displayLines.size) {
                    if (n > 1) append('\n')
                    append(n)
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Spacing.xs),
            verticalAlignment = Alignment.Top
        ) {
            if (showLineNumbers) {
                DisableSelection {
                    Text(
                        text = lineNumbersText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        ),
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(start = Spacing.sm, end = Spacing.xs)
                    )
                }
            }

            Text(
                text = highlighted,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (showLineNumbers) {
                            Modifier.drawBehind {
                                drawLine(
                                    color = dividerColor,
                                    start = Offset.Zero,
                                    end = Offset(0f, size.height),
                                    strokeWidth = 1.dp.toPx()
                                )
                            }
                        } else {
                            Modifier
                        }
                    )
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.sm)
            )
        }

        if (canCollapseLongCode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerBackground.copy(alpha = 0.7f))
                    .clickable {
                        expandLongCode = !expandLongCode
                        haptic.click()
                    }
                    .padding(horizontal = Spacing.md, vertical = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (expandLongCode) {
                        "Collapse (${lines.size} lines)"
                    } else {
                        "Show all ${lines.size} lines (${lines.size - displayLines.size} more)"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        } else {
            Spacer(Modifier.height(Spacing.xs))
        }
    }
}

@Composable
private fun TableView(table: MdBlock.Table) {
    val numCols = maxOf(table.headers.size, table.rows.maxOfOrNull { it.size } ?: 0)
    if (numCols == 0) return

    val headers = List(numCols) { i -> table.headers.getOrElse(i) { "" } }
    val rows = table.rows.map { row -> List(numCols) { i -> row.getOrElse(i) { "" } } }

    val colWidths = remember(headers, rows) {
        List(numCols) { c ->
            val headerLen = headers[c].length
            val maxRowLen = rows.maxOfOrNull { it[c].length } ?: 0
            val maxLen = maxOf(headerLen, maxRowLen)
            when {
                maxLen <= 8 -> 108.dp
                maxLen <= 16 -> 148.dp
                maxLen <= 26 -> 188.dp
                maxLen <= 40 -> 230.dp
                else -> 276.dp
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xs)
    ) {
        Column(
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            val headerDividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            val bodyDividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            // Header Row
            Row(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                    .drawBehind {
                        var x = 0f
                        val divW = 1.dp.toPx()
                        for (idx in 0 until colWidths.lastIndex) {
                            x += colWidths[idx].toPx()
                            drawLine(
                                color = headerDividerColor,
                                start = Offset(x + divW * 0.5f, 0f),
                                end = Offset(x + divW * 0.5f, size.height),
                                strokeWidth = divW
                            )
                            x += divW
                        }
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                headers.forEachIndexed { idx, header ->
                    if (idx > 0) {
                        Spacer(Modifier.width(1.dp))
                    }
                    Box(
                        modifier = Modifier
                            .width(colWidths[idx])
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = InlineMarkdown.toAnnotatedString(header),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f),
                thickness = 1.dp
            )

            // Data Rows
            rows.forEachIndexed { rIdx, row ->
                val bg = if (rIdx % 2 == 1) {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                } else {
                    Color.Transparent
                }
                Row(
                    modifier = Modifier
                        .background(bg)
                        .drawBehind {
                            var x = 0f
                            val divW = 1.dp.toPx()
                            for (cIdx in 0 until colWidths.lastIndex) {
                                x += colWidths[cIdx].toPx()
                                drawLine(
                                    color = bodyDividerColor,
                                    start = Offset(x + divW * 0.5f, 0f),
                                    end = Offset(x + divW * 0.5f, size.height),
                                    strokeWidth = divW
                                )
                                x += divW
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    row.forEachIndexed { cIdx, cell ->
                        if (cIdx > 0) {
                            Spacer(Modifier.width(1.dp))
                        }
                        Box(
                            modifier = Modifier
                                .width(colWidths[cIdx])
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = InlineMarkdown.toAnnotatedString(cell),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                if (rIdx < rows.lastIndex) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        thickness = 0.5.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun LatexBlockView(latex: String) {
    val trimmed = latex.trim()
    val lewisDiagram = remember(trimmed) {
        if (trimmed.contains("\\lewis{") || trimmed.contains("\\electron{")) {
            com.neuron.ai.core.chemistry.ElectronDotParser.parse(trimmed)
        } else null
    }
    if (lewisDiagram != null) {
        com.neuron.ai.ui.chat.diagram.InteractiveElectronDotCard(
            rawInput = trimmed,
            modifier = Modifier.padding(vertical = Spacing.xs)
        )
        return
    }
    val chemDiagram = remember(trimmed) {
        if (trimmed.contains("\\chemfig{")) {
            com.neuron.ai.core.chemistry.ChemStructureParser.parse(trimmed)
        } else null
    }
    if (chemDiagram != null) {
        com.neuron.ai.ui.chat.diagram.InteractiveChemStructureCard(
            rawInput = trimmed,
            modifier = Modifier.padding(vertical = Spacing.xs)
        )
        return
    }
    val atomSpec = remember(trimmed) {
        if (trimmed.contains("\\atom{")) {
            com.neuron.ai.core.chemistry.AtomStructureParser.parse(trimmed)
        } else null
    }
    if (atomSpec != null) {
        com.neuron.ai.ui.chat.diagram.InteractiveAtomStructureCard(
            rawInput = trimmed,
            modifier = Modifier.padding(vertical = Spacing.xs)
        )
        return
    }

    val shape = RoundedCornerShape(Radius.md)
    val preparedLatex = remember(trimmed) { normalizeDisplayLatexForJLatexMath(trimmed) }
    val inkColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val textSizePx = with(density) { 18.sp.toPx() }
    val cacheKey = remember(preparedLatex, inkColor, textSizePx) {
        LatexBitmapKey(preparedLatex, inkColor, textSizePx)
    }
    val cachedBitmap = remember(cacheKey) { LatexBitmapCache[cacheKey] }
    val renderState by produceState<Pair<Boolean, ImageBitmap?>>(
        initialValue = (cachedBitmap != null) to cachedBitmap,
        key1 = cacheKey
    ) {
        val hit = LatexBitmapCache[cacheKey]
        if (hit != null) {
            value = true to hit
            return@produceState
        }
        val rendered = withContext(Dispatchers.Default) {
            runCatching {
                val d = ru.noties.jlatexmath.JLatexMathDrawable.builder(preparedLatex)
                    .textSize(textSizePx)
                    .color(inkColor)
                    .padding(8)
                    .build()
                val w = d.intrinsicWidth.coerceIn(1, 2048)
                val h = d.intrinsicHeight.coerceIn(1, 1024)
                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                d.setBounds(0, 0, w, h)
                d.draw(canvas)
                bmp.asImageBitmap()
            }.getOrNull()
        }
        if (rendered != null) {
            LatexBitmapCache[cacheKey] = rendered
        }
        value = true to rendered
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
    ) {
        val containerInnerWidth = (maxWidth - Spacing.md * 2).coerceAtLeast(1.dp)
        val (buildFinished, bitmap) = renderState
        if (bitmap != null) {
            val wDp = with(density) { bitmap.width.toDp() }.coerceAtLeast(1.dp)
            val hDp = with(density) { bitmap.height.toDp() }.coerceAtLeast(1.dp)
            val overflows = wDp > containerInnerWidth
            DisableSelection {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = Spacing.md, vertical = Spacing.md),
                        horizontalArrangement = if (overflows) Arrangement.Start else Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.foundation.Image(
                            bitmap = bitmap,
                            contentDescription = "Math formula",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.size(width = wDp, height = hDp)
                        )
                    }
                    if (overflows) {
                        Text(
                            text = "Swipe horizontally to view full equation",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            modifier = Modifier
                                .align(Alignment.End)
                                .padding(end = Spacing.md, bottom = 6.dp)
                        )
                    }
                }
            }
        } else if (!buildFinished) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            )
        } else {
            val formattedFallback = remember(trimmed) {
                InlineMarkdown.buildFormattedAnnotatedString("$$trimmed$")
            }
            Text(
                text = formattedFallback,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(Spacing.md)
            )
        }
    }
}

private data class LatexBitmapKey(
    val tex: String,
    val color: Int,
    val textSizePx: Float
)

private val LatexBitmapCache: MutableMap<LatexBitmapKey, ImageBitmap> =
    java.util.Collections.synchronizedMap(
        object : LinkedHashMap<LatexBitmapKey, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LatexBitmapKey, ImageBitmap>?): Boolean =
                size > 64
        }
    )

internal fun normalizeDisplayLatexForJLatexMath(raw: String): String {
    var s = raw.trim()
        .replace("\\*", "*")
        .replace("\\AA", " \\mathring{\\mathrm{A}} ")
        .replace("\\angstrom", " \\mathring{\\mathrm{A}} ")
        .replace("\\degree", "^{\\circ}")
        .replace("\\celsius", "^{\\circ}\\mathrm{C}")
        .replace("\\ohm", " \\Omega ")
        .replace("\\micro", " \\mu ")
        .replace("\\tfrac", "\\frac")
        .replace("\\dfrac", "\\frac")
        .replace("\\cfrac", "\\frac")
        .replace("\\dbinom", "\\binom")
        .replace("\\tbinom", "\\binom")
        .replace("\\dcases", "\\cases")
        .replace("\\implies", " \\Rightarrow ")
        .replace("\\impliedby", " \\Leftarrow ")
        .replace("\\iff", " \\Leftrightarrow ")
        .replace("\\gets", " \\leftarrow ")
        .replace("\\bm{", "\\boldsymbol{")
        .replace("\\operatorname{", "\\mathrm{")
        .replace("\\begin{aligned}", "\\begin{array}{rl}")
        .replace("\\end{aligned}", "\\end{array}")
        .replace("\\begin{gathered}", "\\begin{array}{c}")
        .replace("\\end{gathered}", "\\end{array}")
        .replace("×", " \\times ")
        .replace("·", " \\cdot ")
        .replace("÷", " \\div ")
        .replace("±", " \\pm ")
        .replace("∓", " \\mp ")
        .replace("≈", " \\approx ")
        .replace("≠", " \\neq ")
        .replace("≤", " \\leq ")
        .replace("≥", " \\geq ")
        .replace("≡", " \\equiv ")
        .replace("∝", " \\propto ")
        .replace("∈", " \\in ")
        .replace("∉", " \\notin ")
        .replace("⊂", " \\subset ")
        .replace("⊆", " \\subseteq ")
        .replace("⊃", " \\supset ")
        .replace("⊇", " \\supseteq ")
        .replace("∪", " \\cup ")
        .replace("∩", " \\cap ")
        .replace("∅", " \\emptyset ")
        .replace("∀", " \\forall ")
        .replace("∃", " \\exists ")
        .replace("∞", " \\infty ")
        .replace("∂", " \\partial ")
        .replace("∇", " \\nabla ")
        .replace("ℏ", " \\hbar ")
        .replace("⊥", " \\perp ")
        .replace("∥", " \\parallel ")
        .replace("∠", " \\angle ")
        .replace("△", " \\triangle ")
        .replace("→", " \\rightarrow ")
        .replace("←", " \\leftarrow ")
        .replace("⇌", " \\rightleftharpoons ")
        .replace("⇒", " \\Rightarrow ")
        .replace("⇔", " \\Leftrightarrow ")
        .replace("−", "-")
        .replace("℃", "^{\\circ}\\mathrm{C}")
        .replace("Å", "\\mathring{\\mathrm{A}}")
        .replace("°", "^{\\circ}")
        .replace("π", " \\pi ")
        .replace("θ", " \\theta ")
        .replace("α", " \\alpha ")
        .replace("β", " \\beta ")
        .replace("γ", " \\gamma ")
        .replace("δ", " \\delta ")
        .replace("λ", " \\lambda ")
        .replace("μ", " \\mu ")
        .replace("σ", " \\sigma ")
        .replace("ω", " \\omega ")
        .replace("Δ", " \\Delta ")
        .replace("Ω", " \\Omega ")
        .replace("Σ", " \\Sigma ")
        .replace("Φ", " \\Phi ")
        .replace("Ψ", " \\Psi ")
        .replace("⊙", " \\odot ")

    // Convert `\xrightarrow[below]{above}` / `\xleftarrow[below]{above}` for JLatexMath compatibility
    s = Regex("""\\xrightarrow(?:\[([^\]]*)\])?\{([^{}]*)\}""").replace(s) { m ->
        val below = m.groupValues[1].trim()
        val above = m.groupValues[2].trim()
        when {
            above.isNotEmpty() && below.isNotEmpty() -> "\\stackrel{\\text{$above}}{\\longrightarrow}"
            above.isNotEmpty() -> "\\stackrel{\\text{$above}}{\\longrightarrow}"
            else -> "\\longrightarrow"
        }
    }
    s = Regex("""\\xleftarrow(?:\[([^\]]*)\])?\{([^{}]*)\}""").replace(s) { m ->
        val above = m.groupValues[2].trim()
        if (above.isNotEmpty()) "\\stackrel{\\text{$above}}{\\longleftarrow}" else "\\longleftarrow"
    }

    // Expand `\ce{...}` / `\pu{...}` into JLatexMath expressions (including labeled arrows, hydrates, ions, isotopes)
    s = Regex("""\\ce\{([^{}]+)\}""").replace(s) { m ->
        var chem = m.groupValues[1].trim()
        chem = Regex("""(?:<=>|<->)\s*(?:\[([^\]]*)\])?(?:\[([^\]]*)\])?""").replace(chem) { am ->
            val a = am.groupValues[1].trim()
            if (a.isNotEmpty()) " \\stackrel{\\text{$a}}{\\rightleftharpoons} " else " \\rightleftharpoons "
        }
        chem = Regex("""->\s*(?:\[([^\]]*)\])?(?:\[([^\]]*)\])?""").replace(chem) { am ->
            val a = am.groupValues[1].trim()
            if (a.isNotEmpty()) " \\stackrel{\\text{$a}}{\\longrightarrow} " else " \\rightarrow "
        }
        chem = chem.replace("<-", " \\leftarrow ").replace("*", " \\cdot ")
        chem = Regex("""\^(\d*[+-])""").replace(chem) { "\uE010${it.groupValues[1]}\uE011" }
        chem = Regex("""([A-Za-z)\]])(\d+)""").replace(chem) { "${it.groupValues[1]}_{${it.groupValues[2]}}" }
        chem = chem.replace("\uE010", "^{").replace("\uE011", "}")
        "\\mathrm{$chem}"
    }
    s = Regex("""\\pu\{([^{}]+)\}""").replace(s) { m ->
        val unit = m.groupValues[1]
            .replace("*", " \\cdot ")
            .replace(Regex("""(?i)(\d)\s*e\s*([+-]?\d+)"""), "$1 \\times 10^{$2}")
        "\\mathrm{$unit}"
    }
    return s
}
