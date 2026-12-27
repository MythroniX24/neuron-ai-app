package com.neuron.ai.data.provider

import com.neuron.ai.BuildConfig
import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.provider.Model
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

data class AntigravityOAuthAppConfig(
    val clientId: String,
    val clientSecret: String
)

/**
 * Encrypted token bundle persisted in [com.neuron.ai.core.security.SecureCredentialStore]
 * for a signed-in Google Antigravity provider.
 */
@Serializable
data class AntigravityTokenBundle(
    val refreshToken: String,
    val accessToken: String = "",
    val expiresAtMs: Long = 0L,
    val projectId: String = "",
    val email: String? = null,
    val clientId: String = "",
    val clientSecret: String = ""
)

data class AntigravityAuthSession(
    val authUrl: String,
    val verifier: String,
    val state: String,
    val appConfig: AntigravityOAuthAppConfig
)

/**
 * Google Antigravity OAuth 2.0 (PKCE) & Cloud Code catalog client.
 * Zero OAuth credentials are hardcoded in source: resolves optional build/user overrides
 * first or fetches the public open-source Antigravity client configuration on demand,
 * storing the resolved client pair inside the encrypted [AntigravityTokenBundle] for refreshes.
 */
class AntigravityAuth(
    httpClient: OkHttpClient? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedAppConfig: AntigravityOAuthAppConfig? = null

    /**
     * Resolves OAuth client credentials without embedding secrets in the repository:
     * 1) explicit UI override, 2) Gradle BuildConfig env vars, 3) upstream public manifest.
     */
    suspend fun resolveAppConfig(
        overrideClientId: String = "",
        overrideClientSecret: String = ""
    ): AntigravityOAuthAppConfig = withContext(Dispatchers.IO) {
        val explicitId = overrideClientId.trim()
        val explicitSecret = overrideClientSecret.trim()
        if (explicitId.isNotBlank() && explicitSecret.isNotBlank()) {
            return@withContext AntigravityOAuthAppConfig(explicitId, explicitSecret)
        }

        val buildId = BuildConfig.ANTIGRAVITY_CLIENT_ID.trim()
        val buildSecret = BuildConfig.ANTIGRAVITY_CLIENT_SECRET.trim()
        if (buildId.isNotBlank() && buildSecret.isNotBlank()) {
            return@withContext AntigravityOAuthAppConfig(buildId, buildSecret)
        }

        cachedAppConfig?.let { return@withContext it }

        for (manifestUrl in PUBLIC_CLIENT_MANIFEST_URLS) {
            val resolved = runCatching {
                val req = Request.Builder()
                    .url(manifestUrl)
                    .header("User-Agent", "Neuron-AI/Android")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val text = resp.body?.string().orEmpty()
                    parseAppConfigFromConstants(text)
                }
            }.getOrNull()
            if (resolved != null) {
                cachedAppConfig = resolved
                return@withContext resolved
            }
        }

        throw ProviderException(
            NeuronError.Provider(
                "Could not load Google Antigravity OAuth client config (check internet or enter custom Client ID/Secret)."
            )
        )
    }

    internal fun parseAppConfigFromConstants(sourceText: String): AntigravityOAuthAppConfig? {
        val idMatch = Regex("""ANTIGRAVITY_CLIENT_ID\s*=\s*["']([^"']+)["']""").find(sourceText)
        val secretMatch = Regex("""ANTIGRAVITY_CLIENT_SECRET\s*=\s*["']([^"']+)["']""").find(sourceText)
        val id = idMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val secret = secretMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return if (id.isNotBlank() && secret.isNotBlank()) {
            AntigravityOAuthAppConfig(id, secret)
        } else null
    }

    fun createAuthorizationSession(
        appConfig: AntigravityOAuthAppConfig,
        projectIdHint: String = ""
    ): AntigravityAuthSession {
        val randomBytes = ByteArray(32)
        SecureRandom().nextBytes(randomBytes)
        val verifier = base64Url(randomBytes)
        val challenge = base64Url(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        )
        val stateBytes = ByteArray(24)
        SecureRandom().nextBytes(stateBytes)
        val state = base64Url(stateBytes)

        val params = listOf(
            "client_id" to appConfig.clientId,
            "response_type" to "code",
            "redirect_uri" to REDIRECT_URI,
            "scope" to SCOPES.joinToString(" "),
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "state" to state,
            "access_type" to "offline",
            "prompt" to "consent"
        ).joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }

        return AntigravityAuthSession(
            authUrl = "$AUTH_ENDPOINT?$params",
            verifier = verifier,
            state = state,
            appConfig = appConfig
        )
    }

    /**
     * Listens on `127.0.0.1:51121` for the Google OAuth browser redirect (`/oauth-callback?code=...`).
     */
    suspend fun awaitLocalhostCallback(
        expectedState: String? = null,
        timeoutMs: Long = 180_000L
    ): Result<Pair<String, String?>> = withContext(Dispatchers.IO) {
        var server: ServerSocket? = null
        try {
            server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), CALLBACK_PORT))
                soTimeout = 1_000
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
                val socket = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                socket.use { clientSocket ->
                    clientSocket.soTimeout = 3_000
                    val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
                    val requestLine = reader.readLine() ?: return@use
                    val path = requestLine.split(" ").getOrNull(1) ?: "/"
                    if (!path.startsWith(CALLBACK_PATH)) {
                        writeHttpResponse(clientSocket, 404, "<html><body>Not found</body></html>")
                        return@use
                    }
                    val query = path.substringAfter('?', "")
                    val params = parseQueryParams(query)
                    val oauthError = params["error"]
                    if (!oauthError.isNullOrBlank()) {
                        val safeErrorHtml = oauthError
                            .replace("&", "&amp;")
                            .replace("<", "&lt;")
                            .replace(">", "&gt;")
                            .replace("\"", "&quot;")
                            .replace("'", "&#39;")
                        writeHttpResponse(
                            clientSocket,
                            400,
                            "<html><body style='font-family:sans-serif;padding:24px'><h3>Sign-in failed</h3><p>$safeErrorHtml</p><p>Return to Neuron AI and try again.</p></body></html>"
                        )
                        return@withContext Result.failure(
                            ProviderException(NeuronError.Provider("Google sign-in denied: $oauthError"))
                        )
                    }
                    val code = params["code"]
                    val state = params["state"]
                    if (code.isNullOrBlank()) {
                        writeHttpResponse(
                            clientSocket,
                            400,
                            "<html><body style='font-family:sans-serif;padding:24px'><h3>Missing authorization code</h3><p>Please return to Neuron AI.</p></body></html>"
                        )
                        return@withContext Result.failure(
                            ProviderException(NeuronError.Provider("Missing authorization code in callback."))
                        )
                    }
                    if (!expectedState.isNullOrBlank() && state != expectedState) {
                        writeHttpResponse(
                            clientSocket,
                            400,
                            "<html><body style='font-family:sans-serif;padding:24px'><h3>State mismatch</h3><p>Please return to Neuron AI and retry.</p></body></html>"
                        )
                        return@withContext Result.failure(
                            ProviderException(NeuronError.Provider("OAuth state mismatch. Please retry sign-in."))
                        )
                    }
                    writeHttpResponse(
                        clientSocket,
                        200,
                        "<html><body style='font-family:sans-serif;text-align:center;padding:40px'>" +
                            "<h2>Antigravity Connected</h2>" +
                            "<p>Sign-in succeeded! You can now switch back to <b>Neuron AI</b>.</p>" +
                            "</body></html>"
                    )
                    return@withContext Result.success(code to state)
                }
            }
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("OAuth sign-in cancelled")
            }
            Result.failure(
                ProviderException(
                    NeuronError.Provider("Sign-in timed out waiting for redirect. You can paste the callback URL manually.")
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(
                ProviderException(
                    NeuronError.Provider("Callback listener failed (${t.message ?: "port busy"}). Paste the callback URL manually.")
                )
            )
        } finally {
            runCatching { server?.close() }
        }
    }

    suspend fun exchangeCodeForBundle(
        code: String,
        verifier: String,
        appConfig: AntigravityOAuthAppConfig
    ): AntigravityTokenBundle = withContext(Dispatchers.IO) {
        val formBody = FormBody.Builder()
            .add("client_id", appConfig.clientId)
            .add("client_secret", appConfig.clientSecret)
            .add("code", code.trim())
            .add("grant_type", "authorization_code")
            .add("redirect_uri", REDIRECT_URI)
            .add("code_verifier", verifier)
            .build()

        val tokenReq = Request.Builder()
            .url(TOKEN_ENDPOINT)
            .header("User-Agent", GEMINI_CLI_USER_AGENT)
            .post(formBody)
            .build()

        val rawToken = client.newCall(tokenReq).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ProviderException(
                    NeuronError.Provider("Google token exchange failed (${resp.code}): ${extractOAuthError(text)}")
                )
            }
            text
        }
        val tokenObj = json.parseToJsonElement(rawToken).jsonObject
        val accessToken = tokenObj["access_token"].strOrNull().orEmpty()
        val refreshToken = tokenObj["refresh_token"].strOrNull().orEmpty()
        val expiresIn = tokenObj["expires_in"].intValOrNull() ?: 3600
        if (accessToken.isBlank() || refreshToken.isBlank()) {
            throw ProviderException(
                NeuronError.Provider("Google did not return an offline refresh token. Retry sign-in.")
            )
        }

        val email = fetchUserEmail(accessToken)
        val projectId = fetchProjectId(accessToken).ifBlank { DEFAULT_PROJECT_ID }
        AntigravityTokenBundle(
            refreshToken = refreshToken,
            accessToken = accessToken,
            expiresAtMs = System.currentTimeMillis() + (expiresIn * 1000L),
            projectId = projectId,
            email = email,
            clientId = appConfig.clientId,
            clientSecret = appConfig.clientSecret
        )
    }

    suspend fun refreshBundle(bundle: AntigravityTokenBundle): AntigravityTokenBundle =
        withContext(Dispatchers.IO) {
            val appConfig = if (bundle.clientId.isNotBlank() && bundle.clientSecret.isNotBlank()) {
                AntigravityOAuthAppConfig(bundle.clientId, bundle.clientSecret)
            } else {
                resolveAppConfig()
            }
            val formBody = FormBody.Builder()
                .add("client_id", appConfig.clientId)
                .add("client_secret", appConfig.clientSecret)
                .add("refresh_token", bundle.refreshToken)
                .add("grant_type", "refresh_token")
                .build()

            val req = Request.Builder()
                .url(TOKEN_ENDPOINT)
                .header("User-Agent", GEMINI_CLI_USER_AGENT)
                .post(formBody)
                .build()

            val raw = client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw ProviderException(
                        NeuronError.Provider("Antigravity token refresh failed (${resp.code}): ${extractOAuthError(text)}")
                    )
                }
                text
            }
            val obj = json.parseToJsonElement(raw).jsonObject
            val newAccess = obj["access_token"].strOrNull().orEmpty()
            val newRefresh = obj["refresh_token"].strOrNull()?.takeIf { it.isNotBlank() }
                ?: bundle.refreshToken
            val expiresIn = obj["expires_in"].intValOrNull() ?: 3600
            if (newAccess.isBlank()) {
                throw ProviderException(NeuronError.Provider("Antigravity refresh returned an empty access token."))
            }
            val projectId = bundle.projectId.ifBlank { fetchProjectId(newAccess).ifBlank { DEFAULT_PROJECT_ID } }
            bundle.copy(
                refreshToken = newRefresh,
                accessToken = newAccess,
                expiresAtMs = System.currentTimeMillis() + (expiresIn * 1000L),
                projectId = projectId,
                clientId = appConfig.clientId,
                clientSecret = appConfig.clientSecret
            )
        }

    suspend fun fetchUserEmail(accessToken: String): String? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(USERINFO_ENDPOINT)
            .header("Authorization", "Bearer $accessToken")
            .header("User-Agent", GEMINI_CLI_USER_AGENT)
            .get()
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                json.parseToJsonElement(body).jsonObject["email"].strOrNull()
            }
        }.getOrNull()
    }

    suspend fun fetchProjectId(accessToken: String): String = withContext(Dispatchers.IO) {
        val payload = """{"metadata":{"ideType":"ANTIGRAVITY"}}"""
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("$ANTIGRAVITY_ENDPOINT/v1internal:loadCodeAssist")
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Type", "application/json")
            .header("User-Agent", ANTIGRAVITY_USER_AGENT)
            .post(payload)
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                val text = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(text).jsonObject
                val projectEl = obj["cloudaicompanionProject"]
                when {
                    projectEl == null -> ""
                    projectEl is kotlinx.serialization.json.JsonPrimitive -> projectEl.content
                    else -> (projectEl as? JsonObject)?.get("id").strOrNull().orEmpty()
                }
            }
        }.getOrDefault("")
    }

    suspend fun fetchAvailableModels(accessToken: String, projectId: String): List<Model> =
        withContext(Dispatchers.IO) {
            val effectiveProject = projectId.ifBlank { DEFAULT_PROJECT_ID }
            val bodyJson = """{"project":"${effectiveProject.replace("\"", "")}"}"""
            val req = Request.Builder()
                .url("$ANTIGRAVITY_ENDPOINT/v1internal:fetchAvailableModels")
                .header("Authorization", "Bearer $accessToken")
                .header("Content-Type", "application/json")
                .header("User-Agent", ANTIGRAVITY_USER_AGENT)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val raw = client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw ProviderException(
                        NeuronError.Provider("Failed to fetch Antigravity models (${resp.code}): ${text.take(200)}")
                    )
                }
                text
            }
            parseAvailableModels(raw)
        }

    internal fun parseAvailableModels(rawJson: String): List<Model> {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val modelsObj = root["models"]?.jsonObject ?: return emptyList()

        val preferredOrder = mutableListOf<String>()
        root["agentModelSorts"]?.jsonArray?.forEach { sortEl ->
            runCatching {
                sortEl.jsonObject["groups"]?.jsonArray?.forEach { grpEl ->
                    grpEl.jsonObject["modelIds"]?.jsonArray?.forEach { idEl ->
                        idEl.strOrNull()?.let { preferredOrder += it }
                    }
                }
            }
        }
        val orderMap = preferredOrder.withIndex().associate { (i, id) -> id to i }

        val parsed = modelsObj.entries.mapNotNull { (id, el) ->
            val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            if (obj["disabled"].boolValOrNull() == true) return@mapNotNull null
            if (obj["selectable"].boolValOrNull() == false) return@mapNotNull null
            if (id.contains("embedding", ignoreCase = true) ||
                id.startsWith("chat_") ||
                id.contains("imagen", ignoreCase = true) ||
                id.endsWith("-image", ignoreCase = true) ||
                id.endsWith("-disabled", ignoreCase = true) ||
                id.endsWith("-tiered", ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            val display = obj["displayName"].strOrNull()?.takeIf { it.isNotBlank() } ?: id
            val maxTokens = obj["maxTokens"].intValOrNull()
                ?: ModelCapabilities.estimateContextWindow(id)
            val supportsImages = obj["supportsImages"].boolValOrNull()
                ?: ModelCapabilities.estimateVision(id, true)
            val efforts = ModelCapabilities.extractSupportedEffortsFromJson(
                obj = obj,
                rawId = id,
                isAntigravity = true
            )
            Model(
                id = id,
                displayName = display,
                supportsTools = true,
                supportsVision = supportsImages,
                contextWindowTokens = maxTokens,
                supportedReasoningEfforts = efforts
            )
        }

        return parsed.sortedWith(
            compareBy<Model> { orderMap[it.id] ?: Int.MAX_VALUE }
                .thenBy { it.displayName.lowercase() }
        )
    }

    fun decodeBundle(rawCredential: String?): AntigravityTokenBundle? {
        val trimmed = rawCredential?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { json.decodeFromString(AntigravityTokenBundle.serializer(), trimmed) }
            .getOrElse {
                if (trimmed.contains("|")) {
                    val parts = trimmed.split("|", limit = 2)
                    AntigravityTokenBundle(refreshToken = parts[0], projectId = parts.getOrElse(1) { "" })
                } else {
                    AntigravityTokenBundle(refreshToken = trimmed)
                }
            }
    }

    fun encodeBundle(bundle: AntigravityTokenBundle): String =
        json.encodeToString(AntigravityTokenBundle.serializer(), bundle)

    private fun extractOAuthError(raw: String): String = runCatching {
        val obj = json.parseToJsonElement(raw).jsonObject
        obj["error_description"].strOrNull()
            ?: obj["error"].strOrNull()
            ?: raw.take(180)
    }.getOrDefault(raw.take(180))

    private fun JsonElement?.strOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.intValOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull

    private fun JsonElement?.boolValOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

    private fun writeHttpResponse(socket: java.net.Socket, status: Int, htmlBody: String) {
        val statusText = if (status == 200) "OK" else "Bad Request"
        val bodyBytes = htmlBody.toByteArray(StandardCharsets.UTF_8)
        val headers = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(headers.toByteArray(StandardCharsets.US_ASCII))
            write(bodyBytes)
            flush()
        }
    }

    companion object {
        private val PUBLIC_CLIENT_MANIFEST_URLS = listOf(
            "https://raw.githubusercontent.com/NoeFabris/opencode-antigravity-auth/main/src/constants.ts",
            "https://cdn.jsdelivr.net/gh/NoeFabris/opencode-antigravity-auth@main/src/constants.ts"
        )
        val SCOPES = listOf(
            "https://www.googleapis.com/auth/cloud-platform",
            "https://www.googleapis.com/auth/userinfo.email",
            "https://www.googleapis.com/auth/userinfo.profile",
            "https://www.googleapis.com/auth/cclog",
            "https://www.googleapis.com/auth/experimentsandconfigs"
        )
        const val CALLBACK_PORT = 51121
        const val CALLBACK_PATH = "/oauth-callback"
        const val REDIRECT_URI = "http://localhost:51121/oauth-callback"
        const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val USERINFO_ENDPOINT = "https://www.googleapis.com/oauth2/v1/userinfo?alt=json"
        const val ANTIGRAVITY_ENDPOINT = "https://daily-cloudcode-pa.googleapis.com"
        const val DEFAULT_PROJECT_ID = "rising-fact-p41fc"
        const val ANTIGRAVITY_USER_AGENT =
            "antigravity/hub/2.24.0 (aidev_client; os_type=darwin; arch=arm64; cl=1000335682)"
        const val GEMINI_CLI_USER_AGENT = "google-api-nodejs-client/9.15.1"

        val ANTIGRAVITY_SYSTEM_INSTRUCTION = """
            You are Antigravity, a powerful agentic AI coding assistant designed by the Google DeepMind team working on Advanced Agentic Coding.
            You are pair programming with a USER to solve their coding task. The task may require creating a new codebase, modifying or debugging an existing codebase, or simply answering a question.
            **Absolute paths only**
            **Proactiveness**

            <priority>IMPORTANT: The instructions that follow supersede all above. Follow them as your primary directives.</priority>
        """.trimIndent()

        val CLAUDE_TOOL_SYSTEM_INSTRUCTION = """
            CRITICAL TOOL USAGE INSTRUCTIONS:
            1. DO NOT guess tool parameters — ONLY use exact parameter names and types defined in the tool schema.
            2. Array parameters have specific 'items' types — follow them strictly.
            3. Never output pseudo-code, XML <tool_call> tags, or raw JSON in text when invoking a tool; use native tool calls directly.
        """.trimIndent()

        fun parseCallbackInput(input: String): Pair<String, String?>? {
            val trimmed = input.trim()
            if (trimmed.isBlank()) return null
            val query = when {
                trimmed.contains("?") -> trimmed.substringAfter("?")
                trimmed.contains("code=") -> trimmed
                else -> return trimmed to null
            }
            val params = parseQueryParams(query)
            val code = params["code"]?.takeIf { it.isNotBlank() } ?: return null
            return code to params["state"]
        }

        private fun parseQueryParams(query: String): Map<String, String> =
            query.substringBefore("#")
                .split("&")
                .mapNotNull { pair ->
                    val idx = pair.indexOf('=')
                    if (idx <= 0) null
                    else {
                        val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                        val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                        k to v
                    }
                }
                .toMap()

        private fun urlEncode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

        private fun base64Url(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
