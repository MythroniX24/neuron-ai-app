package com.neuron.ai.data.provider

import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProposedToolCall
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.security.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Native Google Antigravity (`daily-cloudcode-pa.googleapis.com/v1internal`) streaming provider.
 * Uses signed-in OAuth PKCE credentials stored encrypted in [SecureCredentialStore],
 * refreshes expired access tokens transparently, discovers live models via `fetchAvailableModels`,
 * and translates Neuron tool/vision requests & SSE streams.
 */
class AntigravityProvider(
    override val id: String,
    private val config: ProviderConfig,
    private val credentials: SecureCredentialStore,
    private val auth: AntigravityAuth = AntigravityAuth(),
    httpClient: OkHttpClient? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : AIProvider {

    override val displayName: String = config.displayName

    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    var imageByteLoader: (suspend (attachmentId: String) -> ByteArray?)? = null

    private fun baseEndpoint(): String =
        config.baseUrl.trimEnd('/').ifBlank { AntigravityAuth.ANTIGRAVITY_ENDPOINT }

    private suspend fun ensureFreshBundle(forceRefresh: Boolean = false): AntigravityTokenBundle {
        val current = auth.decodeBundle(credentials.get(config.credentialKey))
            ?: throw ProviderException(
                NeuronError.Provider("Not signed in to Antigravity. Open Providers → ${config.displayName} to sign in.")
            )
        val expiringSoon = current.accessToken.isBlank() ||
            System.currentTimeMillis() >= (current.expiresAtMs - 60_000L)
        if (!forceRefresh && !expiringSoon) {
            return current
        }
        val refreshed = auth.refreshBundle(current)
        credentials.put(config.credentialKey, auth.encodeBundle(refreshed))
        return refreshed
    }

    override suspend fun listModels(): List<Model> {
        val bundle = ensureFreshBundle()
        return try {
            val live = auth.fetchAvailableModels(bundle.accessToken, bundle.projectId)
            live.ifEmpty {
                config.modelIds.map { ModelCapabilities.estimate(it, config.visionEnabled, config.toolsEnabled) }
            }
        } catch (e: ProviderException) {
            if (e.error.message.contains("401")) {
                val refreshed = ensureFreshBundle(forceRefresh = true)
                auth.fetchAvailableModels(refreshed.accessToken, refreshed.projectId)
            } else {
                throw e
            }
        }
    }

    override suspend fun complete(request: CompletionRequest): Completion {
        val text = StringBuilder()
        val toolCalls = mutableListOf<ProposedToolCall>()
        var inputTokens: Int? = null
        var outputTokens: Int? = null
        var cachedTokens: Int? = null
        var failure: NeuronError? = null

        stream(request).collect { event ->
            when (event) {
                is StreamEvent.Delta -> text.append(event.text)
                is StreamEvent.ReasoningDelta -> Unit
                is StreamEvent.ToolCallRequested -> toolCalls += ProposedToolCall(
                    callId = event.callId,
                    toolId = event.toolId,
                    argumentsJson = event.argumentsJson
                )
                is StreamEvent.Usage -> {
                    inputTokens = event.inputTokens
                    outputTokens = event.outputTokens
                    cachedTokens = event.cachedTokens
                }
                is StreamEvent.Failed -> failure = event.error
                StreamEvent.Completed -> Unit
            }
        }
        failure?.let { throw ProviderException(it) }
        return Completion(
            message = ChatMessage(
                role = ChatMessage.Role.ASSISTANT,
                content = text.toString(),
                toolCalls = toolCalls
            ),
            modelId = request.model.id,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            cachedTokens = cachedTokens
        )
    }

    override fun stream(request: CompletionRequest): Flow<StreamEvent> = callbackFlow {
        var activeCall: Call? = null
        try {
            val nameMapping = buildToolNameMapping(request)
            val bundle = ensureFreshBundle()
            val payloadJson = buildWrappedRequestJson(request, bundle.projectId, nameMapping.originalToSanitized)
            val url = "${baseEndpoint()}/v1internal:streamGenerateContent?alt=sse"

            fun newHttpRequest(accessToken: String): Request {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $accessToken")
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .header("User-Agent", AntigravityAuth.ANTIGRAVITY_USER_AGENT)
                config.customHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
                return reqBuilder
                    .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            }

            var retriedAuth = false
            fun executeStream(token: String) {
                val call = client.newCall(newHttpRequest(token))
                activeCall = call
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (call.isCanceled()) return
                        trySendBlocking(
                            StreamEvent.Failed(
                                NeuronError.Provider("Antigravity connection failed: ${e.message ?: "network error"}")
                            )
                        )
                        close()
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { resp ->
                            if (resp.code == 401 && !retriedAuth) {
                                retriedAuth = true
                                val refreshed = runCatching {
                                    kotlinx.coroutines.runBlocking { ensureFreshBundle(forceRefresh = true) }
                                }.getOrNull()
                                if (refreshed != null) {
                                    executeStream(refreshed.accessToken)
                                    return
                                }
                            }
                            if (!resp.isSuccessful) {
                                val errorBody = resp.body?.string().orEmpty()
                                trySendBlocking(
                                    StreamEvent.Failed(mapHttpError(resp.code, errorBody))
                                )
                                close()
                                return
                            }

                            val source = resp.body?.source()
                            if (source == null) {
                                trySendBlocking(StreamEvent.Completed)
                                close()
                                return
                            }

                            var lastInputTokens: Int? = null
                            var lastOutputTokens: Int? = null
                            var lastCachedTokens: Int? = null
                            var emittedVisibleOrTools = false
                            var lastTerminalReason: String? = null
                            val dataBuffer = StringBuilder()

                            fun flushSseEvent() {
                                if (dataBuffer.isEmpty()) return
                                val payload = dataBuffer.toString().trim()
                                dataBuffer.clear()
                                if (payload.isBlank() || payload == "[DONE]") return

                                parseSseChunk(
                                    rawPayload = payload,
                                    sanitizedToOriginal = nameMapping.sanitizedToOriginal,
                                    onThoughtDelta = { trySendBlocking(StreamEvent.ReasoningDelta(it)) },
                                    onDelta = {
                                        emittedVisibleOrTools = true
                                        trySendBlocking(StreamEvent.Delta(it))
                                    },
                                    onToolCall = { tc ->
                                        emittedVisibleOrTools = true
                                        trySendBlocking(
                                            StreamEvent.ToolCallRequested(
                                                callId = tc.callId,
                                                toolId = tc.toolId,
                                                argumentsJson = tc.argumentsJson
                                            )
                                        )
                                    },
                                    onUsage = { inTok, outTok, cachedTok ->
                                        if (inTok != null) lastInputTokens = inTok
                                        if (outTok != null) lastOutputTokens = outTok
                                        if (cachedTok != null) lastCachedTokens = cachedTok
                                    },
                                    onTerminalReason = { reason -> lastTerminalReason = reason },
                                    onError = { msg ->
                                        emittedVisibleOrTools = true
                                        trySendBlocking(StreamEvent.Failed(NeuronError.Provider(msg)))
                                    }
                                )
                            }

                            while (!source.exhausted() && !call.isCanceled()) {
                                val line = source.readUtf8Line() ?: break
                                if (line.isEmpty()) {
                                    flushSseEvent()
                                } else if (line.startsWith("data:")) {
                                    if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                                    dataBuffer.append(line.removePrefix("data:").trimStart())
                                } else if (dataBuffer.isEmpty() && (line.trimStart().startsWith("{") || line.trimStart().startsWith("["))) {
                                    // Tolerate raw JSON error/response when endpoint ignores ?alt=sse
                                    dataBuffer.append(line)
                                } else if (dataBuffer.isNotEmpty()) {
                                    dataBuffer.append('\n').append(line)
                                }
                            }
                            flushSseEvent()

                            if (lastInputTokens != null || lastOutputTokens != null || lastCachedTokens != null) {
                                trySendBlocking(
                                    StreamEvent.Usage(
                                        inputTokens = lastInputTokens,
                                        outputTokens = lastOutputTokens,
                                        cachedTokens = lastCachedTokens
                                    )
                                )
                            }
                            if (!emittedVisibleOrTools && !lastTerminalReason.isNullOrBlank()) {
                                trySendBlocking(
                                    StreamEvent.Failed(
                                        NeuronError.Provider("Antigravity stopped (${lastTerminalReason}) before producing an answer.")
                                    )
                                )
                            }
                            trySendBlocking(StreamEvent.Completed)
                            close()
                        }
                    }
                })
            }

            executeStream(bundle.accessToken)
        } catch (e: ProviderException) {
            trySend(StreamEvent.Failed(e.error))
            close()
        } catch (t: Throwable) {
            trySend(StreamEvent.Failed(NeuronError.Provider(t.message ?: "Antigravity request failed.")))
            close()
        }

        awaitClose { activeCall?.cancel() }
    }.flowOn(Dispatchers.IO)

    private data class ToolNameMapping(
        val originalToSanitized: Map<String, String>,
        val sanitizedToOriginal: Map<String, String>
    )

    private fun buildToolNameMapping(request: CompletionRequest): ToolNameMapping {
        val origToSan = LinkedHashMap<String, String>()
        val sanToOrig = LinkedHashMap<String, String>()
        request.tools.forEach { spec ->
            val sanitized = sanitizeToolName(spec.id)
            origToSan[spec.id] = sanitized
            sanToOrig[sanitized] = spec.id
        }
        request.messages.flatMap { it.toolCalls }.forEach { tc ->
            val sanitized = origToSan[tc.toolId] ?: sanitizeToolName(tc.toolId)
            origToSan[tc.toolId] = sanitized
            sanToOrig.putIfAbsent(sanitized, tc.toolId)
        }
        return ToolNameMapping(origToSan, sanToOrig)
    }

    internal suspend fun buildWrappedRequestJson(
        request: CompletionRequest,
        projectId: String,
        originalToSanitized: Map<String, String> = emptyMap()
    ): String {
        val systemTexts = request.messages
            .filter { it.role == ChatMessage.Role.SYSTEM && it.content.isNotBlank() }
            .map { it.content.trim() }

        // Track callId -> toolId so Role.TOOL replies resolve the matching Gemini function name.
        val callIdToToolName = mutableMapOf<String, String>()
        request.messages.forEach { msg ->
            msg.toolCalls.forEach { tc ->
                callIdToToolName[tc.callId] = originalToSanitized[tc.toolId] ?: sanitizeToolName(tc.toolId)
            }
        }

        // Convert non-system messages into Gemini contents, merging consecutive same-role items.
        val contents = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        fun appendContent(role: String, parts: List<JsonObject>) {
            if (parts.isEmpty()) return
            val last = contents.lastOrNull()
            if (last != null && last.first == role) {
                last.second.addAll(parts)
            } else {
                contents += role to parts.toMutableList()
            }
        }

        for (msg in request.messages) {
            when (msg.role) {
                ChatMessage.Role.SYSTEM -> Unit
                ChatMessage.Role.USER -> {
                    val parts = mutableListOf<JsonObject>()
                    if (msg.content.isNotEmpty()) {
                        parts += buildJsonObject { put("text", msg.content) }
                    }
                    msg.attachments.filter { it.isImage }.forEach { att ->
                        val bytes = runCatching { imageByteLoader?.invoke(att.id) }.getOrNull()
                        if (bytes != null && bytes.isNotEmpty()) {
                            val b64 = Base64.getEncoder().encodeToString(bytes)
                            parts += buildJsonObject {
                                put("inlineData", buildJsonObject {
                                    put("mimeType", att.mimeType.ifBlank { "image/jpeg" })
                                    put("data", b64)
                                })
                            }
                        }
                    }
                    if (parts.isEmpty()) {
                        parts += buildJsonObject { put("text", "") }
                    }
                    appendContent("user", parts)
                }
                ChatMessage.Role.ASSISTANT -> {
                    val parts = mutableListOf<JsonObject>()
                    if (msg.content.isNotBlank()) {
                        parts += buildJsonObject { put("text", msg.content) }
                    }
                    msg.toolCalls.forEach { tc ->
                        val fnName = originalToSanitized[tc.toolId] ?: sanitizeToolName(tc.toolId)
                        val argsObj = runCatching {
                            json.parseToJsonElement(tc.argumentsJson.ifBlank { "{}" }).jsonObject
                        }.getOrDefault(buildJsonObject {})
                        parts += buildJsonObject {
                            put("functionCall", buildJsonObject {
                                put("id", tc.callId)
                                put("name", fnName)
                                put("args", argsObj)
                            })
                            put("thoughtSignature", SKIP_THOUGHT_SIGNATURE)
                        }
                    }
                    if (parts.isNotEmpty()) {
                        appendContent("model", parts)
                    }
                }
                ChatMessage.Role.TOOL -> {
                    val callId = msg.toolCallId.orEmpty()
                    val fnName = callIdToToolName[callId] ?: "tool"
                    val part = buildJsonObject {
                        put("functionResponse", buildJsonObject {
                            if (callId.isNotBlank()) put("id", callId)
                            put("name", fnName)
                            put("response", buildJsonObject {
                                put("output", msg.content)
                            })
                        })
                    }
                    appendContent("user", listOf(part))
                }
            }
        }

        val innerRequest = buildJsonObject {
            put("sessionId", request.promptCacheKey ?: UUID.randomUUID().toString())
            if (systemTexts.isNotEmpty()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        systemTexts.forEach { txt ->
                            add(buildJsonObject { put("text", txt) })
                        }
                    })
                })
            }
            put("contents", buildJsonArray {
                contents.forEach { (role, parts) ->
                    add(buildJsonObject {
                        put("role", role)
                        put("parts", buildJsonArray { parts.forEach { add(it) } })
                    })
                }
            })
            if (request.tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            request.tools.forEach { spec ->
                                val fnName = originalToSanitized[spec.id] ?: sanitizeToolName(spec.id)
                                val rawSchema = runCatching {
                                    json.parseToJsonElement(spec.parametersSchemaJson).jsonObject
                                }.getOrDefault(buildJsonObject { put("type", "object") })
                                add(buildJsonObject {
                                    put("name", fnName)
                                    put("description", spec.description)
                                    put("parameters", sanitizeSchemaObject(rawSchema))
                                })
                            }
                        })
                    })
                })
            }
            put("generationConfig", buildJsonObject {
                put("temperature", request.temperature)
                put("maxOutputTokens", request.maxOutputTokens ?: 32_768)
                val lowerModel = request.model.id.lowercase()
                if (lowerModel.contains("gemini-3") ||
                    lowerModel.contains("gemini-4") ||
                    lowerModel.contains("gemini-2.5") ||
                    lowerModel.contains("thinking")
                ) {
                    put("thinkingConfig", buildJsonObject {
                        put("includeThoughts", true)
                    })
                }
            })
            put("safetySettings", buildJsonArray {
                listOf(
                    "HARM_CATEGORY_HARASSMENT",
                    "HARM_CATEGORY_HATE_SPEECH",
                    "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                    "HARM_CATEGORY_DANGEROUS_CONTENT",
                    "HARM_CATEGORY_CIVIC_INTEGRITY"
                ).forEach { cat ->
                    add(buildJsonObject {
                        put("category", cat)
                        put("threshold", "BLOCK_ONLY_HIGH")
                    })
                }
            })
        }

        val effectiveProject = projectId.ifBlank { AntigravityAuth.DEFAULT_PROJECT_ID }
        val envelope = buildJsonObject {
            put("project", effectiveProject)
            put("model", request.model.id)
            put("requestType", "agent")
            put("userAgent", "antigravity")
            put("requestId", "agent-${UUID.randomUUID()}")
            put("request", innerRequest)
        }
        return envelope.toString()
    }

    internal fun parseSseChunk(
        rawPayload: String,
        sanitizedToOriginal: Map<String, String>,
        onThoughtDelta: (String) -> Unit = {},
        onDelta: (String) -> Unit,
        onToolCall: (ProposedToolCall) -> Unit,
        onUsage: (inputTokens: Int?, outputTokens: Int?, cachedTokens: Int?) -> Unit,
        onTerminalReason: (String) -> Unit = {},
        onError: (String) -> Unit
    ) {
        val trimmed = rawPayload.trim()
        if (trimmed.startsWith("[")) {
            val arr = runCatching { json.parseToJsonElement(trimmed).jsonArray }.getOrNull() ?: return
            arr.forEach { el ->
                parseSseChunk(
                    rawPayload = el.toString(),
                    sanitizedToOriginal = sanitizedToOriginal,
                    onThoughtDelta = onThoughtDelta,
                    onDelta = onDelta,
                    onToolCall = onToolCall,
                    onUsage = onUsage,
                    onTerminalReason = onTerminalReason,
                    onError = onError
                )
            }
            return
        }
        val root = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return
        root["error"]?.let { errEl ->
            val msg = runCatching { errEl.jsonObject["message"]?.jsonPrimitive?.content }.getOrNull()
                ?: errEl.toString()
            onError(msg)
            return
        }
        val responseObj = root["response"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root

        responseObj["promptFeedback"]?.let { fbEl ->
            runCatching { fbEl.jsonObject["blockReason"]?.jsonPrimitive?.content }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { onTerminalReason("blocked: $it") }
        }

        responseObj["usageMetadata"]?.let { usageEl ->
            runCatching { usageEl.jsonObject }.getOrNull()?.let { u ->
                onUsage(
                    u["promptTokenCount"]?.jsonPrimitive?.intOrNull,
                    u["candidatesTokenCount"]?.jsonPrimitive?.intOrNull,
                    u["cachedContentTokenCount"]?.jsonPrimitive?.intOrNull
                )
            }
        }

        val candidates = responseObj["candidates"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return
        for (candEl in candidates) {
            val cand = runCatching { candEl.jsonObject }.getOrNull() ?: continue
            val finishReason = cand["finishReason"]?.jsonPrimitive?.content
            if (!finishReason.isNullOrBlank() && finishReason != "STOP") {
                onTerminalReason(finishReason)
            }
            val content = cand["content"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: continue
            val parts = content["parts"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: continue
            for (partEl in parts) {
                val part = runCatching { partEl.jsonObject }.getOrNull() ?: continue
                val isThought = part["thought"]?.jsonPrimitive?.booleanOrNull == true
                if (isThought) {
                    val thoughtText = part["text"]?.jsonPrimitive?.content
                    if (!thoughtText.isNullOrEmpty()) {
                        onThoughtDelta(thoughtText)
                    }
                } else {
                    val text = part["text"]?.jsonPrimitive?.content
                    if (!text.isNullOrEmpty()) {
                        onDelta(text)
                    }
                }
                part["functionCall"]?.let { fcEl ->
                    val fc = runCatching { fcEl.jsonObject }.getOrNull() ?: return@let
                    val rawName = fc["name"]?.jsonPrimitive?.content ?: return@let
                    val toolId = sanitizedToOriginal[rawName] ?: rawName
                    val callId = fc["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                        ?: "ag-${UUID.randomUUID().toString().take(8)}"
                    val argsJson = fc["args"]?.toString() ?: "{}"
                    onToolCall(
                        ProposedToolCall(
                            callId = callId,
                            toolId = toolId,
                            argumentsJson = argsJson
                        )
                    )
                }
            }
        }
    }

    private fun sanitizeSchemaObject(obj: JsonObject): JsonObject {
        val cleaned = buildJsonObject {
            obj.entries.forEach { (k, v) ->
                if (k in STRIPPED_SCHEMA_KEYS) return@forEach
                put(k, sanitizeSchemaElement(v))
            }
        }
        val schemaType = cleaned["type"]?.jsonPrimitive?.content
        if (schemaType == "array" && !cleaned.containsKey("items")) {
            return buildJsonObject {
                cleaned.entries.forEach { (k, v) -> put(k, v) }
                put("items", buildJsonObject { put("type", "string") })
            }
        }
        val props = cleaned["properties"] as? JsonObject
        if (schemaType == "object" && (props == null || props.isEmpty())) {
            return buildJsonObject {
                cleaned.entries.forEach { (k, v) ->
                    if (k != "properties" && k != "required") put(k, v)
                }
                put("properties", buildJsonObject {
                    put("_placeholder", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Placeholder parameter.")
                    })
                })
            }
        }
        return cleaned
    }

    private fun sanitizeSchemaElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> sanitizeSchemaObject(element)
        is JsonArray -> JsonArray(element.map { sanitizeSchemaElement(it) })
        is JsonPrimitive, JsonNull -> element
    }

    private fun mapHttpError(status: Int, body: String): NeuronError.Provider {
        val detail = runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            obj["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: body.take(220)
        return when (status) {
            401, 403 -> NeuronError.Provider("Antigravity auth denied ($status): $detail")
            429 -> NeuronError.Provider("Antigravity quota rate-limited (429): $detail")
            else -> NeuronError.Provider("Antigravity error ($status): $detail")
        }
    }

    companion object {
        private const val SKIP_THOUGHT_SIGNATURE = "skip_thought_signature_validator"
        private val STRIPPED_SCHEMA_KEYS = setOf(
            "\$schema",
            "\$id",
            "additionalProperties",
            "default",
            "examples",
            "minItems",
            "maxItems",
            "minLength",
            "maxLength",
            "pattern",
            "uniqueItems",
            "title"
        )

        internal fun sanitizeToolName(toolId: String): String =
            toolId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)
    }
}
