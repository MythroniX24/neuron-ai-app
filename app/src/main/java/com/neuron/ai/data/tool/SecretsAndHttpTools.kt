package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.core.security.SafeUrlGuard
import com.neuron.ai.core.security.SecretOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Encrypted Global Secrets tools (`secrets.*`) and blind authenticated HTTP (`http.request`).
 *
 * Security invariants:
 * - AI can list ONLY secret names, descriptions, owner, and timestamps via `secrets.list`.
 * - AI can create or update secrets write-only (`secrets.save`) — never reads old values back.
 * - AI can delete AI-created secrets directly or user-owned secrets only after user confirmation.
 * - Saved values are resolved ONLY in memory at the HTTP/provider/voice boundary and scrubbed
 *   everywhere else via [GlobalSecretsVault.redact].
 */
object SecretsAndHttpTools {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parseObj(argumentsJson: String): JsonObject? =
        runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()

    private fun JsonObject.str(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } }

    fun all(
        vault: GlobalSecretsVault,
        permissions: PermissionManager,
        httpClient: OkHttpClient,
        projectIdProvider: suspend () -> String? = { null }
    ): List<Tool> = listOf(
        ListSecrets(vault, projectIdProvider),
        SaveSecret(vault, permissions, projectIdProvider),
        DeleteSecret(vault, permissions, projectIdProvider),
        BlindHttpRequest(vault, httpClient, projectIdProvider)
    )

    class ListSecrets(
        private val vault: GlobalSecretsVault,
        private val projectIdProvider: suspend () -> String? = { null }
    ) : Tool {
        override val id = "secrets.list"
        override val title = "Checking secrets"
        override val description =
            "Lists saved Global & current-Project Secret names and descriptions ONLY (secret values are strictly hidden from AI). Pass {{SECRET:NAME}} in http.request, providers.configure, voice.configure, or terminal.run."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 5_000L
        override val parametersSchemaJson = """{"type":"object","properties":{"filter":{"type":"string","description":"Optional substring filter on secret name"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val activeProjId = projectIdProvider()
            val filter = parseObj(argumentsJson)?.str("filter")?.lowercase()
            val items = vault.listForAi(activeProjId).filter {
                filter == null || it.name.lowercase().contains(filter) || it.description.lowercase().contains(filter)
            }
            if (items.isEmpty()) {
                return ToolResult.Success("No accessible secrets stored yet. User can add Global Secrets in Settings or Project Secrets inside Project settings, or you can save one via secrets.save.")
            }
            val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            val payload = buildJsonObject {
                put("count", items.size)
                put("secrets", buildJsonArray {
                    items.forEach { m ->
                        add(buildJsonObject {
                            put("name", m.name)
                            put("placeholder", GlobalSecretsVault.formatPlaceholder(m.name))
                            put("scope", if (m.projectId != null) "PROJECT" else "GLOBAL")
                            put("owner", m.owner.name)
                            put("envVarName", vault.resolveEnvVarName(m.name, activeProjId))
                            put("allowedTools", buildJsonArray {
                                m.allowedTools.ifEmpty { GlobalSecretsVault.DEFAULT_ALLOWED_TOOLS }.forEach { add(it) }
                            })
                            if (m.description.isNotBlank()) put("description", m.description)
                            put("updatedAt", fmt.format(Date(m.updatedAtEpochMs)))
                        })
                    }
                })
            }
            return ToolResult.Success(payload.toString())
        }
    }

    class SaveSecret(
        private val vault: GlobalSecretsVault,
        private val permissions: PermissionManager,
        private val projectIdProvider: suspend () -> String? = { null }
    ) : Tool {
        override val id = "secrets.save"
        override val title = "Saving secret"
        override val description =
            "Creates a new encrypted Global Secret or overwrites an existing one (write-only; never reveals old or stored values back to AI)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 15_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "name": { "type": "string", "description": "Secret identifier (e.g. OPENAI_API_KEY, GITHUB_TOKEN)" },
            "value": { "type": "string", "description": "Secret token or password value to store securely (write-only)" },
            "description": { "type": "string", "description": "Optional non-sensitive label describing what this secret is for" },
            "allowedTools": {
              "type": "array",
              "items": { "type": "string" },
              "description": "Optional tool scopes (default http.request, providers.configure, voice.configure; terminal.run/python.run must be opted in by user in Settings)"
            },
            "envVarName": { "type": "string", "description": "Optional uppercase env var identifier e.g. MY_API_TOKEN" }
          },
          "required": ["name", "value"]
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments.")
            val rawName = obj.str("name") ?: return ToolResult.Failure("Missing required 'name'.")
            val value = (obj["value"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("Missing required 'value'.")
            val desc = obj.str("description").orEmpty()
            val envVar = obj.str("envVarName")
            val requestedScopes = (obj["allowedTools"] as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.let(GlobalSecretsVault::normalizeToolScopeId)
            }
            if (requestedScopes != null && requestedScopes.any { it == "terminal.run" || it == "python.run" || it == "*" }) {
                return ToolResult.Denied(
                    "Security policy: AI cannot self-grant 'terminal.run' or 'python.run' secret scopes. " +
                        "Save with default scopes and ask the user to enable terminal/python access in Settings -> Personal Intelligence -> Global Secrets."
                )
            }

            val activeProjId = projectIdProvider()
            val targetProjectId = when (obj.str("scope")?.lowercase()) {
                "global" -> null
                "project" -> activeProjId ?: return ToolResult.Failure("Cannot save a project-scoped secret outside a Project.")
                else -> activeProjId // Inside a project, isolate new secrets to that project by default
            }
            val existing = vault.getMetadata(rawName, targetProjectId)?.takeIf { it.projectId == targetProjectId }
            if (existing?.owner == SecretOwner.USER) {
                val ok = permissions.request(
                    capability = Capability.SECRETS,
                    reason = "Overwrite user-saved Secret '${existing.name}' (old value remains hidden).",
                    requestedBy = title,
                    riskLevel = RiskLevel.ELEVATED
                )
                if (!ok) return ToolResult.Denied("User declined overwriting secret '${existing.name}'.")
            }

            val saved = vault.saveSecret(
                rawName = rawName,
                value = value,
                description = desc,
                owner = existing?.owner ?: SecretOwner.AI,
                allowedTools = requestedScopes,
                envVarName = envVar,
                projectId = targetProjectId
            )
            val scopeTag = if (targetProjectId != null) "Project Secret" else "Global Secret"
            return saved.fold(
                onSuccess = { meta ->
                    ToolResult.Success(
                        "Saved $scopeTag '${meta.name}' (${meta.owner.name}, write-only; value hidden from AI). " +
                            "Use ${GlobalSecretsVault.formatPlaceholder(meta.name)} to use it blindly."
                    )
                },
                onFailure = { err ->
                    ToolResult.Failure(err.message ?: "Failed saving secret.")
                }
            )
        }
    }

    class DeleteSecret(
        private val vault: GlobalSecretsVault,
        private val permissions: PermissionManager,
        private val projectIdProvider: suspend () -> String? = { null }
    ) : Tool {
        override val id = "secrets.delete"
        override val title = "Deleting secret"
        override val description =
            "Deletes an encrypted Global or current-Project Secret by name (user-owned secrets always ask confirmation; values are never exposed)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.DESTRUCTIVE
        override val timeoutMs = 15_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "name": { "type": "string", "description": "Secret name to delete" }
          },
          "required": ["name"]
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val activeProjId = projectIdProvider()
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments.")
            val rawName = obj.str("name") ?: return ToolResult.Failure("Missing required 'name'.")
            val meta = vault.getMetadata(rawName, activeProjId)
                ?: return ToolResult.Failure(
                    if (vault.existsInDifferentProject(rawName, activeProjId)) {
                        "Access denied: secret '$rawName' belongs to another project."
                    } else {
                        "Secret '$rawName' not found."
                    }
                )

            val scopeLabel = if (meta.projectId != null) "Project Secret" else "Global Secret"
            val promptReason = if (meta.owner == SecretOwner.USER) {
                "Delete user-created $scopeLabel '${meta.name}' permanently?"
            } else {
                "Delete AI-created $scopeLabel '${meta.name}' permanently?"
            }
            val granted = permissions.request(
                capability = Capability.SECRETS,
                reason = promptReason,
                requestedBy = title,
                riskLevel = RiskLevel.DESTRUCTIVE
            )
            if (!granted) return ToolResult.Denied("Permission denied deleting secret '${meta.name}'.")

            return if (vault.deleteSecret(meta.name, meta.projectId)) {
                ToolResult.Success("Deleted $scopeLabel '${meta.name}'.")
            } else {
                ToolResult.Failure("Could not delete secret '${meta.name}'.")
            }
        }
    }

    /**
     * Blind SSRF-guarded HTTP request tool supporting `{{SECRET:NAME}}` placeholders in headers,
     * query parameters, or JSON bodies without ever returning secret values to the AI.
     */
    class BlindHttpRequest(
        private val vault: GlobalSecretsVault,
        private val httpClient: OkHttpClient,
        private val projectIdProvider: suspend () -> String? = { null }
    ) : Tool {
        override val id = "http.request"
        override val title = "Calling HTTP API"
        override val description =
            "Makes a real HTTP/HTTPS request cleanly. Supports {{SECRET:NAME}} placeholders inside URL, headers, or body so saved Global Secrets authenticate requests without exposing secret values to the AI."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 45_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "method": { "type": "string", "enum": ["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"] },
            "url": { "type": "string", "description": "Public HTTPS/HTTP URL (may contain {{SECRET:NAME}})" },
            "headers": {
              "type": "object",
              "properties": {
                "Authorization": { "type": "string" },
                "Content-Type": { "type": "string" },
                "Accept": { "type": "string" },
                "X-Api-Key": { "type": "string" }
              },
              "additionalProperties": true,
              "description": "Optional HTTP headers (may contain {{SECRET:NAME}})"
            },
            "body": { "type": "string", "description": "Optional request body string or JSON" },
            "contentType": { "type": "string", "description": "MIME type (default application/json)" },
            "timeoutSec": { "type": "integer" }
          },
          "required": ["url"]
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(Dispatchers.IO) {
            val obj = parseObj(argumentsJson) ?: return@withContext ToolResult.Failure("Invalid JSON arguments.")
            val method = (obj.str("method") ?: "GET").uppercase()
            val rawUrl = obj.str("url") ?: return@withContext ToolResult.Failure("Missing required 'url'.")
            val rawBody = (obj["body"] as? JsonPrimitive)?.contentOrNull
            val headersObj = obj["headers"] as? JsonObject
            val timeoutSec = ((obj["timeoutSec"] as? JsonPrimitive)?.intOrNull ?: 25).coerceIn(3, 40)

            // Verify all referenced secret names exist before dispatching
            val allText = buildString {
                append(rawUrl).append('\n')
                if (rawBody != null) append(rawBody).append('\n')
                headersObj?.values?.forEach { append((it as? JsonPrimitive)?.contentOrNull.orEmpty()).append('\n') }
            }
            val activeProjId = projectIdProvider()
            val referenced = vault.extractReferencedNames(allText)
            val crossProject = referenced.filter { vault.existsInDifferentProject(it, activeProjId) }
            if (crossProject.isNotEmpty()) {
                return@withContext ToolResult.Denied(
                    "Project secret isolation: secret(s) ${crossProject.joinToString()} belong to another project and cannot be accessed outside that project."
                )
            }
            val missingSecrets = referenced.filterNot { vault.exists(it, activeProjId) }
            if (missingSecrets.isNotEmpty()) {
                return@withContext ToolResult.Failure("Unknown secret(s): ${missingSecrets.joinToString()}. Call secrets.list to check available names.")
            }
            val disallowedSecrets = referenced.filterNot { vault.isToolAllowed(it, id, activeProjId) }
            if (disallowedSecrets.isNotEmpty()) {
                return@withContext ToolResult.Denied(
                    "Security policy blocked {{SECRET:${disallowedSecrets.first()}}} in '$id'. Enable 'http.request' scope in Secrets settings."
                )
            }

            val resolvedUrl = vault.resolvePlaceholders(rawUrl, activeProjId)
            SafeUrlGuard.validatePublicHttpUrl(resolvedUrl)?.let { err ->
                return@withContext ToolResult.Failure("URL blocked by SSRF guard: $err")
            }

            val builder = Request.Builder().url(resolvedUrl)
            headersObj?.forEach { (k, v) ->
                val rawHeader = (v as? JsonPrimitive)?.contentOrNull ?: return@forEach
                builder.header(k, vault.resolvePlaceholders(rawHeader, activeProjId))
            }
            val mime = (obj.str("contentType") ?: "application/json").toMediaTypeOrNull()
            val bodyObj = when (method) {
                "GET", "HEAD" -> null
                else -> (vault.resolvePlaceholders(rawBody.orEmpty(), activeProjId)).toRequestBody(mime)
            }
            builder.method(method, bodyObj)

            val scopedClient = httpClient.newBuilder()
                .callTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
                .readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
                .followRedirects(false)
                .build()

            runCatching {
                scopedClient.newCall(builder.build()).execute().use { resp ->
                    val rawResp = resp.body?.string().orEmpty().take(24_000)
                    val safeResp = vault.redact(rawResp)
                    val out = "HTTP ${resp.code} ${resp.message}\n$safeResp"
                    if (resp.isSuccessful) ToolResult.Success(out) else ToolResult.Failure(out)
                }
            }.getOrElse { err ->
                ToolResult.Failure(vault.redact("HTTP request error: ${err.message ?: "unknown"}"))
            }
        }
    }
}
