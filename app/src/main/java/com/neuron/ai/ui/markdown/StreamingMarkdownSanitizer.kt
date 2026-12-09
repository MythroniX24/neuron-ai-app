package com.neuron.ai.ui.markdown

/**
 * Prevents raw card/UI creation JSON, incomplete `<tool_call>`/`{"@call":...}` markup,
 * and partial fenced UI blocks (`a2ui`, `question`, `rich_items`, `html_app`, `mindmap`, etc.)
 * from briefly flashing as raw text/code while tokens are streaming.
 */
object StreamingMarkdownSanitizer {

    private val FENCE_OPEN_REGEX = Regex("""^\s{0,3}```\s*(\S*)\s*$""")
    private val FENCE_CLOSE_REGEX = Regex("""^\s{0,3}```\s*$""")

    private val UI_FENCE_NAMES = setOf(
        "a2ui", "a2ui-json", "à2ui", "ui", "card", "neuron-card", "neuron-ui", "custom-card",
        "rich_items", "rich-items", "neuron-rich-items", "ui.rich_items",
        "question", "ask_question", "ui.ask_question", "interactive_question",
        "collage", "photo_collage", "photo-collage", "carousel", "slider", "image_slider",
        "gallery", "media", "ui.show_images",
        "html_app", "html-app", "widget", "webwidget", "interactive_html",
        "geometry", "diagram", "tree", "shapes", "shape",
        "chart", "charts", "barchart", "linechart", "piechart", "donut",
        "mindmap", "mind-map", "mind_map",
        "flashcards", "flashcard", "study_deck", "study-deck",
        "timeline", "chronology", "history_timeline", "milestones",
        "quiz", "mock_test", "mock-test", "mcq", "exam",
        "compare", "comparison"
    )

    private val STREAM_TRAILING_TOOL_MARKERS = listOf(
        "[TOOL_CALL", "<tool_call", "</tool_call", "<function_call", "{\"@call\""
    )

    fun sanitizeForStreaming(raw: String): String {
        if (raw.isEmpty()) return raw

        // 1. Strip complete tool call / @call snippets and cut any incomplete trailing tool call prefix.
        var cleaned = raw
            .replace(Regex("""(?is)\[TOOL_CALL\].*?\[/TOOL_CALL\]"""), "")
            .replace(Regex("""(?is)<tool_call>.*?</tool_call>"""), "")
            .replace(Regex("""(?is)\{\s*"@call"\s*:.*?\}"""), "")

        for (marker in STREAM_TRAILING_TOOL_MARKERS) {
            val idx = cleaned.lastIndexOf(marker, ignoreCase = true)
            if (idx >= 0) {
                cleaned = cleaned.substring(0, idx).trimEnd()
            }
        }

        // 2. Scan lines for an unclosed trailing code fence that looks like UI/card creation.
        val lines = cleaned.lines()
        var i = 0
        var openFenceStartLine = -1
        var openFenceRawTag = ""

        while (i < lines.size) {
            val fenceMatch = FENCE_OPEN_REGEX.find(lines[i])
            if (fenceMatch != null) {
                val startIdx = i
                val tag = fenceMatch.groupValues[1].substringBefore(':').trim().lowercase()
                i++
                var closed = false
                while (i < lines.size) {
                    if (FENCE_CLOSE_REGEX.matches(lines[i])) {
                        closed = true
                        i++
                        break
                    }
                    i++
                }
                if (!closed) {
                    openFenceStartLine = startIdx
                    openFenceRawTag = tag
                    break
                }
            } else {
                i++
            }
        }

        if (openFenceStartLine >= 0) {
            val bodyAfterFence = lines.drop(openFenceStartLine + 1).joinToString("\n").trimStart()
            if (shouldHideUnclosedFence(openFenceRawTag, bodyAfterFence)) {
                return lines.take(openFenceStartLine).joinToString("\n").trimEnd()
            }
        }

        // 3. Hide trailing partial fence opener like "`", "``", "```", "```q", "```a2" on the final line
        val currentLines = cleaned.lines()
        val lastLineTrim = currentLines.lastOrNull()?.trimStart().orEmpty()
        if (lastLineTrim == "`" || lastLineTrim == "``" || lastLineTrim.startsWith("```")) {
            val partialTag = lastLineTrim.removePrefix("```").substringBefore(':').trim().lowercase()
            if (partialTag.isEmpty() || isUiTagOrPrefix(partialTag) || "json".startsWith(partialTag)) {
                return currentLines.dropLast(1).joinToString("\n").trimEnd()
            }
        }

        // 4. Hide unfenced trailing UI JSON / mangled A2UI start (e.g. `a2ui\n{...` or `{"createSurface"...`)
        val unfencedIdx = findUnfencedUiStartLine(currentLines)
        if (unfencedIdx >= 0) {
            return currentLines.take(unfencedIdx).joinToString("\n").trimEnd()
        }

        return cleaned
    }

    private fun isUiTagOrPrefix(tag: String): Boolean {
        if (tag.isEmpty()) return false
        return UI_FENCE_NAMES.any { it == tag || it.startsWith(tag) }
    }

    private fun shouldHideUnclosedFence(tag: String, body: String): Boolean {
        if (isUiTagOrPrefix(tag)) return true
        if (tag == "json" || tag.isEmpty()) {
            val trimmed = body.trimStart()
            // Wait if only `{` or empty body arrived after ```json so UI JSON never flashes before closing
            if (trimmed.isEmpty() || trimmed == "{" || trimmed == "[") return true
            val uiKeys = listOf(
                "createSurface", "updateComponents", "beginRendering", "surfaceUpdate",
                "\"component\"", "\"questions\"", "\"question\"", "\"items\"", "\"series\"",
                "\"mindmapRoot\"", "\"shapeType\"", "\"treeRoot\"", "\"cards\"", "\"events\"",
                "\"@call\"", "\"blocks\"", "\"correctIndex\"", "\"correctAnswer\""
            )
            if (trimmed.startsWith("{") && uiKeys.any { trimmed.contains(it) }) return true
            // Early first tokens of JSON UI object before the key name finishes streaming
            if (trimmed.startsWith("{") && trimmed.length < 180) return true
        }
        return false
    }

    private fun findUnfencedUiStartLine(lines: List<String>): Int {
        for (idx in lines.indices.reversed()) {
            val t = lines[idx].trim()
            val low = t.lowercase()
            if (low == "a2ui" || low == "à2ui") return idx
            if (t.startsWith("{") && (
                    t.contains("createSurface") ||
                        t.contains("updateComponents") ||
                        t.contains("\"@call\"") ||
                        (t.contains("\"version\"") && t.contains("1.0") && idx >= lines.lastIndex - 12)
                    )
            ) {
                return idx
            }
        }
        return -1
    }
}
