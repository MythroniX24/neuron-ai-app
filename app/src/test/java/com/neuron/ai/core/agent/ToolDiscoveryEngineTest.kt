package com.neuron.ai.core.agent

import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.data.agent.DefaultToolExecutor
import com.neuron.ai.data.agent.ToolUsingAgent
import com.neuron.ai.data.permissions.SessionPermissionManager
import com.neuron.ai.data.tool.InMemoryToolRegistry
import com.neuron.ai.data.tool.ToolSearchTool
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDiscoveryEngineTest {

    private fun stubTool(
        id: String,
        title: String = id,
        description: String = "Tool $id",
        schema: String = """{"type":"object","properties":{"input":{"type":"string"}}}""",
        onExecute: suspend (String) -> ToolResult = { ToolResult.Success("ok:$id") }
    ): Tool = object : Tool {
        override val id: String = id
        override val title: String = title
        override val description: String = description
        override val requiredCapabilities: Set<Capability> = emptySet()
        override val parametersSchemaJson: String = schema
        override val riskLevel: RiskLevel = RiskLevel.SAFE
        override suspend fun execute(argumentsJson: String): ToolResult = onExecute(argumentsJson)
    }

    private fun realisticCatalog(): List<Tool> = listOf(
        ToolSearchTool { emptyList() },
        stubTool("web.search", "Searching web", "Search the live web"),
        stubTool("web.read", "Reading webpage", "Fetch and read webpage markdown"),
        stubTool("fs.list", "Listing files", "List directory contents"),
        stubTool("fs.readfile", "Reading file", "Read file text"),
        stubTool("fs.writefile", "Writing file", "Create or write a file"),
        stubTool("code.read", "Reading code", "Read source code with line numbers"),
        stubTool("code.grep", "Searching code", "Regex search across repository"),
        stubTool("code.glob", "Finding files", "Glob workspace files"),
        stubTool("code.edit", "Editing file", "Surgical code edit"),
        stubTool("terminal.run", "Running command", "Execute shell command"),
        stubTool("python.run", "Running Python", "Execute Python 3 script"),
        stubTool("ui.ask_question", "Asking question", "Show interactive choices"),
        stubTool(
            "google.gmail.send",
            "Sending email",
            "Send an email via Gmail to recipients",
            schema = """{"type":"object","properties":{"to":{"type":"string"},"subject":{"type":"string"},"body":{"type":"string"}},"required":["to","subject","body"]}"""
        ),
        stubTool("google.gmail.read", "Reading email", "Read Gmail messages and threads"),
        stubTool("google.sheets.create", "Create Sheet", "Create a Google Sheets spreadsheet"),
        stubTool("doc.create", "Creating document", "Generate real PDF, DOCX Word, XLSX Excel, or CSV documents"),
        stubTool("adb.logcat", "ADB logcat", "Read Android device crash logs and logcat output"),
        stubTool("browser.click", "Clicking element", "Click a button or link in live Chromium browser"),
        stubTool("study.create_deck", "Creating flashcards", "Create spaced-repetition flashcards"),
        stubTool("quiz.create", "Creating quiz", "Generate interactive MCQ practice quiz"),
        stubTool("schedule.create", "Scheduling task", "Schedule recurring or delayed autonomous AI cron job"),
        stubTool("search_conversations", "Searching chats", "Search past chat conversations"),
        stubTool("github.issues.list", "Listing issues", "List GitHub repository issues")
    )

    @Test
    fun `defers specialized tools until searched when catalog exceeds threshold`() {
        val catalog = realisticCatalog()
        assertTrue(ToolDiscoveryEngine.shouldDeferTools(catalog))

        val initial = ToolDiscoveryEngine.selectActiveTools(catalog, unlockedIds = emptySet())
        val initialIds = initial.map { it.id }.toSet()
        assertEquals(ToolDiscoveryEngine.TOOL_SEARCH_ID, initial.first().id)
        assertTrue("web.search" in initialIds)
        assertFalse("google.gmail.send" in initialIds)
        assertFalse("adb.logcat" in initialIds)
        assertFalse("doc.create" in initialIds)

        val unlocked = ToolDiscoveryEngine.selectActiveTools(
            catalog,
            unlockedIds = setOf("google.gmail.send", "doc.create")
        ).map { it.id }.toSet()
        assertTrue("google.gmail.send" in unlocked)
        assertTrue("doc.create" in unlocked)
        assertFalse("adb.logcat" in unlocked)
    }

    @Test
    fun `search discovers accurate tools across intent synonyms and categories`() {
        val catalog = realisticCatalog()

        val emailMatches = ToolDiscoveryEngine.search(query = "send email to friend", tools = catalog)
        assertTrue(emailMatches.matches.any { it.tool.id == "google.gmail.send" })

        val excelMatches = ToolDiscoveryEngine.search(query = "export excel xlsx report", tools = catalog)
        assertTrue(excelMatches.matches.any { it.tool.id == "doc.create" })

        val adbMatches = ToolDiscoveryEngine.search(query = "android crash logcat", tools = catalog)
        assertEquals("adb.logcat", adbMatches.matches.first().tool.id)

        val catMatches = ToolDiscoveryEngine.search(query = "", category = "study", tools = catalog)
        assertEquals(setOf("study.create_deck", "quiz.create"), catMatches.matches.map { it.tool.id }.toSet())

        // Deferred-first search: common words ("search") shouldn't let already-loaded Core tools
        // (web.search, code.grep) crowd out deferred specialized tools (search_conversations, github/gmail).
        val searchMatches = ToolDiscoveryEngine.search(query = "search email", tools = catalog)
        assertTrue(searchMatches.matches.none { it.tool.id == "web.search" })
        assertTrue(searchMatches.matches.any { it.tool.id == "google.gmail.read" })

        // Browse-all overview query works cleanly
        val browseAll = ToolDiscoveryEngine.search(query = "what tools", tools = catalog)
        assertTrue(browseAll.isCatalogOverview)
        assertTrue(browseAll.matches.isNotEmpty())
        assertTrue(browseAll.matches.none { it.tool.id in ToolDiscoveryEngine.CORE_ALWAYS_LOADED_IDS })
    }

    @Test
    fun `formatTextToolCatalog renders active and unlocked schemas for non-native tool models`() {
        val catalog = realisticCatalog()
        val active = ToolDiscoveryEngine.selectActiveTools(catalog, unlockedIds = setOf("google.gmail.send"))
        val textCatalog = ToolDiscoveryEngine.formatTextToolCatalog(active)
        assertTrue(textCatalog.contains("tool.search("))
        assertTrue(textCatalog.contains("google.gmail.send(to*,subject*,body*)"))
    }

    @Test
    fun `AgentStepMapper and AgentTimelinePlanner produce clean UI step card records for tool search`() {
        val runningRecord = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "call-1",
                title = "Finding tools",
                state = AgentActivity.State.RUNNING,
                toolId = ToolDiscoveryEngine.TOOL_SEARCH_ID,
                actionDetail = "send email",
                toolArgsJson = """{"query":"send email"}""",
                startedAtEpochMs = 100L
            )
        )
        assertEquals(AgentStepRecord.TYPE_TOOL_SEARCH, runningRecord.type)
        assertEquals("Finding tools: send email", runningRecord.label)

        val doneRecord = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "call-1",
                title = "Found 2 tools",
                state = AgentActivity.State.DONE,
                toolId = ToolDiscoveryEngine.TOOL_SEARCH_ID,
                actionDetail = "send email",
                detail = "Found and unlocked 2 tool(s)...",
                startedAtEpochMs = 100L,
                finishedAtEpochMs = 250L
            )
        )
        assertEquals(AgentStepRecord.TYPE_TOOL_SEARCH, doneRecord.type)
        assertTrue(doneRecord.label.startsWith("Found 2 tools"))

        val summary = AgentTimelinePlanner.summarizePhaseRootLabel(listOf(doneRecord))
        assertTrue("Summary was: $summary", summary.contains("Found tools"))
    }

    @Test
    fun `ToolUsingAgent unlocks searched tools for subsequent steps and records tool_search card`() = runBlocking {
        val registry = InMemoryToolRegistry()
        val catalogWithoutSearch = realisticCatalog().filterNot { it.id == ToolDiscoveryEngine.TOOL_SEARCH_ID }
        val searchTool = ToolSearchTool { catalogWithoutSearch + stubTool(ToolDiscoveryEngine.TOOL_SEARCH_ID) }
        val fullCatalog = listOf(searchTool) + catalogWithoutSearch
        registry.registerAll(fullCatalog)

        val seenToolSetsPerCall = mutableListOf<List<String>>()
        var turnIndex = 0
        val fakeProvider = object : AIProvider {
            override val id: String = "fake"
            override val displayName: String = "Fake"
            override suspend fun listModels(): List<Model> = emptyList()
            override suspend fun complete(request: CompletionRequest): Completion =
                Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "Email sent successfully."), request.model.id)
            override fun stream(request: CompletionRequest): Flow<StreamEvent> = flow {
                seenToolSetsPerCall += request.tools.map { it.id }
                turnIndex++
                when (turnIndex) {
                    1 -> {
                        emit(
                            StreamEvent.ToolCallRequested(
                                callId = "tc-search",
                                toolId = ToolDiscoveryEngine.TOOL_SEARCH_ID,
                                argumentsJson = """{"query":"send gmail email"}"""
                            )
                        )
                        emit(StreamEvent.Completed)
                    }
                    2 -> {
                        emit(
                            StreamEvent.ToolCallRequested(
                                callId = "tc-gmail",
                                toolId = "google.gmail.send",
                                argumentsJson = """{"to":"a@b.com","subject":"Hi","body":"Hello"}"""
                            )
                        )
                        emit(StreamEvent.Completed)
                    }
                    else -> {
                        emit(StreamEvent.Delta("Email sent successfully."))
                        emit(StreamEvent.Completed)
                    }
                }
            }
        }

        val executor = DefaultToolExecutor(
            registry = registry,
            permissions = SessionPermissionManager(),
            logger = null,
            maxRetries = 0
        )
        val agent = ToolUsingAgent(
            provider = fakeProvider,
            model = Model(
                id = "test-model",
                displayName = "Test Model",
                contextWindowTokens = 64_000,
                supportsTools = true
            ),
            toolRegistry = registry,
            toolExecutor = executor
        )

        val events = agent.run(
            AgentGoal(
                instruction = "Send an email to a@b.com",
                conversationId = "conv-1"
            )
        ).toList()

        assertEquals(3, seenToolSetsPerCall.size)
        // Step 1: deferred tools NOT loaded yet
        assertTrue(ToolDiscoveryEngine.TOOL_SEARCH_ID in seenToolSetsPerCall[0])
        assertFalse("google.gmail.send" in seenToolSetsPerCall[0])

        // Step 2: google.gmail.send unlocked immediately after tool.search
        assertTrue("google.gmail.send" in seenToolSetsPerCall[1])

        val searchDoneActivity = events.filterIsInstance<AgentEvent.ActivityUpdated>()
            .last { it.activity.toolId == ToolDiscoveryEngine.TOOL_SEARCH_ID }
        assertTrue(searchDoneActivity.activity.title.startsWith("Found "))
        assertFalse(
            searchDoneActivity.activity.detail.orEmpty().contains(ToolDiscoveryEngine.UNLOCKED_MARKER_PREFIX)
        )
    }

    @Test
    fun `ToolUsingAgent keeps preUnlockedToolIds loaded on Step 1 across follow-up user turns`() = runBlocking {
        val registry = InMemoryToolRegistry()
        val catalogWithoutSearch = realisticCatalog().filterNot { it.id == ToolDiscoveryEngine.TOOL_SEARCH_ID }
        val searchTool = ToolSearchTool { catalogWithoutSearch + stubTool(ToolDiscoveryEngine.TOOL_SEARCH_ID) }
        registry.registerAll(listOf(searchTool) + catalogWithoutSearch)

        val step1Tools = mutableListOf<String>()
        val fakeProvider = object : AIProvider {
            override val id: String = "fake"
            override val displayName: String = "Fake"
            override suspend fun listModels(): List<Model> = emptyList()
            override suspend fun complete(request: CompletionRequest): Completion =
                Completion(ChatMessage(ChatMessage.Role.ASSISTANT, "Done"), request.model.id)
            override fun stream(request: CompletionRequest): Flow<StreamEvent> = flow {
                step1Tools.addAll(request.tools.map { it.id })
                emit(StreamEvent.Delta("Done"))
                emit(StreamEvent.Completed)
            }
        }
        val executor = DefaultToolExecutor(registry, SessionPermissionManager(), logger = null, maxRetries = 0)
        val agent = ToolUsingAgent(
            provider = fakeProvider,
            model = Model(id = "test-model", displayName = "Test Model", contextWindowTokens = 64_000, supportsTools = true),
            toolRegistry = registry,
            toolExecutor = executor
        )
        agent.run(
            AgentGoal(
                instruction = "Send another email",
                conversationId = "conv-2",
                preUnlockedToolIds = setOf("google.gmail.send")
            )
        ).toList()

        assertTrue("google.gmail.send" in step1Tools)
        assertFalse("adb.logcat" in step1Tools)
    }

    @Test
    fun `suggestPreUnlockedToolIds unlocks studio3d and coding suites upfront on Step 1`() {
        val fullCatalog = realisticCatalog() + listOf(
            stubTool("studio3d.build_scene"),
            stubTool("studio3d.inspect"),
            stubTool("studio3d.present"),
            stubTool("code.outline"),
            stubTool("code.patch"),
            stubTool("code.build"),
            stubTool("code.test"),
            stubTool("web.serve"),
            stubTool("browser.open")
        )
        val car3dIds = ToolDiscoveryEngine.suggestPreUnlockedToolIds(
            prompt = "ek detailed sports car ka 3d model banao",
            eligibleTools = fullCatalog
        )
        assertTrue("studio3d.build_scene" in car3dIds)
        assertTrue("studio3d.inspect" in car3dIds)
        assertTrue("studio3d.present" in car3dIds)

        val buildIds = ToolDiscoveryEngine.suggestPreUnlockedToolIds(
            prompt = "build and test a website app in workspace",
            eligibleTools = fullCatalog
        )
        assertTrue("code.patch" in buildIds)
        assertTrue("code.build" in buildIds)
        assertTrue("code.test" in buildIds)
        assertTrue("web.serve" in buildIds)
    }

    @Test
    fun `unlocked tool cap is 64 and browser atomic bundle pairs core browser actions`() {
        assertEquals(64, ToolDiscoveryEngine.MAX_UNLOCKED_TOOLS)
        val bundle = ToolDiscoveryEngine.atomicBundleFor("browser.batch")
        assertTrue("browser.open" in bundle)
        assertTrue("browser.read" in bundle)
        assertTrue("browser.click" in bundle)

        val studioBundle = ToolDiscoveryEngine.atomicBundleFor("studio3d.build_scene")
        assertTrue("studio3d.inspect" in studioBundle)
        assertTrue("studio3d.present" in studioBundle)
    }
}
