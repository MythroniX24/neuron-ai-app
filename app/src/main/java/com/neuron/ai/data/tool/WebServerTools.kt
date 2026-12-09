package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.data.web.LocalWebServerManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Tools letting the AI deploy a website folder on `http://127.0.0.1:<port>`
 * inside the app without needing Termux background daemon hacks, then test it
 * in the live Chromium browser via `browser.open` / `browser.click` / `browser.read`.
 */
object WebServerTools {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun all(
        env: WorkspaceToolEnv,
        serverManager: LocalWebServerManager,
        permissions: PermissionManager
    ): List<Tool> = listOf(
        ServeDirectory(env, serverManager, permissions),
        ListServers(serverManager),
        StopServer(serverManager)
    )

    class ServeDirectory(
        private val env: WorkspaceToolEnv,
        private val serverManager: LocalWebServerManager,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "web.serve"
        override val title = "Starting local web server"
        override val description =
            "Deploys a local directory (such as a built web app or HTML/JS/CSS folder) on a persistent " +
                "in-app localhost HTTP server (`http://127.0.0.1:<port>`), returning the live URL ready to open and test with `browser.open`."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 15_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "path": { "type": "string", "description": "Directory path to serve (relative to workspace or '.' for workspace root)" },
                "port": { "type": "integer", "description": "Optional port (1024-65535); omit or 0 for automatic free port" },
                "spaFallback": { "type": "boolean", "description": "Fallback 404 paths to index.html for SPAs (default true)" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val rawPath = (obj?.get("path") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "." }
            val port = (obj?.get("port") as? JsonPrimitive)?.intOrNull ?: 0
            val spaFallback = (obj?.get("spaFallback") as? JsonPrimitive)?.booleanOrNull ?: true

            val resolved = env.resolvePath(rawPath, forWrite = false)
                ?: return ToolResult.Failure("Directory is not accessible or blocked by workspace policy: $rawPath")
            val dir = when (resolved) {
                is PathResolution.Denied -> return ToolResult.Denied(resolved.reason)
                is PathResolution.NeedsApproval -> {
                    val ok = permissions.request(
                        capability = Capability.FILES_WRITE,
                        reason = "Allow local web server to read and serve files from ${resolved.target.absolutePath}?",
                        requestedBy = title,
                        riskLevel = RiskLevel.SAFE
                    )
                    if (!ok) return ToolResult.Denied("Permission denied for directory.")
                    resolved.target
                }
                is PathResolution.Allowed -> resolved.target
            }

            if (!dir.exists() || !dir.isDirectory) {
                return ToolResult.Failure("Not an existing directory: ${dir.absolutePath}")
            }

            val res = serverManager.startServer(rootDir = dir, requestedPort = port, spaFallback = spaFallback)
            return res.fold(
                onSuccess = { entry ->
                    val hasIndex = File(entry.rootDir, "index.html").exists()
                    ToolResult.Success(
                        "Local server running!\n" +
                            "URL: ${entry.url}\n" +
                            "Directory: ${entry.rootDir.absolutePath}\n" +
                            "index.html present: $hasIndex\n" +
                            "Next step: Call `browser.open` with url=\"${entry.url}\" to preview and test this site live."
                    )
                },
                onFailure = { err ->
                    ToolResult.Failure("Could not start local server: ${err.message}")
                }
            )
        }
    }

    class ListServers(
        private val serverManager: LocalWebServerManager
    ) : Tool {
        override val id = "web.servers"
        override val title = "Listing local servers"
        override val description = "Lists all active localhost websites deployed via `web.serve`."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 5_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val active = serverManager.listServers()
            if (active.isEmpty()) return ToolResult.Success("No local web servers are currently running.")
            return ToolResult.Success(
                active.joinToString("\n") { s ->
                    "- ${s.url} -> ${s.rootDir.absolutePath} (SPA fallback=${s.spaFallback})"
                }
            )
        }
    }

    class StopServer(
        private val serverManager: LocalWebServerManager
    ) : Tool {
        override val id = "web.stop_server"
        override val title = "Stopping local server"
        override val description = "Stops a running localhost server by port number."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 5_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"port":{"type":"integer"}},"required":["port"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val port = runCatching {
                (json.parseToJsonElement(argumentsJson).jsonObject["port"] as? JsonPrimitive)?.intOrNull
            }.getOrNull() ?: return ToolResult.Failure("Provide integer port.")
            return if (serverManager.stopServer(port)) {
                ToolResult.Success("Stopped local server on port $port.")
            } else {
                ToolResult.Failure("No active local server found on port $port.")
            }
        }
    }
}
