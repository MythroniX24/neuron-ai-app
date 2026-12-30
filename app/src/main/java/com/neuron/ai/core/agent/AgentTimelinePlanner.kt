package com.neuron.ai.core.agent

import com.neuron.ai.core.conversation.AgentStepRecord

/**
 * Pure, unit-tested timeline planner, smooth text pacer, and incremental
 * Markdown stream splitter (UI-framework agnostic).
 */
sealed interface TimelinePhaseSegment {
    data class FlatWork(val steps: List<AgentStepRecord>) : TimelinePhaseSegment

    data class PhaseRoot(
        val phaseId: String,
        val summaryLabel: String,
        val steps: List<AgentStepRecord>,
        val isRunning: Boolean,
        val hasFailed: Boolean
    ) : TimelinePhaseSegment

    data class InterleavedReply(
        val stepId: String,
        val text: String
    ) : TimelinePhaseSegment
}

object AgentTimelinePlanner {

    fun isHiddenStep(step: AgentStepRecord): Boolean =
        step.type == AgentStepRecord.TYPE_ROUTING ||
            step.type == AgentStepRecord.TYPE_PARALLEL_EXECUTION ||
            step.toolId == "parallel_execute" ||
            step.stepId.startsWith("parallel-batch-")

    fun filterVisibleSteps(steps: List<AgentStepRecord>): List<AgentStepRecord> =
        steps.filterNot(::isHiddenStep)

    fun buildPhases(steps: List<AgentStepRecord>): List<TimelinePhaseSegment> {
        val visible = filterVisibleSteps(steps)
        if (visible.isEmpty()) return emptyList()

        val hasIntermediate = visible.any { it.type == AgentStepRecord.TYPE_INTERMEDIATE }
        if (!hasIntermediate) {
            return listOf(TimelinePhaseSegment.FlatWork(visible))
        }

        val segments = mutableListOf<TimelinePhaseSegment>()
        val currentWork = mutableListOf<AgentStepRecord>()
        var phaseCounter = 0

        fun flushWork(afterReply: Boolean) {
            if (currentWork.isEmpty()) return
            val hasTools = currentWork.any { it.type != AgentStepRecord.TYPE_THINKING }
            val hasNarratedThought = currentWork.any {
                it.type == AgentStepRecord.TYPE_THINKING && !it.detail.isNullOrBlank()
            }
            val anyRunning = currentWork.any { it.status == AgentStepRecord.STATUS_RUNNING }
            if (hasTools || hasNarratedThought || anyRunning || afterReply) {
                phaseCounter++
                val slice = currentWork.toList()
                val firstId = slice.first().stepId
                segments += TimelinePhaseSegment.PhaseRoot(
                    phaseId = "phase-$phaseCounter-$firstId",
                    summaryLabel = summarizePhaseRootLabel(slice),
                    steps = slice,
                    isRunning = anyRunning,
                    hasFailed = slice.any { it.status == AgentStepRecord.STATUS_FAILED }
                )
            }
            currentWork.clear()
        }

        var seenIntermediate = false
        for (step in visible) {
            if (step.type == AgentStepRecord.TYPE_INTERMEDIATE) {
                flushWork(afterReply = seenIntermediate)
                seenIntermediate = true
                val replyText = step.detail?.trim().orEmpty().ifBlank { step.label.trim() }
                if (replyText.isNotBlank()) {
                    segments += TimelinePhaseSegment.InterleavedReply(
                        stepId = step.stepId,
                        text = replyText
                    )
                }
            } else {
                currentWork += step
            }
        }
        flushWork(afterReply = seenIntermediate)
        return segments
    }

    /**
     * Builds a concise parent-root label from the work done inside one phase,
     * preserving first-appearance chronological order (e.g. "Read file, Edited file"
     * or "Searching web, Reading file…").
     */
    fun summarizePhaseRootLabel(steps: List<AgentStepRecord>): String {
        val toolSteps = steps.filter { it.type != AgentStepRecord.TYPE_THINKING }
        val anyRunning = steps.any { it.status == AgentStepRecord.STATUS_RUNNING }

        if (toolSteps.isEmpty()) {
            return if (anyRunning) "Thinking…" else "Thought"
        }

        data class Bucket(
            val key: String,
            val runningSingular: String,
            val runningPlural: String,
            val doneSingular: String,
            val donePlural: String,
            var count: Int = 0,
            var running: Boolean = false
        )

        val buckets = linkedMapOf<String, Bucket>()
        for (step in toolSteps) {
            val cat = actionCategory(step)
            val b = buckets.getOrPut(cat.key) {
                Bucket(
                    key = cat.key,
                    runningSingular = cat.runningSingular,
                    runningPlural = cat.runningPlural,
                    doneSingular = cat.doneSingular,
                    donePlural = cat.donePlural
                )
            }
            b.count++
            if (step.status == AgentStepRecord.STATUS_RUNNING) {
                b.running = true
            }
        }

        val ordered = buckets.values.toList()
        val shown = ordered.take(3).map { b ->
            when {
                b.running && b.count > 1 -> b.runningPlural.replace("{n}", b.count.toString())
                b.running -> b.runningSingular
                b.count > 1 -> b.donePlural.replace("{n}", b.count.toString())
                else -> b.doneSingular
            }
        }
        val extra = (ordered.size - 3).coerceAtLeast(0)
        val joined = if (extra > 0) {
            shown.joinToString(", ") + ", +$extra more"
        } else {
            shown.joinToString(", ")
        }
        return if (anyRunning && !joined.endsWith("…")) "$joined…" else joined
    }

    private data class ActionCategory(
        val key: String,
        val runningSingular: String,
        val runningPlural: String,
        val doneSingular: String,
        val donePlural: String
    )

    private fun actionCategory(step: AgentStepRecord): ActionCategory {
        val tool = step.toolId.orEmpty()
        val label = step.label.lowercase()
        return when {
            step.type == AgentStepRecord.TYPE_FILE_READ || tool == "fs.read" || tool == "fs.readfile" || tool == "code.read" || tool == "code.outline" || tool == "web.read" -> {
                if (tool == "web.read" || "page" in label) {
                    ActionCategory("web_read", "Reading page", "Reading {n} pages", "Read page", "Read {n} pages")
                } else {
                    ActionCategory("file_read", "Reading file", "Reading {n} files", "Read file", "Read {n} files")
                }
            }
            step.type == AgentStepRecord.TYPE_FILE_CREATE -> {
                if (tool == "fs.mkdir" || "folder" in label) {
                    ActionCategory("folder_create", "Creating folder", "Creating {n} folders", "Created folder", "Created {n} folders")
                } else {
                    ActionCategory("file_create", "Creating file", "Creating {n} files", "Created file", "Created {n} files")
                }
            }
            step.type == AgentStepRecord.TYPE_FILE_EDIT || tool in setOf("code.edit", "code.patch", "fs.writefile", "fs.rename", "fs.move", "fs.copy") -> {
                ActionCategory("file_edit", "Editing file", "Editing {n} files", "Edited file", "Edited {n} files")
            }
            step.type == AgentStepRecord.TYPE_WEB_SEARCH || tool.startsWith("web.search") || tool.startsWith("browser.") -> {
                if (tool.startsWith("browser.")) {
                    ActionCategory("browser", "Using browser", "Running {n} browser steps", "Used browser", "Ran {n} browser steps")
                } else {
                    ActionCategory("web_search", "Searching web", "Searching web ({n}×)", "Searched web", "Searched web ({n}×)")
                }
            }
            step.type == AgentStepRecord.TYPE_GIT_COMMIT_PUSH ->
                ActionCategory("git_cp", "Committing & pushing", "Committing & pushing", "Committed & pushed", "Committed & pushed")
            step.type == AgentStepRecord.TYPE_GIT_COMMIT ->
                ActionCategory("git_c", "Committing", "Committing", "Committed", "Committed")
            step.type == AgentStepRecord.TYPE_GIT_PUSH ->
                ActionCategory("git_p", "Pushing", "Pushing", "Pushed", "Pushed")
            step.type == AgentStepRecord.TYPE_COMMAND || tool.startsWith("terminal.") || tool.startsWith("python.") -> {
                if (tool == "python.run") {
                    ActionCategory("python", "Running Python", "Running Python ({n}×)", "Ran Python", "Ran Python ({n}×)")
                } else {
                    ActionCategory("cmd", "Running command", "Running {n} commands", "Ran command", "Ran {n} commands")
                }
            }
            step.type == AgentStepRecord.TYPE_BUILD_TEST ->
                ActionCategory("build", "Building", "Running {n} checks", "Built", "Ran {n} checks")
            step.type == AgentStepRecord.TYPE_MEMORY -> {
                if ("recall" in label || "search" in label) {
                    ActionCategory("mem_read", "Recalling memory", "Recalling memories", "Recalled memory", "Recalled {n} memories")
                } else {
                    ActionCategory("mem_write", "Updating memory", "Updating memories", "Updated memory", "Updated {n} memories")
                }
            }
            step.type == AgentStepRecord.TYPE_CONTEXT_COMPACTION ->
                ActionCategory("compaction", "Compacting context", "Compacting context", "Compacted context", "Compacted context")
            step.type == AgentStepRecord.TYPE_CONVERSATION_SEARCH ->
                ActionCategory("chat_search", "Searching chats", "Searching chats", "Searched chats", "Searched chats")
            step.type == AgentStepRecord.TYPE_HISTORICAL_RETRIEVAL ->
                ActionCategory("history", "Retrieving history", "Retrieving history", "Retrieved history", "Retrieved history")
            step.type == AgentStepRecord.TYPE_CONTEXT_RECONSTRUCTION ->
                ActionCategory("context", "Reconstructing context", "Reconstructing context", "Constructed context", "Constructed context")
            step.type == AgentStepRecord.TYPE_GITHUB ->
                ActionCategory("github", "Checking GitHub", "Checking GitHub ({n}×)", "Used GitHub", "Used GitHub ({n}×)")
            step.type == AgentStepRecord.TYPE_TOOL_SEARCH || tool == ToolDiscoveryEngine.TOOL_SEARCH_ID ->
                ActionCategory("tool_search", "Finding tools", "Finding tools ({n}×)", "Found tools", "Found tools ({n}×)")
            step.type == AgentStepRecord.TYPE_PRESENT ||
                tool == com.neuron.ai.core.conversation.PresentationLayout.PRESENT_TOOL_ID ||
                tool in setOf("ui.rich_items", "ui.show_images", "ui.compare", "study.create_deck") -> when {
                "file" in label -> ActionCategory("present_file", "Presenting file", "Presenting {n} files", "Presented file", "Presented {n} files")
                "gallery" in label || "image" in label -> ActionCategory("present_gallery", "Presenting gallery", "Presenting galleries", "Presented gallery", "Presented galleries")
                "comparison" in label || "compar" in label -> ActionCategory("present_cmp", "Presenting comparison", "Presenting comparisons", "Presented comparison", "Presented comparisons")
                "app" in label || "html" in label -> ActionCategory("present_app", "Presenting app", "Presenting apps", "Presented app", "Presented apps")
                "flashcard" in label -> ActionCategory("present_study", "Presenting flashcards", "Presenting flashcards", "Presented flashcards", "Presented flashcards")
                else -> ActionCategory("present_card", "Presenting card", "Presenting {n} cards", "Presented card", "Presented {n} cards")
            }
            step.type == AgentStepRecord.TYPE_3D_STUDIO || tool.startsWith("studio3d.") -> when {
                tool == "studio3d.present" || "present" in label ->
                    ActionCategory("studio3d_present", "Presenting 3D card", "Presenting 3D card", "Presented 3D card", "Presented 3D card")
                "camera" in label ->
                    ActionCategory("studio3d_camera", "Controlling camera", "Adjusting camera ({n}×)", "Controlled camera", "Adjusted camera ({n}×)")
                "rig" in label ->
                    ActionCategory("studio3d_rig", "Rigging 3D model", "Rigging 3D model ({n}×)", "Rigged 3D model", "Rigged 3D model ({n}×)")
                "animat" in label ->
                    ActionCategory("studio3d_anim", "Animating 3D model", "Animating 3D scene ({n}×)", "Animated 3D model", "Animated 3D scene ({n}×)")
                "video" in label || tool == "studio3d.render_video" ->
                    ActionCategory("studio3d_video", "Rendering 3D video", "Rendering 3D videos", "Rendered 3D video", "Rendered 3D videos")
                "inspect" in label || "path-trac" in label || tool == "studio3d.inspect" ->
                    ActionCategory("studio3d_inspect", "Inspecting 3D render", "Inspecting 3D ({n}×)", "Inspected 3D render", "Inspected 3D ({n}×)")
                "edit" in label || "undo" in label ->
                    ActionCategory("studio3d_edit", "Editing 3D model", "Editing 3D model ({n}×)", "Edited 3D model", "Edited 3D model ({n}×)")
                "build" in label ->
                    ActionCategory("studio3d_build", "Building 3D model", "Building 3D model ({n}×)", "Built 3D model", "Built 3D model ({n}×)")
                "water" in label || "configur" in label ->
                    ActionCategory("studio3d_env", "Configuring 3D scene", "Configuring 3D scene ({n}×)", "Configured 3D scene", "Configured 3D scene ({n}×)")
                else ->
                    ActionCategory("studio3d", "Editing 3D scene", "Running {n} 3D steps", "Edited 3D scene", "Ran {n} 3D steps")
            }
            tool == "fs.listdir" || tool == "fs.list" ->
                ActionCategory("list", "Listing files", "Listing folders", "Listed folder", "Listed {n} folders")
            tool == "fs.search" || tool == "fs.glob" || tool == "fs.find" || tool == "fs.searchfiles" || tool == "code.grep" || tool == "code.glob" ->
                ActionCategory("find", "Finding files", "Finding files", "Found files", "Found files")
            else -> ActionCategory(
                key = "other_${step.type}",
                runningSingular = "Running tool",
                runningPlural = "Running {n} tools",
                doneSingular = "Ran tool",
                donePlural = "Ran {n} tools"
            )
        }
    }
}

/**
 * Adaptive display-frame pacer so large SSE bursts flow smoothly across frames
 * without stalling fast models or splitting UTF-16 surrogate pairs.
 */
object SmoothTextStreamPacer {
    fun nextRevealCount(current: Int, target: Int, text: CharSequence): Int {
        if (target <= current) return target.coerceAtLeast(0)
        val remaining = target - current
        val baseStep = when {
            remaining <= 12 -> minOf(remaining, 3)
            remaining <= 48 -> maxOf(3, remaining / 8)
            remaining <= 140 -> maxOf(6, remaining / 6)
            else -> maxOf(14, remaining / 5)
        }
        var next = (current + baseStep).coerceAtMost(target)
        // Prefer landing right after a space/newline when within 4 chars ahead on smaller queues
        if (remaining <= 64 && next < target) {
            val maxLookahead = (next + 4).coerceAtMost(target)
            for (i in next until maxLookahead) {
                if (text[i].isWhitespace()) {
                    next = i + 1
                    break
                }
            }
        }
        // Never bisect a UTF-16 surrogate pair
        if (next in 1 until target && Character.isHighSurrogate(text[next - 1])) {
            next = (next + 1).coerceAtMost(target)
        }
        return next
    }
}

/**
 * Splits a streaming Markdown document at the last blank-line paragraph boundary
 * outside open fenced code (` ``` ` / ` ~~~ `) or display math (`$$`) blocks.
 */
object MarkdownStreamSplitter {
    fun splitStablePrefix(markdown: String): Pair<String, String> {
        if (markdown.length < 160) return "" to markdown
        var inFenceChar: Char? = null
        var inLatexBlock = false
        var lastSafeSplitOffset = -1

        var i = 0
        val n = markdown.length
        while (i < n) {
            val lineEnd = markdown.indexOf('\n', i).let { if (it < 0) n else it }
            var start = i
            while (start < lineEnd && markdown[start] <= ' ') start++
            var end = lineEnd
            while (end > start && markdown[end - 1] <= ' ') end--
            val trimmedLen = end - start

            if (inFenceChar != null) {
                if (trimmedLen >= 3) {
                    var allMatch = true
                    for (k in start until end) {
                        if (markdown[k] != inFenceChar) {
                            allMatch = false
                            break
                        }
                    }
                    if (allMatch) inFenceChar = null
                }
            } else if (inLatexBlock) {
                if (trimmedLen >= 2 && markdown[end - 2] == '$' && markdown[end - 1] == '$') {
                    inLatexBlock = false
                }
            } else {
                when {
                    trimmedLen >= 3 && markdown[start] == '`' && markdown[start + 1] == '`' && markdown[start + 2] == '`' ->
                        inFenceChar = '`'
                    trimmedLen >= 3 && markdown[start] == '~' && markdown[start + 1] == '~' && markdown[start + 2] == '~' ->
                        inFenceChar = '~'
                    trimmedLen == 2 && markdown[start] == '$' && markdown[start + 1] == '$' ->
                        inLatexBlock = true
                    trimmedLen > 2 && markdown[start] == '$' && markdown[start + 1] == '$' -> {
                        var hasClosing = false
                        for (k in (start + 2) until (end - 1)) {
                            if (markdown[k] == '$' && markdown[k + 1] == '$') {
                                hasClosing = true
                                break
                            }
                        }
                        if (!hasClosing) inLatexBlock = true
                    }
                    trimmedLen == 0 && lineEnd < n -> {
                        lastSafeSplitOffset = lineEnd + 1
                    }
                }
            }

            i = if (lineEnd < n) lineEnd + 1 else n
        }

        if (lastSafeSplitOffset <= 0 || lastSafeSplitOffset >= n) {
            return "" to markdown
        }
        return markdown.substring(0, lastSafeSplitOffset) to markdown.substring(lastSafeSplitOffset)
    }
}
