package com.neuron.ai.core.terminal

/**
 * Pure VT100/xterm-256color automation codec for AI interactive PTY/TUI control.
 * Encodes named keys, chords (Ctrl/Alt/Shift), application-mode cursor keys,
 * SGR mouse events, and formats structured 2D terminal screen snapshots + diffs.
 */
object TuiAutomationCodec {

    data class TuiScreenState(
        val sessionId: String,
        val title: String,
        val cols: Int,
        val rows: Int,
        val cursorRow: Int,
        val cursorCol: Int,
        val altBuffer: Boolean,
        val mouseTracking: Boolean,
        val cursorAppMode: Boolean = false,
        val keypadAppMode: Boolean = false,
        val running: Boolean,
        val exitCode: Int?,
        val screenLines: List<String>
    )

    private val functionKeyMap = mapOf(
        "F1" to "\u001BOP",
        "F2" to "\u001BOQ",
        "F3" to "\u001BOR",
        "F4" to "\u001BOS",
        "F5" to "\u001B[15~",
        "F6" to "\u001B[17~",
        "F7" to "\u001B[18~",
        "F8" to "\u001B[19~",
        "F9" to "\u001B[20~",
        "F10" to "\u001B[21~",
        "F11" to "\u001B[23~",
        "F12" to "\u001B[24~"
    )

    /**
     * Encodes a sequence of key tokens (e.g. `["DOWN", "ENTER", "CTRL+C", "hello"]`)
     * into raw terminal byte strings respecting DECCKM (`cursorAppMode`).
     */
    fun encodeKeys(
        keys: List<String>,
        cursorAppMode: Boolean = false,
        keypadAppMode: Boolean = false
    ): String {
        if (keys.isEmpty()) return ""
        val sb = StringBuilder()
        for (rawToken in keys) {
            sb.append(encodeSingleKey(rawToken, cursorAppMode, keypadAppMode))
        }
        return sb.toString()
    }

    fun encodeSingleKey(
        rawToken: String,
        cursorAppMode: Boolean = false,
        keypadAppMode: Boolean = false
    ): String {
        if (rawToken.isEmpty()) return ""
        if (rawToken.startsWith("TEXT:", ignoreCase = true)) {
            return rawToken.substring(5)
        }
        val upper = rawToken.trim().uppercase()

        functionKeyMap[upper]?.let { return it }

        // Shorthand caret notation like ^C, ^D, ^L, ^Z, ^[
        if (rawToken.length == 2 && rawToken[0] == '^') {
            return ctrlChar(rawToken[1]) ?: rawToken
        }

        // Modifier combinations: CTRL+X, ALT+X, SHIFT+X, CTRL-X, etc.
        val modMatch = Regex("""^(CTRL|CONTROL|ALT|META|SHIFT)[+\-_](.+)$""").matchEntire(upper)
        if (modMatch != null) {
            val mod = modMatch.groupValues[1]
            val target = modMatch.groupValues[2]
            val targetRaw = rawToken.trim().substringAfter(modMatch.groupValues[1]).drop(1)
            when (mod) {
                "CTRL", "CONTROL" -> {
                    when (target) {
                        "UP", "ARROW_UP" -> return "\u001B[1;5A"
                        "DOWN", "ARROW_DOWN" -> return "\u001B[1;5B"
                        "RIGHT", "ARROW_RIGHT" -> return "\u001B[1;5C"
                        "LEFT", "ARROW_LEFT" -> return "\u001B[1;5D"
                        "HOME" -> return "\u001B[1;5H"
                        "END" -> return "\u001B[1;5F"
                        "SPACE", "@" -> return "\u0000"
                        else -> if (target.length == 1) {
                            ctrlChar(target[0])?.let { return it }
                        }
                    }
                }
                "ALT", "META" -> {
                    when (target) {
                        "UP", "ARROW_UP" -> return "\u001B[1;3A"
                        "DOWN", "ARROW_DOWN" -> return "\u001B[1;3B"
                        "RIGHT", "ARROW_RIGHT" -> return "\u001B[1;3C"
                        "LEFT", "ARROW_LEFT" -> return "\u001B[1;3D"
                        "ENTER", "RETURN" -> return "\u001B\r"
                        "TAB" -> return "\u001B\t"
                        "BACKSPACE", "BS" -> return "\u001B\u007F"
                        else -> if (targetRaw.length == 1) return "\u001B$targetRaw"
                    }
                }
                "SHIFT" -> {
                    when (target) {
                        "TAB" -> return "\u001B[Z"
                        "UP", "ARROW_UP" -> return "\u001B[1;2A"
                        "DOWN", "ARROW_DOWN" -> return "\u001B[1;2B"
                        "RIGHT", "ARROW_RIGHT" -> return "\u001B[1;2C"
                        "LEFT", "ARROW_LEFT" -> return "\u001B[1;2D"
                    }
                }
            }
        }

        return when (upper) {
            "ENTER", "RETURN", "CR" -> "\r"
            "LF", "NEWLINE" -> "\n"
            "TAB" -> "\t"
            "BTAB", "BACKTAB" -> "\u001B[Z"
            "ESC", "ESCAPE" -> "\u001B"
            "SPACE", "SPC" -> " "
            "BACKSPACE", "BS", "BSPACE" -> "\u007F"
            "DEL", "DELETE", "DC" -> "\u001B[3~"
            "INS", "INSERT", "IC" -> "\u001B[2~"
            "HOME" -> if (cursorAppMode) "\u001BOH" else "\u001B[H"
            "END" -> if (cursorAppMode) "\u001BOF" else "\u001B[F"
            "PGUP", "PAGEUP", "PAGE_UP", "PPAGE" -> "\u001B[5~"
            "PGDN", "PAGEDOWN", "PAGE_DOWN", "NPAGE" -> "\u001B[6~"
            "UP", "ARROW_UP" -> if (cursorAppMode) "\u001BOA" else "\u001B[A"
            "DOWN", "ARROW_DOWN" -> if (cursorAppMode) "\u001BOB" else "\u001B[B"
            "RIGHT", "ARROW_RIGHT" -> if (cursorAppMode) "\u001BOC" else "\u001B[C"
            "LEFT", "ARROW_LEFT" -> if (cursorAppMode) "\u001BOD" else "\u001B[D"
            "KP_ENTER" -> if (keypadAppMode) "\u001BOM" else "\r"
            else -> rawToken
        }
    }

    private fun ctrlChar(ch: Char): String? {
        val up = ch.uppercaseChar()
        return when (up) {
            in 'A'..'Z' -> (up.code - 'A'.code + 1).toChar().toString()
            '[' -> "\u001B"
            '\\' -> "\u001C"
            ']' -> "\u001D"
            '^' -> "\u001E"
            '_' -> "\u001F"
            '@' -> "\u0000"
            '?' -> "\u007F"
            else -> null
        }
    }

    /**
     * Encodes SGR 1006 mouse sequence `\e[<btn;col;rowM` (+ release `m` for click buttons 0..2).
     */
    fun encodeSgrMouseClick(
        col1Based: Int,
        row1Based: Int,
        cols: Int,
        rows: Int,
        button: Int = 0,
        releaseOnClick: Boolean = true
    ): String {
        val safeCols = cols.coerceAtLeast(1)
        val safeRows = rows.coerceAtLeast(1)
        val col = col1Based.coerceIn(1, safeCols)
        val row = row1Based.coerceIn(1, safeRows)
        val press = "\u001B[<$button;$col;$row" + "M"
        return if (releaseOnClick && button in 0..2) {
            press + "\u001B[<$button;$col;$row" + "m"
        } else {
            press
        }
    }

    /**
     * Formats an exact 2D terminal screen snapshot with metadata and changed-row summary.
     */
    fun formatSnapshot(
        state: TuiScreenState,
        previousLines: List<String>? = null,
        includeLineNumbers: Boolean = true
    ): String {
        val header = buildString {
            append("[TUI session=").append(state.sessionId)
            append(" | ").append(state.cols).append('x').append(state.rows)
            append(" | cursor=").append(state.cursorRow + 1).append(':').append(state.cursorCol + 1)
            append(" | buf=").append(if (state.altBuffer) "ALT_SCREEN" else "MAIN")
            if (state.mouseTracking) append(" | mouse=ON")
            append(" | ").append(if (state.running) "RUNNING" else "EXITED(${state.exitCode ?: 0})")
            if (state.title.isNotBlank()) append(" | title=\"").append(state.title.take(40)).append('"')
            append(']')
        }

        val changedRows = if (previousLines != null) {
            state.screenLines.indices.mapNotNull { r ->
                val cur = state.screenLines[r].trimEnd()
                val prev = previousLines.getOrNull(r)?.trimEnd() ?: ""
                if (cur != prev) r + 1 else null
            }
        } else {
            emptyList()
        }

        // Trim trailing completely blank lines at bottom only in MAIN screen mode; ALT_SCREEN keeps full grid context
        val rowsToRender = state.screenLines.size
        val digits = rowsToRender.coerceAtLeast(1).toString().length.coerceAtLeast(2)

        return buildString {
            appendLine(header)
            if (previousLines != null) {
                if (changedRows.isEmpty()) {
                    appendLine("Changed rows since last read: none")
                } else {
                    appendLine("Changed rows (${changedRows.size}): ${changedRows.take(20).joinToString(",")}${if (changedRows.size > 20) "..." else ""}")
                }
            }
            for (r in 0 until rowsToRender) {
                val content = state.screenLines[r].trimEnd()
                if (includeLineNumbers) {
                    val num = (r + 1).toString().padStart(digits, '0')
                    val marker = if (r == state.cursorRow) '>' else '|'
                    append(num).append(marker).append(' ').appendLine(content)
                } else {
                    appendLine(content)
                }
            }
        }.trimEnd()
    }
}
