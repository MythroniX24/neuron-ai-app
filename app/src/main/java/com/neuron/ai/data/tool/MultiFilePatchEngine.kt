package com.neuron.ai.data.tool

/**
 * OpenCode-grade multi-file, multi-hunk patch engine (`*** Begin Patch ... *** End Patch`)
 * plus standard unified diff (`--- a/path`, `+++ b/path`, `@@ ... @@`) support.
 *
 * Uses a 4-tier fuzzy hunk seeker (`exact` -> `trimEnd` -> `trim` -> `unicodeNormalize`)
 * so small indentation/whitespace/CRLF differences never break multi-file edits.
 */
object MultiFilePatchEngine {

    sealed class FileOperation {
        abstract val path: String

        data class AddFile(
            override val path: String,
            val content: String
        ) : FileOperation()

        data class DeleteFile(
            override val path: String
        ) : FileOperation()

        data class UpdateFile(
            override val path: String,
            val moveToPath: String? = null,
            val chunks: List<HunkChunk>
        ) : FileOperation()
    }

    data class HunkChunk(
        val oldLines: List<String>,
        val newLines: List<String>,
        val changeContext: String? = null,
        val hintStartLine: Int? = null,
        val endOfFile: Boolean = false
    )

    sealed class ParseResult {
        data class Success(val ops: List<FileOperation>) : ParseResult()
        data class Error(val message: String) : ParseResult()
    }

    fun looksLikeMultiFilePatch(raw: String): Boolean {
        val t = raw.trim()
        return t.contains("*** Begin Patch") ||
            (t.contains("--- ") && t.contains("+++ ") && t.contains("@@"))
    }

    fun parse(rawInput: String): ParseResult {
        val text = stripHeredoc(rawInput.trim())
        if (text.contains("*** Begin Patch")) {
            return parseOpenCodePatch(text)
        }
        if (text.contains("--- ") && text.contains("+++ ") && text.contains("@@")) {
            return parseUnifiedDiff(text)
        }
        return ParseResult.Error("Unsupported patch format: expected '*** Begin Patch' or unified '--- / +++ / @@' diff.")
    }

    /**
     * Applies [chunks] onto [originalContent] cleanly while preserving dominant EOL.
     */
    fun applyUpdateChunks(
        path: String,
        originalContent: String,
        chunks: List<HunkChunk>
    ): Result<String> {
        if (chunks.isEmpty()) {
            return Result.failure(IllegalArgumentException("No hunks found for '$path'."))
        }
        val useCrlf = originalContent.contains("\r\n") &&
            originalContent.windowed(2).count { it == "\r\n" } * 2 >= originalContent.count { it == '\n' }
        val lines = originalContent.replace("\r\n", "\n").split("\n").toMutableList()
        val hadTrailingEmpty = lines.isNotEmpty() && lines.last() == ""
        if (hadTrailingEmpty) lines.removeAt(lines.lastIndex)

        var cursor = 0
        val planned = mutableListOf<Triple<Int, Int, List<String>>>()
        for (chunk in chunks) {
            if (!chunk.changeContext.isNullOrBlank()) {
                val ctxIdx = seek(lines, listOf(chunk.changeContext), cursor, eof = false)
                if (ctxIdx != -1) {
                    cursor = ctxIdx + 1
                }
            } else if (chunk.hintStartLine != null && chunk.hintStartLine > 0) {
                cursor = (chunk.hintStartLine - 4).coerceIn(0, lines.size)
            }

            if (chunk.oldLines.isEmpty()) {
                planned += Triple(lines.size, 0, chunk.newLines)
                continue
            }

            var oldLines = chunk.oldLines
            var newLines = chunk.newLines
            var found = seek(lines, oldLines, cursor, eof = chunk.endOfFile)
            // Retry from top if hintStartLine was slightly stale
            if (found == -1 && cursor > 0) {
                found = seek(lines, oldLines, 0, eof = chunk.endOfFile)
            }
            if (found == -1 && oldLines.lastOrNull() == "") {
                oldLines = oldLines.dropLast(1)
                if (newLines.lastOrNull() == "") newLines = newLines.dropLast(1)
                found = seek(lines, oldLines, 0, eof = chunk.endOfFile)
            }
            if (found == -1) {
                val preview = oldLines.take(6).joinToString("\n")
                return Result.failure(
                    IllegalStateException("Patch hunk failed in '$path' — could not locate:\n$preview")
                )
            }
            planned += Triple(found, oldLines.size, newLines)
            cursor = found + oldLines.size
        }

        // Apply bottom-up so earlier line indices stay valid
        for ((start, removeCount, insertLines) in planned.sortedByDescending { it.first }) {
            repeat(removeCount) {
                if (start < lines.size) lines.removeAt(start)
            }
            lines.addAll(start.coerceAtMost(lines.size), insertLines)
        }

        if (hadTrailingEmpty) lines += ""
        val eol = if (useCrlf) "\r\n" else "\n"
        return Result.success(lines.joinToString(eol))
    }

    private fun parseOpenCodePatch(text: String): ParseResult {
        val lines = text.replace("\r\n", "\n").split("\n")
        val beginIdx = lines.indexOfFirst { it.trim() == "*** Begin Patch" }
        val endIdx = lines.indexOfLast { it.trim() == "*** End Patch" }
        if (beginIdx == -1 || endIdx <= beginIdx) {
            return ParseResult.Error("Patch must start with '*** Begin Patch' and end with '*** End Patch'.")
        }

        val ops = mutableListOf<FileOperation>()
        var i = beginIdx + 1
        while (i < endIdx) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty()) {
                i++; continue
            }
            when {
                trimmed.startsWith("*** Add File: ") -> {
                    val path = trimmed.removePrefix("*** Add File: ").trim()
                    if (path.isBlank()) return ParseResult.Error("Empty path in '*** Add File:' at line ${i + 1}")
                    i++
                    val contentLines = mutableListOf<String>()
                    while (i < endIdx && !isOpenCodeBoundary(lines[i].trim())) {
                        val rawLine = lines[i]
                        if (!rawLine.startsWith("+")) {
                            return ParseResult.Error("Add File line ${i + 1} for '$path' must start with '+'")
                        }
                        contentLines += rawLine.drop(1)
                        i++
                    }
                    ops += FileOperation.AddFile(path, contentLines.joinToString("\n"))
                }
                trimmed.startsWith("*** Delete File: ") -> {
                    val path = trimmed.removePrefix("*** Delete File: ").trim()
                    if (path.isBlank()) return ParseResult.Error("Empty path in '*** Delete File:' at line ${i + 1}")
                    ops += FileOperation.DeleteFile(path)
                    i++
                }
                trimmed.startsWith("*** Update File: ") -> {
                    val path = trimmed.removePrefix("*** Update File: ").trim()
                    if (path.isBlank()) return ParseResult.Error("Empty path in '*** Update File:' at line ${i + 1}")
                    i++
                    var moveTo: String? = null
                    if (i < endIdx && lines[i].trim().startsWith("*** Move to: ")) {
                        moveTo = lines[i].trim().removePrefix("*** Move to: ").trim().takeIf { it.isNotBlank() }
                        i++
                    }
                    val chunks = mutableListOf<HunkChunk>()
                    var curOld = mutableListOf<String>()
                    var curNew = mutableListOf<String>()
                    var curCtx: String? = null
                    var hasActiveChunk = false

                    fun flushChunk(eof: Boolean = false) {
                        if (hasActiveChunk && (curOld.isNotEmpty() || curNew.isNotEmpty())) {
                            chunks += HunkChunk(curOld.toList(), curNew.toList(), curCtx, endOfFile = eof)
                            curOld = mutableListOf()
                            curNew = mutableListOf()
                            curCtx = null
                            hasActiveChunk = false
                        }
                    }

                    while (i < endIdx && !isOpenCodeBoundary(lines[i].trim())) {
                        val raw = lines[i]
                        val lineTrim = raw.trimEnd()
                        when {
                            lineTrim == "*** End of File" -> {
                                flushChunk(eof = true)
                                i++
                            }
                            lineTrim == "@@" || lineTrim.startsWith("@@ ") -> {
                                flushChunk()
                                curCtx = if (lineTrim == "@@") null else lineTrim.removePrefix("@@ ").trim()
                                hasActiveChunk = true
                                i++
                            }
                            raw.isEmpty() -> {
                                hasActiveChunk = true
                                curOld += ""
                                curNew += ""
                                i++
                            }
                            raw.startsWith(" ") -> {
                                hasActiveChunk = true
                                val s = raw.drop(1)
                                curOld += s
                                curNew += s
                                i++
                            }
                            raw.startsWith("-") -> {
                                hasActiveChunk = true
                                curOld += raw.drop(1)
                                i++
                            }
                            raw.startsWith("+") -> {
                                hasActiveChunk = true
                                curNew += raw.drop(1)
                                i++
                            }
                            else -> {
                                return ParseResult.Error("Invalid line inside Update File '$path' at line ${i + 1}: '$raw'")
                            }
                        }
                    }
                    flushChunk()
                    if (chunks.isEmpty()) {
                        return ParseResult.Error("Update File '$path' contains no hunks.")
                    }
                    ops += FileOperation.UpdateFile(path, moveTo, chunks)
                }
                else -> {
                    return ParseResult.Error("Unexpected patch directive at line ${i + 1}: '$trimmed'")
                }
            }
        }
        return if (ops.isEmpty()) ParseResult.Error("Patch is empty.") else ParseResult.Success(ops)
    }

    private fun parseUnifiedDiff(text: String): ParseResult {
        val lines = text.replace("\r\n", "\n").split("\n")
        val ops = mutableListOf<FileOperation>()
        var i = 0
        val hunkHeaderRegex = Regex("""^@@\s+-(\d+)(?:,\d+)?\s+\+(\d+)(?:,\d+)?\s+@@(?:\s+(.*))?$""")

        while (i < lines.size) {
            val l = lines[i]
            if (!l.startsWith("--- ")) {
                i++; continue
            }
            val oldPathRaw = l.removePrefix("--- ").trim().substringBefore('\t')
            if (i + 1 >= lines.size || !lines[i + 1].startsWith("+++ ")) {
                i++; continue
            }
            val newPathRaw = lines[i + 1].removePrefix("+++ ").trim().substringBefore('\t')
            i += 2

            val cleanOld = cleanGitPrefix(oldPathRaw)
            val cleanNew = cleanGitPrefix(newPathRaw)
            val isAdd = oldPathRaw == "/dev/null"
            val isDelete = newPathRaw == "/dev/null"

            val chunks = mutableListOf<HunkChunk>()
            val addedLinesForNewFile = mutableListOf<String>()

            while (i < lines.size && !lines[i].startsWith("--- ") && !lines[i].startsWith("diff --git ")) {
                val m = hunkHeaderRegex.find(lines[i])
                if (m != null) {
                    val hintStart = m.groupValues[1].toIntOrNull()
                    val ctx = m.groupValues.getOrNull(3)?.trim()?.takeIf { it.isNotBlank() }
                    i++
                    val oldH = mutableListOf<String>()
                    val newH = mutableListOf<String>()
                    while (i < lines.size) {
                        val hl = lines[i]
                        if (hl.startsWith("@@") || hl.startsWith("--- ") || hl.startsWith("diff --git ")) break
                        when {
                            hl.startsWith("\\ No newline") -> i++
                            hl.startsWith(" ") -> {
                                val s = hl.drop(1)
                                oldH += s
                                newH += s
                                i++
                            }
                            hl.startsWith("-") -> {
                                oldH += hl.drop(1)
                                i++
                            }
                            hl.startsWith("+") -> {
                                val s = hl.drop(1)
                                newH += s
                                if (isAdd) addedLinesForNewFile += s
                                i++
                            }
                            hl.isEmpty() -> {
                                oldH += ""
                                newH += ""
                                i++
                            }
                            else -> break
                        }
                    }
                    chunks += HunkChunk(oldH, newH, ctx, hintStartLine = hintStart)
                } else {
                    i++
                }
            }

            when {
                isAdd && cleanNew.isNotBlank() -> ops += FileOperation.AddFile(cleanNew, addedLinesForNewFile.joinToString("\n"))
                isDelete && cleanOld.isNotBlank() -> ops += FileOperation.DeleteFile(cleanOld)
                chunks.isNotEmpty() && cleanNew.isNotBlank() -> ops += FileOperation.UpdateFile(cleanNew, null, chunks)
            }
        }
        return if (ops.isEmpty()) ParseResult.Error("No valid unified diff hunks found.") else ParseResult.Success(ops)
    }

    private fun cleanGitPrefix(raw: String): String =
        raw.removePrefix("a/").removePrefix("b/").trim()

    private fun isOpenCodeBoundary(trimmed: String): Boolean =
        trimmed == "*** End Patch" ||
            trimmed.startsWith("*** Add File: ") ||
            trimmed.startsWith("*** Delete File: ") ||
            trimmed.startsWith("*** Update File: ")

    private fun stripHeredoc(input: String): String {
        val m = Regex("""^(?:cat\s+)?<<(['"]?)(\w+)\1\s*\n([\s\S]*?)\n\2\s*$""").find(input)
        return m?.groupValues?.get(3) ?: input
    }

    private fun seek(lines: List<String>, pattern: List<String>, start: Int, eof: Boolean): Int {
        if (pattern.isEmpty()) return -1
        val comparators: List<(String, String) -> Boolean> = listOf(
            { a, b -> a == b },
            { a, b -> a.trimEnd() == b.trimEnd() },
            { a, b -> a.trim() == b.trim() },
            { a, b ->
                CodeEditEngine.normalizeUnicodeChars(a.trim()) ==
                    CodeEditEngine.normalizeUnicodeChars(b.trim())
            }
        )
        if (eof) {
            val offset = lines.size - pattern.size
            if (offset >= start) {
                for (cmp in comparators) {
                    if (matchesAt(lines, pattern, offset, cmp)) return offset
                }
            }
            return -1
        }
        for (cmp in comparators) {
            for (offset in start..(lines.size - pattern.size)) {
                if (matchesAt(lines, pattern, offset, cmp)) return offset
            }
        }
        return -1
    }

    private fun matchesAt(
        lines: List<String>,
        pattern: List<String>,
        offset: Int,
        cmp: (String, String) -> Boolean
    ): Boolean {
        for (k in pattern.indices) {
            if (!cmp(lines[offset + k], pattern[k])) return false
        }
        return true
    }
}
