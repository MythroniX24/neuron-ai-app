package com.neuron.ai.core.agent

import com.neuron.ai.core.conversation.AgentStepRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mapping-layer tests for the live activity timeline: UI-safe summaries,
 * correct type classification, and the chain-of-thought guard.
 */
class AgentStepMapperTest {

    private fun activity(
        stepId: String = "call-1",
        title: String = "Searching web",
        state: AgentActivity.State = AgentActivity.State.RUNNING,
        toolId: String? = "web.search",
        actionDetail: String? = null
    ) = AgentActivity(
        stepId = stepId,
        title = title,
        state = state,
        toolId = toolId,
        actionDetail = actionDetail,
        startedAtEpochMs = 1_000L
    )

    @Test
    fun `web search maps to web_search type with query detail`() {
        val record = AgentStepMapper.toRecord(
            activity(actionDetail = "Elon Musk net worth 2025")
        )
        assertEquals(AgentStepRecord.TYPE_WEB_SEARCH, record.type)
        assertEquals("Elon Musk net worth 2025", record.detail)
        assertEquals(AgentStepRecord.STATUS_RUNNING, record.status)
    }

    @Test
    fun `terminal maps to command with command detail`() {
        val record = AgentStepMapper.toRecord(
            activity(toolId = "terminal.run", actionDetail = "./gradlew test")
        )
        assertEquals(AgentStepRecord.TYPE_COMMAND, record.type)
        assertTrue(record.detail!!.contains("gradlew"))
    }

    @Test
    fun `fs read and code edit classify separately`() {
        val read = AgentStepMapper.toRecord(
            activity(toolId = "fs.read", actionDetail = "notes.txt")
        )
        assertEquals(AgentStepRecord.TYPE_FILE_READ, read.type)
        val edit = AgentStepMapper.toRecord(
            activity(toolId = "code.edit", actionDetail = "app/Main.kt")
        )
        assertEquals(AgentStepRecord.TYPE_FILE_EDIT, edit.type)
        val build = AgentStepMapper.toRecord(
            activity(toolId = "code.test", actionDetail = "--tests X")
        )
        assertEquals(AgentStepRecord.TYPE_BUILD_TEST, build.type)
    }

    @Test
    fun `thinking steps never carry detail - hard CoT guard`() {
        val record = AgentStepMapper.toRecord(
            activity(
                stepId = "think-1",
                title = "Understanding request",
                toolId = null,
                actionDetail = "SECRET INTERNAL REASONING TRACE"
            )
        )
        assertEquals(AgentStepRecord.TYPE_THINKING, record.type)
        assertNull(record.detail)
        assertTrue(record.label.isNotBlank())
    }

    @Test
    fun `status mapping covers done and failed`() {
        val done = AgentStepMapper.toRecord(activity(state = AgentActivity.State.DONE))
        assertEquals(AgentStepRecord.STATUS_DONE, done.status)
        val failed = AgentStepMapper.toRecord(activity(state = AgentActivity.State.FAILED))
        assertEquals(AgentStepRecord.STATUS_FAILED, failed.status)
    }

    @Test
    fun `label combines tool title and action`() {
        val record = AgentStepMapper.toRecord(
            activity(title = "Reading page", actionDetail = "https://example.com")
        )
        assertTrue(record.label.contains("Reading page"))
        assertTrue(record.label.contains("example.com"))
    }

    @Test
    fun `action detail extraction picks the right argument per tool`() {
        assertEquals(
            "6*7",
            AgentStepMapper.extractActionDetail("math.evaluate", "{\"expression\":\"6*7\"}")
        )
        assertEquals(
            "ls -la",
            AgentStepMapper.extractActionDetail("terminal.run", "{\"command\":\"ls -la\"}")
        )
        assertEquals(
            "kotlin",
            AgentStepMapper.extractActionDetail("web.search", "{\"query\":\"kotlin\"}")
        )
        assertEquals(
            null,
            AgentStepMapper.extractActionDetail("web.search", "not-json")
        )
    }

    @Test
    fun `git commit and push action extraction and title resolution`() {
        val commitTitle = AgentStepMapper.resolveActivityTitle(
            "terminal.run",
            "{\"command\":\"git commit -m \\\"feat: new feature\\\"\"}",
            "Running command"
        )
        assertEquals("Commit", commitTitle)

        val pushTitle = AgentStepMapper.resolveActivityTitle(
            "terminal.run",
            "{\"command\":\"git push origin main\"}",
            "Running command"
        )
        assertEquals("Push", pushTitle)

        val commitPushTitle = AgentStepMapper.resolveActivityTitle(
            "terminal.run",
            "{\"command\":\"git commit -am \\\"update\\\" && git push\"}",
            "Running command"
        )
        assertEquals("Commit & push", commitPushTitle)

        val commitDetail = AgentStepMapper.extractActionDetail(
            "terminal.run",
            "{\"command\":\"git commit -m \\\"fix(ui): navbar\\\"\"}"
        )
        assertEquals("fix(ui): navbar", commitDetail)
    }

    @Test
    fun `connector activity title resolution`() {
        assertEquals("Send email", AgentStepMapper.resolveActivityTitle("google.gmail.send", "{}", "Tool"))
        assertEquals("Create issue", AgentStepMapper.resolveActivityTitle("github.issues.create", "{}", "Tool"))
        assertEquals("Google Drive", AgentStepMapper.resolveActivityTitle("google.drive.list", "{}", "Tool"))
        assertEquals("Using skill", AgentStepMapper.resolveActivityTitle("skill.use", "{\"skill\":\"Android Reviewer\"}", "Tool"))
    }

    @Test
    fun `skill tool calls classify as skill type and extract skill name`() {
        val act = AgentActivity(
            stepId = "skill-1",
            title = "Using skill",
            state = AgentActivity.State.DONE,
            toolId = "skill.use",
            actionDetail = AgentStepMapper.extractActionDetail("skill.use", "{\"skill\":\"Compose Expert\"}"),
            toolArgsJson = "{\"skill\":\"Compose Expert\"}",
            startedAtEpochMs = 1_000L,
            finishedAtEpochMs = 1_200L
        )
        val record = AgentStepMapper.toRecord(act)
        assertEquals(AgentStepRecord.TYPE_SKILL, record.type)
        assertEquals("Compose Expert", record.actionDetail)
        assertTrue(record.label.contains("Using skill"))
        assertTrue(record.label.contains("Compose Expert"))
    }

    @Test
    fun `memory remember classifies as memory type and extracts key value detail`() {
        val args = """{"type":"USER_PREFERENCE","key":"Name","value":"Rohit"}"""
        val title = AgentStepMapper.resolveActivityTitle("memory.remember", args, "Updating memory")
        assertEquals("Updating memory", title)
        val detail = AgentStepMapper.extractActionDetail("memory.remember", args)
        assertEquals("Name: Rohit", detail)

        val record = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "mem-1",
                title = title,
                state = AgentActivity.State.DONE,
                toolId = "memory.remember",
                actionDetail = detail,
                toolArgsJson = args,
                startedAtEpochMs = 1_000L,
                finishedAtEpochMs = 1_150L
            )
        )
        assertEquals(AgentStepRecord.TYPE_MEMORY, record.type)
        assertEquals("Name: Rohit", record.actionDetail)
        assertTrue(record.label.contains("Updating memory"))
    }

    @Test
    fun `mcp schedule and rag tools classify with clean human titles and details`() {
        val mcpAdd = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "mcp-1",
                title = "Adding MCP server",
                state = AgentActivity.State.DONE,
                toolId = "mcp.add_server",
                actionDetail = AgentStepMapper.extractActionDetail(
                    "mcp.add_server",
                    """{"name":"Context7","url":"https://mcp.context7.com/mcp"}"""
                ),
                toolArgsJson = """{"name":"Context7","url":"https://mcp.context7.com/mcp"}""",
                startedAtEpochMs = 1_000L,
                finishedAtEpochMs = 1_100L
            )
        )
        assertEquals(AgentStepRecord.TYPE_MCP, mcpAdd.type)
        assertEquals("Context7 (https://mcp.context7.com/mcp)", mcpAdd.actionDetail)

        val sched = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "sched-1",
                title = "Scheduling task",
                state = AgentActivity.State.DONE,
                toolId = "schedule.create",
                actionDetail = AgentStepMapper.extractActionDetail(
                    "schedule.create",
                    """{"title":"Daily News","prompt":"Summarize headlines","kind":"interval","intervalMinutes":1440}"""
                ),
                startedAtEpochMs = 1_000L,
                finishedAtEpochMs = 1_050L
            )
        )
        assertEquals(AgentStepRecord.TYPE_SCHEDULE, sched.type)
        assertEquals("Daily News · every 1440m", sched.actionDetail)

        val rag = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "rag-1",
                title = "Searching knowledge",
                state = AgentActivity.State.DONE,
                toolId = "rag.search",
                actionDetail = AgentStepMapper.extractActionDetail(
                    "rag.search",
                    """{"query":"architecture migration","scope":"all"}"""
                ),
                startedAtEpochMs = 1_000L,
                finishedAtEpochMs = 1_050L
            )
        )
        assertEquals(AgentStepRecord.TYPE_RAG, rag.type)
        assertEquals("architecture migration", rag.actionDetail)

        val dev = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "dev-1",
                title = "Setting alarm",
                state = AgentActivity.State.DONE,
                toolId = "device.set_alarm",
                actionDetail = AgentStepMapper.extractActionDetail(
                    "device.set_alarm",
                    """{"hour":7,"minute":30,"message":"Wake up"}"""
                ),
                startedAtEpochMs = 1_000L,
                finishedAtEpochMs = 1_050L
            )
        )
        assertEquals(AgentStepRecord.TYPE_DEVICE, dev.type)
        assertEquals("07:30 · Wake up", dev.actionDetail)
    }
}
