package com.neuron.ai.ui.chat

import com.neuron.ai.core.conversation.AgentStepRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTimelineFormatTest {

    @Test
    fun `completed tool labels render in past tense`() {
        assertEquals("Edited file", formatToolTense("Editing file", AgentStepRecord.STATUS_DONE))
        assertEquals("Read file", formatToolTense("Reading file", AgentStepRecord.STATUS_DONE))
        assertEquals("Created file", formatToolTense("Creating file", AgentStepRecord.STATUS_DONE))
        assertEquals("Created file", formatToolTense("Running writing file", AgentStepRecord.STATUS_DONE))
        assertEquals("Ran command", formatToolTense("Running command", AgentStepRecord.STATUS_DONE))
        assertEquals("Searched web", formatToolTense("Searching web", AgentStepRecord.STATUS_DONE))
        assertEquals("Editing file…", formatToolTense("Editing file", AgentStepRecord.STATUS_RUNNING))
        assertEquals("Editing file failed", formatToolTense("Editing file", AgentStepRecord.STATUS_FAILED))
    }

    @Test
    fun `thought entry displays elapsed duration and preserves real reasoning text`() {
        val steps = listOf(
            AgentStepRecord(
                stepId = "think-1",
                type = AgentStepRecord.TYPE_THINKING,
                label = "Thinking…",
                detail = "First check the directory layout before running cargo test.",
                status = AgentStepRecord.STATUS_DONE,
                startedAtEpochMs = 1_000L,
                finishedAtEpochMs = 6_700L
            ),
            AgentStepRecord(
                stepId = "call-1",
                type = AgentStepRecord.TYPE_FILE_EDIT,
                label = "Editing file: Main.kt",
                actionDetail = "Main.kt",
                toolId = "code.edit",
                status = AgentStepRecord.STATUS_DONE,
                startedAtEpochMs = 6_800L,
                finishedAtEpochMs = 7_100L
            )
        )

        val entries = buildAgentRunEntries(steps)
        assertEquals(2, entries.size)
        val thought = entries[0] as AgentRunEntry.Thought
        assertEquals("Thought for 5.7s", thought.title)
        assertTrue(thought.isNarration)
        assertTrue(thought.text.contains("directory layout"))

        val tools = entries[1] as AgentRunEntry.Tools
        assertEquals("Edited file", tools.group.calls.first().title)
    }

    @Test
    fun `memory, mcp, schedule, ocr, and device timeline tenses transition cleanly`() {
        assertEquals("Updated memory", formatToolTense("Updating memory", AgentStepRecord.STATUS_DONE))
        assertEquals("Added MCP server", formatToolTense("Adding MCP server", AgentStepRecord.STATUS_DONE))
        assertEquals("Removed MCP server", formatToolTense("Removing MCP server", AgentStepRecord.STATUS_DONE))
        assertEquals("Called resolve_docs", formatToolTense("Calling resolve_docs", AgentStepRecord.STATUS_DONE))
        assertEquals("Scheduled task", formatToolTense("Scheduling task", AgentStepRecord.STATUS_DONE))
        assertEquals("Indexed document", formatToolTense("Indexing document", AgentStepRecord.STATUS_DONE))
        assertEquals("Scanned image text", formatToolTense("Scanning image text", AgentStepRecord.STATUS_DONE))
        assertEquals("Set alarm", formatToolTense("Setting alarm", AgentStepRecord.STATUS_DONE))
        assertEquals("Copied to clipboard", formatToolTense("Copying to clipboard", AgentStepRecord.STATUS_DONE))
        assertEquals("Generated QR code", formatToolTense("Generating QR code", AgentStepRecord.STATUS_DONE))
        assertEquals("Running command failed", formatToolTense("Running command", AgentStepRecord.STATUS_FAILED))
    }

    @Test
    fun `consecutive generic thinking and narration steps merge without duplicate Thought row`() {
        val steps = listOf(
            AgentStepRecord(
                stepId = "think-2",
                type = AgentStepRecord.TYPE_THINKING,
                label = "Thought",
                detail = null,
                status = AgentStepRecord.STATUS_DONE,
                startedAtEpochMs = 1_000L,
                finishedAtEpochMs = 7_000L
            ),
            AgentStepRecord(
                stepId = "thought-2-narration",
                type = AgentStepRecord.TYPE_THINKING,
                label = "Thought",
                detail = "Testing the terminal command cleanly now.",
                status = AgentStepRecord.STATUS_DONE,
                startedAtEpochMs = 7_000L,
                finishedAtEpochMs = 7_000L
            ),
            AgentStepRecord(
                stepId = "call-2",
                type = AgentStepRecord.TYPE_COMMAND,
                label = "Running command: pwd",
                actionDetail = "pwd",
                toolId = "terminal.run",
                status = AgentStepRecord.STATUS_DONE,
                startedAtEpochMs = 7_010L,
                finishedAtEpochMs = 7_200L
            )
        )

        val entries = buildAgentRunEntries(steps)
        assertEquals(2, entries.size)
        val thought = entries[0] as AgentRunEntry.Thought
        assertEquals("Thought for 6.0s", thought.title)
        assertTrue(thought.isNarration)
        assertEquals("Testing the terminal command cleanly now.", thought.text)
    }
}
