package com.neuron.ai.data.tool

/**
 * Multi-tier surgical file editor combining OpenCode `edit.ts` and Cline `editor.ts`:
 *
 * 1. Line-ending (CRLF vs LF) & BOM-safe view matching (edits match normalized LF
 *    text and write back preserving the file's dominant line ending).
 * 2. Automatic stripping of accidental `42: ` / `42| ` line-number prefixes copied
 *    from numbered reads.
 * 3. 4-tier match cascade:
 *    - Tier 1 (`EXACT`): byte-for-byte text match
 *    - Tier 2 (`UNICODE_NORMALIZED`): smart quotes, unicode dashes, NBSP/spaces
 *    - Tier 3 (`TRIM_END`): line-by-line trailing whitespace tolerance
 *    - Tier 4 (`FLEXIBLE_INDENT`): common-indentation-insensitive match that auto
 *      re-indents `newText` to match the file's real base indentation
 * 4. Smart `missHint` (OpenCode line-voting window finder): tells the AI if the
 *    change is already applied OR shows the closest numbered lines so the retry passes
 *    without re-reading the file.
 * 5. Line-range replacement (`startLine..endLine`), 1-based line insertion (`insertLine`),
 *    `replaceAll`, and atomic multi-edit sequences.
 */
object CodeEditEngine {

    enum class MatchTier {
        EXACT,
        UNICODE_NORMALIZED,
        TRIM_END,
        FLEXIBLE_INDENT,
        LINE_RANGE,
        INSERT_LINE
    }

    data class TextEditSpec(
        val oldText: String? = null,
        val newText: String,
        val replaceAll: Boolean = false,
        val startLine: Int? = null,
        val endLine: Int? = null,
        val insertLine: Int? = null
    )

    sealed class EditOutcome {
        data class Success(
            val updatedContent: String,
            val tier: MatchTier,
            val replacements: Int
        ) : EditOutcome()

        data class Failure(
            val message: String,
            val emittedMissHint: Boolean = false
        ) : EditOutcome()
    }

    private data class SpanMatch(
        val start: Int,
        val end: Int,
        val searchBaseIndent: Int = 0,
        val fileBaseIndent: Int = 0,
        val searchIndentStep: Int = 0,
        val fileIndentStep: Int = 0
    )

    fun applySingle(source: String, spec: TextEditSpec): EditOutcome {
        if (spec.insertLine != null) {
            return insertAtLine(source, spec.insertLine, spec.newText)
        }
        if (spec.startLine != null || spec.endLine != null) {
            return replaceLineRange(source, spec.startLine ?: 1, spec.endLine ?: spec.startLine ?: 1, spec.newText)
        }
        val oldRaw = spec.oldText
            ?: return EditOutcome.Failure("Provide oldText (or start_line/end_line or insert_line) to code.edit.")
        return replaceByText(source, oldRaw, spec.newText, spec.replaceAll)
    }

    fun applyBatch(source: String, specs: List<TextEditSpec>): EditOutcome {
        if (specs.isEmpty()) return EditOutcome.Failure("Empty edits list passed to code.edit.")
        var current = source
        var totalReplacements = 0
        var highestTier = MatchTier.EXACT
        for ((idx, spec) in specs.withIndex()) {
            when (val res = applySingle(current, spec)) {
                is EditOutcome.Failure -> {
                    return EditOutcome.Failure(
                        message = "Batch edit #${idx + 1} failed: ${res.message}",
                        emittedMissHint = res.emittedMissHint
                    )
                }
                is EditOutcome.Success -> {
                    current = res.updatedContent
                    totalReplacements += res.replacements
                    if (res.tier.ordinal > highestTier.ordinal) {
                        highestTier = res.tier
                    }
                }
            }
        }
        return EditOutcome.Success(
            updatedContent = current,
            tier = highestTier,
            replacements = totalReplacements
        )
    }

    fun replaceByText(
        source: String,
        oldRaw: String,
        newRaw: String,
        replaceAll: Boolean = false
    ): EditOutcome {
        if (oldRaw.isEmpty()) {
            return EditOutcome.Failure("oldText must not be empty. Use insert_line or fs.writefile for new files.")
        }
        if (oldRaw == newRaw) {
            return EditOutcome.Failure("No changes to apply: oldText and newText are identical.")
        }

        val eol = detectLineEnding(source)
        val view = source.replace("\r\n", "\n")
        val cleanedOld = stripLineNumberPrefixes(oldRaw.replace("\r\n", "\n"))
        val cleanedNew = stripLineNumberPrefixes(newRaw.replace("\r\n", "\n"))

        if (cleanedOld == cleanedNew) {
            return EditOutcome.Failure("No changes to apply: normalized oldText and newText are identical.")
        }

        // Exact CRLF-only change check
        if (oldRaw.replace("\r", "") == newRaw.replace("\r", "")) {
            val exactBytes = findExactOccurrences(source, oldRaw)
            if (exactBytes.isEmpty()) return EditOutcome.Failure("Exact line-ending target not found.")
            if (exactBytes.size > 1 && !replaceAll) {
                return EditOutcome.Failure("oldText matches ${exactBytes.size} places — add context or pass replaceAll=true.")
            }
            val selected = if (replaceAll) exactBytes else exactBytes.take(1)
            val updated = applySpans(source, selected) { newRaw }
            return EditOutcome.Success(updated, MatchTier.EXACT, selected.size)
        }

        // Tier 1: Exact LF match
        var tier = MatchTier.EXACT
        var matches = findExactOccurrences(view, cleanedOld)

        // Tier 2: Unicode quote / dash / NBSP normalization (preserves exact char count / offsets)
        if (matches.isEmpty()) {
            val normView = normalizeUnicodeChars(view)
            val normSearch = normalizeUnicodeChars(cleanedOld)
            val normMatches = findExactOccurrences(normView, normSearch)
            if (normMatches.isNotEmpty()) {
                tier = MatchTier.UNICODE_NORMALIZED
                matches = normMatches
            }
        }

        // Tier 3: Line-by-line trimEnd() match
        if (matches.isEmpty()) {
            val lineMatches = findTrimEndLineOccurrences(view, cleanedOld)
            if (lineMatches.isNotEmpty()) {
                tier = MatchTier.TRIM_END
                matches = lineMatches
            }
        }

        // Tier 4: Flexible indentation match (only when unique or replaceAll=true)
        if (matches.isEmpty()) {
            val indentMatches = findFlexibleIndentOccurrences(view, cleanedOld)
            if (indentMatches.isNotEmpty()) {
                tier = MatchTier.FLEXIBLE_INDENT
                matches = indentMatches
            }
        }

        if (matches.isEmpty()) {
            val hint = buildMissHint(view, cleanedOld, cleanedNew)
            return EditOutcome.Failure(
                message = buildString {
                    append("oldText not found — ensure surrounding context matches cleanly.")
                    if (!hint.isNullOrBlank()) {
                        append("\n\n").append(hint)
                    }
                },
                emittedMissHint = !hint.isNullOrBlank()
            )
        }

        if (matches.size > 1 && !replaceAll) {
            val matchedLines = matches.take(6).joinToString(", ") { m ->
                "L${lineNumberAt(view, m.start)}"
            }
            return EditOutcome.Failure(
                "oldText matches ${matches.size} places ($matchedLines). Add surrounding lines to disambiguate, or pass replaceAll=true."
            )
        }

        val selected = if (replaceAll) matches else matches.take(1)
        val updatedView = applySpans(view, selected) { span ->
            if (tier == MatchTier.FLEXIBLE_INDENT) {
                reindentBlock(cleanedNew, span)
            } else {
                cleanedNew
            }
        }
        val restoredEol = if (eol == "\r\n") updatedView.replace("\n", "\r\n") else updatedView
        return EditOutcome.Success(restoredEol, tier, selected.size)
    }

    fun replaceLineRange(
        source: String,
        startLine: Int,
        endLine: Int,
        newRaw: String
    ): EditOutcome {
        val eol = detectLineEnding(source)
        val lines = source.replace("\r\n", "\n").split("\n").toMutableList()
        if (startLine < 1 || endLine < startLine || startLine > lines.size) {
            return EditOutcome.Failure(
                "Invalid line range $startLine..$endLine (file has ${lines.size} lines)."
            )
        }
        val safeEnd = endLine.coerceAtMost(lines.size)
        val replacementLines = stripLineNumberPrefixes(newRaw.replace("\r\n", "\n")).split("\n")
        val updatedLines = buildList {
            addAll(lines.subList(0, startLine - 1))
            addAll(replacementLines)
            addAll(lines.subList(safeEnd, lines.size))
        }
        val joined = updatedLines.joinToString(eol)
        return EditOutcome.Success(joined, MatchTier.LINE_RANGE, 1)
    }

    fun insertAtLine(
        source: String,
        insertLineOneBased: Int,
        newRaw: String
    ): EditOutcome {
        val eol = detectLineEnding(source)
        val view = source.replace("\r\n", "\n")
        val lines = if (view.isEmpty()) mutableListOf() else view.split("\n").toMutableList()
        val maxBoundary = lines.size + 1
        if (insertLineOneBased < 1 || insertLineOneBased > maxBoundary) {
            return EditOutcome.Failure(
                "Invalid insert_line $insertLineOneBased: must be in 1..$maxBoundary ($maxBoundary appends at EOF)."
            )
        }
        val insertionLines = stripLineNumberPrefixes(newRaw.replace("\r\n", "\n")).split("\n")
        lines.addAll(insertLineOneBased - 1, insertionLines)
        return EditOutcome.Success(lines.joinToString(eol), MatchTier.INSERT_LINE, 1)
    }

    private fun detectLineEnding(text: String): String {
        val crlf = "\r\n"
        if (!text.contains(crlf)) return "\n"
        val crlfCount = text.windowed(2).count { it == crlf }
        val lfCount = text.count { it == '\n' } - crlfCount
        return if (crlfCount > lfCount) crlf else "\n"
    }

    internal fun stripLineNumberPrefixes(block: String): String {
        val lines = block.split("\n")
        if (lines.size < 2) return block
        val numberedPrefix = Regex("""^\s{0,4}\d{1,5}(?:: |\t|\| )""")
        val nonEmpty = lines.filter { it.isNotBlank() }
        if (nonEmpty.isEmpty()) return block
        // Only strip when >= 75% of non-empty lines actually carry line-number prefixes (avoid touching real prose/YAML!)
        val hits = nonEmpty.count { numberedPrefix.containsMatchIn(it) }
        if (hits * 4 < nonEmpty.size * 3) return block
        return lines.joinToString("\n") { line ->
            if (line.isBlank()) line else line.replaceFirst(numberedPrefix, "")
        }
    }

    internal fun normalizeUnicodeChars(value: String): String {
        val sb = StringBuilder(value.length)
        for (c in value) {
            sb.append(
                when (c) {
                    '\u2018', '\u2019', '\u201A', '\u201B' -> '\''
                    '\u201C', '\u201D', '\u201E', '\u201F' -> '"'
                    '\u2010', '\u2011', '\u2012', '\u2013', '\u2014', '\u2015', '\u2212' -> '-'
                    '\u00A0', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006',
                    '\u2007', '\u2008', '\u2009', '\u200A', '\u202F', '\u205F', '\u3000' -> ' '
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    private fun findExactOccurrences(haystack: String, needle: String): List<SpanMatch> {
        val out = mutableListOf<SpanMatch>()
        var idx = haystack.indexOf(needle)
        while (idx >= 0) {
            out += SpanMatch(idx, idx + needle.length)
            idx = haystack.indexOf(needle, idx + needle.length)
        }
        return out
    }

    private fun indexLinesWithOffsets(view: String): List<Triple<Int, Int, String>> {
        // Triple(lineStartCharOffset, lineContentEndCharOffset, lineText)
        val out = mutableListOf<Triple<Int, Int, String>>()
        var start = 0
        var i = 0
        while (i <= view.length) {
            if (i == view.length || view[i] == '\n') {
                out += Triple(start, i, view.substring(start, i))
                start = i + 1
            }
            i++
        }
        return out
    }

    private fun findTrimEndLineOccurrences(view: String, search: String): List<SpanMatch> {
        val trailingNl = search.endsWith("\n")
        val rawExpected = search.split("\n")
        val expected = if (trailingNl && rawExpected.isNotEmpty()) rawExpected.dropLast(1) else rawExpected
        if (expected.isEmpty()) return emptyList()

        val lines = indexLinesWithOffsets(view)
        if (lines.size < expected.size) return emptyList()

        val results = mutableListOf<SpanMatch>()
        var i = 0
        while (i <= lines.size - expected.size) {
            var matched = true
            for (k in expected.indices) {
                val a = normalizeUnicodeChars(lines[i + k].third.trimEnd())
                val b = normalizeUnicodeChars(expected[k].trimEnd())
                if (a != b) {
                    matched = false
                    break
                }
            }
            if (matched) {
                val startOff = lines[i].first
                val lastLine = lines[i + expected.size - 1]
                val endOff = if (trailingNl && lastLine.second < view.length) lastLine.second + 1 else lastLine.second
                results += SpanMatch(startOff, endOff)
                i += expected.size
            } else {
                i++
            }
        }
        return results
    }

    private fun findFlexibleIndentOccurrences(view: String, search: String): List<SpanMatch> {
        val trailingNl = search.endsWith("\n")
        val rawExpected = search.split("\n")
        val expected = if (trailingNl && rawExpected.isNotEmpty()) rawExpected.dropLast(1) else rawExpected
        val nonBlankExpected = expected.filter { it.isNotBlank() }
        if (nonBlankExpected.isEmpty()) return emptyList()

        val searchMinIndent = nonBlankExpected.minOf { leadingSpaces(it) }
        val searchStep = indentStep(nonBlankExpected, searchMinIndent)
        val lines = indexLinesWithOffsets(view)
        if (lines.size < expected.size) return emptyList()

        // Pass 1: Uniform indentation shift (preserves relative inner nesting exactly)
        val uniformMatches = mutableListOf<SpanMatch>()
        var i = 0
        while (i <= lines.size - expected.size) {
            val candidateSlice = lines.subList(i, i + expected.size)
            val nonBlankActual = candidateSlice.map { it.third }.filter { it.isNotBlank() }
            val fileMinIndent = nonBlankActual.minOfOrNull { leadingSpaces(it) } ?: 0

            var matched = true
            for (k in expected.indices) {
                val actualLine = candidateSlice[k].third
                val expLine = expected[k]
                if (actualLine.isBlank() && expLine.isBlank()) continue
                val actualCore = normalizeUnicodeChars(actualLine.drop(fileMinIndent).trimEnd())
                val expCore = normalizeUnicodeChars(expLine.drop(searchMinIndent).trimEnd())
                if (actualCore != expCore) {
                    matched = false
                    break
                }
            }
            if (matched) {
                val startOff = lines[i].first
                val lastLine = candidateSlice.last()
                val endOff = if (trailingNl && lastLine.second < view.length) lastLine.second + 1 else lastLine.second
                uniformMatches += SpanMatch(
                    start = startOff,
                    end = endOff,
                    searchBaseIndent = searchMinIndent,
                    fileBaseIndent = fileMinIndent
                )
                i += expected.size
            } else {
                i++
            }
        }
        if (uniformMatches.isNotEmpty()) return uniformMatches

        // Pass 2: Scaled indent match (handles 2-space LLM snippets vs 4-space files) only when unique & multi-line
        if (nonBlankExpected.size < 2) return emptyList()
        val trimmedMatches = mutableListOf<SpanMatch>()
        var j = 0
        while (j <= lines.size - expected.size) {
            val candidateSlice = lines.subList(j, j + expected.size)
            var matched = true
            for (k in expected.indices) {
                val actualTrim = normalizeUnicodeChars(candidateSlice[k].third.trim())
                val expTrim = normalizeUnicodeChars(expected[k].trim())
                if (actualTrim != expTrim) {
                    matched = false
                    break
                }
            }
            if (matched) {
                val nonBlankActual = candidateSlice.map { it.third }.filter { it.isNotBlank() }
                val fileMinIndent = nonBlankActual.minOfOrNull { leadingSpaces(it) } ?: 0
                val fileStep = indentStep(nonBlankActual, fileMinIndent)
                val startOff = lines[j].first
                val lastLine = candidateSlice.last()
                val endOff = if (trailingNl && lastLine.second < view.length) lastLine.second + 1 else lastLine.second
                trimmedMatches += SpanMatch(
                    start = startOff,
                    end = endOff,
                    searchBaseIndent = searchMinIndent,
                    fileBaseIndent = fileMinIndent,
                    searchIndentStep = searchStep,
                    fileIndentStep = fileStep
                )
                j += expected.size
            } else {
                j++
            }
        }
        return if (trimmedMatches.size == 1) trimmedMatches else emptyList()
    }

    private fun indentStep(nonBlankLines: List<String>, baseIndent: Int): Int =
        nonBlankLines
            .map { (leadingSpaces(it) - baseIndent).coerceAtLeast(0) }
            .filter { it > 0 }
            .minOrNull() ?: 0

    private fun leadingSpaces(line: String): Int {
        var count = 0
        while (count < line.length && (line[count] == ' ' || line[count] == '\t')) count++
        return count
    }

    private fun reindentBlock(block: String, span: SpanMatch): String {
        val blockLines = block.split("\n")
        val nonBlank = blockLines.filter { it.isNotBlank() }
        val newBase = nonBlank.minOfOrNull { leadingSpaces(it) } ?: span.searchBaseIndent
        val newStep = indentStep(nonBlank, newBase).takeIf { it > 0 } ?: span.searchIndentStep
        val shouldScale = span.fileIndentStep > 0 && newStep > 0 && span.fileIndentStep != newStep
        val delta = span.fileBaseIndent - newBase
        if (delta == 0 && !shouldScale) return block

        return blockLines.joinToString("\n") { line ->
            if (line.isBlank()) {
                line
            } else {
                val origIndent = leadingSpaces(line)
                val rel = (origIndent - newBase).coerceAtLeast(0)
                val targetIndent = if (shouldScale) {
                    (span.fileBaseIndent + (rel * span.fileIndentStep) / newStep).coerceAtLeast(0)
                } else {
                    (origIndent + delta).coerceAtLeast(0)
                }
                " ".repeat(targetIndent) + line.drop(origIndent)
            }
        }
    }

    private fun applySpans(
        text: String,
        spans: List<SpanMatch>,
        replacementFor: (SpanMatch) -> String
    ): String {
        val sb = StringBuilder(text.length)
        var cursor = 0
        for (span in spans) {
            sb.append(text, cursor, span.start)
            sb.append(replacementFor(span))
            cursor = span.end
        }
        sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private fun lineNumberAt(view: String, charOffset: Int): Int {
        var line = 1
        val limit = charOffset.coerceAtMost(view.length)
        for (i in 0 until limit) {
            if (view[i] == '\n') line++
        }
        return line
    }

    /**
     * OpenCode-style `missHint`: detects already-applied replacements OR finds the closest
     * line-voted region in [view] and returns numbered preview lines for immediate self-recovery.
     */
    internal fun buildMissHint(view: String, oldBlock: String, newBlock: String): String? {
        val normView = normalizeUnicodeChars(view)
        val normNew = normalizeUnicodeChars(newBlock.trim())
        if (normNew.length >= 16 && normView.contains(normNew)) {
            return "Hint: newText is already present in the file — this edit may already be applied."
        }
        fun key(line: String): String = normalizeUnicodeChars(line).replace(Regex("\\s+"), " ").trim()
        fun distinct(line: String): Boolean = line.any { it.isLetterOrDigit() }

        val fileLines = view.split("\n")
        val searchLines = oldBlock.split("\n")
        val positionsByKey = HashMap<String, MutableList<Int>>()
        fileLines.forEachIndexed { idx, line ->
            val k = key(line)
            if (distinct(k)) {
                positionsByKey.getOrPut(k) { mutableListOf() }.add(idx)
            }
        }

        val votes = HashMap<Int, Int>()
        var wanted = 0
        searchLines.forEachIndexed { offset, line ->
            val k = key(line)
            if (distinct(k)) {
                wanted++
                positionsByKey[k]?.forEach { fileIdx ->
                    val startCandidate = fileIdx - offset
                    votes[startCandidate] = (votes[startCandidate] ?: 0) + 1
                }
            }
        }
        val best = votes.maxByOrNull { it.value }
        val exactRange: IntRange? = if (wanted > 0 && best != null && best.value * 2 >= wanted) {
            val from = best.key.coerceIn(0, (fileLines.size - 1).coerceAtLeast(0))
            val to = (from + searchLines.size.coerceAtLeast(6)).coerceAtMost(fileLines.size).coerceAtMost(from + 14)
            from until to
        } else {
            findFuzzyTokenWindow(fileLines, searchLines)
        }
        if (exactRange == null || exactRange.isEmpty()) return null

        return buildString {
            appendLine("Closest matching lines in file:")
            for (idx in exactRange) {
                val content = fileLines[idx].let { if (it.length > 180) it.take(180) + "…" else it }
                appendLine("${idx + 1}: $content")
            }
        }.trimEnd()
    }

    private fun findFuzzyTokenWindow(fileLines: List<String>, searchLines: List<String>): IntRange? {
        val tokenRegex = Regex("""[A-Za-z0-9_]{2,}""")
        val queryTokens = searchLines
            .flatMap { line -> tokenRegex.findAll(line).map { it.value.lowercase() }.toList() }
            .toSet()
        if (queryTokens.size < 2) return null

        val windowSize = searchLines.size.coerceIn(1, 12)
        val effectiveCount = if (fileLines.size > 1 && fileLines.last().isEmpty()) fileLines.size - 1 else fileLines.size
        if (effectiveCount == 0) return null

        var bestStart = -1
        var bestShared = 0
        for (start in 0 until effectiveCount) {
            val end = (start + windowSize).coerceAtMost(effectiveCount)
            var shared = 0
            val windowText = (start until end).joinToString(" ") { fileLines[it] }.lowercase()
            for (tok in queryTokens) {
                if (tok in windowText) shared++
            }
            if (shared > bestShared) {
                bestShared = shared
                bestStart = start
            }
        }
        if (bestStart == -1 || bestShared < 2 || bestShared * 3 < queryTokens.size) return null

        val contextFrom = (bestStart - 1).coerceAtLeast(0)
        val contextTo = (bestStart + windowSize.coerceAtLeast(4)).coerceAtMost(effectiveCount).coerceAtMost(contextFrom + 12)
        return contextFrom until contextTo
    }
}
