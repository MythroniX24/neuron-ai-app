package com.neuron.ai.data.mcp

import com.neuron.ai.TestDispatchers
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.mcp.McpServerConfig
import com.neuron.ai.core.mcp.McpTransport
import com.neuron.ai.data.db.McpDao
import com.neuron.ai.data.db.McpServerEntity
import com.neuron.ai.data.tool.InMemoryToolRegistry
import com.neuron.ai.data.tool.McpTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class McpServerManagerAndToolsTest {

    private class FakeMcpDao : McpDao {
        private val store = MutableStateFlow<List<McpServerEntity>>(emptyList())

        override fun observeAll(): Flow<List<McpServerEntity>> =
            store.map { it.sortedByDescending { e -> e.createdAtEpochMs } }

        override suspend fun getAll(): List<McpServerEntity> =
            store.value.sortedByDescending { it.createdAtEpochMs }

        override suspend fun getById(id: String): McpServerEntity? =
            store.value.firstOrNull { it.id == id }

        override suspend fun upsert(server: McpServerEntity) {
            store.value = store.value.filterNot { it.id == server.id } + server
        }

        override suspend fun delete(id: String) {
            store.value = store.value.filterNot { it.id == id }
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var dao: FakeMcpDao
    private lateinit var registry: InMemoryToolRegistry
    private lateinit var manager: McpServerManager

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dao = FakeMcpDao()
        registry = InMemoryToolRegistry()
        manager = McpServerManager(
            dao = dao,
            client = McpClient(TestDispatchers),
            toolRegistry = registry,
            dispatchers = TestDispatchers
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueueInitializeAndList(toolName: String = "search_docs") {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05"}}""")
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(
                    """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"$toolName","description":"Searches library documentation","inputSchema":{"type":"object","properties":{"q":{"type":"string"}}}}]}}"""
                )
        )
    }

    private fun enqueueToolCall(replyText: String) {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"jsonrpc":"2.0","id":3,"result":{"protocolVersion":"2024-11-05"}}""")
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"$replyText"}]}}""")
        )
    }

    @Test
    fun `ai can add, list, invoke dynamic tool, update, disable, and delete MCP server`() = runBlocking {
        val tools = McpTools.all(manager).associateBy { it.id }

        // 1. Add server via AI tool
        enqueueInitializeAndList("resolve_docs")
        val url = server.url("/mcp").toString()
        val addRes = tools.getValue("mcp.add_server").execute(
            """{"name":"Context7","transport":"HTTP_SSE","url":"$url","headers":{"X-Api-Key":"secret"}}"""
        )
        assertTrue(addRes is ToolResult.Success)
        val addMsg = (addRes as ToolResult.Success).output
        assertTrue(addMsg.contains("Context7"))
        assertTrue(addMsg.contains("resolve_docs"))

        // Verify dynamic tool auto-registered in InMemoryToolRegistry
        val dynamicTool = registry.find("mcp.context7.resolve_docs")
        assertNotNull(dynamicTool)

        // 2. Call dynamic tool directly
        enqueueToolCall("Found Compose BOM 2024.09.02")
        val dynCallRes = dynamicTool!!.execute("""{"q":"compose"}""")
        assertTrue(dynCallRes is ToolResult.Success)
        assertEquals("Found Compose BOM 2024.09.02", (dynCallRes as ToolResult.Success).output)

        // 3. Call via universal mcp.call_tool bridge
        enqueueToolCall("Bridge response ok")
        val bridgeRes = tools.getValue("mcp.call_tool").execute(
            """{"server":"Context7","tool":"resolve_docs","arguments":{"q":"room"}}"""
        )
        assertTrue(bridgeRes is ToolResult.Success)
        assertEquals("Bridge response ok", (bridgeRes as ToolResult.Success).output)

        // 4. List servers cleanly
        val listRes = tools.getValue("mcp.list_servers").execute("{}") as ToolResult.Success
        assertTrue(listRes.output.contains("Context7"))
        assertTrue(listRes.output.contains("resolve_docs"))

        // 5. Disable server via mcp.update_server -> dynamic tool must unregister
        val disableRes = tools.getValue("mcp.update_server").execute(
            """{"server":"Context7","enabled":false}"""
        )
        assertTrue(disableRes is ToolResult.Success)
        assertNull(registry.find("mcp.context7.resolve_docs"))

        // 6. Re-enable & re-sync with a renamed tool -> old dynamic tool cleared, new registered
        enqueueInitializeAndList("get_library_docs")
        val enableRes = tools.getValue("mcp.update_server").execute(
            """{"server":"Context7","enabled":true}"""
        )
        assertTrue(enableRes is ToolResult.Success)
        assertNull(registry.find("mcp.context7.resolve_docs"))
        assertNotNull(registry.find("mcp.context7.get_library_docs"))

        // 7. Delete server -> completely removed & unregistered
        val delRes = tools.getValue("mcp.delete_server").execute("""{"server":"Context7"}""")
        assertTrue(delRes is ToolResult.Success)
        assertNull(registry.find("mcp.context7.get_library_docs"))
        assertTrue(manager.listServers().isEmpty())
    }

    @Test
    fun `mcp tools validate missing args and missing servers cleanly`() = runBlocking {
        val tools = McpTools.all(manager).associateBy { it.id }

        assertTrue(tools.getValue("mcp.add_server").execute("{}") is ToolResult.Failure)
        assertTrue(tools.getValue("mcp.add_server").execute("""{"name":"Bad","transport":"HTTP_SSE"}""") is ToolResult.Failure)
        assertTrue(tools.getValue("mcp.add_server").execute("""{"name":"BadStdio","transport":"STDIO"}""") is ToolResult.Failure)
        assertTrue(tools.getValue("mcp.update_server").execute("""{"server":"Nope"}""") is ToolResult.Failure)
        assertTrue(tools.getValue("mcp.delete_server").execute("""{"server":"Nope"}""") is ToolResult.Failure)
        assertTrue(tools.getValue("mcp.call_tool").execute("""{"server":"Nope","tool":"x"}""") is ToolResult.Failure)
    }

    @Test
    fun `server slug normalizes unicode punctuation and empty fallback cleanly`() {
        val s1 = McpServerConfig(id = "mcp-12345678", name = "My GitHub & Notion 🚀", transport = McpTransport.HTTP_SSE)
        assertEquals("my_github_notion", s1.slug)

        val s2 = McpServerConfig(id = "mcp-abcdef99", name = "!!!", transport = McpTransport.STDIO)
        assertEquals("mcp-abcdef99", s2.slug)
    }
}
