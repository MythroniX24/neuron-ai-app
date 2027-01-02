package com.neuron.ai.context.compression

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Bounded per-session LRU store for oversized tool results (inspired by Cline's
 * `ToolResultCache` `cline://cache/...` spillover paging).
 *
 * Giant outputs (`> 12 KB`) are spilled here under `neuron://cache/<conv>/<callId>`
 * so active turns see head+tail plus line counts and can page middle ranges
 * on demand using `fs.readfile(path="neuron://cache/...", start_line=..., end_line=...)`.
 */
class SpilloverResultStore(
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val ttlAccessSteps: Int = DEFAULT_TTL_STEPS,
    private val secretRedactor: (String) -> String = { it }
) {
    private data class Entry(
        val uri: String,
        val conversationId: String,
        val callId: String,
        val toolName: String,
        val lines: List<String>,
        val totalChars: Int,
        val byteSize: Long,
        var remainingTtl: Int,
        var lastTouchedEpochMs: Long
    )

    data class PageResult(
        val uri: String,
        val toolName: String,
        val startLine: Int,
        val endLine: Int,
        val totalLines: Int,
        val totalChars: Int,
        val content: String
    ) {
        fun render(): String = buildString {
            appendLine("[Cached $toolName output ($uri) · lines $startLine-$endLine of $totalLines · $totalChars chars total]")
            append(content)
            if (endLine < totalLines) {
                val nextStart = endLine + 1
                val nextEnd = (nextStart + DEFAULT_PAGE_LINES - 1).coerceAtMost(totalLines)
                append("\n\n[… ${totalLines - endLine} lines remaining. Call fs.readfile(path=\"$uri\", start_line=$nextStart, end_line=$nextEnd) to continue.]")
            }
        }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var totalBytesUsed: Long = 0L

    fun put(
        conversationId: String,
        callId: String,
        toolName: String,
        rawOutput: String
    ): String {
        val scrubbedOutput = secretRedactor(rawOutput)
        val uri = buildUri(conversationId, callId)
        val lines = scrubbedOutput.lines()
        val byteSize = scrubbedOutput.toByteArray(Charsets.UTF_8).size.toLong()
        synchronized(lock) {
            entries.remove(uri)?.let { totalBytesUsed = (totalBytesUsed - it.byteSize).coerceAtLeast(0L) }
            // Do not allow a single oversized blob to blow past the whole cache cap.
            if (byteSize > maxTotalBytes) {
                val capped = scrubbedOutput.take((maxTotalBytes / 2).toInt())
                val cappedLines = capped.lines()
                val cappedBytes = capped.toByteArray(Charsets.UTF_8).size.toLong()
                entries[uri] = Entry(
                    uri = uri,
                    conversationId = conversationId,
                    callId = callId,
                    toolName = toolName,
                    lines = cappedLines,
                    totalChars = capped.length,
                    byteSize = cappedBytes,
                    remainingTtl = ttlAccessSteps,
                    lastTouchedEpochMs = System.currentTimeMillis()
                )
                totalBytesUsed += cappedBytes
            } else {
                entries[uri] = Entry(
                    uri = uri,
                    conversationId = conversationId,
                    callId = callId,
                    toolName = toolName,
                    lines = lines,
                    totalChars = scrubbedOutput.length,
                    byteSize = byteSize,
                    remainingTtl = ttlAccessSteps,
                    lastTouchedEpochMs = System.currentTimeMillis()
                )
                totalBytesUsed += byteSize
            }
            evictToFitLocked()
        }
        return uri
    }

    fun readPage(
        uri: String,
        startLine: Int = 1,
        endLine: Int? = null
    ): PageResult? {
        val normalized = normalizeUri(uri) ?: return null
        synchronized(lock) {
            val entry = entries[normalized] ?: return null
            entry.remainingTtl = ttlAccessSteps
            entry.lastTouchedEpochMs = System.currentTimeMillis()
            val totalLines = entry.lines.size.coerceAtLeast(1)
            val safeStart = startLine.coerceIn(1, totalLines)
            val defaultEnd = (safeStart + DEFAULT_PAGE_LINES - 1).coerceAtMost(totalLines)
            val safeEnd = (endLine ?: defaultEnd).coerceIn(safeStart, totalLines)
            val slice = if (entry.lines.isEmpty()) {
                ""
            } else {
                entry.lines.subList(safeStart - 1, safeEnd).joinToString("\n")
            }
            return PageResult(
                uri = entry.uri,
                toolName = entry.toolName,
                startLine = safeStart,
                endLine = safeEnd,
                totalLines = entry.lines.size,
                totalChars = entry.totalChars,
                content = slice
            )
        }
    }

    fun onTurnCompleted(conversationId: String) {
        synchronized(lock) {
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val item = iter.next().value
                if (item.conversationId != conversationId) continue
                item.remainingTtl -= 1
                if (item.remainingTtl <= 0) {
                    totalBytesUsed = (totalBytesUsed - item.byteSize).coerceAtLeast(0L)
                    iter.remove()
                }
            }
        }
    }

    fun clearConversation(conversationId: String) {
        synchronized(lock) {
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val item = iter.next().value
                if (item.conversationId == conversationId) {
                    totalBytesUsed = (totalBytesUsed - item.byteSize).coerceAtLeast(0L)
                    iter.remove()
                }
            }
        }
    }

    fun stats(): Pair<Int, Long> = synchronized(lock) { entries.size to totalBytesUsed }

    private fun evictToFitLocked() {
        val iter = entries.entries.iterator()
        while (totalBytesUsed > maxTotalBytes && iter.hasNext()) {
            val oldest = iter.next().value
            totalBytesUsed = (totalBytesUsed - oldest.byteSize).coerceAtLeast(0L)
            iter.remove()
        }
    }

    companion object {
        const val URI_SCHEME_PREFIX = "neuron://cache/"
        const val DEFAULT_MAX_TOTAL_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_TTL_STEPS = 8
        const val DEFAULT_PAGE_LINES = 160

        fun isCacheUri(path: String?): Boolean =
            path?.trim()?.startsWith(URI_SCHEME_PREFIX, ignoreCase = true) == true

        fun buildUri(conversationId: String, callId: String): String {
            val conv = URLEncoder.encode(conversationId.ifBlank { "default" }, "UTF-8")
            val id = URLEncoder.encode(callId.ifBlank { "call" }, "UTF-8")
            return "$URI_SCHEME_PREFIX$conv/$id.txt"
        }

        private fun normalizeUri(uri: String): String? {
            val trimmed = uri.trim()
            if (!trimmed.startsWith(URI_SCHEME_PREFIX, ignoreCase = true)) return null
            val rest = trimmed.substring(URI_SCHEME_PREFIX.length)
            val parts = rest.split('/', limit = 2)
            if (parts.size != 2) return null
            val conv = runCatching { URLDecoder.decode(parts[0], "UTF-8") }.getOrDefault(parts[0])
            val idPart = parts[1].removeSuffix(".txt")
            val id = runCatching { URLDecoder.decode(idPart, "UTF-8") }.getOrDefault(idPart)
            return buildUri(conv, id)
        }
    }
}
