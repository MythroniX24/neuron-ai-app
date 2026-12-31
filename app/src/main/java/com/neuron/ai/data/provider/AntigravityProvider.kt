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
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
import java.util.concurrent.ConcurrentHashMap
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

    // Preserves real thoughtSignature tokens emitted by Gemini 3/4/Claude across tool loops.
    private val thoughtSignatureByCallId = ConcurrentHashMap<String, String>()

    // Models that rejected thinkingConfig on an earlier request (scoped per model ID, never global).
    private val thinkingRejectedModels = ConcurrentHashMap.newKeySet<String>()

    private fun baseEndpoint(): String =
        config.baseUrl.trimEnd('/').ifBlank { AntigravityAuth.ANTIGRAVITY_ENDPOINT }

    private fun loadAccountPool(): MutableList<AntigravityTokenBundle> {
        val rawAccounts = credentials.get(ProviderRepository.accountsStorageKey(config.credentialKey))?.trim().orEmpty()
        val list = if (rawAccounts.isNotEmpty()) {
            runCatching { json.decodeFromString<List<AntigravityTokenBundle>>(rawAccounts) }.getOrNull().orEmpty()
        } else emptyList()
        if (list.isNotEmpty()) return list.toMutableList()
        val single = auth.decodeBundle(credentials.get(config.credentialKey))
            ?: throw ProviderException(
                NeuronError.Provider("Not signed in to Antigravity. Open Providers → ${config.displayName} to sign in.")
            )
        return mutableListOf(single)
    }

    private suspend fun ensureFreshBundle(
        accountIdx: Int = 0,
        forceRefresh: Boolean = false
    ): AntigravityTokenBundle {
        val pool = loadAccountPool()
        val idx = accountIdx.coerceIn(0, pool.lastIndex)
        val current = pool[idx]
        val expiringSoon = current.accessToken.isBlank() ||
            System.currentTimeMillis() >= (current.expiresAtMs - 60_000L)
        if (!forceRefresh && !expiringSoon) {
            return current
        }
        val refreshed = auth.refreshBundle(current)
        pool[idx] = refreshed
        credentials.put(ProviderRepository.accountsStorageKey(config.credentialKey), json.encodeToString(pool))
        if (idx == 0) {
            credentials.put(config.credentialKey, auth.encodeBundle(refreshed))
        }
        return refreshed
    }

    override suspend fun listModels(): List<Model> {
        val poolSize = loadAccountPool().size
        var lastError: Throwable? = null
        for (idx in 0 until poolSize) {
            try {
                val bundle = ensureFreshBundle(accountIdx = idx)
                val live = try {
                    auth.fetchAvailableModels(bundle.accessToken, bundle.projectId)
                } catch (e: ProviderException) {
                    if (e.error.message.contains("401")) {
                        val refreshed = ensureFreshBundle(accountIdx = idx, forceRefresh = true)
                        auth.fetchAvailableModels(refreshed.accessToken, refreshed.projectId)
                    } else {
                        throw e
                    }
                }
                return live.ifEmpty {
                    config.modelIds.map { ModelCapabilities.estimate(it, config.visionEnabled, config.toolsEnabled) }
                }
            } catch (e: ProviderException) {
                lastError = e
                if (idx >= poolSize - 1) throw e
            }
        }
        throw (lastError as? ProviderException ?: ProviderException(NeuronError.Provider("Failed to list Antigravity models.")))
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
                is StreamEvent.ToolCallPreparing -> Unit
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
        val activeCallRef = java.util.concurrent.atomic.AtomicReference<Call?>(null)
        try {
            val nameMapping = buildToolNameMapping(request)
            val accountPoolSize = loadAccountPool().size
            var currentAccountIdx = 0
            var activeBundle = ensureFreshBundle(accountIdx = 0)
            val url = "${baseEndpoint()}/v1internal:streamGenerateContent?alt=sse"

            suspend fun newHttpRequest(bundle: AntigravityTokenBundle, includeThinking: Boolean): Request {
                val payloadJson = buildWrappedRequestJson(
                    request = request,
                    projectId = bundle.projectId,
                    originalToSanitized = nameMapping.originalToSanitized,
                    includeThinking = includeThinking
                )
                val lowerModel = request.model.id.lowercase()
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer ${bundle.accessToken}")
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .header("Accept-Encoding", "identity")
                    .header("Cache-Control", "no-cache")
                    .header("User-Agent", AntigravityAuth.ANTIGRAVITY_USER_AGENT)
                if (lowerModel.contains("claude") && isThinkingModel(lowerModel)) {
                    reqBuilder.header("anthropic-beta", "interleaved-thinking-2025-05-14")
                }
                config.customHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
                return reqBuilder
                    .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            }

            fun shouldFallbackAccount(code: Int, errorBody: String): Boolean {
                if (code in setOf(401, 403, 429, 500, 502, 503)) return true
                val low = errorBody.lowercase()
                return low.contains("quota") || low.contains("resource_exhausted") ||
                    low.contains("rate") || low.contains("limit")
            }

            val lowerModelKey = request.model.id.lowercase()
            var retriedAuth = false
            var retriedNoThinking = false
            fun executeStream(
                bundle: AntigravityTokenBundle,
                accountIdx: Int,
                includeThinking: Boolean = lowerModelKey !in thinkingRejectedModels
            ) {
                this@callbackFlow.launch(Dispatchers.IO) {
                    val req = try {
                        newHttpRequest(bundle, includeThinking)
                    } catch (t: Throwable) {
                        trySend(StreamEvent.Failed(NeuronError.Provider(t.message ?: "Failed to build Antigravity request")))
                        close()
                        return@launch
                    }
                    val call = client.newCall(req)
                    activeCallRef.set(call)
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (call.isCanceled()) return
                            if (accountIdx + 1 < accountPoolSize) {
                                val nextIdx = accountIdx + 1
                                this@callbackFlow.launch(Dispatchers.IO) {
                                    val nextBundle = runCatching { ensureFreshBundle(accountIdx = nextIdx) }.getOrNull()
                                    if (nextBundle != null) {
                                        currentAccountIdx = nextIdx
                                        activeBundle = nextBundle
                                        retriedAuth = false
                                        executeStream(nextBundle, nextIdx, includeThinking)
                                    } else {
                                        trySend(
                                            StreamEvent.Failed(
                                                NeuronError.Provider("Antigravity connection failed: ${e.message ?: "network error"}")
                                            )
                                        )
                                        close()
                                    }
                                }
                                return
                            }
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
                                    this@callbackFlow.launch(Dispatchers.IO) {
                                        val refreshed = runCatching {
                                            ensureFreshBundle(accountIdx = accountIdx, forceRefresh = true)
                                        }.getOrNull()
                                        if (refreshed != null) {
                                            activeBundle = refreshed
                                            executeStream(refreshed, accountIdx, includeThinking)
                                        } else {
                                            trySend(StreamEvent.Failed(mapHttpError(401, "")))
                                            close()
                                        }
                                    }
                                    return
                                }
                                if (!resp.isSuccessful) {
                                    val code = resp.code
                                    val errorBody = resp.body?.string().orEmpty()
                                    val thinkingRejected = code == 400 && !retriedNoThinking && includeThinking && (
                                        errorBody.contains("thinkingConfig", ignoreCase = true) ||
                                            errorBody.contains("thinking_budget", ignoreCase = true) ||
                                            errorBody.contains("include_thoughts", ignoreCase = true) ||
                                            errorBody.contains("thinkingLevel", ignoreCase = true) ||
                                            errorBody.contains("includeThoughts", ignoreCase = true)
                                        )
                                    if (thinkingRejected) {
                                        retriedNoThinking = true
                                        thinkingRejectedModels.add(lowerModelKey)
                                        executeStream(bundle, accountIdx, includeThinking = false)
                                        return
                                    }
                                    if (accountIdx + 1 < accountPoolSize && shouldFallbackAccount(code, errorBody)) {
                                        val nextIdx = accountIdx + 1
                                        this@callbackFlow.launch(Dispatchers.IO) {
                                            val nextBundle = runCatching {
                                                ensureFreshBundle(accountIdx = nextIdx)
                                            }.getOrNull()
                                            if (nextBundle != null) {
                                                currentAccountIdx = nextIdx
                                                activeBundle = nextBundle
                                                retriedAuth = false
                                                executeStream(nextBundle, nextIdx, includeThinking)
                                            } else {
                                                trySend(StreamEvent.Failed(mapHttpError(code, errorBody)))
                                                close()
                                            }
                                        }
                                        return
                                    }
                                    trySendBlocking(
                                        StreamEvent.Failed(mapHttpError(code, errorBody))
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
                            var sawFailed = false
                            var lastTerminalReason: String? = null
                            val sentThoughtSoFar = StringBuilder()
                            val sentTextSoFar = StringBuilder()
                            val dataBuffer = StringBuilder()

                            fun flushSseEvent() {
                                if (dataBuffer.isEmpty()) return
                                val payload = dataBuffer.toString().trim()
                                dataBuffer.clear()
                                if (payload.isBlank() || payload == "[DONE]") return

                                parseSseChunk(
                                    rawPayload = payload,
                                    sanitizedToOriginal = nameMapping.sanitizedToOriginal,
                                    onThoughtDelta = { rawThought ->
                                        val already = sentThoughtSoFar.toString()
                                        val delta = when {
                                            already.isNotEmpty() && rawThought == already -> ""
                                            already.isNotEmpty() && rawThought.startsWith(already) ->
                                                rawThought.substring(already.length)
                                            else -> rawThought
                                        }
                                        if (delta.isNotEmpty()) {
                                            sentThoughtSoFar.append(delta)
                                            trySendBlocking(StreamEvent.ReasoningDelta(delta))
                                        }
                                    },
                                    onDelta = { rawText ->
                                        val already = sentTextSoFar.toString()
                                        val delta = when {
                                            already.isNotEmpty() && rawText == already -> ""
                                            already.isNotEmpty() && rawText.startsWith(already) ->
                                                rawText.substring(already.length)
                                            else -> rawText
                                        }
                                        if (delta.isNotEmpty()) {
                                            sentTextSoFar.append(delta)
                                            emittedVisibleOrTools = true
                                            trySendBlocking(StreamEvent.Delta(delta))
                                        }
                                    },
                                    onToolPreparing = { callId, toolId, partialArgs ->
                                        emittedVisibleOrTools = true
                                        trySendBlocking(
                                            StreamEvent.ToolCallPreparing(
                                                callId = callId,
                                                toolId = toolId,
                                                partialArguments = partialArgs
                                            )
                                        )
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
                                        sawFailed = true
                                        trySendBlocking(StreamEvent.Failed(NeuronError.Provider(msg)))
                                    }
                                )
                            }

                            while (!source.exhausted() && !call.isCanceled()) {
                                val line = source.readUtf8Line() ?: break
                                if (line.isEmpty()) {
                                    flushSseEvent()
                                } else if (line.startsWith("data:")) {
                                    val chunkData = line.removePrefix("data:").trimStart()
                                    if (chunkData == "[DONE]") {
                                        flushSseEvent()
                                        continue
                                    }
                                    if (dataBuffer.isNotEmpty()) {
                                        val cur = dataBuffer.toString().trim()
                                        if ((cur.startsWith("{") && cur.endsWith("}")) ||
                                            (cur.startsWith("[") && cur.endsWith("]"))
                                        ) {
                                            flushSseEvent()
                                        } else {
                                            dataBuffer.append('\n')
                                        }
                                    }
                                    dataBuffer.append(chunkData)
                                } else if (dataBuffer.isEmpty() && (line.trimStart().startsWith("{") || line.trimStart().startsWith("["))) {
                                    // Tolerate raw JSON error/response when endpoint ignores ?alt=sse
                                    dataBuffer.append(line)
                                } else if (dataBuffer.isNotEmpty() && !line.startsWith(":")) {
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
                                sawFailed = true
                                trySendBlocking(
                                    StreamEvent.Failed(
                                        NeuronError.Provider("Antigravity stopped (${lastTerminalReason}) before producing an answer.")
                                    )
                                )
                            }
                            if (!sawFailed && !call.isCanceled()) {
                                trySendBlocking(StreamEvent.Completed)
                            }
                            close()
                        }
                    }
                    })
                }
            }

            executeStream(activeBundle, currentAccountIdx)
        } catch (e: ProviderException) {
            trySend(StreamEvent.Failed(e.error))
            close()
        } catch (t: Throwable) {
            trySend(StreamEvent.Failed(NeuronError.Provider(t.message ?: "Antigravity request failed.")))
            close()
        }

        awaitClose { activeCallRef.get()?.cancel() }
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
        originalToSanitized: Map<String, String> = emptyMap(),
        includeThinking: Boolean = true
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

        // Convert non-system messages into Gemini contents, strictly preserving the invariant that:
        // 1) every `model` `functionCall` turn comes immediately after a `user` turn or a pure `functionResponse` turn,
        // 2) every `functionCall` has a matching `functionResponse` in the very next turn (no dangling calls),
        // 3) `user` `functionResponse` turns never mix plain text / inlineData with `functionResponse` parts,
        // 4) `contents` always begins with a `user` turn.
        data class GeminiTurn(val role: String, val parts: MutableList<JsonObject>)

        fun isToolResponseTurn(t: GeminiTurn?): Boolean =
            t != null && t.role == "user" && t.parts.isNotEmpty() && t.parts.all { it.containsKey("functionResponse") }

        fun hasFunctionCall(t: GeminiTurn?): Boolean =
            t != null && t.role == "model" && t.parts.any { it.containsKey("functionCall") }

        val rawTurns = mutableListOf<GeminiTurn>()
        var pendingCallIds = linkedSetOf<String>()

        fun closeDanglingFunctionCallsOnLastModelTurn() {
            if (pendingCallIds.isEmpty()) return
            val modelIdx = rawTurns.indexOfLast { hasFunctionCall(it) }
            if (modelIdx >= 0) {
                val filteredParts = rawTurns[modelIdx].parts.filterNot { part ->
                    val fc = part["functionCall"] as? JsonObject ?: return@filterNot false
                    val cid = fc["id"].strOrNull().orEmpty()
                    "__anon__" in pendingCallIds || cid in pendingCallIds || cid.isBlank()
                }.toMutableList()
                if (filteredParts.isEmpty()) {
                    rawTurns.removeAt(modelIdx)
                } else {
                    rawTurns[modelIdx] = GeminiTurn("model", filteredParts)
                }
            }
            pendingCallIds.clear()
        }

        fun appendUserTextOrMedia(parts: List<JsonObject>) {
            if (parts.isEmpty()) return
            val last = rawTurns.lastOrNull()
            when {
                isToolResponseTurn(last) -> {
                    // Never merge user text into a pure functionResponse turn; close the exchange first.
                    rawTurns += GeminiTurn("model", mutableListOf(buildJsonObject { put("text", "(Acknowledged.)") }))
                    rawTurns += GeminiTurn("user", parts.toMutableList())
                }
                last != null && last.role == "user" -> last.parts.addAll(parts)
                else -> rawTurns += GeminiTurn("user", parts.toMutableList())
            }
        }

        for (msg in request.messages) {
            when (msg.role) {
                ChatMessage.Role.SYSTEM -> Unit
                ChatMessage.Role.USER -> {
                    closeDanglingFunctionCallsOnLastModelTurn()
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
                    appendUserTextOrMedia(parts)
                }
                ChatMessage.Role.ASSISTANT -> {
                    closeDanglingFunctionCallsOnLastModelTurn()
                    val parts = mutableListOf<JsonObject>()
                    if (msg.content.isNotBlank()) {
                        parts += buildJsonObject { put("text", msg.content) }
                    }
                    val newPending = linkedSetOf<String>()
                    msg.toolCalls.forEach { tc ->
                        val fnName = originalToSanitized[tc.toolId] ?: sanitizeToolName(tc.toolId)
                        val argsObj = runCatching {
                            json.parseToJsonElement(tc.argumentsJson.ifBlank { "{}" }).jsonObject
                        }.getOrDefault(buildJsonObject {})
                        val signature = thoughtSignatureByCallId[tc.callId] ?: SKIP_THOUGHT_SIGNATURE
                        parts += buildJsonObject {
                            put("functionCall", buildJsonObject {
                                put("id", tc.callId)
                                put("name", fnName)
                                put("args", argsObj)
                            })
                            put("thoughtSignature", signature)
                        }
                        if (tc.callId.isNotBlank()) newPending += tc.callId
                    }
                    if (parts.isNotEmpty()) {
                        val last = rawTurns.lastOrNull()
                        if (msg.toolCalls.isNotEmpty()) {
                            // Ensure a functionCall model turn ALWAYS immediately follows a user or functionResponse turn.
                            if (last == null || last.role == "model") {
                                rawTurns += GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") }))
                            }
                            rawTurns += GeminiTurn("model", parts)
                            pendingCallIds = newPending
                            if (pendingCallIds.isEmpty()) {
                                pendingCallIds.add("__anon__")
                            }
                        } else if (last != null && last.role == "model" && !hasFunctionCall(last)) {
                            last.parts.addAll(parts)
                        } else if (last != null && last.role == "model") {
                            rawTurns += GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") }))
                            rawTurns += GeminiTurn("model", parts)
                        } else {
                            rawTurns += GeminiTurn("model", parts)
                        }
                    }
                }
                ChatMessage.Role.TOOL -> {
                    val callId = msg.toolCallId.orEmpty()
                    val resolvedName = callIdToToolName[callId]
                    val lastTurn = rawTurns.lastOrNull()
                    val lastIsModelWithCalls = hasFunctionCall(lastTurn)
                    val lastIsToolResponseBatch = isToolResponseTurn(lastTurn)
                    val canAttachNativeResponse = resolvedName != null &&
                        (callId in pendingCallIds || "__anon__" in pendingCallIds) &&
                        (lastIsModelWithCalls || lastIsToolResponseBatch)

                    if (canAttachNativeResponse) {
                        pendingCallIds.remove(callId)
                        val part = buildJsonObject {
                            put("functionResponse", buildJsonObject {
                                if (callId.isNotBlank()) put("id", callId)
                                put("name", resolvedName)
                                put("response", buildJsonObject {
                                    put("output", msg.content)
                                })
                            })
                        }
                        if (lastIsToolResponseBatch && lastTurn != null) {
                            lastTurn.parts.add(part)
                        } else {
                            rawTurns += GeminiTurn("user", mutableListOf(part))
                        }
                    } else {
                        // Orphaned historical tool message or unmatched callId: degrade safely to text context
                        // so Gemini never rejects with 400 "Got function response with name 'tool'".
                        val label = resolvedName ?: "tool"
                        val snippet = msg.content.trim().take(1200)
                        if (snippet.isNotEmpty()) {
                            appendUserTextOrMedia(
                                listOf(buildJsonObject { put("text", "[Previous $label result]: $snippet") })
                            )
                        }
                    }
                }
            }
        }
        closeDanglingFunctionCallsOnLastModelTurn()

        // Final invariant enforcement pass: guarantee clean user/model alternation & exact call/response pairing.
        val contents = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        run {
            val cleaned = rawTurns.filter { it.parts.isNotEmpty() }.toMutableList()
            val normalized = mutableListOf<GeminiTurn>()
            var idx = 0
            while (idx < cleaned.size) {
                val cur = cleaned[idx]
                if (hasFunctionCall(cur)) {
                    val next = cleaned.getOrNull(idx + 1)
                    if (isToolResponseTurn(next) && next != null) {
                        val respIds = next.parts.mapNotNull {
                            (it["functionResponse"] as? JsonObject)?.get("id").strOrNull()?.takeIf { id -> id.isNotBlank() }
                        }.toSet()
                        val keptModelParts = cur.parts.filter { p ->
                            val fc = p["functionCall"] as? JsonObject ?: return@filter true
                            val cid = fc["id"].strOrNull().orEmpty()
                            cid.isBlank() || respIds.isEmpty() || cid in respIds
                        }.toMutableList()
                        val keptFcIds = keptModelParts.mapNotNull {
                            (it["functionCall"] as? JsonObject)?.get("id").strOrNull()?.takeIf { id -> id.isNotBlank() }
                        }.toSet()
                        val keptRespParts = next.parts.filter { p ->
                            val fr = p["functionResponse"] as? JsonObject ?: return@filter false
                            val cid = fr["id"].strOrNull().orEmpty()
                            cid.isBlank() || keptFcIds.isEmpty() || cid in keptFcIds
                        }.toMutableList()

                        if (keptModelParts.any { it.containsKey("functionCall") } && keptRespParts.isNotEmpty()) {
                            val prev = normalized.lastOrNull()
                            if (prev == null || prev.role == "model") {
                                normalized += GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") }))
                            }
                            normalized += GeminiTurn("model", keptModelParts)
                            normalized += GeminiTurn("user", keptRespParts)
                        } else {
                            val textOnly = cur.parts.filterNot { it.containsKey("functionCall") }.toMutableList()
                            if (textOnly.isNotEmpty()) {
                                val prev = normalized.lastOrNull()
                                if (prev == null || prev.role == "model") {
                                    normalized += GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") }))
                                }
                                normalized += GeminiTurn("model", textOnly)
                            }
                        }
                        idx += 2
                        continue
                    } else {
                        // Dangling functionCall without tool responses: strip calls and keep only text if any.
                        val textOnly = cur.parts.filterNot { it.containsKey("functionCall") }.toMutableList()
                        if (textOnly.isNotEmpty()) {
                            val prev = normalized.lastOrNull()
                            if (prev != null && prev.role == "model" && !hasFunctionCall(prev)) {
                                prev.parts.addAll(textOnly)
                            } else {
                                if (prev == null || prev.role == "model") {
                                    normalized += GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") }))
                                }
                                normalized += GeminiTurn("model", textOnly)
                            }
                        }
                        idx++
                        continue
                    }
                } else if (isToolResponseTurn(cur)) {
                    // Orphan functionResponse turn -> convert to user text context cleanly.
                    val textSummaries = cur.parts.mapNotNull { part ->
                        val fr = part["functionResponse"] as? JsonObject ?: return@mapNotNull null
                        val fn = fr["name"].strOrNull() ?: "tool"
                        val out = (fr["response"] as? JsonObject)?.get("output").strOrNull().orEmpty().trim().take(1200)
                        if (out.isBlank()) null else buildJsonObject { put("text", "[Previous $fn result]: $out") }
                    }.toMutableList()
                    if (textSummaries.isNotEmpty()) {
                        val prev = normalized.lastOrNull()
                        if (prev != null && prev.role == "user" && !isToolResponseTurn(prev)) {
                            prev.parts.addAll(textSummaries)
                        } else {
                            if (isToolResponseTurn(prev)) {
                                normalized += GeminiTurn("model", mutableListOf(buildJsonObject { put("text", "(Acknowledged.)") }))
                            }
                            normalized += GeminiTurn("user", textSummaries)
                        }
                    }
                    idx++
                    continue
                } else {
                    val prev = normalized.lastOrNull()
                    if (cur.role == "user") {
                        if (prev != null && prev.role == "user" && !isToolResponseTurn(prev)) {
                            prev.parts.addAll(cur.parts)
                        } else {
                            if (isToolResponseTurn(prev)) {
                                normalized += GeminiTurn("model", mutableListOf(buildJsonObject { put("text", "(Acknowledged.)") }))
                            }
                            normalized += GeminiTurn("user", cur.parts.toMutableList())
                        }
                    } else {
                        if (prev == null) {
                            normalized += GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") }))
                            normalized += GeminiTurn("model", cur.parts.toMutableList())
                        } else if (prev.role == "model" && !hasFunctionCall(prev)) {
                            prev.parts.addAll(cur.parts)
                        } else if (prev.role == "model") {
                            normalized += GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") }))
                            normalized += GeminiTurn("model", cur.parts.toMutableList())
                        } else {
                            normalized += GeminiTurn("model", cur.parts.toMutableList())
                        }
                    }
                    idx++
                }
            }
            if (normalized.firstOrNull()?.role == "model") {
                normalized.add(0, GeminiTurn("user", mutableListOf(buildJsonObject { put("text", "Continue.") })))
            }
            normalized.forEach { contents += it.role to it.parts }
        }

        val lowerModel = request.model.id.lowercase()
        val isClaude = lowerModel.contains("claude")
        val isClaudeThinking = isClaude && isThinkingModel(lowerModel)
        val isImageModel = lowerModel.contains("image") || lowerModel.contains("imagen")
        val hasTools = !isImageModel && request.tools.isNotEmpty()

        val innerRequest = buildJsonObject {
            put("sessionId", request.promptCacheKey ?: UUID.randomUUID().toString())
            val orderedReplacements = originalToSanitized.entries
                .filter { it.key != it.value }
                .sortedByDescending { it.key.length }
            fun alignToolNamesForModel(text: String): String {
                if (orderedReplacements.isEmpty() || text.isEmpty()) return text
                var updated = text
                for ((orig, sanitized) in orderedReplacements) {
                    if (updated.contains(orig)) {
                        updated = updated.replace(orig, sanitized)
                    }
                }
                return updated
            }
            val combinedSystemParts = buildList {
                add(AntigravityAuth.ANTIGRAVITY_SYSTEM_INSTRUCTION)
                if (hasTools) {
                    if (isClaude) {
                        add(AntigravityAuth.CLAUDE_TOOL_SYSTEM_INSTRUCTION)
                    }
                    add(ANTIGRAVITY_TOOL_EXECUTION_DIRECTIVE)
                }
                systemTexts.forEach { add(alignToolNamesForModel(it)) }
            }
            put("systemInstruction", buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", combinedSystemParts.joinToString("\n\n")) })
                })
            })
            put("contents", buildJsonArray {
                contents.forEach { (role, parts) ->
                    add(buildJsonObject {
                        put("role", role)
                        put("parts", buildJsonArray { parts.forEach { add(it) } })
                    })
                }
            })
            if (hasTools) {
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            request.tools.forEach { spec ->
                                val fnName = originalToSanitized[spec.id] ?: sanitizeToolName(spec.id)
                                val rawSchema = runCatching {
                                    json.parseToJsonElement(spec.parametersSchemaJson).jsonObject
                                }.getOrDefault(buildJsonObject { put("type", "object") })
                                val rawProps = rawSchema["properties"] as? JsonObject
                                val hasTopLevelProps = rawProps != null && rawProps.isNotEmpty()
                                add(buildJsonObject {
                                    put("name", fnName)
                                    put("description", alignToolNamesForModel(spec.description))
                                    if (hasTopLevelProps || isClaude) {
                                        val cleanedSchema = sanitizeSchemaObject(
                                            rawSchema,
                                            uppercaseTypes = !isClaude,
                                            requireNonEmptyProps = isClaude
                                        )
                                        put("parameters", cleanedSchema)
                                    }
                                })
                            }
                        })
                    })
                })
                put("toolConfig", buildJsonObject {
                    put("functionCallingConfig", buildJsonObject {
                        put("mode", if (isClaude) "VALIDATED" else "AUTO")
                    })
                })
            }
            put("generationConfig", buildJsonObject {
                put("temperature", request.temperature)
                val maxOut = request.maxOutputTokens ?: if (isClaudeThinking) 64_000 else 32_768
                put("maxOutputTokens", maxOut)
                if (includeThinking && !isImageModel) {
                    val requestedEffort = request.reasoningEffort?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                    when {
                        requestedEffort == "none" || requestedEffort == "off" -> {
                            if (!isClaude && !lowerModel.contains("-pro")) {
                                put("thinkingConfig", buildJsonObject {
                                    put("includeThoughts", false)
                                    put("thinkingBudget", 0)
                                })
                            }
                        }
                        isClaudeThinking -> {
                            val desiredBudget = when (requestedEffort) {
                                "minimal" -> 2_048
                                "low" -> 4_096
                                "medium" -> 16_384
                                "high" -> 24_576
                                "xhigh", "max" -> 32_768
                                else -> 16_384
                            }
                            val budget = minOf(desiredBudget, maxOut - 1024).coerceAtLeast(1024)
                            put("thinkingConfig", buildJsonObject {
                                put("include_thoughts", true)
                                put("thinking_budget", budget)
                            })
                        }
                        !isClaude && isGemini3TierModel(lowerModel) -> {
                            val level = resolveGemini3ThinkingLevel(lowerModel, requestedEffort)
                            put("thinkingConfig", buildJsonObject {
                                put("includeThoughts", true)
                                if (level != null) put("thinkingLevel", level)
                            })
                        }
                        !isClaude && (
                            lowerModel.contains("gemini") ||
                                lowerModel.contains("thinking") ||
                                lowerModel.contains("gpt-oss")
                            ) -> {
                            val budget = when (requestedEffort) {
                                "minimal" -> 1_024
                                "low" -> 4_096
                                "medium" -> 12_288
                                "high" -> 24_576
                                "xhigh", "max" -> 32_768
                                else -> if (lowerModel.contains("-pro")) 16_384 else 12_288
                            }
                            put("thinkingConfig", buildJsonObject {
                                put("includeThoughts", true)
                                if (budget != null) put("thinkingBudget", minOf(budget, maxOut - 1024).coerceAtLeast(1024))
                            })
                        }
                    }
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
        onToolPreparing: (callId: String, toolId: String, partialArgs: String) -> Unit = { _, _, _ -> },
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
                    onToolPreparing = onToolPreparing,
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
            val msg = runCatching { errEl.jsonObject["message"].strOrNull() }.getOrNull()
                ?: errEl.toString()
            onError(msg)
            return
        }
        val responseObj = root["response"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root

        responseObj["promptFeedback"]?.let { fbEl ->
            runCatching { fbEl.jsonObject["blockReason"].strOrNull() }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { onTerminalReason("blocked: $it") }
        }

        responseObj["usageMetadata"]?.let { usageEl ->
            runCatching { usageEl.jsonObject }.getOrNull()?.let { u ->
                val candTok = u["candidatesTokenCount"].intValOrNull()
                val thoughtTok = u["thoughtsTokenCount"].intValOrNull()
                // Output throughput MUST include reasoning/thinking + tool/answer tokens, NEVER prompt/cached input tokens
                val totalOutputInclThinking = if (candTok != null || thoughtTok != null) {
                    (candTok ?: 0) + (thoughtTok ?: 0)
                } else null
                onUsage(
                    u["promptTokenCount"].intValOrNull(),
                    totalOutputInclThinking,
                    u["cachedContentTokenCount"].intValOrNull()
                )
            }
        }

        val candidates = responseObj["candidates"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return
        for (candEl in candidates) {
            val cand = runCatching { candEl.jsonObject }.getOrNull() ?: continue
            val finishReason = cand["finishReason"].strOrNull()
            if (!finishReason.isNullOrBlank() && finishReason != "STOP") {
                onTerminalReason(finishReason)
            }
            val content = cand["content"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: continue
            val parts = content["parts"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: continue
            for ((partIdx, partEl) in parts.withIndex()) {
                val part = runCatching { partEl.jsonObject }.getOrNull() ?: continue
                val partType = part["type"].strOrNull()
                val isThought = part["thought"].boolValOrNull() == true ||
                    partType.equals("thinking", ignoreCase = true) ||
                    partType.equals("thought", ignoreCase = true) ||
                    partType.equals("reasoning", ignoreCase = true)
                val inlineThoughtStr = part["thought"].strOrNull()?.takeIf {
                    !it.equals("true", ignoreCase = true) && !it.equals("false", ignoreCase = true) && it.isNotBlank()
                } ?: part["thoughtText"].strOrNull()?.takeIf { it.isNotBlank() }
                    ?: part["thoughtSummary"].strOrNull()?.takeIf { it.isNotBlank() }
                    ?: part["thinking"].strOrNull()?.takeIf { it.isNotBlank() }
                    ?: part["reasoning"].strOrNull()?.takeIf { it.isNotBlank() }
                    ?: part["reasoningContent"].strOrNull()?.takeIf { it.isNotBlank() }
                    ?: part["reasoning_content"].strOrNull()?.takeIf { it.isNotBlank() }
                if (inlineThoughtStr != null) {
                    onThoughtDelta(inlineThoughtStr)
                } else if (isThought) {
                    val thoughtText = part["text"].strOrNull()
                    if (!thoughtText.isNullOrEmpty()) {
                        onThoughtDelta(thoughtText)
                    }
                } else {
                    val text = part["text"].strOrNull()
                    if (!text.isNullOrEmpty()) {
                        onDelta(text)
                    }
                }
                val partThoughtSig = part["thoughtSignature"].strOrNull()
                    ?.takeIf { it.isNotBlank() }
                part["functionCall"]?.let { fcEl ->
                    val fc = runCatching { fcEl.jsonObject }.getOrNull() ?: return@let
                    val rawName = fc["name"].strOrNull() ?: return@let
                    val strippedNs = rawName.substringAfterLast(':')
                    val toolId = sanitizedToOriginal[rawName]
                        ?: sanitizedToOriginal[strippedNs]
                        ?: sanitizedToOriginal[sanitizeToolName(strippedNs)]
                        ?: rawName
                    val callId = fc["id"].strOrNull()?.takeIf { it.isNotBlank() }
                        ?: "ag-part-$partIdx-${rawName.replace(Regex("[^A-Za-z0-9_-]"), "_")}"
                    val fcSig = partThoughtSig
                        ?: fc["thoughtSignature"].strOrNull()?.takeIf { it.isNotBlank() }
                    if (fcSig != null) {
                        if (thoughtSignatureByCallId.size >= 256) {
                            thoughtSignatureByCallId.clear()
                        }
                        thoughtSignatureByCallId[callId] = fcSig
                    }
                    val partialArgs = fc["partialArgs"]?.toString()
                    val argsJson = fc["args"]?.toString() ?: partialArgs ?: "{}"
                    onToolPreparing(callId, toolId, argsJson.take(300))
                    if (partialArgs == null || fc["args"] != null) {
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
    }

    private fun isThinkingModel(lowerModel: String): Boolean =
        lowerModel.contains("thinking") ||
            lowerModel.contains("4-0") ||
            lowerModel.contains("4.0") ||
            lowerModel.contains("4-1") ||
            lowerModel.contains("4.1") ||
            lowerModel.contains("4-5") ||
            lowerModel.contains("4.5") ||
            lowerModel.contains("4-6") ||
            lowerModel.contains("4.6") ||
            lowerModel.contains("4-7") ||
            lowerModel.contains("4.7") ||
            lowerModel.contains("5-") ||
            lowerModel.contains("5.") ||
            lowerModel.contains("opus-4") ||
            lowerModel.contains("sonnet-4") ||
            lowerModel.contains("hydrogen") ||
            lowerModel.contains("gpt-oss") ||
            lowerModel.contains("3-7") ||
            lowerModel.contains("3.7")

    private fun isGemini3TierModel(lowerModel: String): Boolean =
        Regex("""^gemini-(?:3(?:\.\d+)?-(?:pro|flash)|(?:4[-_ ])?hydrogen)""").containsMatchIn(lowerModel) &&
            !lowerModel.startsWith("gemini-3.8-")

    private fun resolveGemini3ThinkingLevel(lowerModel: String, requestedEffort: String? = null): String? {
        val isPro = lowerModel.contains("-pro")
        if (!requestedEffort.isNullOrBlank()) {
            return when (requestedEffort.trim().lowercase()) {
                "minimal" -> if (isPro) "low" else "minimal"
                "low" -> "low"
                "medium" -> "medium"
                "high", "xhigh", "max" -> "high"
                else -> if (isPro) "medium" else "low"
            }
        }
        return when {
            lowerModel.endsWith("-high") -> "high"
            lowerModel.endsWith("-medium") -> if (isPro) "high" else "medium"
            lowerModel.endsWith("-low") -> "low"
            lowerModel.endsWith("-minimal") -> if (isPro) "low" else "minimal"
            else -> if (isPro) "high" else "medium"
        }
    }

    private fun sanitizeSchemaObject(
        obj: JsonObject,
        uppercaseTypes: Boolean = true,
        requireNonEmptyProps: Boolean = false
    ): JsonObject {
        // 1. Flatten nullable/union type arrays & anyOf/oneOf first
        var working = obj
        val unionEl = working["anyOf"] ?: working["oneOf"]
        if (unionEl is JsonArray && unionEl.isNotEmpty()) {
            val picked = unionEl.filterIsInstance<JsonObject>().maxByOrNull { opt ->
                val t = opt["type"].strOrNull()?.lowercase()
                when {
                    t == "object" || opt.containsKey("properties") -> 3
                    t == "array" || opt.containsKey("items") -> 2
                    t != null && t != "null" -> 1
                    else -> 0
                }
            }
            if (picked != null) {
                working = buildJsonObject {
                    working.entries.forEach { (k, v) ->
                        if (k != "anyOf" && k != "oneOf") put(k, v)
                    }
                    picked.entries.forEach { (k, v) ->
                        if (!working.containsKey(k)) put(k, v)
                    }
                }
            }
        }

        val cleaned = buildJsonObject {
            working.entries.forEach { (k, v) ->
                if (k in STRIPPED_SCHEMA_KEYS || k == "anyOf" || k == "oneOf") return@forEach
                when {
                    // Map property names to sanitized sub-schemas without treating "properties" itself
                    // as a JSON Schema (prevents a field named "type" from throwing JsonObject cast errors).
                    k == "properties" && v is JsonObject -> {
                        put("properties", buildJsonObject {
                            v.entries.forEach { (propName, propSchema) ->
                                put(propName, sanitizeSchemaElement(propSchema, uppercaseTypes, requireNonEmptyProps))
                            }
                        })
                    }
                    k == "type" && v is JsonPrimitive && v.isString -> {
                        val rawType = v.content.trim()
                        put("type", if (uppercaseTypes) rawType.uppercase() else rawType.lowercase())
                    }
                    k == "type" && v is JsonArray -> {
                        val primary = v.firstOrNull { el ->
                            el.strOrNull()?.equals("null", ignoreCase = true) == false
                        }.strOrNull() ?: "string"
                        put("type", if (uppercaseTypes) primary.uppercase() else primary.lowercase())
                    }
                    else -> put(k, sanitizeSchemaElement(v, uppercaseTypes, requireNonEmptyProps))
                }
            }
        }

        val schemaType = cleaned["type"].strOrNull()?.lowercase()
        val props = cleaned["properties"] as? JsonObject
        val propNames = props?.keys ?: emptySet()

        // Filter `required` strictly to existing properties (prevents VALIDATED 400 / MALFORMED_FUNCTION_CALL)
        val filteredRequired = (cleaned["required"] as? JsonArray)
            ?.mapNotNull { el -> (el as? JsonPrimitive)?.content }
            ?.filter { it in propNames }
            ?.distinct()
            .orEmpty()

        if (schemaType == "array" && !cleaned.containsKey("items")) {
            return buildJsonObject {
                cleaned.entries.forEach { (k, v) ->
                    if (k != "required") put(k, v)
                }
                put("items", buildJsonObject { put("type", if (uppercaseTypes) "STRING" else "string") })
            }
        }
        if (schemaType == "object" && (props == null || props.isEmpty())) {
            val allowsFreeform = cleaned["additionalProperties"] != null
            if (!requireNonEmptyProps && allowsFreeform) {
                return cleaned
            }
            return buildJsonObject {
                cleaned.entries.forEach { (k, v) ->
                    if (k != "properties" && k != "required") put(k, v)
                }
                put("properties", buildJsonObject {
                    put("_placeholder", buildJsonObject {
                        put("type", if (uppercaseTypes) "BOOLEAN" else "boolean")
                        put("description", "Placeholder. Always pass true.")
                    })
                })
                if (requireNonEmptyProps) {
                    put("required", buildJsonArray { add(JsonPrimitive("_placeholder")) })
                }
            }
        }
        return buildJsonObject {
            cleaned.entries.forEach { (k, v) ->
                if (k == "required") {
                    if (filteredRequired.isNotEmpty()) {
                        put("required", buildJsonArray { filteredRequired.forEach { add(JsonPrimitive(it)) } })
                    }
                } else {
                    put(k, v)
                }
            }
        }
    }

    private fun sanitizeSchemaElement(
        element: JsonElement,
        uppercaseTypes: Boolean = true,
        requireNonEmptyProps: Boolean = false
    ): JsonElement = when (element) {
        is JsonObject -> sanitizeSchemaObject(element, uppercaseTypes, requireNonEmptyProps)
        is JsonArray -> JsonArray(element.map { sanitizeSchemaElement(it, uppercaseTypes, requireNonEmptyProps) })
        is JsonPrimitive, JsonNull -> element
    }

    private fun mapHttpError(status: Int, body: String): NeuronError.Provider {
        val detail = runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            (obj["error"] as? JsonObject)?.get("message").strOrNull()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: body.take(220)
        return when (status) {
            401, 403 -> NeuronError.Provider("Antigravity auth denied ($status): $detail")
            429 -> NeuronError.Provider("Antigravity quota rate-limited (429): $detail")
            else -> NeuronError.Provider("Antigravity error ($status): $detail")
        }
    }

    private fun JsonElement?.strOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.intValOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull

    private fun JsonElement?.boolValOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

    companion object {
        private const val SKIP_THOUGHT_SIGNATURE = "skip_thought_signature_validator"
        private val STRIPPED_SCHEMA_KEYS = setOf(
            "\$schema",
            "\$id",
            "\$defs",
            "\$ref",
            "\$comment",
            "definitions",
            "const",
            "additionalProperties",
            "propertyNames",
            "default",
            "examples",
            "minItems",
            "maxItems",
            "minLength",
            "maxLength",
            "exclusiveMinimum",
            "exclusiveMaximum",
            "pattern",
            "format",
            "uniqueItems",
            "unevaluatedProperties",
            "unevaluatedItems",
            "patternProperties",
            "dependentRequired",
            "dependentSchemas",
            "minContains",
            "maxContains",
            "title"
        )

        private const val TOOL_EXECUTION_REMINDER_MARKER = "ANTIGRAVITY_NATIVE_TOOL_EXECUTION"

        private val ANTIGRAVITY_TOOL_EXECUTION_DIRECTIVE = """
            [$TOOL_EXECUTION_REMINDER_MARKER]
            1. You have REAL native function declarations attached to this request (including terminal_run for Termux/Linux shell commands, filesystem tools, web search, memory_remember, and UI tools).
            2. Whenever the user asks you to run a command, inspect the terminal/environment, read/edit files, or save a memory, IMMEDIATELY emit a native structured functionCall part.
            3. NEVER pretend you ran a command, NEVER say "I am running the command..." or "Running now..." without emitting the actual functionCall in the SAME response, and NEVER write <tool_call> XML or @call JSON as text.
        """.trimIndent()

        internal fun sanitizeToolName(toolId: String): String =
            toolId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)
    }
}
