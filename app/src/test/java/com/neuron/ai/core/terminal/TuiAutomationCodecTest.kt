package com.neuron.ai.core.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TuiAutomationCodecTest {

    @Test
    fun `encodeKeys encodes arrows in normal and application cursor mode`() {
        assertEquals(
            "\u001B[A\u001B[B\u001B[C\u001B[D\u001B[H\u001B[F",
            TuiAutomationCodec.encodeKeys(
                listOf("UP", "DOWN", "RIGHT", "LEFT", "HOME", "END"),
                cursorAppMode = false
            )
        )
        assertEquals(
            "\u001BOA\u001BOB\u001BOC\u001BOD\u001BOH\u001BOF",
            TuiAutomationCodec.encodeKeys(
                listOf("UP", "DOWN", "RIGHT", "LEFT", "HOME", "END"),
                cursorAppMode = true
            )
        )
    }

    @Test
    fun `encodeKeys handles Ctrl chords Alt chords Shift-Tab and function keys`() {
        assertEquals("\u0003", TuiAutomationCodec.encodeKeys(listOf("CTRL+C")))
        assertEquals("\u0003", TuiAutomationCodec.encodeKeys(listOf("^C")))
        assertEquals("\u000C", TuiAutomationCodec.encodeKeys(listOf("CTRL+L")))
        assertEquals("\u0000", TuiAutomationCodec.encodeKeys(listOf("CTRL+SPACE")))
        assertEquals("\u001Bx", TuiAutomationCodec.encodeKeys(listOf("ALT+x")))
        assertEquals("\u001B\r", TuiAutomationCodec.encodeKeys(listOf("ALT+ENTER")))
        assertEquals("\u001B[Z", TuiAutomationCodec.encodeKeys(listOf("SHIFT+TAB")))
        assertEquals("\u001BOP\u001B[15~\u001B[21~\u001B[24~", TuiAutomationCodec.encodeKeys(listOf("F1", "F5", "F10", "F12")))
        assertEquals("UP\r", TuiAutomationCodec.encodeKeys(listOf("TEXT:UP", "ENTER")))
    }

    @Test
    fun `encodeSgrMouseClick clamps coordinates and emits press plus release for clicks`() {
        assertEquals(
            "\u001B[<0;10;5M\u001B[<0;10;5m",
            TuiAutomationCodec.encodeSgrMouseClick(col1Based = 10, row1Based = 5, cols = 80, rows = 24, button = 0)
        )
        assertEquals(
            "\u001B[<2;80;24M\u001B[<2;80;24m",
            TuiAutomationCodec.encodeSgrMouseClick(col1Based = 999, row1Based = 999, cols = 80, rows = 24, button = 2)
        )
        assertEquals(
            "\u001B[<64;1;1M",
            TuiAutomationCodec.encodeSgrMouseClick(col1Based = -3, row1Based = 0, cols = 80, rows = 24, button = 64)
        )
    }

    @Test
    fun `formatSnapshot renders header cursor row indicator and changed row diff`() {
        val state = TuiAutomationCodec.TuiScreenState(
            sessionId = "ai-tui-1",
            title = "htop",
            cols = 80,
            rows = 4,
            cursorRow = 1,
            cursorCol = 6,
            altBuffer = true,
            mouseTracking = true,
            running = true,
            exitCode = null,
            screenLines = listOf(
                "CPU [||||      18%]",
                "Mem [||        2.1G]  ",
                "PID USER     COMMAND",
                "102 u0_a317  python3"
            )
        )
        val prev = listOf(
            "CPU [||||      18%]",
            "Mem [|         1.9G]",
            "PID USER     COMMAND",
            "102 u0_a317  python3"
        )
        val out = TuiAutomationCodec.formatSnapshot(state, prev)
        assertTrue(out.contains("[TUI session=ai-tui-1 | 80x4 | cursor=2:7 | buf=ALT_SCREEN | mouse=ON | RUNNING | title=\"htop\"]"))
        assertTrue(out.contains("Changed rows (1): 2"))
        assertTrue(out.contains("01| CPU [||||      18%]"))
        assertTrue(out.contains("02> Mem [||        2.1G]"))
        assertFalse(out.contains("02> Mem [||        2.1G]  \n"))
    }
}
