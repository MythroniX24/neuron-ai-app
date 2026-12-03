package com.neuron.ai.ui.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import java.io.File

/**
 * Pure JVM helper functions for Neuron's authentic Termux console:
 * - ANSI SGR escape color parser (`parseAnsiToAnnotatedString`)
 * - Termux path shortening (`formatTermuxPromptDir`)
 * - Interactive TAB autocomplete (`completeTerminalInput`)
 */
object TerminalConsoleHelper {

    private val ANSI_CSI_REGEX = Regex("""\u001B\[([0-9;?]*)([A-Za-z])""")
    private val ANSI_OSC_REGEX = Regex("""\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")
    private val ANSI_SINGLE_REGEX = Regex("""\u001B[@-Z\\-_]""")

    private val STANDARD_FG = mapOf(
        30 to Color(0xFF4D4D4D),
        31 to Color(0xFFEF5350),
        32 to Color(0xFF4ADE80),
        33 to Color(0xFFFACC15),
        34 to Color(0xFF60A5FA),
        35 to Color(0xFFC084FC),
        36 to Color(0xFF22D3EE),
        37 to Color(0xFFE5E7EB)
    )

    private val BRIGHT_FG = mapOf(
        90 to Color(0xFF9CA3AF),
        91 to Color(0xFFF87171),
        92 to Color(0xFF86EFAC),
        93 to Color(0xFFFDE047),
        94 to Color(0xFF93C5FD),
        95 to Color(0xFFD8B4FE),
        96 to Color(0xFF67E8F9),
        97 to Color(0xFFFFFFFF)
    )

    private val COMMON_COMMANDS = listOf(
        "apk", "apt", "bash", "cat", "cd", "chmod", "chown", "clear", "cp", "curl",
        "df", "du", "echo", "env", "exit", "find", "git", "grep", "head", "help",
        "id", "kill", "ls", "mkdir", "mv", "nano", "pip", "pkg", "ps", "pwd",
        "python", "python3", "rm", "rmdir", "sed", "sh", "tail", "tar", "termux-info",
        "touch", "uname", "unzip", "wget", "which", "whoami", "xargs"
    )

    /** Parses ANSI SGR codes (`\e[...m`) into styled Compose [AnnotatedString] while stripping control sequences cleanly. */
    fun parseAnsiToAnnotatedString(raw: String, defaultColor: Color): AnnotatedString {
        // Handle carriage return overwrites (progress bars like curl/apt) keeping final visual segment.
        val crNormalized = if ('\r' in raw) {
            raw.substringAfterLast('\r')
        } else {
            raw
        }
        val withoutOsc = ANSI_OSC_REGEX.replace(crNormalized, "")

        return buildAnnotatedString {
            var currentColor = defaultColor
            var bold = false
            var cursor = 0

            fun appendStyled(chunk: String) {
                if (chunk.isEmpty()) return
                val clean = ANSI_SINGLE_REGEX.replace(chunk, "")
                if (clean.isEmpty()) return
                withStyle(
                    SpanStyle(
                        color = currentColor,
                        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal
                    )
                ) {
                    append(clean)
                }
            }

            ANSI_CSI_REGEX.findAll(withoutOsc).forEach { match ->
                if (match.range.first > cursor) {
                    appendStyled(withoutOsc.substring(cursor, match.range.first))
                }
                val finalChar = match.groupValues[2]
                if (finalChar == "m") {
                    val paramsRaw = match.groupValues[1]
                    val codes = if (paramsRaw.isEmpty()) {
                        listOf(0)
                    } else {
                        paramsRaw.split(';').mapNotNull { it.toIntOrNull() }
                    }
                    var i = 0
                    while (i < codes.size) {
                        val code = codes[i]
                        when {
                            code == 0 -> {
                                currentColor = defaultColor
                                bold = false
                            }
                            code == 1 -> bold = true
                            code == 22 -> bold = false
                            code == 39 -> currentColor = defaultColor
                            code in 30..37 -> currentColor = STANDARD_FG[code] ?: defaultColor
                            code in 90..97 -> currentColor = BRIGHT_FG[code] ?: defaultColor
                            code == 38 && i + 2 < codes.size && codes[i + 1] == 5 -> {
                                currentColor = xterm256Color(codes[i + 2], defaultColor)
                                i += 2
                            }
                            code == 38 && i + 4 < codes.size && codes[i + 1] == 2 -> {
                                val r = codes[i + 2].coerceIn(0, 255)
                                val g = codes[i + 3].coerceIn(0, 255)
                                val b = codes[i + 4].coerceIn(0, 255)
                                currentColor = Color(r, g, b)
                                i += 4
                            }
                        }
                        i++
                    }
                }
                cursor = match.range.last + 1
            }

            if (cursor < withoutOsc.length) {
                appendStyled(withoutOsc.substring(cursor))
            }
        }
    }

    private fun xterm256Color(index: Int, fallback: Color): Color {
        val c = index.coerceIn(0, 255)
        if (c < 8) return STANDARD_FG[30 + c] ?: fallback
        if (c < 16) return BRIGHT_FG[90 + (c - 8)] ?: fallback
        if (c < 232) {
            val cube = c - 16
            val r = (cube / 36) * 51
            val g = ((cube % 36) / 6) * 51
            val b = (cube % 6) * 51
            return Color(r, g, b)
        }
        val gray = 8 + (c - 232) * 10
        return Color(gray, gray, gray)
    }

    /** Formats a Termux-style compact directory badge (`~`, `~/project`, or basename). */
    fun formatTermuxPromptDir(workingDir: File, homeDir: File?): String {
        val dirPath = workingDir.path.trimEnd('/')
        val homePath = homeDir?.path?.trimEnd('/')
        return when {
            homePath != null && dirPath == homePath -> "~"
            homePath != null && dirPath.startsWith("$homePath/") ->
                "~/" + dirPath.removePrefix("$homePath/")
            dirPath.isEmpty() -> "/"
            else -> workingDir.name.ifEmpty { "/" }
        }
    }

    data class CompletionResult(
        val text: String,
        val cursor: Int
    )

    /**
     * Completes command names (for first word) or file/directory names inside [workingDir].
     * Returns updated text + cursor, or null if nothing matched.
     */
    fun completeTerminalInput(
        input: String,
        cursorPos: Int,
        workingDir: File
    ): CompletionResult? {
        val safeCursor = cursorPos.coerceIn(0, input.length)
        val beforeCursor = input.substring(0, safeCursor)
        val afterCursor = input.substring(safeCursor)
        val tokenStart = beforeCursor.lastIndexOfAny(charArrayOf(' ', '\t')).let {
            if (it == -1) 0 else it + 1
        }
        val token = beforeCursor.substring(tokenStart)
        val isFirstToken = tokenStart == 0 && !token.contains('/')

        val candidates: List<String> = if (isFirstToken) {
            val fileMatches = listMatchingFiles(workingDir, token)
            val cmdMatches = COMMON_COMMANDS.filter { it.startsWith(token) }
            (cmdMatches + fileMatches).distinct().sorted()
        } else {
            val slashIdx = token.lastIndexOf('/')
            val (searchDir, namePrefix, pathPrefix) = if (slashIdx >= 0) {
                val relDir = token.substring(0, slashIdx + 1)
                val targetDir = if (relDir.startsWith("/")) File(relDir) else File(workingDir, relDir)
                Triple(targetDir, token.substring(slashIdx + 1), relDir)
            } else {
                Triple(workingDir, token, "")
            }
            listMatchingFiles(searchDir, namePrefix)
                .map { pathPrefix + it }
                .sorted()
        }

        if (candidates.isEmpty()) return null

        val completedToken = if (candidates.size == 1) {
            val single = candidates.first()
            if (single.endsWith("/")) single else "$single "
        } else {
            longestCommonPrefix(candidates)
        }
        if (completedToken.length <= token.length && candidates.size > 1) {
            return null
        }

        val replaced = beforeCursor.substring(0, tokenStart) + completedToken + afterCursor
        val newCursor = tokenStart + completedToken.length
        return CompletionResult(replaced, newCursor)
    }

    private fun listMatchingFiles(dir: File, prefix: String): List<String> {
        if (!dir.isDirectory) return emptyList()
        val entries = dir.listFiles() ?: return emptyList()
        return entries
            .filter { it.name.startsWith(prefix) }
            .map { if (it.isDirectory) "${it.name}/" else it.name }
    }

    private fun longestCommonPrefix(items: List<String>): String {
        if (items.isEmpty()) return ""
        var prefix = items.first()
        for (i in 1 until items.size) {
            val item = items[i]
            var len = minOf(prefix.length, item.length)
            while (len > 0 && !item.startsWith(prefix.substring(0, len))) {
                len--
            }
            prefix = prefix.substring(0, len)
            if (prefix.isEmpty()) break
        }
        return prefix
    }
}
