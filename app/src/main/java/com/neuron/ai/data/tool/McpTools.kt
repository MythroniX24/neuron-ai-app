package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.mcp.McpTransport
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.data.mcp.McpServerManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Built-in MCP management & universal invocation tools so the AI can
 * list, add, edit, delete, sync, and execute MCP servers on the user's behalf.
 */
object McpTools {

    private val json = Json { ignoreUnknownKeys = true }

    fun all(
        manager: McpServerManager,
        permissions: PermissionManager? = null
    ): List<Tool> = listOf(
        ListServers(manager),
        AddServer(manager, permissions),
        UpdateServer(manager, permissions),
        DeleteServer(manager),
        CallTool(manager, permissions)
    )

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }

    private fun parseStringList(obj: JsonObject, key: String): List<String>? {
        val arr = obj[key] as? JsonArray ?: return null
        return arr.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { s -> s.isNotBlank() } }
    }

    private fun parseHeaders(obj: JsonObject, key: String): Map<String, String>? {
        val h = obj[key] as? JsonObject ?: return null
        return h.entries.mapNotNull { (k, v) ->
            val valStr = (v as? JsonPrimitive)?.content ?: return@mapNotNull null
            if (k.isBlank()) null else k.trim() to valStr.trim()
        }.toMap()
    }

    class ListServers(private val manager: McpServerManager) : Tool {
        override val id = "mcp.list_servers"
        override val title = "Checking MCP servers"
        override val description =
            "Lists all configured MCP servers, their status, transport, and discovered tools."
        override val requiredCapabilities = emptySet<Capability>()
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val servers = manager.listServers()
            if (servers.isEmpty()) {
                return ToolResult.Success("No MCP servers configured yet.")
            }
            val summary = servers.joinToString("\n\n") { s ->
                val state = if (s.enabled) "Active" else "Disabled"
                val endpoint = if (s.transport == McpTransport.HTTP_SSE) s.url else "${s.command} ${s.args.joinToString(" ")}".trim()
                val toolNames = if (s.tools.isEmpty()) "None synced" else s.tools.joinToString(", ") { it.name }
                val errLine = s.lastError?.let { "\n  Error: $it" }.orEmpty()
                "${s.name} ($state · ${s.transport.label})\n  Endpoint: $endpoint\n  Tools (${s.tools.size}): $toolNames$errLine"
            }
            return ToolResult.Success(summary)
        }
    }

    class AddServer(
        private val manager: McpServerManager,
        private val permissions: PermissionManager? = null
    ) : Tool {
        override val id = "mcp.add_server"
        override val title = "Adding MCP server"
        override val description =
            "Adds a new MCP server (remote HTTP/SSE URL or local stdio command), syncs its tools, " +
                "and registers them immediately so you can use them."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 35_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"name":{"type":"string","description":"Friendly server name"},"transport":{"type":"string","enum":["HTTP_SSE","STDIO"],"description":"Transport type"},"url":{"type":"string","description":"HTTPS endpoint for HTTP_SSE"},"command":{"type":"string","description":"Shell executable for STDIO"},"args":{"type":"array","items":{"type":"string"}},"headers":{"type":"object","description":"Optional HTTP headers like Authorization","additionalProperties":true}},"required":["name"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val name = str(obj, "name") ?: return ToolResult.Failure("Missing server name.")
            val transportStr = str(obj, "transport")?.uppercase()
            val url = str(obj, "url").orEmpty()
            val command = str(obj, "command").orEmpty()
            val transport = when {
                transportStr == "STDIO" || (transportStr == null && command.isNotBlank() && url.isBlank()) ->
                    McpTransport.STDIO
                else -> McpTransport.HTTP_SSE
            }
            if (transport == McpTransport.HTTP_SSE && url.isBlank()) {
                return ToolResult.Failure("HTTP_SSE MCP server requires a valid url.")
            }
            if (transport == McpTransport.STDIO && command.isBlank()) {
                return ToolResult.Failure("STDIO MCP server requires a command.")
            }
            if (transport == McpTransport.STDIO && permissions != null) {
                val allowed = permissions.request(
                    capability = Capability.TERMINAL,
                    reason = "Allow registering STDIO MCP server '$name' to run command '$command'?",
                    requestedBy = id,
                    riskLevel = RiskLevel.ELEVATED
                )
                if (!allowed) {
                    return ToolResult.Failure("Terminal permission denied for STDIO MCP server '$name'.")
                }
            }
            val args = parseStringList(obj, "args") ?: emptyList()
            val headers = parseHeaders(obj, "headers") ?: emptyMap()

            val created = manager.addServer(
                name = name,
                transport = transport,
                url = url,
                command = command,
                args = args,
                headers = headers,
                enabled = true
            )
            val toolSummary = if (created.tools.isNotEmpty()) {
                "Discovered ${created.tools.size} tool(s): ${created.tools.joinToString(", ") { it.name }}"
            } else if (!created.lastError.isNullOrBlank()) {
                "Added, but tool sync failed: ${created.lastError}"
            } else {
                "Added server with 0 tools."
            }
            return ToolResult.Success("Added MCP server '${created.name}' (${created.transport.label}). $toolSummary")
        }
    }

    class UpdateServer(
        private val manager: McpServerManager,
        private val permissions: PermissionManager? = null
    ) : Tool {
        override val id = "mcp.update_server"
        override val title = "Updating MCP server"
        override val description =
            "Edits an existing MCP server by server name or id (URL, command, args, headers, or enabled flag) and re-syncs tools."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 35_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"server":{"type":"string","description":"Existing server name or id"},"name":{"type":"string"},"url":{"type":"string"},"command":{"type":"string"},"args":{"type":"array","items":{"type":"string"}},"headers":{"type":"object"},"enabled":{"type":"boolean"}},"required":["server"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val targetKey = str(obj, "server") ?: str(obj, "id") ?: str(obj, "name")
                ?: return ToolResult.Failure("Specify which server to update.")
            val existing = manager.findByIdOrName(targetKey)
                ?: return ToolResult.Failure("MCP server '$targetKey' not found.")
            val enabled = (obj["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
            if (existing.transport == McpTransport.STDIO && permissions != null && enabled != false) {
                val cmdPreview = str(obj, "command") ?: existing.command
                val allowed = permissions.request(
                    capability = Capability.TERMINAL,
                    reason = "Allow updating/enabling STDIO MCP server '${existing.name}' ($cmdPreview)?",
                    requestedBy = id,
                    riskLevel = RiskLevel.ELEVATED
                )
                if (!allowed) {
                    return ToolResult.Failure("Terminal permission denied for STDIO MCP server '${existing.name}'.")
                }
            }

            val updated = manager.updateServer(
                id = existing.id,
                name = str(obj, "name"),
                url = str(obj, "url"),
                command = str(obj, "command"),
                args = parseStringList(obj, "args"),
                headers = parseHeaders(obj, "headers"),
                enabled = enabled
            ) ?: return ToolResult.Failure("Failed to update MCP server.")

            val state = if (updated.enabled) "Active (${updated.tools.size} tools)" else "Disabled"
            val errSuffix = updated.lastError?.let { " · Warning: $it" }.orEmpty()
            return ToolResult.Success("Updated MCP server '${updated.name}' — $state$errSuffix")
        }
    }

    class DeleteServer(private val manager: McpServerManager) : Tool {
        override val id = "mcp.delete_server"
        override val title = "Removing MCP server"
        override val description =
            "Deletes a configured MCP server by name or id and unregisters its tools."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"server":{"type":"string","description":"Server name or id to delete"}},"required":["server"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val key = str(obj, "server") ?: str(obj, "id") ?: str(obj, "name")
                ?: return ToolResult.Failure("Specify which MCP server to remove.")
            val target = manager.findByIdOrName(key)
                ?: return ToolResult.Failure("MCP server '$key' not found.")
            manager.deleteServer(target.id)
            return ToolResult.Success("Removed MCP server '${target.name}' and unregistered its tools.")
        }
    }

    class CallTool(
        private val manager: McpServerManager,
        private val permissions: PermissionManager? = null
    ) : Tool {
        override val id = "mcp.call_tool"
        override val title = "Calling MCP tool"
        override val description =
            "Calls a specific tool on a configured MCP server when its dynamic mcp.<server>.<tool> alias is not used."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 35_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"server":{"type":"string"},"tool":{"type":"string"},"arguments":{"type":"object"}},"required":["server","tool"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val server = str(obj, "server") ?: return ToolResult.Failure("Missing server name.")
            val toolName = str(obj, "tool") ?: return ToolResult.Failure("Missing tool name.")
            val innerArgs = (obj["arguments"] as? JsonObject)?.toString() ?: "{}"

            val matchedServer = manager.findByIdOrName(server)
            if (matchedServer?.transport == McpTransport.STDIO && permissions != null) {
                val allowed = permissions.request(
                    capability = Capability.TERMINAL,
                    reason = "Allow STDIO MCP server '${matchedServer.name}' to execute tool '$toolName'?",
                    requestedBy = id,
                    riskLevel = RiskLevel.ELEVATED
                )
                if (!allowed) {
                    return ToolResult.Failure("Terminal permission denied for STDIO MCP server '${matchedServer.name}'.")
                }
            }

            return manager.callTool(server, toolName, innerArgs).fold(
                onSuccess = { ToolResult.Success(it) },
                onFailure = { ToolResult.Failure(it.message ?: "MCP call failed.") }
            )
        }
    }
}
