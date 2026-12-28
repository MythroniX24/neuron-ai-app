package com.neuron.ai.ui.markdown

import androidx.compose.runtime.Immutable

/**
 * Block-level Markdown parser tuned for AI chat output: headings, paragraphs,
 * fenced code, lists, quotes, tables, rules, images and display math. Tolerates
 * partial/streaming input — unfinished constructs degrade to paragraphs.
 */
@Immutable
sealed class MdBlock {

    data class Heading(val level: Int, val text: String) : MdBlock()

    data class Paragraph(val text: String) : MdBlock()

    data class CodeBlock(
        val language: String?,
        val code: String,
        val fileName: String? = null
    ) : MdBlock()

    data class LatexBlock(val latex: String) : MdBlock()

    data class Quote(val text: String) : MdBlock()

    data object HorizontalRule : MdBlock()

    /** A standalone picture — either `![alt](url)` or an inline image split out. */
    data class Image(val url: String, val alt: String = "") : MdBlock()

    /** Auto-grouped multi-image collage or horizontal carousel from consecutive Markdown images. */
    data class ImageGroup(
        val images: List<Image>,
        val layout: com.neuron.ai.core.conversation.MediaLayout = com.neuron.ai.core.conversation.MediaLayout.COLLAGE
    ) : MdBlock()

    /** A fenced `collage`, `carousel`, `slider`, or `gallery` visual block. */
    data class MediaGalleryBlock(
        val json: String,
        val layoutHint: com.neuron.ai.core.conversation.MediaLayout = com.neuron.ai.core.conversation.MediaLayout.COLLAGE
    ) : MdBlock()

    /** An inline interactive HTML/JS widget card. */
    data class HtmlApp(
        val html: String,
        val title: String = "Interactive Preview",
        val fileName: String? = null
    ) : MdBlock()

    /**
     * A fenced `a2ui` block: agent-authored UI (cards, file lists, forms)
     * rendered with the A2UI protocol instead of being shown as JSON text.
     */
    data class A2ui(val json: String) : MdBlock()

    /**
     * A fenced `rich_items` recommendation block: films, products, books, etc.
     */
    data class RichItemsBlock(val json: String) : MdBlock()

    /**
     * A fenced `question` interactive choice block.
     */
    data class QuestionBlock(val json: String) : MdBlock()

    /**
     * A fenced `geometry`, `diagram`, or `tree` interactive math canvas block.
     */
    data class DiagramBlock(val type: String, val content: String) : MdBlock()

    /** Interactive Bar / Line / Pie / Donut chart card. */
    data class ChartBlock(val typeHint: String, val json: String) : MdBlock()

    /** Interactive zoomable & collapsible Mind-Map card. */
    data class MindMapBlock(val json: String) : MdBlock()

    /** Interactive SM-2 flip flashcard deck block. */
    data class FlashcardsBlock(val json: String) : MdBlock()

    /** Interactive chronological timeline card (#23). */
    data class TimelineBlock(val json: String) : MdBlock()

    /** Interactive MCQ quiz / mock test card (#14). */
    data class QuizBlock(val json: String) : MdBlock()

    /** Interactive Electron Dot / Lewis Structure chemistry diagram card. */
    data class ElectronDotBlock(val raw: String) : MdBlock()

    /** Interactive Organic / Bond Chemical Structure & Reaction card. */
    data class ChemStructureBlock(val raw: String) : MdBlock()

    /** Interactive Bohr Atomic Shell Diagram card. */
    data class AtomStructureBlock(val raw: String) : MdBlock()

    /** Native Compose vector / SVG / Mermaid flowchart & diagram card. */
    data class VectorDiagramBlock(val kind: String, val content: String) : MdBlock()

    /**
     * One list row. [number] carries the number the model actually wrote
     * (`3.` → 3) so a list that the parser splits into several blocks — nested
     * bullets in between do that — keeps counting 1, 2, 3 instead of
     * restarting at 1 every time.
     */
    @Immutable
    data class ListItem(val text: String, val number: Int? = null)

    data class ListBlock(
        val items: List<ListItem>,
        val ordered: Boolean
    ) : MdBlock()

    data class Table(
        val headers: List<String>,
        val rows: List<List<String>>
    ) : MdBlock()
}

object MarkdownParser {

    private val bulletRegex = Regex("""^\s{0,3}[-*+]\s+(.*)$""")
    private val orderedRegex = Regex("""^\s{0,3}(\d{1,9})[.)]\s+(.*)$""")
    private val headingRegex = Regex("""^\s{0,3}(#{1,6})\s+(.*)$""")
    private val hrRegex = Regex("""^\s{0,3}([-*_])\s*(?:\1\s*){2,}$""")
    private val quoteRegex = Regex("""^\s{0,3}>\s?(.*)$""")
    private val tableDividerRegex = Regex("""^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?\s*$""")
    private val imageRegex = Regex("""!\[([^\]]*)]\(\s*<?([^\s>)]+)>?(?:\s+["'][^"']*["'])?\s*\)""")
    private val htmlImgRegex = Regex("""<img\s+[^>]*?src=["']([^"']+)["'][^>]*?>""", RegexOption.IGNORE_CASE)
    private val htmlAltRegex = Regex("""alt=["']([^"']*)["']""", RegexOption.IGNORE_CASE)

    private val fenceStartRegex = Regex("""^\s{0,3}```\s*(\S*)\s*$""")
    private val fenceEndRegex = Regex("""^\s{0,3}```\s*$""")
    private val unescapedJsonColonRegex = Regex("""(?<!\\)":""")
    private val carouselHintRegex = Regex("""(?i)\b(carousel|slider|slide|horizontal|swipe)\b""")
    private val latexEnvStartRegex = Regex("""^\\begin\{(align\*?|aligned|equation\*?|gather\*?|cases|dcases|pmatrix|bmatrix|Bmatrix|vmatrix|Vmatrix|matrix|array)\}""")
    private val A2UI_FENCES = setOf("a2ui", "a2ui-json", "ui", "card", "neuron-card", "neuron-ui", "custom-card")
    private val RICH_ITEMS_FENCES = setOf("rich_items", "rich-items", "neuron-rich-items", "ui.rich_items")
    private val QUESTION_FENCES = setOf("question", "ask_question", "ui.ask_question", "interactive_question")
    private val MEDIA_GALLERY_FENCES = setOf("collage", "photo_collage", "photo-collage", "carousel", "slider", "image_slider", "gallery", "media", "ui.show_images")
    private val HTML_APP_FENCES = setOf("html_app", "html-app", "widget", "webwidget", "interactive_html")
    private val DIAGRAM_FENCES = setOf("geometry", "diagram", "tree", "shapes", "shape", "3d", "3d_shape", "solid", "solid3d")
    private val CHART_FENCES = setOf("chart", "charts", "barchart", "linechart", "piechart", "donut", "areachart", "radarchart", "scatterchart")
    private val MINDMAP_FENCES = setOf("mindmap", "mind-map", "mind_map")
    private val FLASHCARDS_FENCES = setOf("flashcards", "flashcard", "study_deck", "study-deck")
    private val TIMELINE_FENCES = setOf("timeline", "chronology", "history_timeline", "milestones")
    private val QUIZ_FENCES = setOf("quiz", "mock_test", "mock-test", "mcq", "exam")
    private val ELECTRON_DOT_FENCES = setOf("electron_dot", "electron-dot", "electrondot", "lewis", "lewis_dot", "lewis-dot", "dot_structure")
    private val CHEM_STRUCTURE_FENCES = setOf("chem_structure", "chem-structure", "chemistry", "chemfig", "molecule", "organic", "reaction", "structural")
    private val ATOM_FENCES = setOf("atom", "atomic_structure", "atomic-structure", "bohr", "atom_structure", "electron_shell")
    private val VECTOR_DIAGRAM_FENCES = setOf("svg", "svg_diagram", "vector", "canvas", "mermaid", "mmd", "flowchart", "sequence")
    private val SVG_FENCES = setOf("svg", "svg_diagram", "vector", "canvas")
    private val MERMAID_FENCES = setOf("mermaid", "mmd", "flowchart", "sequence")
    private val parseCache = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, List<MdBlock>>(180, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MdBlock>>?): Boolean =
                size > 180
        }
    )

    private data class ParsedImage(
        val range: IntRange,
        val url: String,
        val alt: String
    )

    fun parse(text: String, cacheResult: Boolean = true): List<MdBlock> {
        if (cacheResult && text.length <= 60_000) {
            parseCache[text]?.let { return it }
        }
        val parsed = parseUncached(text)
        if (cacheResult && text.length <= 60_000) {
            parseCache[text] = parsed
        }
        return parsed
    }

    private fun parseUncached(text: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val lines = text.lines()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]

            // Fenced code block (supports optional `:filename` tag like `html_app:index.html` or `css:style.css`).
            val fence = fenceStartRegex.find(line)
            if (fence != null) {
                val rawInfo = fence.groupValues[1].takeIf { it.isNotBlank() }
                val language = rawInfo?.substringBefore(':')?.takeIf { it.isNotBlank() }
                val fileName = rawInfo?.substringAfter(':', "")?.trim()?.takeIf { it.isNotBlank() }
                val langLower = language?.lowercase()
                val isA2uiFence = langLower in A2UI_FENCES
                val isRichItemsFence = langLower in RICH_ITEMS_FENCES
                val isQuestionFence = langLower in QUESTION_FENCES
                val isMediaGalleryFence = langLower in MEDIA_GALLERY_FENCES
                val isHtmlAppFence = langLower in HTML_APP_FENCES

                val body = StringBuilder()
                i++
                while (i < lines.size && !fenceEndRegex.matches(lines[i])) {
                    body.appendLine(lines[i])
                    i++
                }
                if (i < lines.size) i++

                val content = body.toString().trim()
                // A2UI, rich_items and question blocks are UI, not code: they are handed to their
                // native renderers, and an unfinished block while streaming becomes a
                // placeholder instead of a wall of raw JSON.
                val looksLikeA2ui = isA2uiFence || (
                    (langLower == "json" || langLower == null) &&
                    (content.contains(""""createSurface"""") ||
                     content.contains(""""updateComponents"""") ||
                     (content.contains(""""component"""") && content.contains(""""Card"""")))
                )

                val looksLikeRichItems = isRichItemsFence || (
                    (langLower == "json" || langLower == null) &&
                    content.contains(""""items"""") && (content.contains(""""title"""") || content.contains(""""intro""""))
                )

                val looksLikeQuestion = isQuestionFence || (
                    (langLower == "json" || langLower == null) &&
                    (content.contains(""""questions"""") || (content.contains(""""question"""") && content.contains(""""options"""")))
                )

                val isDiagramFence = langLower in DIAGRAM_FENCES
                val isChartFence = langLower in CHART_FENCES
                val isMindMapFence = langLower in MINDMAP_FENCES
                val isFlashcardsFence = langLower in FLASHCARDS_FENCES
                val isTimelineFence = langLower in TIMELINE_FENCES
                val isQuizFence = langLower in QUIZ_FENCES
                val isElectronDotFence = langLower in ELECTRON_DOT_FENCES
                val isChemStructureFence = langLower in CHEM_STRUCTURE_FENCES
                val isAtomFence = langLower in ATOM_FENCES
                val isVectorDiagramFence = langLower in VECTOR_DIAGRAM_FENCES
                val looksLikeSvg = isVectorDiagramFence && langLower in SVG_FENCES ||
                    ((langLower == "xml" || langLower == "html") && content.trimStart().startsWith("<svg", ignoreCase = true))
                val looksLikeMermaid = langLower in MERMAID_FENCES
                val looksLikeElectronDot = isElectronDotFence || (
                    (langLower == "json" || langLower == null) &&
                    content.contains(""""atoms"""") &&
                    (content.contains(""""dots"""") || content.contains(""""transfers"""") || content.contains(""""showShells""""))
                )
                val looksLikeChemStructure = isChemStructureFence || (
                    (langLower == "json" || langLower == null) &&
                    ((content.contains(""""rings"""") && content.contains(""""bonds"""")) ||
                        (content.contains(""""nodes"""") && content.contains(""""bonds"""") && content.contains(""""aromatic"""")))
                )
                val looksLikeAtom = isAtomFence || (
                    (langLower == "json" || langLower == null) &&
                    content.contains(""""atomicNumber"""") &&
                    content.contains(""""shells"""")
                )
                val looksLikeDiagram = isDiagramFence || (
                    (langLower == "json" || langLower == null) &&
                    (content.contains(""""shapeType"""") ||
                     content.contains(""""treeRoot"""") ||
                     content.contains(""""solid3d"""") ||
                     content.contains(""""scene3d"""") ||
                     content.contains(""""vertices3d"""") ||
                     content.contains(""""vectors3d"""") ||
                     (content.contains(""""points"""") && content.contains(""""angles"""")))
                )
                val looksLikeChart = isChartFence || (
                    (langLower == "json" || langLower == null) &&
                    content.contains(""""series"""") &&
                    (content.contains(""""labels"""") || content.contains(""""categories""""))
                )
                val looksLikeMindMap = isMindMapFence || (
                    (langLower == "json" || langLower == null) &&
                    (content.contains(""""mindmapRoot"""") ||
                        (content.contains(""""nodes"""") && content.contains(""""edges"""")))
                )
                val looksLikeFlashcards = isFlashcardsFence || (
                    (langLower == "json" || langLower == null) &&
                    content.contains(""""cards"""") &&
                    content.contains(""""front"""") &&
                    content.contains(""""back"""")
                )
                val looksLikeTimeline = isTimelineFence || (
                    (langLower == "json" || langLower == null) &&
                    content.contains(""""events"""") &&
                    (content.contains(""""date"""") || content.contains(""""year"""") || content.contains(""""time""""))
                )
                val looksLikeQuiz = isQuizFence || (
                    (langLower == "json" || langLower == null) &&
                    content.contains(""""questions"""") &&
                    (content.contains(""""correctIndex"""") || content.contains(""""correctAnswer"""") || content.contains(""""answerIndex""""))
                )

                when {
                    isHtmlAppFence -> blocks += MdBlock.HtmlApp(
                        html = content,
                        title = fileName ?: "Interactive Preview",
                        fileName = fileName
                    )
                    isMediaGalleryFence -> blocks += MdBlock.MediaGalleryBlock(
                        json = content,
                        layoutHint = com.neuron.ai.core.conversation.MediaGalleryParser.layoutForHint(langLower)
                    )
                    looksLikeA2ui -> blocks += MdBlock.A2ui(content)
                    looksLikeFlashcards -> blocks += MdBlock.FlashcardsBlock(content)
                    looksLikeQuiz -> blocks += MdBlock.QuizBlock(content)
                    looksLikeTimeline -> blocks += MdBlock.TimelineBlock(content)
                    looksLikeRichItems -> blocks += MdBlock.RichItemsBlock(content)
                    looksLikeQuestion -> blocks += MdBlock.QuestionBlock(content)
                    looksLikeChart -> blocks += MdBlock.ChartBlock(langLower ?: "bar", content)
                    looksLikeMindMap -> blocks += MdBlock.MindMapBlock(content)
                    looksLikeElectronDot -> blocks += MdBlock.ElectronDotBlock(content)
                    looksLikeChemStructure -> blocks += MdBlock.ChemStructureBlock(content)
                    looksLikeAtom -> blocks += MdBlock.AtomStructureBlock(content)
                    looksLikeSvg -> blocks += MdBlock.VectorDiagramBlock("svg", content)
                    looksLikeMermaid -> blocks += MdBlock.VectorDiagramBlock("mermaid", content)
                    isVectorDiagramFence -> blocks += MdBlock.VectorDiagramBlock(langLower ?: "svg", content)
                    looksLikeDiagram -> blocks += MdBlock.DiagramBlock(langLower ?: "geometry", content)
                    else -> blocks += MdBlock.CodeBlock(language, content, fileName = fileName)
                }
                continue
            }

            // Catch un-fenced or mangled A2UI blocks (e.g. `à2ui`, bare `a2ui`, or bare JSON lines
            // starting with `{"version":"1.0","createSurface"`, `{"updateComponents"`, etc.) so raw
            // wire protocol JSON never leaks onto the chat screen!
            if (isUnfencedA2uiStart(lines, i)) {
                val a2uiBody = StringBuilder()
                if (looksLikeMangledA2uiHeader(line)) i++
                while (i < lines.size) {
                    val cur = lines[i]
                    val t = cur.trim()
                    if (t.isBlank() && a2uiBody.isNotEmpty() && !looksLikeA2uiJsonLine(lines.getOrNull(i + 1).orEmpty())) {
                        break
                    }
                    if (t.isNotBlank() && !looksLikeA2uiContinuation(t)) {
                        break
                    }
                    if (t.isNotBlank()) a2uiBody.appendLine(cur)
                    i++
                }
                val captured = a2uiBody.toString().trim()
                if (captured.isNotEmpty()) {
                    blocks += MdBlock.A2ui(captured)
                    continue
                }
            }

            // Catch un-fenced or backslash-escaped (`\"`) 3D geometry / mindmap / chemistry JSON
            // when a model omits code fences so raw JSON never leaks onto the chat screen.
            val diagramCapture = tryCaptureUnfencedStructuredJson(lines, i)
            if (diagramCapture != null) {
                blocks += diagramCapture.first
                i = diagramCapture.second
                continue
            }

            // Display math: $$ ... $$ or \[ ... \] or bare LaTeX math environment \begin{align|equation|cases|pmatrix...}
            val lineTrimmed = line.trim()
            if (lineTrimmed.startsWith("$$")) {
                val inner = lineTrimmed.removePrefix("$$").trim()
                if (inner.endsWith("$$") && inner.length >= 2) {
                    blocks += MdBlock.LatexBlock(inner.dropLast(2).trim())
                    i++
                    continue
                }
                val latex = StringBuilder(inner)
                i++
                while (i < lines.size && !lines[i].trim().endsWith("$$")) {
                    latex.append('\n').append(lines[i])
                    i++
                }
                if (i < lines.size) {
                    latex.append('\n').append(lines[i].trim().removeSuffix("$$"))
                    i++
                }
                val content = latex.toString().trim()
                if (content.isNotEmpty()) blocks += MdBlock.LatexBlock(content)
                continue
            }

            if (lineTrimmed.startsWith("\\[")) {
                val inner = lineTrimmed.removePrefix("\\[").trim()
                if (inner.endsWith("\\]")) {
                    val content = inner.dropLast(2).trim()
                    if (content.isNotEmpty()) blocks += MdBlock.LatexBlock(content)
                    i++
                    continue
                }
                val latex = StringBuilder(inner)
                i++
                while (i < lines.size && !lines[i].trim().endsWith("\\]")) {
                    latex.append('\n').append(lines[i])
                    i++
                }
                if (i < lines.size) {
                    latex.append('\n').append(lines[i].trim().removeSuffix("\\]"))
                    i++
                }
                val content = latex.toString().trim()
                if (content.isNotEmpty()) blocks += MdBlock.LatexBlock(content)
                continue
            }

            val envMatch = latexEnvStartRegex.find(lineTrimmed)
            if (envMatch != null) {
                val envName = envMatch.groupValues[1]
                val endTag = "\\end{$envName}"
                if (lineTrimmed.contains(endTag)) {
                    blocks += MdBlock.LatexBlock(lineTrimmed)
                    i++
                    continue
                }
                val latex = StringBuilder(lineTrimmed)
                i++
                while (i < lines.size && !lines[i].contains(endTag)) {
                    latex.append('\n').append(lines[i])
                    i++
                }
                if (i < lines.size) {
                    latex.append('\n').append(lines[i])
                    i++
                }
                blocks += MdBlock.LatexBlock(latex.toString().trim())
                continue
            }

            // Un-fenced inline `<svg ...> ... </svg>` scene emitted directly by the model
            if (lineTrimmed.startsWith("<svg", ignoreCase = true)) {
                val svgBuf = StringBuilder(line)
                if (!lineTrimmed.contains("</svg>", ignoreCase = true)) {
                    i++
                    while (i < lines.size) {
                        svgBuf.append('\n').append(lines[i])
                        if (lines[i].contains("</svg>", ignoreCase = true)) {
                            i++
                            break
                        }
                        i++
                    }
                } else {
                    i++
                }
                blocks += MdBlock.VectorDiagramBlock("svg", svgBuf.toString().trim())
                continue
            }

            // Heading.
            val heading = headingRegex.find(line)
            if (heading != null) {
                blocks += MdBlock.Heading(
                    level = heading.groupValues[1].length,
                    text = heading.groupValues[2].trim()
                )
                i++
                continue
            }

            // Horizontal rule.
            if (hrRegex.matches(line)) {
                blocks += MdBlock.HorizontalRule
                i++
                continue
            }

            // Quote.
            val quoteStart = quoteRegex.find(line)
            if (quoteStart != null) {
                val quote = StringBuilder(quoteStart.groupValues[1])
                i++
                while (i < lines.size) {
                    val continuation = quoteRegex.find(lines[i]) ?: break
                    quote.append('\n').append(continuation.groupValues[1])
                    i++
                }
                blocks += MdBlock.Quote(quote.toString())
                continue
            }

            // Table: header row with | and a divider row beneath.
            if (line.contains('|') && i + 1 < lines.size && tableDividerRegex.matches(lines[i + 1])) {
                val headers = splitTableRow(line)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                    rows += splitTableRow(lines[i])
                    i++
                }
                blocks += MdBlock.Table(headers, rows)
                continue
            }

            // Lists.
            val bullet = bulletRegex.find(line)
            val ordered = orderedRegex.find(line)
            if (bullet != null || ordered != null) {
                val isOrdered = ordered != null
                val items = mutableListOf(
                    if (ordered != null) {
                        MdBlock.ListItem(
                            text = ordered.groupValues[2],
                            number = ordered.groupValues[1].toIntOrNull()
                        )
                    } else {
                        MdBlock.ListItem(bullet!!.groupValues[1])
                    }
                )
                i++
                while (i < lines.size) {
                    val nextBullet = bulletRegex.find(lines[i])
                    val nextOrdered = orderedRegex.find(lines[i])
                    if (nextBullet == null && nextOrdered == null) break
                    // A different list kind breaks the group.
                    if ((nextOrdered != null) != isOrdered) break
                    items += if (nextOrdered != null) {
                        MdBlock.ListItem(
                            text = nextOrdered.groupValues[2],
                            number = nextOrdered.groupValues[1].toIntOrNull()
                        )
                    } else {
                        MdBlock.ListItem(nextBullet!!.groupValues[1])
                    }
                    i++
                }
                blocks += MdBlock.ListBlock(items, isOrdered)
                continue
            }

            // Blank line.
            if (line.isBlank()) {
                i++
                continue
            }

            // Paragraph: gather until blank line or a block starter.
            val paragraph = StringBuilder(line.trim())
            i++
            while (i < lines.size) {
                val next = lines[i]
                if (next.isBlank() ||
                    headingRegex.matches(next) ||
                    bulletRegex.matches(next) ||
                    orderedRegex.matches(next) ||
                    quoteRegex.matches(next) ||
                    (next.contains('|') && i + 1 < lines.size && tableDividerRegex.matches(lines[i + 1])) ||
                    next.trimStart().startsWith("```") ||
                    next.trimStart().startsWith("$$") ||
                    hrRegex.matches(next)
                ) break
                paragraph.append('\n').append(next.trim())
                i++
            }
            // Images inside a paragraph become their own block so they render
            // as pictures instead of raw `![alt](url)` text.
            appendParagraphWithImages(blocks, paragraph.toString())
        }

        return postProcessBlocks(groupConsecutiveImages(blocks))
    }

    private fun postProcessBlocks(blocks: List<MdBlock>): List<MdBlock> {
        val hasHtmlApp = blocks.any { it is MdBlock.HtmlApp }
        if (!hasHtmlApp) return blocks
        // Suppress redundant standalone A2UI HTML file cards when an HtmlApp card is already shown
        return blocks.filterNot { block ->
            block is MdBlock.A2ui &&
                block.json.contains("\"File\"") &&
                block.json.contains(".html", ignoreCase = true) &&
                !block.json.contains("\"Metric\"") &&
                !block.json.contains("\"Button\"")
        }
    }

    private fun tryCaptureUnfencedStructuredJson(lines: List<String>, startIndex: Int): Pair<MdBlock, Int>? {
        val firstTrimmed = lines[startIndex].trimStart()
        if (!firstTrimmed.startsWith("{")) return null
        val isEscapedJson = firstTrimmed.startsWith("{\\\"") ||
            (firstTrimmed.contains("\\\"") && !unescapedJsonColonRegex.containsMatchIn(firstTrimmed))
        val normFirst = if (isEscapedJson) firstTrimmed.replace("\\\"", "\"") else firstTrimmed

        val isDiagramKey = normFirst.contains("\"solid3d\"") ||
            normFirst.contains("\"solidPreset\"") ||
            (normFirst.contains("\"dimension\"") && (normFirst.contains("\"3d\"") || normFirst.contains("\"2d\""))) ||
            normFirst.contains("\"shapeType\"") ||
            normFirst.contains("\"treeRoot\"") ||
            normFirst.contains("\"mindmapRoot\"")
        if (!isDiagramKey) return null

        val sb = StringBuilder()
        var idx = startIndex
        var depth = 0
        var inString = false
        var prevBackslash = false
        while (idx < lines.size) {
            val rawLine = lines[idx]
            val cleanLine = if (isEscapedJson || (rawLine.contains("\\\"") && !unescapedJsonColonRegex.containsMatchIn(rawLine))) {
                rawLine.replace("\\\"", "\"")
            } else rawLine
            sb.appendLine(cleanLine)
            for (ch in cleanLine) {
                if (inString) {
                    if (prevBackslash) prevBackslash = false
                    else if (ch == '\\') prevBackslash = true
                    else if (ch == '"') inString = false
                } else {
                    when (ch) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> depth--
                    }
                }
            }
            idx++
            if (depth <= 0 && sb.isNotEmpty()) break
        }
        val payload = sb.toString().trim()
        if (depth != 0 || payload.length < 10) return null
        val block = when {
            payload.contains("\"mindmapRoot\"") -> MdBlock.MindMapBlock(payload)
            payload.contains("\"treeRoot\"") -> MdBlock.DiagramBlock("tree", payload)
            else -> MdBlock.DiagramBlock("geometry", payload)
        }
        return block to idx
    }

    private fun groupConsecutiveImages(blocks: List<MdBlock>): List<MdBlock> {
        if (blocks.size < 2) return blocks
        val out = ArrayList<MdBlock>(blocks.size)
        var i = 0
        while (i < blocks.size) {
            val current = blocks[i]
            if (current is MdBlock.Image) {
                val run = mutableListOf(current)
                var j = i + 1
                while (j < blocks.size && blocks[j] is MdBlock.Image) {
                    run += blocks[j] as MdBlock.Image
                    j++
                }
                if (run.size >= 2) {
                    val prevText = (out.lastOrNull() as? MdBlock.Paragraph)?.text
                        ?: (out.lastOrNull() as? MdBlock.Heading)?.text
                        ?: ""
                    val prefersCarousel = carouselHintRegex.containsMatchIn(prevText)
                    val layout = if (prefersCarousel) {
                        com.neuron.ai.core.conversation.MediaLayout.CAROUSEL
                    } else {
                        com.neuron.ai.core.conversation.MediaLayout.COLLAGE
                    }
                    out += MdBlock.ImageGroup(images = run, layout = layout)
                } else {
                    out += current
                }
                i = j
            } else {
                out += current
                i++
            }
        }
        return out
    }

    private fun looksLikeMangledA2uiHeader(line: String): Boolean {
        val t = line.trim().lowercase()
        return t == "a2ui" || t == "à2ui" || (t.length in 3..6 && t.endsWith("2ui"))
    }

    private fun looksLikeA2uiJsonLine(line: String): Boolean {
        val t = line.trim()
        if (!t.startsWith("{")) return false
        return t.contains("createSurface") ||
            t.contains("updateComponents") ||
            t.contains("beginRendering") ||
            t.contains("surfaceUpdate") ||
            t.contains("updateDataModel") ||
            (t.contains("\"version") && (t.contains("1.0") || t.contains("surface") || t.contains("component")))
    }

    private fun looksLikeA2uiContinuation(trimmed: String): Boolean {
        if (trimmed == "\"" || trimmed == "\"}}" || trimmed == "]}}" || trimmed == "}" || trimmed == "]") return true
        if (trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\"") || trimmed.startsWith("]")) return true
        return trimmed.contains("\"component\"") || trimmed.contains("\"surfaceId\"") ||
            trimmed.contains("createSurface") || trimmed.contains("updateComponents") ||
            trimmed.contains("\"children\"") || trimmed.contains("\"FileCard\"")
    }

    private fun isUnfencedA2uiStart(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        if (looksLikeMangledA2uiHeader(line)) {
            val nextNonBlank = (index + 1 until minOf(lines.size, index + 4))
                .firstOrNull { lines[it].isNotBlank() }
                ?.let { lines[it].trim() }
                .orEmpty()
            return nextNonBlank.startsWith("{") || nextNonBlank.contains("createSurface") || nextNonBlank.contains("version")
        }
        return looksLikeA2uiJsonLine(line)
    }

    private fun appendParagraphWithImages(blocks: MutableList<MdBlock>, text: String) {
        val matches = mutableListOf<ParsedImage>()
        for (match in imageRegex.findAll(text)) {
            matches += ParsedImage(
                range = match.range,
                url = match.groupValues[2],
                alt = match.groupValues[1].trim()
            )
        }
        for (match in htmlImgRegex.findAll(text)) {
            val alt = htmlAltRegex.find(match.value)?.groupValues?.get(1)?.trim() ?: ""
            matches += ParsedImage(
                range = match.range,
                url = match.groupValues[1],
                alt = alt
            )
        }
        matches.sortBy { it.range.first }

        var cursor = 0
        for (img in matches) {
            if (img.range.first < cursor) continue
            val before = text.substring(cursor, img.range.first).trim()
            if (before.isNotBlank()) blocks += MdBlock.Paragraph(before)
            blocks += MdBlock.Image(
                url = img.url,
                alt = img.alt
            )
            cursor = img.range.last + 1
        }
        val rest = text.substring(cursor).trim()
        if (rest.isNotBlank()) blocks += MdBlock.Paragraph(rest)
    }

    private fun splitTableRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|")
            .split('|')
            .map { it.trim() }
}
