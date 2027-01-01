package com.neuron.ai.ui.chat

import androidx.compose.runtime.Immutable
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.ComparisonUiBlock
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.PresentationLayout
import com.neuron.ai.core.conversation.PresentationSegment
import com.neuron.ai.core.conversation.PresentedItemPlacement
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.ui.files.StudioFile
import com.neuron.ai.ui.markdown.MdBlock
import com.neuron.ai.ui.markdown.MarkdownParser

/**
 * Splits chat messages into viewport-virtualized [LazyColumn] items so long
 * assistant replies (dozens of paragraphs, long code blocks, tables, LaTeX math,
 * interactive diagrams, and comparison cards) measure and recycle piecemeal at
 * 90/120fps instead of forcing a single monolithic composable measurement.
 *
 * Pure JVM logic — 100% unit testable.
 */
object ChatFeedChunker {

    private const val MAX_PROSE_BLOCKS_PER_CHUNK = 3
    private const val MAX_PROSE_CHARS_PER_CHUNK = 900
    private const val MESSAGE_CACHE_CAPACITY = 96

    private data class MessageChunkCacheKey(
        val messageId: String,
        val contentHash: Int,
        val metadataHash: Int,
        val needsTopBoundary: Boolean
    )

    private val messageItemCache = object : LinkedHashMap<MessageChunkCacheKey, List<FeedItem>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MessageChunkCacheKey, List<FeedItem>>?): Boolean =
            size > MESSAGE_CACHE_CAPACITY
    }

    fun clearCache() {
        synchronized(messageItemCache) {
            messageItemCache.clear()
        }
    }

    sealed class FeedItem {
        abstract val key: String
        abstract val contentType: String
        abstract val messageId: String
        abstract val topGapMessageBoundary: Boolean
        open val isFirstItemOfMessage: Boolean = false
    }

    @Immutable
    data class UserMessageItem(
        val message: Message,
        override val topGapMessageBoundary: Boolean
    ) : FeedItem() {
        override val key: String = message.id
        override val contentType: String = "user_msg"
        override val messageId: String = message.id
        override val isFirstItemOfMessage: Boolean = true
    }

    @Immutable
    data class AssistantWorkHeaderItem(
        val message: Message,
        val steps: List<AgentStepRecord>,
        val replySpacing: ReplySpacingProfile,
        override val topGapMessageBoundary: Boolean,
        override val isFirstItemOfMessage: Boolean = true
    ) : FeedItem() {
        override val key: String = "${message.id}:work"
        override val contentType: String = "assistant_work"
        override val messageId: String = message.id
    }

    @Immutable
    data class AssistantMarkdownChunkItem(
        val message: Message,
        val chunkIndex: Int,
        val blocks: List<MdBlock>,
        val precedingTextBlocks: List<MdBlock>,
        val studioFiles: List<StudioFile>,
        val replySpacing: ReplySpacingProfile,
        val bottomPadScale: Float,
        override val contentType: String,
        override val topGapMessageBoundary: Boolean,
        override val isFirstItemOfMessage: Boolean = false
    ) : FeedItem() {
        override val key: String = "${message.id}:md:$chunkIndex"
        override val messageId: String = message.id
    }

    @Immutable
    data class AssistantComparisonBlockItem(
        val message: Message,
        val blockIndex: Int,
        val block: ComparisonUiBlock,
        val replySpacing: ReplySpacingProfile,
        override val topGapMessageBoundary: Boolean,
        override val isFirstItemOfMessage: Boolean = false
    ) : FeedItem() {
        override val key: String = "${message.id}:cmp:$blockIndex"
        override val contentType: String = "cmp_block"
        override val messageId: String = message.id
    }

    @Immutable
    data class AssistantPresentedItem(
        val message: Message,
        val itemIndex: Int,
        val placement: PresentedItemPlacement,
        val replySpacing: ReplySpacingProfile,
        override val topGapMessageBoundary: Boolean,
        override val isFirstItemOfMessage: Boolean = false
    ) : FeedItem() {
        override val key: String = "${message.id}:pres:$itemIndex:${placement.slotId}"
        override val contentType: String = "pres_item"
        override val messageId: String = message.id
    }

    @Immutable
    data class AssistantFooterItem(
        val message: Message,
        val replySpacing: ReplySpacingProfile,
        val hasContentAbove: Boolean,
        override val topGapMessageBoundary: Boolean,
        override val isFirstItemOfMessage: Boolean = false
    ) : FeedItem() {
        override val key: String = "${message.id}:footer"
        override val contentType: String = "assistant_footer"
        override val messageId: String = message.id
    }

    fun buildItems(visibleMessages: List<Message>): List<FeedItem> {
        if (visibleMessages.isEmpty()) return emptyList()
        val out = ArrayList<FeedItem>(visibleMessages.size * 3)

        visibleMessages.forEachIndexed { msgIdx, message ->
            val needsTopBoundary = msgIdx > 0
            val cacheKey = MessageChunkCacheKey(
                messageId = message.id,
                contentHash = message.content.hashCode(),
                metadataHash = message.metadata?.hashCode() ?: 0,
                needsTopBoundary = needsTopBoundary
            )
            val cachedItems = synchronized(messageItemCache) { messageItemCache[cacheKey] }
            if (cachedItems != null) {
                out.addAll(cachedItems)
                return@forEachIndexed
            }

            val perMessageItems = ArrayList<FeedItem>(6)
            when (message.role) {
                Message.Role.USER -> {
                    perMessageItems += UserMessageItem(
                        message = message,
                        topGapMessageBoundary = needsTopBoundary
                    )
                }

                Message.Role.ASSISTANT -> {
                    var messageStarted = false
                    fun takeFirstAndBoundary(): Pair<Boolean, Boolean> {
                        val isFirst = !messageStarted
                        if (!messageStarted) {
                            messageStarted = true
                            return true to needsTopBoundary
                        }
                        return isFirst to false
                    }

                    val spacing = ReplySpacingProfile.fromNames(
                        paragraph = message.metadata?.paragraphSpacing,
                        list = message.metadata?.listSpacing,
                        legacy = message.metadata?.replySpacing,
                        gap = message.metadata?.blockGapSpacing
                    )

                    val persistedSteps = message.metadata?.agentSteps.orEmpty()
                    if (persistedSteps.isNotEmpty()) {
                        val (first, gap) = takeFirstAndBoundary()
                        perMessageItems += AssistantWorkHeaderItem(
                            message = message,
                            steps = persistedSteps,
                            replySpacing = spacing,
                            topGapMessageBoundary = gap,
                            isFirstItemOfMessage = first
                        )
                    }

                    val segments = PresentationLayout.buildSegments(
                        markdown = message.content,
                        presentedItems = message.metadata?.presentedItems.orEmpty(),
                        legacyComparisons = message.metadata?.comparisonBlocks.orEmpty()
                    )

                    val allMarkdownBlocksForStudio = ArrayList<MdBlock>()
                    val parsedSegments = segments.map { seg ->
                        if (seg is PresentationSegment.Text) {
                            val blocks = MarkdownParser.parse(seg.text, cacheResult = true)
                            allMarkdownBlocksForStudio.addAll(blocks)
                            seg to blocks
                        } else {
                            seg to null
                        }
                    }
                    val studioFiles = collectStudioFiles(allMarkdownBlocksForStudio)
                    val precedingTextBlocks = ArrayList<MdBlock>()

                    var mdChunkIdx = 0
                    var cmpBlockIdx = 0
                    var presItemIdx = 0

                    parsedSegments.forEachIndexed { segIdx, (segment, parsedBlocks) ->
                        when (segment) {
                            is PresentationSegment.Presented -> {
                                val (first, gap) = takeFirstAndBoundary()
                                perMessageItems += AssistantPresentedItem(
                                    message = message,
                                    itemIndex = presItemIdx++,
                                    placement = segment.placement,
                                    replySpacing = spacing,
                                    topGapMessageBoundary = gap,
                                    isFirstItemOfMessage = first
                                )
                            }

                            is PresentationSegment.Comparison -> {
                                val (first, gap) = takeFirstAndBoundary()
                                perMessageItems += AssistantComparisonBlockItem(
                                    message = message,
                                    blockIndex = cmpBlockIdx++,
                                    block = segment.block,
                                    replySpacing = spacing,
                                    topGapMessageBoundary = gap,
                                    isFirstItemOfMessage = first
                                )
                            }

                            is PresentationSegment.Text -> {
                                val blocks = parsedBlocks.orEmpty()
                                val chunks = chunkMarkdownBlocks(blocks)
                                val hasMoreSegmentsAfter = segIdx < parsedSegments.lastIndex
                                chunks.forEachIndexed { cIdx, chunk ->
                                    val isLastChunkOfSeg = cIdx == chunks.lastIndex
                                    val bottomScale = if (!isLastChunkOfSeg || hasMoreSegmentsAfter) {
                                        spacing.gap.blockGapScale
                                    } else {
                                        0f
                                    }
                                    val (first, gap) = takeFirstAndBoundary()
                                    perMessageItems += AssistantMarkdownChunkItem(
                                        message = message,
                                        chunkIndex = mdChunkIdx++,
                                        blocks = chunk.blocks,
                                        precedingTextBlocks = precedingTextBlocks.toList(),
                                        studioFiles = studioFiles,
                                        replySpacing = spacing,
                                        bottomPadScale = bottomScale,
                                        contentType = chunk.contentType,
                                        topGapMessageBoundary = gap,
                                        isFirstItemOfMessage = first
                                    )
                                    chunk.blocks.forEach { b ->
                                        if (isTtsMatchableBlock(b)) precedingTextBlocks += b
                                    }
                                }
                            }
                        }
                    }

                    val hadContent = messageStarted
                    val (first, gap) = takeFirstAndBoundary()
                    perMessageItems += AssistantFooterItem(
                        message = message,
                        replySpacing = spacing,
                        hasContentAbove = hadContent,
                        topGapMessageBoundary = gap,
                        isFirstItemOfMessage = first
                    )
                }

                Message.Role.TOOL,
                Message.Role.SYSTEM -> Unit
            }

            if (perMessageItems.isNotEmpty()) {
                synchronized(messageItemCache) {
                    messageItemCache[cacheKey] = perMessageItems
                }
                out.addAll(perMessageItems)
            }
        }

        return out
    }

    internal data class MarkdownChunk(
        val blocks: List<MdBlock>,
        val contentType: String
    )

    internal fun chunkMarkdownBlocks(blocks: List<MdBlock>): List<MarkdownChunk> {
        if (blocks.isEmpty()) return emptyList()
        val result = ArrayList<MarkdownChunk>(blocks.size)
        val pending = ArrayList<MdBlock>(MAX_PROSE_BLOCKS_PER_CHUNK)
        var pendingChars = 0

        fun flushPending() {
            if (pending.isNotEmpty()) {
                result += MarkdownChunk(blocks = pending.toList(), contentType = "md_prose")
                pending.clear()
                pendingChars = 0
            }
        }

        for (block in blocks) {
            val heavyType = heavyContentTypeOrNull(block)
            if (heavyType != null) {
                flushPending()
                result += MarkdownChunk(blocks = listOf(block), contentType = heavyType)
            } else {
                val blockChars = approximateCharLength(block)
                val startsNewSection = block is MdBlock.Heading && pending.isNotEmpty()
                val exceedsChunk = pending.size >= MAX_PROSE_BLOCKS_PER_CHUNK ||
                    (pending.isNotEmpty() && pendingChars + blockChars > MAX_PROSE_CHARS_PER_CHUNK)
                if (startsNewSection || exceedsChunk) {
                    flushPending()
                }
                pending += block
                pendingChars += blockChars
            }
        }
        flushPending()
        return result
    }

    internal fun collectStudioFiles(blocks: List<MdBlock>): List<StudioFile> {
        var idx = 0
        return blocks.mapNotNull { block ->
            when (block) {
                is MdBlock.HtmlApp -> {
                    idx++
                    val name = block.fileName ?: if (idx == 1) "index.html" else "app_$idx.html"
                    StudioFile(name, "html", block.html)
                }
                is MdBlock.CodeBlock -> {
                    idx++
                    val lang = block.language?.lowercase().orEmpty()
                    val defaultExt = when (lang) {
                        "html", "htm" -> "html"
                        "css" -> "css"
                        "js", "javascript" -> "js"
                        "ts", "typescript" -> "ts"
                        "py", "python" -> "py"
                        "kt", "kotlin" -> "kt"
                        "json" -> "json"
                        else -> lang.ifBlank { "txt" }
                    }
                    val name = block.fileName ?: when (lang) {
                        "css" -> "style.css"
                        "js", "javascript" -> "app.js"
                        else -> "file_$idx.$defaultExt"
                    }
                    StudioFile(name, block.language ?: "text", block.code)
                }
                else -> null
            }
        }
    }

    /**
     * Maps a message-global TTS occurrence index into the local occurrence index
     * within [chunkBlocks], counting occurrences inside [precedingTextBlocks] first.
     */
    fun resolveLocalTtsHighlight(
        precedingTextBlocks: List<MdBlock>,
        chunkBlocks: List<MdBlock>,
        highlightWord: String?,
        globalOccurrence: Int
    ): Pair<String?, Int> {
        val word = highlightWord?.trim()?.takeIf { it.isNotEmpty() } ?: return null to 0
        val regex = Regex("""(?i)\b${Regex.escape(word)}\b""")
        var priorCount = 0
        for (block in precedingTextBlocks) {
            val txt = blockPlainText(block)
            if (txt.isNotEmpty()) priorCount += regex.findAll(txt).count()
        }
        val localOcc = globalOccurrence - priorCount
        if (localOcc < 0) return null to 0

        var hereCount = 0
        for (block in chunkBlocks) {
            val txt = blockPlainText(block)
            if (txt.isNotEmpty()) hereCount += regex.findAll(txt).count()
        }
        return if (localOcc < hereCount) word to localOcc else null to 0
    }

    private fun isTtsMatchableBlock(block: MdBlock): Boolean = when (block) {
        is MdBlock.Paragraph, is MdBlock.Heading, is MdBlock.Quote, is MdBlock.ListBlock -> true
        else -> false
    }

    private fun blockPlainText(block: MdBlock): String = when (block) {
        is MdBlock.Paragraph -> block.text
        is MdBlock.Heading -> block.text
        is MdBlock.Quote -> block.text
        is MdBlock.ListBlock -> block.items.joinToString(" ") { it.text }
        else -> ""
    }

    private fun approximateCharLength(block: MdBlock): Int = when (block) {
        is MdBlock.Paragraph -> block.text.length
        is MdBlock.Heading -> block.text.length + 24
        is MdBlock.Quote -> block.text.length + 16
        is MdBlock.ListBlock -> block.items.sumOf { it.text.length + 8 }
        is MdBlock.HorizontalRule -> 16
        else -> 250
    }

    private fun heavyContentTypeOrNull(block: MdBlock): String? = when (block) {
        is MdBlock.CodeBlock -> "md_code"
        is MdBlock.LatexBlock -> "md_latex"
        is MdBlock.Table -> "md_table"
        is MdBlock.HtmlApp -> "md_html"
        is MdBlock.Image, is MdBlock.ImageGroup, is MdBlock.MediaGalleryBlock -> "md_image"
        is MdBlock.DiagramBlock,
        is MdBlock.ElectronDotBlock,
        is MdBlock.ChemStructureBlock,
        is MdBlock.AtomStructureBlock,
        is MdBlock.VectorDiagramBlock -> "md_diagram"
        is MdBlock.A2ui,
        is MdBlock.RichItemsBlock,
        is MdBlock.QuestionBlock,
        is MdBlock.ChartBlock,
        is MdBlock.MindMapBlock,
        is MdBlock.FlashcardsBlock,
        is MdBlock.TimelineBlock,
        is MdBlock.QuizBlock -> "md_card"
        is MdBlock.Heading,
        is MdBlock.Paragraph,
        is MdBlock.Quote,
        is MdBlock.HorizontalRule,
        is MdBlock.ListBlock -> null
    }
}
