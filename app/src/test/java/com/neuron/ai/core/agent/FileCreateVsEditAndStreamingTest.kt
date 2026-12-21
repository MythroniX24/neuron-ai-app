package com.neuron.ai.core.agent

import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.data.provider.SseChunkParser
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileCreateVsEditAndStreamingTest {

    @Test
    fun `extractActionDetail parses path from incomplete streaming JSON`() {
        val partial = """{"path":"app/src/main/Main.kt","content":"fun main() { println(\"hi"""
        assertEquals(
            "app/src/main/Main.kt",
            AgentStepMapper.extractActionDetail("fs.writefile", partial)
        )
    }

    @Test
    fun `fs writefile maps Created vs Edited output to distinct types and titles`() {
        val createdRecord = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "call-1",
                title = "Created file",
                state = AgentActivity.State.DONE,
                toolId = "fs.writefile",
                actionDetail = "notes.txt",
                detail = "Created: notes.txt (42 chars)"
            )
        )
        assertEquals(AgentStepRecord.TYPE_FILE_CREATE, createdRecord.type)
        assertTrue(createdRecord.label.startsWith("Created file"))

        val editedRecord = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "call-2",
                title = "Edited file",
                state = AgentActivity.State.DONE,
                toolId = "fs.writefile",
                actionDetail = "notes.txt",
                detail = "Edited: notes.txt (88 chars)"
            )
        )
        assertEquals(AgentStepRecord.TYPE_FILE_EDIT, editedRecord.type)
        assertTrue(editedRecord.label.startsWith("Edited file"))
    }

    @Test
    fun `timeline planner groups Created vs Edited separately`() {
        val steps = listOf(
            AgentStepRecord("s0", AgentStepRecord.TYPE_INTERMEDIATE, "Intermediate", detail = "Working on it", status = AgentStepRecord.STATUS_DONE),
            AgentStepRecord("s1", AgentStepRecord.TYPE_FILE_CREATE, "Created file: a.kt", toolId = "fs.writefile", status = AgentStepRecord.STATUS_DONE),
            AgentStepRecord("s2", AgentStepRecord.TYPE_FILE_EDIT, "Edited file: b.kt", toolId = "code.edit", status = AgentStepRecord.STATUS_DONE)
        )
        val phases = AgentTimelinePlanner.buildPhases(steps)
        val workPhase = phases.filterIsInstance<TimelinePhaseSegment.PhaseRoot>().last()
        assertEquals("Created file, Edited file", workPhase.summaryLabel)
    }

    @Test
    fun `openai sse parser emits ToolCallPreparing on name arrival and again once path streams`() {
        val parser = SseChunkParser(Json { ignoreUnknownKeys = true })
        val c1 = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"fs.writefile","arguments":"{\"pa"}}]}}]}"""
        val c2 = """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"th\":\"Foo.kt\",\"content\":\"abc\"}"}}]}}]}"""

        val e1 = parser.parse(c1)
        assertTrue(e1.any { it is StreamEvent.ToolCallPreparing && it.toolId == "fs.writefile" })

        val e2 = parser.parse(c2)
        val prep2 = e2.filterIsInstance<StreamEvent.ToolCallPreparing>().firstOrNull()
        assertTrue(prep2 != null && prep2.partialArguments.contains("Foo.kt"))
    }
}
