package com.neuron.ai.data.schedule

import android.content.ContextWrapper
import com.neuron.ai.TestDispatchers
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.schedule.ScheduleKind
import com.neuron.ai.core.schedule.ScheduledRunStatus
import com.neuron.ai.data.db.ScheduledTaskDao
import com.neuron.ai.data.db.ScheduledTaskEntity
import com.neuron.ai.data.tool.ScheduledTaskTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScheduledTaskToolsAndManagerTest {

    private class FakeScheduledTaskDao : ScheduledTaskDao {
        private val rows = MutableStateFlow<List<ScheduledTaskEntity>>(emptyList())

        override fun observeAll(): Flow<List<ScheduledTaskEntity>> =
            rows.map { it.sortedByDescending { e -> e.createdAtEpochMs } }

        override suspend fun getAll(): List<ScheduledTaskEntity> =
            rows.value.sortedByDescending { it.createdAtEpochMs }

        override suspend fun getById(id: String): ScheduledTaskEntity? =
            rows.value.firstOrNull { it.id == id }

        override suspend fun upsert(task: ScheduledTaskEntity) {
            rows.value = rows.value.filterNot { it.id == task.id } + task
        }

        override suspend fun delete(id: String) {
            rows.value = rows.value.filterNot { it.id == id }
        }
    }

    private lateinit var dao: FakeScheduledTaskDao
    private lateinit var manager: ScheduledTaskManager

    @Before
    fun setUp() {
        dao = FakeScheduledTaskDao()
        manager = ScheduledTaskManager(
            context = ContextWrapper(null),
            dao = dao,
            dispatchers = TestDispatchers
        )
    }

    @Test
    fun `interval schedules clamp below 15 minutes and one-shot allows 1 minute`() = runBlocking {
        val tools = ScheduledTaskTools.all(
            manager = manager,
            activeConversationProvider = { "chat-99" },
            defaultModelProvider = { "prov-ag" to "gemini-2.5-flash" }
        ).associateBy { it.id }

        // 1. Recurring clamped from 2m -> 15m (WorkManager floor)
        val createInterval = tools.getValue("schedule.create").execute(
            """{"title":"Server Health","prompt":"Ping production endpoint","kind":"interval","intervalMinutes":2}"""
        )
        assertTrue(createInterval is ToolResult.Success)
        assertTrue((createInterval as ToolResult.Success).output.contains("Every 15 min"))

        val created = manager.listTasks().single()
        assertEquals(ScheduleKind.INTERVAL, created.scheduleKind)
        assertEquals(15L, created.intervalMinutes)
        assertEquals("chat-99", created.conversationId)
        assertEquals("gemini-2.5-flash", created.modelId)
        assertNotNull(created.nextRunAtEpochMs)

        // 2. One-shot allows 1m delay
        val createOnce = tools.getValue("schedule.create").execute(
            """{"title":"Tea Reminder","prompt":"Remind user tea is ready","kind":"once","intervalMinutes":-5}"""
        )
        assertTrue(createOnce is ToolResult.Success)
        val onceTask = manager.findByIdOrTitle("Tea Reminder")!!
        assertEquals(ScheduleKind.ONCE, onceTask.scheduleKind)
        assertEquals(1L, onceTask.intervalMinutes)
    }

    @Test
    fun `markRunning and markCompleted transitions keep interval active and disable once`() = runBlocking {
        val recurring = manager.createTask("Daily Digest", "Summarize AI news", ScheduleKind.INTERVAL, 1440)
        val oneShot = manager.createTask("One-Time Check", "Check build", ScheduleKind.ONCE, 10)

        manager.markRunning(recurring.id)
        assertEquals(ScheduledRunStatus.RUNNING, manager.getById(recurring.id)!!.lastRunStatus)

        manager.markCompleted(recurring.id, ScheduledRunStatus.SUCCESS, "3 top headlines summarized")
        val doneRecurring = manager.getById(recurring.id)!!
        assertEquals(ScheduledRunStatus.SUCCESS, doneRecurring.lastRunStatus)
        assertTrue(doneRecurring.enabled)
        assertEquals("3 top headlines summarized", doneRecurring.lastRunSummary)

        manager.markCompleted(oneShot.id, ScheduledRunStatus.SUCCESS, "Build green")
        val doneOneShot = manager.getById(oneShot.id)!!
        assertEquals(ScheduledRunStatus.SUCCESS, doneOneShot.lastRunStatus)
        assertFalse(doneOneShot.enabled)
        assertNull(doneOneShot.nextRunAtEpochMs)
    }

    @Test
    fun `update, list, delete tools and validation edge cases behave cleanly`() = runBlocking {
        val tools = ScheduledTaskTools.all(manager).associateBy { it.id }

        assertTrue(tools.getValue("schedule.list").execute("{}").let {
            it is ToolResult.Success && it.output.contains("No scheduled tasks")
        })

        tools.getValue("schedule.create").execute(
            """{"title":"Repo Watch","prompt":"Check open PRs","kind":"interval","intervalMinutes":60}"""
        )

        val upd = tools.getValue("schedule.update").execute(
            """{"task":"Repo Watch","enabled":false,"intervalMinutes":120}"""
        ) as ToolResult.Success
        assertTrue(upd.output.contains("Paused"))
        assertEquals(120L, manager.findByIdOrTitle("Repo Watch")!!.intervalMinutes)

        val del = tools.getValue("schedule.delete").execute("""{"task":"Repo Watch"}""")
        assertTrue(del is ToolResult.Success)
        assertTrue(manager.listTasks().isEmpty())

        // Invalid & missing lookups
        assertTrue(tools.getValue("schedule.create").execute("""{"title":""}""") is ToolResult.Failure)
        assertTrue(tools.getValue("schedule.update").execute("""{"task":"Unknown"}""") is ToolResult.Failure)
        assertTrue(tools.getValue("schedule.delete").execute("""{"task":"Unknown"}""") is ToolResult.Failure)
    }
}
