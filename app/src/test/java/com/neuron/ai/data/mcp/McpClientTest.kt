package com.neuron.ai.data.mcp

import com.neuron.ai.TestDispatchers
import com.neuron.ai.core.mcp.McpServerConfig
import com.neuron.ai.core.mcp.McpTransport
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class McpClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: McpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = McpClient(dispatchers = TestDispatchers())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `lists and calls tools over HTTP JSON-RPC and SSE`() = runBlocking {
        // initialize response
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Mcp-Session-Id", "sess-42")
                .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","capabilities":{}}}""")
        )
        // notifications/initialized
        server.enqueue(MockResponse().setResponseCode(202))
        // tools/list over SSE
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    event: message
                    data: {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"resolve_docs","description":"Finds library docs","inputSchema":{"type":"object","properties":{"query":{"type":"string"}}}}]}}
                    """.trimIndent()
                )
        )

        val cfg = McpServerConfig(
            id = "mcp-1",
            name = "Context7",
            transport = McpTransport.HTTP_SSE,
            url = server.url("/mcp").toString(),
            headers = mapOf("Authorization" to "Bearer test")
        )

        val tools = client.listTools(cfg).getOrThrow()
        assertEquals(1, tools.size)
        assertEquals("resolve_docs", tools[0].name)

        // Call tool
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"jsonrpc":"2.0","id":3,"result":{"protocolVersion":"2024-11-05"}}""")
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"Compose BOM 2024.09.02 docs loaded."}]}}"""
                )
        )

        val output = client.callTool(cfg, "resolve_docs", """{"query":"compose"}""").getOrThrow()
        assertTrue(output.contains("Compose BOM 2024.09.02"))
    }
}
