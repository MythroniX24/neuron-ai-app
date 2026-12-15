package com.neuron.ai.data.provider

import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.security.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Carrier for [NeuronError]s across suspend boundaries. */
class ProviderException(val error: NeuronError) : Exception(error.message)

/**
 * OpenAI-compatible chat-completions provider over OkHttp + SSE.
 * Works with OpenAI, OpenRouter, Groq, Together, Ollama, LM Studio, vLLM…
 * The API key never leaves [SecureCredentialStore] except into the
 * Authorization header of a single request.
 */
class OpenAICompatibleProvider(
    override val id: String,
    private val config: ProviderConfig,
    private val credentials: SecureCredentialStore,
    httpClient: OkHttpClient? = null,
    json: Json = Json { ignoreUnknownKeys = true }
) : AIProvider {

    override val displayName: String = config.displayName

    private val wire = OpenAIWireCodec(json)
    private val jsonParser: Json = json

    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Injected by the DI layer so vision bytes come from the attachment store. */
    var imageByteLoader: (suspend (attachmentId: String) -> ByteArray?)? = null

    /** Flips off automatically if this specific gateway rejects prompt-cache params. */
    @Volatile
    private var stripCacheFields = false

    /** Flips off automatically if this specific gateway rejects reasoning_effort / include_reasoning params. */
    @Volatile
    private var stripReasoningFields = false

    private fun authHeader(): String? =
        credentials.get(config.credentialKey)?.trim()?.takeIf { it.isNotEmpty() }

    private fun Request.Builder.withProviderHeaders(): Request.Builder {
        header("Content-Type", "application/json")
        authHeader()?.let { header("Authorization", "Bearer $it") }
        config.customHeaders.forEach { (name, value) -> header(name, value) }
        return this
    }

    private fun endpoint(path: String): String = config.baseUrl.trimEnd('/') + path

    private fun supportsPromptCaching(): Boolean {
        val url = config.baseUrl.lowercase()
        return url.contains("openrouter.ai") ||
            url.contains("api.openai.com") ||
            url.contains("api.deepseek.com") ||
            url.contains("api.anthropic.com") ||
            url.contains("dashscope") ||
            url.contains("generativelanguage.googleapis.com")
    }

    private fun supportsExplicitCacheControl(modelId: String): Boolean {
        val url = config.baseUrl.lowercase()
        val m = modelId.lowercase()
        return (url.contains("openrouter.ai") || url.contains("anthropic")) &&
            (m.contains("claude") || m.contains("gemini") || m.contains("anthropic"))
    }

    // ---- Model discovery ------------------------------------------------------

    override suspend fun listModels(): List<Model> {
        // Explicit user-configured model ids win over discovery.
        if (config.modelIds.isNotEmpty()) {
            return config.modelIds.map { Model(id = it, displayName = it) }
        }

        val request = Request.Builder()
            .url(endpoint("/models"))
            .withProviderHeaders()
            .get()
            .build()

        return try {
            val body = execute(request)
            parseModels(body)
        } catch (e: ProviderException) {
            throw e
        } catch (t: Throwable) {
            throw ProviderException(NeuronError.Provider("Could not list models: ${t.message}"))
        }
    }

    private fun parseModels(body: String): List<Model> = runCatching {
        val root = jsonParser.parseToJsonElement(body).jsonObject
        val data = root["data"]?.jsonArray ?: emptyList()
        data.mapNotNull { element ->
            val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            val modelId = OpenAIWireCodec.safeContent(obj["id"]) ?: return@mapNotNull null
            val supportedParams = (obj["supported_parameters"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                ?.toSet()
                .orEmpty()
            val efforts = ModelCapabilities.extractSupportedEffortsFromJson(
                obj = obj,
                rawId = modelId,
                hasExplicitParamSchema = obj.containsKey("supported_parameters"),
                supportedParams = supportedParams,
                baseUrl = config.baseUrl
            )
            Model(
                id = modelId,
                displayName = modelId,
                supportedReasoningEfforts = efforts
            )
        }
    }.getOrDefault(emptyList())

    // ---- One-shot completion ---------------------------------------------------

    override suspend fun complete(request: CompletionRequest): Completion {
        val payload = wire.encodeRequest(
            request = request,
            imageData = imageDataOf(request),
            toolsEnabled = request.tools.isNotEmpty(),
            stream = false
        )
            .toString()
            .toRequestBody("application/json".toMediaType())

        val httpRequest = Request.Builder()
            .url(endpoint("/chat/completions"))
            .withProviderHeaders()
            .post(payload)
            .build()

        val body = try {
            execute(httpRequest)
        } catch (e: ProviderException) {
            throw e
        } catch (t: Throwable) {
            throw ProviderException(NeuronError.Provider("Request failed: ${t.message}"))
        }

        val trimmed = body.trimStart()
        var usageEvent: StreamEvent.Usage? = null
        val content = if (!trimmed.startsWith("{") && body.contains("data:")) {
            // Some OpenAI-compatible gateways stream SSE even when stream=false.
            val parser = SseChunkParser(jsonParser)
            val sb = StringBuilder()
            body.lineSequence().forEach { line ->
                if (line.startsWith("data:")) {
                    runCatching { parser.parse(line.removePrefix("data:").trim()) }
                        .getOrNull()
                        ?.forEach { event ->
                            when (event) {
                                is StreamEvent.Delta -> sb.append(event.text)
                                is StreamEvent.Usage -> usageEvent = event
                                else -> Unit
                            }
                        }
                }
            }
            parser.flush().forEach { event ->
                if (event is StreamEvent.Delta) sb.append(event.text)
            }
            sb.toString()
        } else {
            val rootObj = runCatching {
                jsonParser.parseToJsonElement(body).jsonObject
            }.getOrNull() ?: throw ProviderException(NeuronError.Provider("Malformed response from provider."))
            usageEvent = SseChunkParser.parseUsage(rootObj)
            val choice = runCatching {
                rootObj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            }.getOrNull() ?: throw ProviderException(NeuronError.Provider("Malformed response from provider."))

            OpenAIWireCodec.safeContent(
                choice["message"]?.jsonObject?.get("content")
            ) ?: ""
        }

        return Completion(
            message = ChatMessage(role = ChatMessage.Role.ASSISTANT, content = content),
            modelId = request.model.id,
            inputTokens = usageEvent?.inputTokens,
            outputTokens = usageEvent?.outputTokens,
            cachedTokens = usageEvent?.cachedTokens
        )
    }

    // ---- Streaming ----------------------------------------------------------------

    override fun stream(request: CompletionRequest): Flow<StreamEvent> = callbackFlow {
        val parser = SseChunkParser(jsonParser)
        val cachedImages = imageDataOf(request)

        fun buildHttpRequest(allowCacheFields: Boolean, allowReasoningFields: Boolean): Request {
            val payload = wire.encodeRequest(
                request = request,
                imageData = cachedImages,
                toolsEnabled = request.tools.isNotEmpty(),
                stream = true,
                promptCacheEnabled = allowCacheFields && !stripCacheFields && supportsPromptCaching(),
                explicitCacheControl = allowCacheFields && !stripCacheFields && supportsExplicitCacheControl(request.model.id),
                enableReasoning = allowReasoningFields && !stripReasoningFields,
                baseUrlHint = config.baseUrl
            )
                .toString()
                .toRequestBody("application/json".toMediaType())

            return Request.Builder()
                .url(endpoint("/chat/completions"))
                .withProviderHeaders()
                .post(payload)
                .build()
        }

        val initialAllowCache = !stripCacheFields && supportsPromptCaching()
        val initialAllowReasoning = !stripReasoningFields
        var activeCall = client.newCall(buildHttpRequest(initialAllowCache, initialAllowReasoning))

        fun handleStreamResponse(resp: Response, allowFallbackRetry: Boolean) {
            resp.use { r ->
                if (!r.isSuccessful) {
                    val errorBody = runCatching { r.body?.string() }.getOrNull()
                    val cacheRejected = allowFallbackRetry && r.code == 400 && errorBody != null && (
                        errorBody.contains("prompt_cache_key", ignoreCase = true) ||
                            errorBody.contains("stream_options", ignoreCase = true) ||
                            errorBody.contains("cache_control", ignoreCase = true)
                        )
                    val reasoningRejected = allowFallbackRetry && r.code == 400 && errorBody != null && (
                        errorBody.contains("reasoning_effort", ignoreCase = true) ||
                            errorBody.contains("include_reasoning", ignoreCase = true) ||
                            errorBody.contains("extra_body", ignoreCase = true) ||
                            errorBody.contains("\"reasoning\"", ignoreCase = true)
                        )
                    if (cacheRejected || reasoningRejected) {
                        if (cacheRejected) stripCacheFields = true
                        if (reasoningRejected) stripReasoningFields = true
                        val retryCall = client.newCall(
                            buildHttpRequest(
                                allowCacheFields = initialAllowCache && !cacheRejected,
                                allowReasoningFields = initialAllowReasoning && !reasoningRejected
                            )
                        )
                        activeCall = retryCall
                        try {
                            retryCall.execute().use { retryResp ->
                                handleStreamResponse(retryResp, allowFallbackRetry = false)
                            }
                        } catch (e: IOException) {
                            trySend(StreamEvent.Failed(mapFailure(e)))
                            close()
                        }
                        return
                    }
                    trySend(StreamEvent.Failed(OpenAIWireCodec.mapHttpError(errorBody, r.code)))
                    close()
                    return
                }

                val source = r.body?.source()
                if (source == null) {
                    trySend(StreamEvent.Failed(NeuronError.Provider("Empty response stream.")))
                    close()
                    return
                }

                try {
                    var sawSseData = false
                    val rawBody = StringBuilder()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) {
                            // Collect non-SSE lines: some providers ignore
                            // stream:true and return one plain JSON body.
                            if (!sawSseData) rawBody.append(line)
                            continue
                        }
                        sawSseData = true
                        runCatching {
                            parser.parse(line.removePrefix("data:").trim())
                        }.getOrNull()?.forEach { event ->
                            trySendBlocking(event)
                        }
                    }
                    if (sawSseData) {
                        parser.flush().forEach { trySendBlocking(it) }
                    } else {
                        // No SSE at all → check for JSON error or treat as non-stream completion
                        val bodyText = rawBody.toString().trim()
                        var handled = false
                        if (bodyText.isNotEmpty()) {
                            val rootObj = runCatching {
                                jsonParser.parseToJsonElement(bodyText).jsonObject
                            }.getOrNull()
                            val errObj = rootObj?.get("error")?.takeIf { it !is JsonNull }
                            if (errObj != null) {
                                val errMsg = runCatching {
                                    OpenAIWireCodec.safeContent(errObj.jsonObject["message"])
                                }.getOrNull() ?: OpenAIWireCodec.safeContent(errObj) ?: "Provider error"
                                trySendBlocking(StreamEvent.Failed(NeuronError.Provider(errMsg)))
                                handled = true
                            } else {
                                rootObj?.let { SseChunkParser.parseUsage(it) }?.let { usage ->
                                    trySendBlocking(usage)
                                }
                                val msgObj = rootObj?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject
                                    ?.get("message")?.jsonObject
                                val reasoningText = OpenAIWireCodec.extractReasoningText(msgObj)
                                if (!reasoningText.isNullOrEmpty()) {
                                    trySendBlocking(StreamEvent.ReasoningDelta(reasoningText))
                                }
                                val content = OpenAIWireCodec.extractVisibleText(msgObj)
                                if (!content.isNullOrEmpty()) {
                                    trySendBlocking(StreamEvent.Delta(content))
                                }
                            }
                        }
                        if (!handled) trySendBlocking(StreamEvent.Completed)
                    }
                } catch (e: IOException) {
                    trySendBlocking(StreamEvent.Failed(mapFailure(e)))
                } finally {
                    close()
                }
            }
        }

        activeCall.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                trySend(StreamEvent.Failed(mapFailure(e)))
                close()
            }

            override fun onResponse(call: Call, response: Response) {
                handleStreamResponse(response, allowFallbackRetry = initialAllowCache)
            }
        })

        awaitClose { activeCall.cancel() }
    }.flowOn(Dispatchers.IO)

    // ---- Helpers -----------------------------------------------------------------

    private suspend fun imageDataOf(request: CompletionRequest): Map<String, ByteArray> {
        val loader = imageByteLoader ?: return emptyMap()
        return request.messages
            .flatMap { msg -> msg.attachments.filter { it.isImage }.map { it.id } }
            .distinct()
            .mapNotNull { id ->
                runCatching { loader(id) }.getOrNull()?.let { id to it }
            }
            .toMap()
    }

    private fun mapFailure(e: IOException): NeuronError = when {
        e.message?.contains("timeout", ignoreCase = true) == true ->
            NeuronError.Provider("Connection timed out. Check the base URL and your network.")
        e.message?.contains("Unable to resolve", ignoreCase = true) == true ->
            NeuronError.Provider("Could not reach the provider. Check the base URL and internet.")
        else -> NeuronError.Provider("Connection failed: ${e.message ?: "network error"}")
    }

    private suspend fun execute(request: Request): String =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(ProviderException(mapFailure(e)))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        val bodyString = runCatching { resp.body?.string() }.getOrNull()
                        if (!resp.isSuccessful) {
                            continuation.resumeWithException(
                                ProviderException(OpenAIWireCodec.mapHttpError(bodyString, resp.code))
                            )
                        } else {
                            continuation.resume(bodyString.orEmpty())
                        }
                    }
                }
            })
        }
}
