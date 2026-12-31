package com.neuron.ai.core.conversation

import com.neuron.ai.core.agent.AgentActivity
import com.neuron.ai.core.agent.AgentStepMapper
import com.neuron.ai.core.agent.AgentTimelinePlanner
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.data.tool.PresentTool
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentationTest {

    @Test
    fun `buildSegments orders top, explicit inline marker, anchor, and bottom cleanly`() {
        val topItem = PresentedItemPlacement(
            slotId = "top1",
            position = CardPlacementPosition.TOP,
            payload = PresentedPayload.SingleFile(
                PresentedFileEntry(path = "/tmp/top.pdf", name = "top.pdf", format = "PDF")
            )
        )
        val inlineMarkerItem = PresentedItemPlacement(
            slotId = "mid1",
            anchor = 0,
            position = CardPlacementPosition.INLINE,
            payload = PresentedPayload.HtmlApp(title = "Widget", html = "<h1>Hi</h1>")
        )
        val bottomItem = PresentedItemPlacement(
            slotId = "bot1",
            position = CardPlacementPosition.BOTTOM,
            payload = PresentedPayload.SingleFile(
                PresentedFileEntry(path = "/tmp/bot.csv", name = "bot.csv", format = "CSV")
            )
        )

        val prose = "Intro paragraph.\n\n[[present:mid1]]\n\nClosing remarks."
        val segments = PresentationLayout.buildSegments(
            markdown = prose,
            presentedItems = listOf(bottomItem, inlineMarkerItem, topItem)
        )

        assertEquals(5, segments.size)
        assertEquals("top1", (segments[0] as PresentationSegment.Presented).placement.slotId)
        assertEquals("Intro paragraph.", (segments[1] as PresentationSegment.Text).text)
        assertEquals("mid1", (segments[2] as PresentationSegment.Presented).placement.slotId)
        assertEquals("Closing remarks.", (segments[3] as PresentationSegment.Text).text)
        assertEquals("bot1", (segments[4] as PresentationSegment.Presented).placement.slotId)
    }

    @Test
    fun `stripPendingMarkerTail hides partial marker while streaming`() {
        assertEquals("Hello world", PresentationLayout.stripPendingMarkerTail("Hello world[[present:rep"))
        assertEquals("Hello world", PresentationLayout.stripPendingMarkerTail("Hello world[[pre"))
        assertEquals("Clean\n\nbody.", PresentationLayout.stripMarkers("Clean [[present:a1]]\n\n\nbody."))
        assertEquals("Clean body.", PresentationLayout.stripMarkers("Clean [[present:a1]] body."))
    }

    @Test
    fun `PresentTool validates missing files and encodes valid files cleanly`() = runBlocking {
        val tool = PresentTool(
            resolveLocalFile = { path, _ ->
                if (path.endsWith("real.pdf")) {
                    PresentedFileEntry(
                        path = "/storage/emulated/0/Download/real.pdf",
                        name = "real.pdf",
                        format = "PDF",
                        mimeType = "application/pdf",
                        sizeBytes = 2048L,
                        detail = "PDF · 2 KB"
                    )
                } else null
            }
        )

        val failed = tool.execute("""{"kind":"file","path":"missing.pdf"}""")
        assertTrue(failed is ToolResult.Failure)

        val ok = tool.execute("""{"kind":"file","path":"real.pdf","placement":"top","slotId":"rep1"}""")
        assertTrue(ok is ToolResult.Success)
        val raw = (ok as ToolResult.Success).output
        val (marker, visible) = PresentTool.extractMarker(raw)
        assertNotNull(marker)
        assertEquals("rep1", marker!!.slotId)
        assertEquals(CardPlacementPosition.TOP, marker.position)
        assertTrue(marker.payload is PresentedPayload.SingleFile)
        assertTrue(visible.contains("slotId=rep1"))
    }

    @Test
    fun `AgentStepMapper and AgentTimelinePlanner produce Presenting and Presented labels`() {
        val running = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "step-p1",
                title = "Presenting item",
                toolId = PresentationLayout.PRESENT_TOOL_ID,
                toolArgsJson = """{"kind":"file","path":"report.pdf","placement":"inline"}""",
                state = AgentActivity.State.RUNNING,
                startedAtEpochMs = 100L
            ),
            toolTitle = "Presenting item"
        )
        assertEquals(AgentStepRecord.TYPE_PRESENT, running.type)
        assertEquals("Presenting file", running.label)

        val done = running.copy(status = AgentStepRecord.STATUS_DONE, finishedAtEpochMs = 200L)
        val summary = AgentTimelinePlanner.summarizePhaseRootLabel(listOf(done))
        assertTrue(summary.contains("Presented file"))
    }
}
