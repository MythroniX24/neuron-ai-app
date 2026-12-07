package com.neuron.ai.core.mcp

import kotlinx.serialization.Serializable

enum class McpTransport {
    HTTP_SSE,
    STDIO;

    val label: String
        get() = when (this) {
            HTTP_SSE -> "HTTP / SSE"
            STDIO -> "Local Shell (Stdio)"
        }
}

@Serializable
data class McpDiscoveredTool(
    val name: String,
    val description: String = "",
    val inputSchemaJson: String = """{"type":"object","properties":{}}"""
)

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val transport: McpTransport = McpTransport.HTTP_SSE,
    val url: String = "",
    val command: String = "",
    val args: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val tools: List<McpDiscoveredTool> = emptyList(),
    val lastError: String? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long = 0L
) {
    /** Stable identifier slug used when registering tools as `mcp.<serverSlug>.<tool>`. */
    val slug: String
        get() = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(24)
            .ifBlank { id.take(12) }
}
