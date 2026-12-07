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
        client = McpClient(dispatchers = TestDispatchers)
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

    @Test
    fun `surfaces rpc error, http failure, invalid url, and tool isError cleanly`() = runBlocking {
        // 1. Invalid URL rejected
        val invalidUrlCfg = McpServerConfig(id = "bad", name = "Bad", transport = McpTransport.HTTP_SSE, url = "ftp://bad")
        assertTrue(client.listTools(invalidUrlCfg).isFailure)

        // 2. Blank stdio command rejected
        val blankCmdCfg = McpServerConfig(id = "cmd", name = "Stdio", transport = McpTransport.STDIO, command = " ")
        assertTrue(client.listTools(blankCmdCfg).isFailure)

        // 3. HTTP 500 error during initialize
        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
        val httpCfg = McpServerConfig(
            id = "mcp-err",
            name = "Broken",
            transport = McpTransport.HTTP_SSE,
            url = server.url("/mcp").toString()
        )
        val httpRes = client.listTools(httpCfg)
        assertTrue(httpRes.isFailure)
        assertTrue(httpRes.exceptionOrNull()!!.message!!.contains("500"))

        // 4. Tool returns isError=true inside result
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"jsonrpc":"2.0","id":1,"result":{}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"jsonrpc":"2.0","id":2,"result":{"isError":true,"content":[{"type":"text","text":"Permission denied on repo"}]}}""")
        )
        val callErr = client.callTool(httpCfg, "read", "{}")
        assertTrue(callErr.isFailure)
        assertTrue(callErr.exceptionOrNull()!!.message!!.contains("Permission denied"))
    }

    @Test
    fun `formatMcpCallResult handles resource blocks and structuredContent cleanly`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val el = json.parseToJsonElement(
            """{"content":[{"type":"resource","resource":{"uri":"file:///notes.md","text":"Hello world"}}]}"""
        ) as kotlinx.serialization.json.JsonObject
        val out = client.formatMcpCallResult(el)
        assertTrue(out.contains("Resource: file:///notes.md"))
        assertTrue(out.contains("Hello world"))

        val structuredEl = json.parseToJsonElement(
            """{"structuredContent":{"status":"ok","count":3}}"""
        ) as kotlinx.serialization.json.JsonObject
        val sOut = client.formatMcpCallResult(structuredEl)
        assertTrue(sOut.contains("status: ok"))
        assertTrue(sOut.contains("count: 3"))
    }
}
