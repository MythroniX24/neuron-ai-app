package com.neuron.ai.data.mcp

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.mcp.McpDiscoveredTool
import com.neuron.ai.core.mcp.McpServerConfig
import com.neuron.ai.core.mcp.McpTransport
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight Model Context Protocol (MCP) JSON-RPC 2.0 client supporting
 * Streamable HTTP / SSE endpoints and local Stdio shell servers.
 */
class McpClient(
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val rpcId = AtomicInteger(1)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun listTools(server: McpServerConfig): Result<List<McpDiscoveredTool>> =
        withContext(dispatchers.io) {
            runCatching {
                when (server.transport) {
                    McpTransport.HTTP_SSE -> listToolsHttp(server)
                    McpTransport.STDIO -> listToolsStdio(server)
                }
            }
        }

    suspend fun callTool(
        server: McpServerConfig,
        toolName: String,
        argumentsJson: String
    ): Result<String> = withContext(dispatchers.io) {
        runCatching {
            val argsObj = runCatching {
                val parsed = json.parseToJsonElement(argumentsJson)
                if (parsed is JsonObject) parsed else buildJsonObject {}
            }.getOrDefault(buildJsonObject {})

            when (server.transport) {
                McpTransport.HTTP_SSE -> callToolHttp(server, toolName, argsObj)
                McpTransport.STDIO -> callToolStdio(server, toolName, argsObj)
            }
        }
    }

    private fun listToolsHttp(server: McpServerConfig): List<McpDiscoveredTool> {
        val sessionId = initializeHttp(server)
        val reqObj = rpcRequest(method = "tools/list", params = buildJsonObject {})
        val respObj = postJsonRpcHttp(server, reqObj, sessionId)
        extractRpcError(respObj)?.let { error(it) }
        val toolsArr = respObj["result"]?.jsonObject?.get("tools")?.jsonArray ?: JsonArray(emptyList())
        return parseToolsArray(toolsArr)
    }

    private fun callToolHttp(
        server: McpServerConfig,
        toolName: String,
        argsObj: JsonObject
    ): String {
        val sessionId = initializeHttp(server)
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", argsObj)
        }
        val respObj = postJsonRpcHttp(server, rpcRequest("tools/call", params), sessionId)
        extractRpcError(respObj)?.let { error(it) }
        val resultObj = respObj["result"]?.jsonObject ?: return "Completed with empty response."
        return formatMcpCallResult(resultObj)
    }

    private fun validateHttpUrl(rawUrl: String): String {
        val url = rawUrl.trim()
        val uri = java.net.URI(url)
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "10.0.2.2"
        require(scheme == "https" || (scheme == "http" && isLoopback)) {
            "MCP HTTP endpoints must use https:// (or http:// on localhost/127.0.0.1): $url"
        }
        return url
    }

    private fun initializeHttp(server: McpServerConfig): String? {
        val url = validateHttpUrl(server.url)
        val initReq = rpcRequest(
            method = "initialize",
            params = buildJsonObject {
                put("protocolVersion", "2024-11-05")
                put("capabilities", buildJsonObject {})
                put("clientInfo", buildJsonObject {
                    put("name", "Neuron-AI")
                    put("version", "1.0")
                })
            }
        )
        val (respObj, sessionId) = postJsonRpcHttpWithHeaders(server, initReq, sessionId = null)
        extractRpcError(respObj)?.let { error("MCP initialize failed: $it") }
        // Fire notifications/initialized best-effort per MCP lifecycle spec.
        runCatching {
            val notifyBody = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
            }.toString()
            val reqBuilder = Request.Builder()
                .url(url)
                .post(notifyBody.toRequestBody(jsonMediaType))
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
            server.headers.forEach { (k, v) ->
                if (k.isNotBlank() && !k.equals("Content-Type", ignoreCase = true) && !k.equals("Mcp-Session-Id", ignoreCase = true)) {
                    reqBuilder.header(k, v)
                }
            }
            if (!sessionId.isNullOrBlank()) reqBuilder.header("Mcp-Session-Id", sessionId)
            httpClient.newCall(reqBuilder.build()).execute().close()
        }
        return sessionId
    }

    private fun postJsonRpcHttp(
        server: McpServerConfig,
        payload: JsonObject,
        sessionId: String?
    ): JsonObject = postJsonRpcHttpWithHeaders(server, payload, sessionId).first

    private fun postJsonRpcHttpWithHeaders(
        server: McpServerConfig,
        payload: JsonObject,
        sessionId: String?
    ): Pair<JsonObject, String?> {
        val url = validateHttpUrl(server.url)
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
        server.headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() &&
                !k.equals("Content-Type", ignoreCase = true) &&
                !k.equals("Mcp-Session-Id", ignoreCase = true)
            ) {
                reqBuilder.header(k, v)
            }
        }
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.header("Mcp-Session-Id", sessionId)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val newSessionId = resp.header("Mcp-Session-Id") ?: sessionId
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}: ${rawBody.take(240)}")
            }
            val parsed = parseJsonOrSse(rawBody)
                ?: error("Unrecognized MCP response format (${rawBody.take(160)})")
            return parsed to newSessionId
        }
    }

    private suspend fun listToolsStdio(server: McpServerConfig): List<McpDiscoveredTool> {
        val response = runStdioSession(
            server = server,
            followUpRequest = rpcRequest("tools/list", buildJsonObject {})
        )
        extractRpcError(response)?.let { error(it) }
        val toolsArr = response["result"]?.jsonObject?.get("tools")?.jsonArray ?: JsonArray(emptyList())
        return parseToolsArray(toolsArr)
    }

    private suspend fun callToolStdio(
        server: McpServerConfig,
        toolName: String,
        argsObj: JsonObject
    ): String {
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", argsObj)
        }
        val response = runStdioSession(
            server = server,
            followUpRequest = rpcRequest("tools/call", params)
        )
        extractRpcError(response)?.let { error(it) }
        val resultObj = response["result"]?.jsonObject ?: return "Completed with empty response."
        return formatMcpCallResult(resultObj)
    }

    private suspend fun runStdioSession(
        server: McpServerConfig,
        followUpRequest: JsonObject
    ): JsonObject = withTimeout(30_000L) {
        val cmdParts = buildList {
            val trimmed = server.command.trim()
            require(trimmed.isNotBlank()) { "MCP stdio command is blank." }
            add(trimmed)
            addAll(server.args.filter { it.isNotBlank() })
        }
        val process = ProcessBuilder(cmdParts)
            .redirectErrorStream(false)
            .start()
        val stderrThread = Thread {
            runCatching {
                val buf = ByteArray(1024)
                while (process.errorStream.read(buf) > 0) {
                    // Drain stderr so verbose child logs never fill the pipe buffer.
                }
            }
        }.apply {
            isDaemon = true
            name = "mcp-stderr-drain"
            start()
        }
        val cancelWatcher = launch {
            try {
                awaitCancellation()
            } finally {
                runCatching { process.inputStream.close() }
                runCatching { process.outputStream.close() }
                runCatching { process.errorStream.close() }
                runCatching { process.destroyForcibly() }
            }
        }
        try {
            val writer = BufferedWriter(OutputStreamWriter(process.outputStream))
            val reader = BufferedReader(InputStreamReader(process.inputStream))

            val initId = rpcId.getAndIncrement()
            val initMsg = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", initId)
                put("method", "initialize")
                put("params", buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject {
                        put("name", "Neuron-AI")
                        put("version", "1.0")
                    })
                })
            }
            writer.write(initMsg.toString())
            writer.newLine()
            writer.flush()

            val initResp = readRpcResponseForId(reader, initId)
                ?: error("Stdio MCP server did not respond to initialize.")
            extractRpcError(initResp)?.let { error("MCP initialize failed: $it") }

            val initializedNotif = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
            }
            writer.write(initializedNotif.toString())
            writer.newLine()
            writer.flush()

            val targetId = followUpRequest["id"]?.jsonPrimitive?.content?.toIntOrNull()
            writer.write(followUpRequest.toString())
            writer.newLine()
            writer.flush()

            readRpcResponseForId(reader, targetId)
                ?: error("Stdio MCP server closed without responding.")
        } finally {
            cancelWatcher.cancel()
            runCatching { process.inputStream.close() }
            runCatching { process.outputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.destroyForcibly() }
            runCatching { stderrThread.join(250L) }
            logger?.d("MCP", "Closed stdio MCP session for ${server.name}")
        }
    }

    private fun readRpcResponseForId(reader: BufferedReader, expectedId: Int?): JsonObject? {
        while (true) {
            val line = reader.readLine() ?: return null
            val trimmed = line.trim()
            if (!trimmed.startsWith("{")) continue
            val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
            val respId = obj["id"]?.jsonPrimitive?.content?.toIntOrNull()
            if (expectedId == null) {
                if (obj.containsKey("result") || obj.containsKey("error") || respId != null) return obj
            } else if (respId == expectedId) {
                return obj
            }
        }
    }

    internal fun parseJsonOrSse(raw: String): JsonObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            return runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
        }
        // SSE format (`data: ...` potentially spanning multiple data lines per event).
        var lastObj: JsonObject? = null
        val dataBuf = StringBuilder()
        fun flushEvent() {
            val payload = dataBuf.toString().trim()
            dataBuf.setLength(0)
            if (payload.startsWith("{") && payload != "[DONE]") {
                val parsed = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull()
                if (parsed != null && (parsed.containsKey("result") || parsed.containsKey("error") || parsed.containsKey("id"))) {
                    lastObj = parsed
                }
            }
        }
        for (line in trimmed.lineSequence()) {
            val l = line.trimEnd('\r')
            if (l.isBlank()) {
                flushEvent()
            } else if (l.startsWith("data:")) {
                val piece = l.removePrefix("data:").trimStart()
                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                dataBuf.append(piece)
            }
        }
        flushEvent()
        return lastObj
    }

    private fun parseToolsArray(arr: JsonArray): List<McpDiscoveredTool> =
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
            val schema = obj["inputSchema"]?.toString()
                ?: obj["parameters"]?.toString()
                ?: """{"type":"object","properties":{}}"""
            McpDiscoveredTool(name = name, description = desc, inputSchemaJson = schema)
        }

    internal fun formatMcpCallResult(resultObj: JsonObject): String {
        val isError = resultObj["isError"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() == true
        val contentArr = resultObj["content"] as? JsonArray
        val lines = mutableListOf<String>()
        contentArr?.forEach { el ->
            val item = el as? JsonObject ?: return@forEach
            val type = item["type"]?.jsonPrimitive?.content ?: "text"
            when (type) {
                "text" -> item["text"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { lines += it }
                "resource" -> {
                    val uri = item["resource"]?.jsonObject?.get("uri")?.jsonPrimitive?.content
                    val text = item["resource"]?.jsonObject?.get("text")?.jsonPrimitive?.content
                    if (!uri.isNullOrBlank()) lines += "Resource: $uri"
                    if (!text.isNullOrBlank()) lines += text
                }
                else -> lines += "[$type content returned]"
            }
        }
        val combined = lines.joinToString("\n\n").trim()
        if (isError) {
            error(combined.ifBlank { "MCP tool returned an error." })
        }
        if (combined.isNotBlank()) return combined
        val structured = resultObj["structuredContent"]
        if (structured != null) return formatStructuredText(structured)
        return "Completed."
    }

    private fun formatStructuredText(el: JsonElement): String = when (el) {
        is JsonObject -> el.entries.joinToString("\n") { (k, v) ->
            val valStr = (v as? JsonPrimitive)?.content ?: v.toString()
            "$k: $valStr"
        }
        is JsonArray -> el.joinToString("\n") { formatStructuredText(it) }
        is JsonPrimitive -> el.content
    }

    private fun extractRpcError(obj: JsonObject): String? {
        val err = obj["error"] as? JsonObject ?: return null
        val msg = err["message"]?.jsonPrimitive?.content ?: "MCP error"
        val code = err["code"]?.jsonPrimitive?.content
        return if (code != null) "$msg (code $code)" else msg
    }

    private fun rpcRequest(method: String, params: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", rpcId.getAndIncrement())
        put("method", method)
        put("params", params)
    }
}
