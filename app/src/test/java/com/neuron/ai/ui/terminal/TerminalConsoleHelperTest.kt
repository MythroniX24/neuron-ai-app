package com.neuron.ai.ui.terminal

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TerminalConsoleHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseAnsiStripsEscapesAndAppliesColors() {
        val raw = "\u001B[1;32mok\u001B[0m \u001B[31merr\u001B[0m\u001B]0;title\u0007"
        val parsed = TerminalConsoleHelper.parseAnsiToAnnotatedString(raw, Color.White)
        assertEquals("ok err", parsed.text)
        assertTrue(parsed.spanStyles.any { it.item.color == Color(0xFF4ADE80) })
        assertTrue(parsed.spanStyles.any { it.item.color == Color(0xFFEF5350) })
    }

    @Test
    fun parseAnsiRespectsCarriageReturnProgressOverwrite() {
        val raw = "10% downloaded\r95% downloaded\r100% done"
        val parsed = TerminalConsoleHelper.parseAnsiToAnnotatedString(raw, Color.White)
        assertEquals("100% done", parsed.text)
    }

    @Test
    fun formatTermuxPromptDirShortensHomePrefix() {
        val home = tempFolder.newFolder("home")
        val sub = java.io.File(home, "projects/app").apply { mkdirs() }
        val outside = tempFolder.newFolder("etc")

        assertEquals("~", TerminalConsoleHelper.formatTermuxPromptDir(home, home))
        assertEquals("~/projects/app", TerminalConsoleHelper.formatTermuxPromptDir(sub, home))
        assertEquals("etc", TerminalConsoleHelper.formatTermuxPromptDir(outside, home))
    }

    @Test
    fun completeTerminalInputCompletesCommandAndDirectoryPaths() {
        val work = tempFolder.newFolder("work")
        java.io.File(work, "scripts").mkdirs()
        java.io.File(work, "notes.txt").writeText("hi")

        val cmdRes = TerminalConsoleHelper.completeTerminalInput("pyth", 4, work)
        assertNotNull(cmdRes)
        assertTrue(cmdRes!!.text.startsWith("python"))

        val dirRes = TerminalConsoleHelper.completeTerminalInput("cd scr", 6, work)
        assertNotNull(dirRes)
        assertEquals("cd scripts/", dirRes!!.text)

        val fileRes = TerminalConsoleHelper.completeTerminalInput("cat no", 6, work)
        assertNotNull(fileRes)
        assertEquals("cat notes.txt ", fileRes!!.text)

        assertNull(TerminalConsoleHelper.completeTerminalInput("cat nonexistent", 15, work))
    }
}
