package com.neuron.ai.data.mcp

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolRegistry
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.mcp.McpDiscoveredTool
import com.neuron.ai.core.mcp.McpServerConfig
import com.neuron.ai.core.mcp.McpTransport
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.db.McpDao
import com.neuron.ai.data.db.McpServerEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Manages persisted MCP servers, syncs their live tool schemas over HTTP/SSE or Stdio,
 * and exposes every discovered tool dynamically in [ToolRegistry].
 */
class McpServerManager(
    private val dao: McpDao,
    private val client: McpClient,
    private val toolRegistry: ToolRegistry,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val registryMutex = Mutex()
    private val registeredDynamicIds = mutableSetOf<String>()

    val servers: Flow<List<McpServerConfig>> = dao.observeAll().map { list ->
        list.map { it.toDomain() }
    }

    suspend fun listServers(): List<McpServerConfig> = withContext(dispatchers.io) {
        dao.getAll().map { it.toDomain() }
    }

    suspend fun findByIdOrName(idOrName: String): McpServerConfig? = withContext(dispatchers.io) {
        val q = idOrName.trim()
        val all = dao.getAll().map { it.toDomain() }
        all.firstOrNull { it.id == q }
            ?: all.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: all.firstOrNull { it.slug.equals(q, ignoreCase = true) }
    }

    suspend fun addServer(
        name: String,
        transport: McpTransport,
        url: String = "",
        command: String = "",
        args: List<String> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        enabled: Boolean = true
    ): McpServerConfig = withContext(dispatchers.io) {
        val cleanName = name.trim().ifBlank { "MCP Server" }
        val config = McpServerConfig(
            id = "mcp-" + UUID.randomUUID().toString().take(8),
            name = cleanName,
            transport = transport,
            url = url.trim(),
            command = command.trim(),
            args = args,
            headers = headers,
            enabled = enabled,
            createdAtEpochMs = System.currentTimeMillis()
        )
        dao.upsert(config.toEntity())
        val synced = if (enabled) syncServer(config.id) ?: config else config
        syncToolsIntoRegistry()
        synced
    }

    suspend fun updateServer(
        id: String,
        name: String? = null,
        transport: McpTransport? = null,
        url: String? = null,
        command: String? = null,
        args: List<String>? = null,
        headers: Map<String, String>? = null,
        enabled: Boolean? = null
    ): McpServerConfig? = withContext(dispatchers.io) {
        val current = dao.getById(id)?.toDomain() ?: return@withContext null
        val updated = current.copy(
            name = name?.trim()?.takeIf { it.isNotBlank() } ?: current.name,
            transport = transport ?: current.transport,
            url = url?.trim() ?: current.url,
            command = command?.trim() ?: current.command,
            args = args ?: current.args,
            headers = headers ?: current.headers,
            enabled = enabled ?: current.enabled
        )
        dao.upsert(updated.toEntity())
        val synced = if (updated.enabled) syncServer(updated.id) ?: updated else updated
        syncToolsIntoRegistry()
        synced
    }

    suspend fun setEnabled(id: String, enabled: Boolean): McpServerConfig? {
        val updated = updateServer(id = id, enabled = enabled)
        syncToolsIntoRegistry()
        return updated
    }

    suspend fun deleteServer(id: String): Boolean = withContext(dispatchers.io) {
        val existing = dao.getById(id) ?: return@withContext false
        dao.delete(existing.id)
        syncToolsIntoRegistry()
        true
    }

    suspend fun syncServer(id: String): McpServerConfig? = withContext(dispatchers.io) {
        val server = dao.getById(id)?.toDomain() ?: return@withContext null
        val result = client.listTools(server)
        val now = System.currentTimeMillis()
        val updated = result.fold(
            onSuccess = { discovered ->
                server.copy(
                    tools = discovered,
                    lastError = null,
                    lastSyncedAtEpochMs = now
                )
            },
            onFailure = { err ->
                logger?.w("MCP", "Failed syncing ${server.name}", err)
                server.copy(
                    lastError = err.message ?: "Connection failed",
                    lastSyncedAtEpochMs = now
                )
            }
        )
        dao.upsert(updated.toEntity())
        syncToolsIntoRegistry()
        updated
    }

    suspend fun callTool(
        serverIdOrName: String,
        toolName: String,
        argumentsJson: String
    ): Result<String> {
        val server = findByIdOrName(serverIdOrName)
            ?: return Result.failure(IllegalArgumentException("MCP server '$serverIdOrName' not found."))
        if (!server.enabled) {
            return Result.failure(IllegalStateException("MCP server '${server.name}' is disabled."))
        }
        return client.callTool(server, toolName, argumentsJson)
    }

    suspend fun syncToolsIntoRegistry() = registryMutex.withLock {
        val previous = registeredDynamicIds.toList()
        previous.forEach { toolRegistry.unregister(it) }
        registeredDynamicIds.clear()

        val activeServers = dao.getAll().map { it.toDomain() }.filter { it.enabled }
        for (server in activeServers) {
            for (toolSpec in server.tools) {
                val safeToolSlug = toolSpec.name.lowercase()
                    .replace(Regex("[^a-z0-9_]+"), "_")
                    .trim('_')
                    .ifBlank { "tool" }
                val dynamicId = "mcp.${server.slug}.$safeToolSlug"
                registeredDynamicIds += dynamicId
                toolRegistry.register(DynamicMcpTool(dynamicId, server, toolSpec))
            }
        }
    }

    private inner class DynamicMcpTool(
        override val id: String,
        private val server: McpServerConfig,
        private val spec: McpDiscoveredTool
    ) : Tool {
        override val title: String = "Calling ${spec.name}"
        override val description: String =
            "[MCP: ${server.name}] ${spec.description.ifBlank { spec.name }}"
        override val requiredCapabilities: Set<Capability> = when (server.transport) {
            McpTransport.HTTP_SSE -> setOf(Capability.NETWORK)
            McpTransport.STDIO -> setOf(Capability.TERMINAL)
        }
        override val riskLevel: RiskLevel = when (server.transport) {
            McpTransport.STDIO -> RiskLevel.ELEVATED
            McpTransport.HTTP_SSE -> RiskLevel.SAFE
        }
        override val timeoutMs: Long = 30_000L
        override val parametersSchemaJson: String = spec.inputSchemaJson.ifBlank {
            """{"type":"object","properties":{}}"""
        }

        override suspend fun execute(argumentsJson: String): ToolResult {
            val latest = dao.getById(server.id)?.toDomain() ?: server
            if (!latest.enabled) {
                return ToolResult.Failure("MCP server '${latest.name}' is currently disabled.")
            }
            return client.callTool(latest, spec.name, argumentsJson).fold(
                onSuccess = { output -> ToolResult.Success(output) },
                onFailure = { err -> ToolResult.Failure(err.message ?: "MCP call failed") }
            )
        }
    }

    private fun McpServerEntity.toDomain(): McpServerConfig = McpServerConfig(
        id = id,
        name = name,
        transport = runCatching { McpTransport.valueOf(transport) }.getOrDefault(McpTransport.HTTP_SSE),
        url = url,
        command = command,
        args = runCatching { json.decodeFromString<List<String>>(argsJson) }.getOrDefault(emptyList()),
        headers = runCatching { json.decodeFromString<Map<String, String>>(headersJson) }.getOrDefault(emptyMap()),
        enabled = enabled,
        tools = runCatching { json.decodeFromString<List<McpDiscoveredTool>>(toolsJson) }.getOrDefault(emptyList()),
        lastError = lastError,
        lastSyncedAtEpochMs = lastSyncedAtEpochMs,
        createdAtEpochMs = createdAtEpochMs
    )

    private fun McpServerConfig.toEntity(): McpServerEntity = McpServerEntity(
        id = id,
        name = name,
        transport = transport.name,
        url = url,
        command = command,
        argsJson = json.encodeToString(args),
        headersJson = json.encodeToString(headers),
        enabled = enabled,
        toolsJson = json.encodeToString(tools),
        lastError = lastError,
        lastSyncedAtEpochMs = lastSyncedAtEpochMs,
        createdAtEpochMs = createdAtEpochMs
    )
}
