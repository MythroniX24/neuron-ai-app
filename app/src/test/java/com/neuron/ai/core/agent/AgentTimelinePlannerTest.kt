package com.neuron.ai.core.agent

import com.neuron.ai.core.conversation.AgentStepRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTimelinePlannerTest {

    private fun step(
        id: String,
        type: String,
        label: String,
        toolId: String? = null,
        detail: String? = null,
        status: String = AgentStepRecord.STATUS_DONE
    ) = AgentStepRecord(
        stepId = id,
        type = type,
        label = label,
        detail = detail,
        toolId = toolId,
        status = status,
        startedAtEpochMs = 1_000L,
        finishedAtEpochMs = if (status == AgentStepRecord.STATUS_RUNNING) null else 2_000L
    )

    @Test
    fun `hides routing and parallel execution boxes while keeping memory and file tools`() {
        val raw = listOf(
            step("route-1", AgentStepRecord.TYPE_ROUTING, "Auto Routing"),
            step("mem-1", AgentStepRecord.TYPE_MEMORY, "Recalling memory", toolId = "memory.recall"),
            step("par-1", AgentStepRecord.TYPE_PARALLEL_EXECUTION, "Parallel Task Execution", toolId = "parallel_execute"),
            step("parallel-batch-2", AgentStepRecord.TYPE_TOOL_CALL, "Parallel Task Execution"),
            step("read-1", AgentStepRecord.TYPE_FILE_READ, "Reading file", toolId = "fs.read"),
            step("edit-1", AgentStepRecord.TYPE_FILE_EDIT, "Editing file", toolId = "code.edit")
        )

        val visible = AgentTimelinePlanner.filterVisibleSteps(raw)
        assertEquals(listOf("mem-1", "read-1", "edit-1"), visible.map { it.stepId })
    }

    @Test
    fun `flat work preserved when there are no interleaved mid-work replies`() {
        val raw = listOf(
            step("t-1", AgentStepRecord.TYPE_THINKING, "Thought", detail = "Checking files"),
            step("r-1", AgentStepRecord.TYPE_FILE_READ, "Reading file", toolId = "fs.readfile"),
            step("e-1", AgentStepRecord.TYPE_FILE_EDIT, "Editing file", toolId = "code.edit")
        )

        val phases = AgentTimelinePlanner.buildPhases(raw)
        assertEquals(1, phases.size)
        assertTrue(phases.first() is TimelinePhaseSegment.FlatWork)
    }

    @Test
    fun `interleaved replies split work into phase roots with summarized work labels`() {
        val raw = listOf(
            step("t-1", AgentStepRecord.TYPE_THINKING, "Thought", detail = "Planning inspection"),
            step("r-1", AgentStepRecord.TYPE_FILE_READ, "Reading file", toolId = "fs.readfile"),
            step("e-1", AgentStepRecord.TYPE_FILE_EDIT, "Editing file", toolId = "code.edit"),
            step("mid-1", AgentStepRecord.TYPE_INTERMEDIATE, "Progress", detail = "Found the bug and patched Main.kt. Now searching docs and testing."),
            step("w-1", AgentStepRecord.TYPE_WEB_SEARCH, "Searching web", toolId = "web.search"),
            step("c-1", AgentStepRecord.TYPE_COMMAND, "Running command", toolId = "terminal.run", status = AgentStepRecord.STATUS_RUNNING)
        )

        val phases = AgentTimelinePlanner.buildPhases(raw)
        assertEquals(3, phases.size)

        val p1 = phases[0] as TimelinePhaseSegment.PhaseRoot
        assertEquals("Read file, Edited file", p1.summaryLabel)
        assertFalse(p1.isRunning)
        assertEquals(3, p1.steps.size)

        val reply = phases[1] as TimelinePhaseSegment.InterleavedReply
        assertEquals("Found the bug and patched Main.kt. Now searching docs and testing.", reply.text)

        val p2 = phases[2] as TimelinePhaseSegment.PhaseRoot
        assertEquals("Searched web, Running command…", p2.summaryLabel)
        assertTrue(p2.isRunning)
        assertEquals(2, p2.steps.size)
    }

    @Test
    fun `summarize phase root aggregates multiple reads cleanly`() {
        val steps = listOf(
            step("r-1", AgentStepRecord.TYPE_FILE_READ, "Reading file", toolId = "fs.read"),
            step("r-2", AgentStepRecord.TYPE_FILE_READ, "Reading file", toolId = "fs.readfile"),
            step("m-1", AgentStepRecord.TYPE_MEMORY, "Updating memory", toolId = "memory.remember")
        )
        assertEquals("Read 2 files, Updated memory", AgentTimelinePlanner.summarizePhaseRootLabel(steps))
    }

    @Test
    fun `read and edit titles resolve to Reading file and Editing file`() {
        assertEquals("Reading file", AgentStepMapper.resolveActivityTitle("fs.read", "{}", "Tool"))
        assertEquals("Reading file", AgentStepMapper.resolveActivityTitle("fs.readfile", "{}", "Tool"))
        assertEquals("Editing file", AgentStepMapper.resolveActivityTitle("code.edit", "{}", "Tool"))
        assertEquals("Editing file", AgentStepMapper.resolveActivityTitle("code.patch", "{}", "Tool"))
        assertEquals("Editing file", AgentStepMapper.resolveActivityTitle("fs.writefile", "{}", "Tool"))
    }

    @Test
    fun `smooth stream pacer never splits surrogate pairs and finishes cleanly`() {
        val text = "Hello 🚀✨ world! Here is a much longer paragraph that simulates a bursty server SSE chunk arrival across lines."
        var cur = 0
        var steps = 0
        while (cur < text.length) {
            val next = SmoothTextStreamPacer.nextRevealCount(cur, text.length, text)
            assertTrue("Must advance strictly", next > cur)
            if (next < text.length) {
                assertFalse(
                    "Must not split high surrogate at $next",
                    Character.isHighSurrogate(text[next - 1])
                )
            }
            cur = next
            steps++
        }
        assertEquals(text.length, cur)
        assertTrue("Multiple smooth steps produced ($steps)", steps > 4)
    }

    @Test
    fun `markdown splitter never splits inside open code fence or display math`() {
        val insideFence = """
            First complete paragraph that is definitely long enough to cross the threshold for splitting nicely when rendered cleanly in Compose.

            ```kotlin
            fun demo() {
                val x = 1

                val y = 2
            }
        """.trimIndent()
        val (prefixFence, tailFence) = MarkdownStreamSplitter.splitStablePrefix(insideFence)
        assertTrue(prefixFence.startsWith("First complete paragraph"))
        assertTrue(tailFence.startsWith("```kotlin"))

        val withLaterParagraph = insideFence + "\n```\n\nTrailing active paragraph."
        val (prefix2, tail2) = MarkdownStreamSplitter.splitStablePrefix(withLaterParagraph)
        assertTrue(prefix2.contains("fun demo()"))
        assertEquals("Trailing active paragraph.", tail2)

        val tildeAndMath = """
            ~~~python
            x = 1

            y = 2
            ~~~

            ${'$'}${'$'}
            a + b = c

            d = e
            ${'$'}${'$'}

            Final line.
        """.trimIndent().padEnd(200, ' ')
        val (prefix3, tail3) = MarkdownStreamSplitter.splitStablePrefix(tildeAndMath)
        assertTrue(prefix3.contains("a + b = c"))
        assertTrue(prefix3.contains("${'$'}${'$'}"))
        assertTrue(tail3.trim().startsWith("Final line."))
    }
}
