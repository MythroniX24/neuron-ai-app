package com.neuron.ai.data.tool

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaToolPureHelpersTest {

    @Test
    fun `video frame sampling stays ordered distinct and inside duration`() {
        val durationMs = 10_000L
        val times = VideoAnalyzerTool.sampleFrameTimesUs(durationMs, frames = 3)
        assertEquals(3, times.size)
        assertEquals(times.sorted(), times)
        assertEquals(times.distinct(), times)
        assertTrue(times.all { it > 0L && it < durationMs * 1_000L })
        // 10s split into 4 intervals => 2.5s, 5s, 7.5s.
        assertEquals(listOf(2_500_000L, 5_000_000L, 7_500_000L), times)
    }

    @Test
    fun `video frame sampling clamps count and handles unknown duration`() {
        assertEquals(listOf(0L), VideoAnalyzerTool.sampleFrameTimesUs(0L, frames = 4))
        val one = VideoAnalyzerTool.sampleFrameTimesUs(1_000L, frames = 0)
        assertEquals(1, one.size)
        val max = VideoAnalyzerTool.sampleFrameTimesUs(12_000L, frames = 99)
        assertEquals(5, max.size)
        assertEquals(max.distinct(), max)
    }

    @Test
    fun `image analyzer returns failure value for invalid JSON without touching ML Kit`() = runTest {
        val tool = ImageAnalyzerTool(
            vision = com.neuron.ai.data.media.MediaVision(),
            dispatchers = com.neuron.ai.TestDispatchers
        )
        val bad = tool.execute("not json")
        assertTrue(bad is com.neuron.ai.core.agent.ToolResult.Failure)
        val missing = tool.execute("{}")
        assertTrue(missing is com.neuron.ai.core.agent.ToolResult.Failure)
        assertTrue((missing as com.neuron.ai.core.agent.ToolResult.Failure).message.contains("attachmentId"))
    }

    @Test
    fun `video analyzer rejects unsupported scheme without network`() = runTest {
        val tool = VideoAnalyzerTool(
            extractor = com.neuron.ai.data.web.YouTubeTranscriptExtractor(com.neuron.ai.TestDispatchers)
        )
        val result = tool.execute("""{"url":"file:///sdcard/secret.mp4"}""")
        assertTrue(result is com.neuron.ai.core.agent.ToolResult.Failure)
        val missing = tool.execute("""{}""")
        assertTrue(missing is com.neuron.ai.core.agent.ToolResult.Failure)
    }
}
