package com.neuron.ai.data.provider

import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Wire codec between Neuron's transport-agnostic [ChatMessage] model and the
 * OpenAI-compatible JSON protocol. Stateless and pure Kotlin — unit-testable
 * without Android. Streaming state lives in [SseChunkParser] (one per stream).
 */
internal class OpenAIWireCodec(private val json: Json) {

    /**
     * Encodes a completion request. [imageData] maps attachment ids to already
     * loaded PNG/JPEG bytes; image attachments without an entry are skipped.
     * [toolsEnabled] = false omits the function-calling schema entirely — many
     * models/providers reject it outright, and a tool-less turn must still
     * complete (the agent loop falls back to plain chat in that case).
     */
    fun encodeRequest(
        request: CompletionRequest,
        imageData: Map<String, ByteArray> = emptyMap(),
        toolsEnabled: Boolean = true,
        stream: Boolean = true,
        promptCacheEnabled: Boolean = false,
        explicitCacheControl: Boolean = false,
        enableReasoning: Boolean = false,
        baseUrlHint: String = ""
    ): JsonObject = buildJsonObject {
        put("model", request.model.id)
        put(
            "messages",
            buildJsonArray {
                // The safety net also needs to know whether TOOL rows are
                // legal on THIS request: when no tools are wired (schema
                // rejection fallback, tool-less models), tool rows and
                // tool_calls are converted to plain text instead — strict
                // gateways reject tool messages without a tools array.
                val toolsWired = request.tools.isNotEmpty() && toolsEnabled
                repairToolSequence(request.messages, toolsWired)
                    .forEach { add(encodeMessage(it, imageData, explicitCacheControl)) }
            }
        )
        if (request.tools.isNotEmpty() && toolsEnabled) {
            put("tools", buildJsonArray {
                request.tools.forEach { tool ->
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", tool.id)
                            put("description", tool.description)
                            put(
                                "parameters",
                                runCatching { json.parseToJsonElement(tool.parametersSchemaJson) }
                                    .getOrElse { buildJsonObject { put("type", "object") } }
                            )
                        })
                    })
                }
            })
        }
        put("temperature", request.temperature)
        put("stream", stream)
        if (stream && promptCacheEnabled) {
            put("stream_options", buildJsonObject { put("include_usage", true) })
        }
        if (promptCacheEnabled && !request.promptCacheKey.isNullOrBlank()) {
            put("prompt_cache_key", request.promptCacheKey)
        }
        if (enableReasoning) {
            val lowerUrl = baseUrlHint.lowercase()
            val lowerModel = request.model.id.lowercase()
            val explicitEffort = request.reasoningEffort?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (explicitEffort == "none" || explicitEffort == "off") {
                when {
                    lowerUrl.contains("openrouter.ai") -> {
                        put("include_reasoning", false)
                        put("reasoning", buildJsonObject {
                            put("enabled", false)
                            put("effort", "none")
                        })
                    }
                    lowerUrl.contains("generativelanguage.googleapis.com") -> {
                        put("reasoning_effort", "none")
                        put(
                            "extra_body",
                            buildJsonObject {
                                put(
                                    "google",
                                    buildJsonObject {
                                        put(
                                            "thinking_config",
                                            buildJsonObject {
                                                put("include_thoughts", false)
                                                put("thinking_budget", 0)
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                    isLikelyReasoningModel(lowerModel) -> {
                        put("reasoning_effort", "none")
                    }
                }
            } else {
                val resolvedEffort = explicitEffort ?: if (request.tools.isNotEmpty() || isLikelyReasoningModel(lowerModel)) "high" else "medium"
                when {
                    lowerUrl.contains("openrouter.ai") -> {
                        put("include_reasoning", true)
                        put("reasoning", buildJsonObject { put("effort", resolvedEffort) })
                    }
                    lowerUrl.contains("generativelanguage.googleapis.com") -> {
                        put("reasoning_effort", resolvedEffort)
                        put(
                            "extra_body",
                            buildJsonObject {
                                put(
                                    "google",
                                    buildJsonObject {
                                        put(
                                            "thinking_config",
                                            buildJsonObject { put("include_thoughts", true) }
                                        )
                                    }
                                )
                            }
                        )
                    }
                    isLikelyReasoningModel(lowerModel) || explicitEffort != null -> {
                        put("reasoning_effort", resolvedEffort)
                    }
                }
            }
        }
        request.maxOutputTokens?.let { put("max_tokens", it) }
    }

    internal fun encodeMessage(
        message: ChatMessage,
        imageData: Map<String, ByteArray> = emptyMap(),
        explicitCacheControl: Boolean = false
    ): JsonObject = buildJsonObject {
        put("role", message.role.name.lowercase())
        when (message.role) {
            ChatMessage.Role.TOOL -> {
                // Never emit an empty/null TOOL content — strict validators
                // require a non-empty string here.
                put("content", message.content.ifBlank { "[no output]" })
                message.toolCallId?.let { put("tool_call_id", it) }
            }

            ChatMessage.Role.ASSISTANT ->
                if (message.toolCalls.isNotEmpty()) {
                    // Empty STRING, never null: several OpenAI-compatible
                    // servers (vLLM/llama.cpp-style) reject "content": null
                    // on assistant messages outright.
                    put("content", message.content.ifBlank { "" })
                    put("tool_calls", buildJsonArray {
                        message.toolCalls.forEach { call ->
                            add(buildJsonObject {
                                put("id", call.callId)
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", call.toolId)
                                    put("arguments", call.argumentsJson)
                                })
                            })
                        }
                    })
                } else {
                    put("content", message.content)
                }

            ChatMessage.Role.USER -> {
                val images = message.attachments
                    .filter { it.isImage }
                    .mapNotNull { att -> imageData[att.id]?.let { att to it } }

                if (images.isEmpty()) {
                    put("content", message.content)
                } else {
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", message.content)
                        })
                        images.forEach { (att, bytes) ->
                            add(buildJsonObject {
                                put("type", "image_url")
                                put("image_url", buildJsonObject { put("url", toDataUrl(att, bytes)) })
                            })
                        }
                    })
                }
            }

            ChatMessage.Role.SYSTEM -> {
                if (explicitCacheControl && message.content.length >= 256) {
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", message.content)
                            put("cache_control", buildJsonObject { put("type", "ephemeral") })
                        })
                    })
                } else {
                    put("content", message.content)
                }
            }
        }
    }

    /**
     * Tool-sequence safety net (OpenAI protocol): a TOOL message is only
     * valid when the previous message is an ASSISTANT carrying a matching
     * tool_call id. The agent loop always emits valid sequences, but rebuilt
     * histories (persisted TOOL rows, compaction, budget trimming) can break
     * the pairing — providers then reject the WHOLE request with a 400 and
     * the chat dies until a new conversation is opened. Repair defensively:
     * synthesize any missing ASSISTANT(tool_calls) rows and drop unfixable
     * TOOL rows whose call id cannot be paired.
     */
    internal fun repairToolSequence(
        messages: List<ChatMessage>,
        toolsPresent: Boolean = true
    ): List<ChatMessage> {
        if (!toolsPresent) return deToolify(messages)
        val out = mutableListOf<ChatMessage>()
        var synthCounter = 0
        for (message in messages) {
            if (message.role != ChatMessage.Role.TOOL) {
                out += message
                continue
            }
            val callId = message.toolCallId ?: "call-repair-${synthCounter++}"
            val last = out.lastOrNull()
            when {
                // Already paired — nothing to do.
                last != null && last.role == ChatMessage.Role.ASSISTANT &&
                    last.toolCalls.any { it.callId == callId } -> Unit

                // Consecutive TOOL row: register this call on the assistant
                // row that owns the running tool block (stopping at USER/SYSTEM).
                last != null && last.role == ChatMessage.Role.TOOL -> {
                    var assistantIndex = -1
                    for (i in out.lastIndex downTo 0) {
                        val r = out[i].role
                        if (r == ChatMessage.Role.ASSISTANT) {
                            assistantIndex = i
                            break
                        }
                        if (r == ChatMessage.Role.USER || r == ChatMessage.Role.SYSTEM) {
                            break
                        }
                    }
                    if (assistantIndex < 0) continue // no owning assistant in this turn — drop orphan
                    if (out[assistantIndex].toolCalls.none { it.callId == callId }) {
                        out[assistantIndex] = out[assistantIndex].copy(
                            toolCalls = out[assistantIndex].toolCalls + com.neuron.ai.core.provider.ProposedToolCall(
                                callId = callId,
                                toolId = "tool",
                                argumentsJson = "{}"
                            )
                        )
                    }
                }

                // Assistant row present but missing THIS call id: append it.
                last != null && last.role == ChatMessage.Role.ASSISTANT ->
                    out[out.lastIndex] = last.copy(
                        toolCalls = last.toolCalls + com.neuron.ai.core.provider.ProposedToolCall(
                            callId = callId,
                            toolId = "tool",
                            argumentsJson = "{}"
                        )
                    )

                // No pairable assistant (start of history / after USER):
                // synthesize the missing assistant tool-request row.
                else -> out += ChatMessage(
                    role = ChatMessage.Role.ASSISTANT,
                    content = "",
                    toolCalls = listOf(
                        com.neuron.ai.core.provider.ProposedToolCall(
                            callId = callId,
                            toolId = "tool",
                            argumentsJson = "{}"
                        )
                    )
                )
            }
            out += message.copy(toolCallId = callId)
        }
        // A trailing ASSISTANT with tool_calls and NO following TOOL rows is
        // also invalid — strip dangling tool_calls from a trailing assistant.
        val trailing = out.lastOrNull()
        if (trailing != null && trailing.role == ChatMessage.Role.ASSISTANT &&
            trailing.toolCalls.isNotEmpty()
        ) {
            out[out.lastIndex] = trailing.copy(toolCalls = emptyList())
        }
        return out
    }

    /**
     * Converts tool machinery to PLAIN TEXT for requests that carry NO tools
     * array (schema-rejection fallback, tool-less models): strict gateways
     * reject "tool" role messages and tool_calls when no tools are wired.
     * Tool calls/results become bracketed narration inside ASSISTANT rows,
     * merged so the output stays a valid USER/ASSISTANT conversation.
     */
    private fun deToolify(messages: List<ChatMessage>): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        val narration = StringBuilder()

        fun flushNarration() {
            if (narration.isNotBlank()) {
                out += ChatMessage(ChatMessage.Role.ASSISTANT, narration.toString().trim())
                narration.clear()
            }
        }

        for (message in messages) {
            when (message.role) {
                ChatMessage.Role.TOOL -> narration
                    .append("[tool result] ")
                    .append(message.content.take(800))
                    .append('\n')

                ChatMessage.Role.ASSISTANT -> {
                    message.toolCalls.forEach { call ->
                        narration.append("[used tool: ").append(call.toolId).append("]\n")
                    }
                    if (message.content.isNotBlank()) {
                        narration.append(message.content).append('\n')
                    }
                }

                ChatMessage.Role.USER -> {
                    flushNarration()
                    // Merge consecutive USER rows — some strict endpoints
                    // reject adjacent same-role messages.
                    val last = out.lastOrNull()
                    if (last != null && last.role == ChatMessage.Role.USER) {
                        out[out.lastIndex] = last.copy(
                            content = last.content + "\n" + message.content
                        )
                    } else {
                        out += message
                    }
                }

                else -> {
                    flushNarration()
                    out += message
                }
            }
        }
        flushNarration()
        return out
    }

    private fun toDataUrl(att: Attachment, bytes: ByteArray): String {
        val base64 = java.util.Base64.getEncoder().encodeToString(bytes)
        return "data:${att.mimeType};base64,$base64"
    }

    companion object {
        /**
         * Reads a primitive string from a JSON element WITHOUT the kotlinx
         * gotcha where `JsonNull.content` returns the literal string "null".
         * A model's tool-call deltas carry "content": null — naive parsing
         * used to stream the word "null" into the chat.
         */
        fun safeContent(element: kotlinx.serialization.json.JsonElement?): String? {
            if (element == null || element is kotlinx.serialization.json.JsonNull) return null
            return runCatching { element.jsonPrimitive.content }.getOrNull()
        }

        private fun isLikelyReasoningModel(lowerModel: String): Boolean =
            lowerModel.contains("o1") ||
                lowerModel.contains("o3") ||
                lowerModel.contains("o4") ||
                lowerModel.contains("gpt-5") ||
                lowerModel.contains("deepseek-r1") ||
                lowerModel.contains("reason") ||
                lowerModel.contains("qwq") ||
                lowerModel.contains("qwen3") ||
                lowerModel.contains("gemini-2.5") ||
                lowerModel.contains("gemini-3") ||
                lowerModel.contains("claude") ||
                lowerModel.contains("thinking") ||
                lowerModel.contains("kimi")

        /**
         * Extracts model reasoning/thinking text across all common OpenAI-compatible extensions:
         * `reasoning_content`, `reasoning`, `thinking`, `thought`, `reasoning_text`,
         * `extra_content.google.thought`, OpenRouter `reasoning_details[]`, and typed content parts.
         */
        fun extractReasoningText(obj: JsonObject?): String? {
            if (obj == null) return null
            val direct = listOf("reasoning_content", "reasoning", "thinking", "thought", "reasoning_text")
                .firstNotNullOfOrNull { key -> safeContent(obj[key])?.takeIf { it.isNotEmpty() } }
            if (!direct.isNullOrEmpty()) return direct

            val googleThought = runCatching {
                safeContent(obj["extra_content"]?.jsonObject?.get("google")?.jsonObject?.get("thought"))
            }.getOrNull()
            if (!googleThought.isNullOrEmpty()) return googleThought

            val detailsArr = runCatching { obj["reasoning_details"]?.jsonArray }.getOrNull()
            if (detailsArr != null && detailsArr.isNotEmpty()) {
                val joined = detailsArr.mapNotNull { item ->
                    val dObj = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
                    safeContent(dObj["text"])
                        ?: safeContent(dObj["thinking"])
                        ?: safeContent(dObj["content"])
                        ?: safeContent(dObj["summary"])
                }.filter { it.isNotEmpty() }.joinToString("")
                if (joined.isNotEmpty()) return joined
            }

            val contentArr = runCatching { obj["content"]?.jsonArray }.getOrNull()
            if (contentArr != null && contentArr.isNotEmpty()) {
                val thoughtParts = contentArr.mapNotNull { item ->
                    val p = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
                    val pType = safeContent(p["type"])?.lowercase()
                    val isThoughtFlag = runCatching { p["thought"]?.jsonPrimitive?.content == "true" }.getOrDefault(false)
                    if (pType == "thinking" || pType == "reasoning" || isThoughtFlag) {
                        safeContent(p["thinking"]) ?: safeContent(p["text"]) ?: safeContent(p["content"])
                    } else null
                }.filter { it.isNotEmpty() }.joinToString("")
                if (thoughtParts.isNotEmpty()) return thoughtParts
            }
            return null
        }

        /**
         * Extracts user-visible assistant text from an OpenAI `delta`/`message` object,
         * handling both primitive string `"content"` and typed multi-part content arrays.
         */
        fun extractVisibleText(obj: JsonObject?): String? {
            if (obj == null) return null
            val el = obj["content"] ?: return null
            safeContent(el)?.let { return it }
            val arr = runCatching { el.jsonArray }.getOrNull() ?: return null
            val parts = arr.mapNotNull { item ->
                val p = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull safeContent(item)
                val pType = safeContent(p["type"])?.lowercase()
                val isThoughtFlag = runCatching { p["thought"]?.jsonPrimitive?.content == "true" }.getOrDefault(false)
                if (pType == "thinking" || pType == "reasoning" || isThoughtFlag) {
                    null
                } else {
                    safeContent(p["text"]) ?: safeContent(p["content"])
                }
            }.filter { it.isNotEmpty() }.joinToString("")
            return parts.takeIf { it.isNotEmpty() }
        }

        /** Maps an HTTP failure to a user-presentable [NeuronError]. */
        fun mapHttpError(body: String?, code: Int?): NeuronError {
            val json = Json { ignoreUnknownKeys = true }
            val remoteMessage = runCatching {
                body
                    ?.let { json.parseToJsonElement(it).jsonObject["error"]?.jsonObject }
                    ?.get("message")?.jsonPrimitive?.content
            }.getOrNull()

            val remoteType = runCatching {
                body
                    ?.let { json.parseToJsonElement(it).jsonObject["error"]?.jsonObject }
                    ?.get("type")?.jsonPrimitive?.content
            }.getOrNull()

            // The provider's own message is often the ONLY clue (e.g. "model
            // does not support tools") — always surface it.
            val detail = remoteMessage?.let { " — $it" } ?: ""
            if (remoteType.equals("FreeUsageLimitError", ignoreCase = true) ||
                remoteMessage?.contains("Free models work in OpenCode", ignoreCase = true) == true
            ) {
                return NeuronError.Provider(
                    "OpenCode free tier requires the official OpenCode app or an OpenCode Console/Go API key " +
                        "(add your key at Settings → AI Providers → OpenCode Zen, or switch to Kilo AI / Pollinations / Antigravity).$detail"
                )
            }
            return when (code) {
                401 -> NeuronError.Provider("Invalid or missing API key.$detail")
                403 -> NeuronError.Provider("Access denied by the provider.$detail")
                404 -> NeuronError.Provider("Model or endpoint not found. Check the model id and base URL.$detail")
                408 -> NeuronError.Provider("The provider took too long to respond.$detail")
                429 -> NeuronError.Provider("Rate limit reached. Wait a moment and try again.$detail")
                in 500..599 -> NeuronError.Provider("Provider server error. Try again shortly.$detail")
                else -> NeuronError.Provider("Provider request failed (HTTP ${code ?: "?"}).$detail")
            }
        }
    }
}

/**
 * Incremental parser for one SSE stream. OpenAI streams tool calls as
 * argument fragments across chunks; this assembles them until finish_reason.
 */
internal class SseChunkParser(private val json: Json) {

    private val toolCallBuffers = linkedMapOf<String, ToolCallBuffer>()
    private var sawFinish = false
    private var emittedCompleted = false

    /** Flushes any pending tool-call buffers (e.g. when a stream ends without finish_reason). */
    fun flush(): List<com.neuron.ai.core.provider.StreamEvent> {
        if (toolCallBuffers.isEmpty()) return emptyList()
        val flushed = toolCallBuffers.values.map { buffer ->
            val rawArgs = buffer.arguments.toString().ifBlank { "{}" }
            com.neuron.ai.core.provider.StreamEvent.ToolCallRequested(
                callId = buffer.callId,
                toolId = buffer.name,
                argumentsJson = com.neuron.ai.data.agent.TextToolCallParser.sanitizeArgumentsJson(rawArgs)
            )
        }
        toolCallBuffers.clear()
        sawFinish = true
        return flushed
    }

    /** Parses one `data:` payload; empty list for keep-alives and noise. */
    fun parse(payload: String): List<com.neuron.ai.core.provider.StreamEvent> {
        if (payload.trim() == DONE) {
            val tail = flush()
            return if (emittedCompleted) tail else {
                emittedCompleted = true
                tail + listOf(com.neuron.ai.core.provider.StreamEvent.Completed)
            }
        }
        if (payload.isBlank()) return emptyList()

        val root = try {
            json.parseToJsonElement(payload).jsonObject
        } catch (t: Throwable) {
            return emptyList()
        }

        root["error"]?.takeIf { it !is JsonNull }?.let { err ->
            val message = runCatching { OpenAIWireCodec.safeContent(err.jsonObject["message"]) }
                .getOrNull() ?: OpenAIWireCodec.safeContent(err) ?: "Provider error"
            return listOf(com.neuron.ai.core.provider.StreamEvent.Failed(NeuronError.Provider(message)))
        }

        val events = mutableListOf<com.neuron.ai.core.provider.StreamEvent>()

        parseUsage(root)?.let { events += it }

        val choices = root["choices"]?.jsonArray ?: return events
        if (choices.isEmpty()) return events
        val choice = choices[0].jsonObject

        val deltaObj = choice["delta"]?.jsonObject
        val msgObj = choice["message"]?.jsonObject
        val activeContainer = deltaObj ?: msgObj
        val reasoning = OpenAIWireCodec.extractReasoningText(activeContainer)
        if (!reasoning.isNullOrEmpty()) {
            events += com.neuron.ai.core.provider.StreamEvent.ReasoningDelta(reasoning)
        }

        val visibleText = OpenAIWireCodec.extractVisibleText(activeContainer)
        if (!visibleText.isNullOrEmpty()) {
            events += com.neuron.ai.core.provider.StreamEvent.Delta(visibleText)
        }

        val toolCallChunks = choice["delta"]?.jsonObject?.get("tool_calls")
            ?: choice["message"]?.jsonObject?.get("tool_calls")
        toolCallChunks?.let { calls ->
            runCatching { calls.jsonArray }.getOrNull()?.forEach { element ->
                val call = element.jsonObject
                val indexKey = OpenAIWireCodec.safeContent(call["index"])
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "idx_$it" }
                    ?: OpenAIWireCodec.safeContent(call["id"])?.takeIf { it.isNotBlank() }
                    ?: "tool_${toolCallBuffers.size}"
                val buffer = toolCallBuffers.getOrPut(indexKey) {
                    ToolCallBuffer(
                        OpenAIWireCodec.safeContent(call["id"])
                            ?: "call-" + UUID.randomUUID().toString().take(8)
                    )
                }
                OpenAIWireCodec.safeContent(call["id"])?.let { buffer.callId = it }
                call["function"]?.jsonObject?.let { fn ->
                    OpenAIWireCodec.safeContent(fn["name"])?.let { fnName ->
                        if (buffer.name.isBlank() && fnName.isNotBlank()) {
                            buffer.name = fnName
                        }
                    }
                    OpenAIWireCodec.safeContent(fn["arguments"])?.let { buffer.arguments.append(it) }
                }
                if (buffer.name.isNotBlank() && !buffer.notifiedPreparing) {
                    buffer.notifiedPreparing = true
                    events += com.neuron.ai.core.provider.StreamEvent.ToolCallPreparing(
                        callId = buffer.callId,
                        toolId = buffer.name,
                        partialArguments = buffer.arguments.toString().take(300)
                    )
                } else if (buffer.notifiedPreparing && !buffer.notifiedArgsDetail && buffer.arguments.length >= 12) {
                    val partial = buffer.arguments.toString()
                    if (PARTIAL_DETAIL_HINT.containsMatchIn(partial)) {
                        buffer.notifiedArgsDetail = true
                        events += com.neuron.ai.core.provider.StreamEvent.ToolCallPreparing(
                            callId = buffer.callId,
                            toolId = buffer.name,
                            partialArguments = partial.take(300)
                        )
                    }
                }
            }
        }

        val finish = OpenAIWireCodec.safeContent(choice["finish_reason"])?.takeIf { it.isNotBlank() }
        if (finish != null && !sawFinish) {
            sawFinish = true
            toolCallBuffers.values.forEach { buffer ->
                val rawArgs = buffer.arguments.toString().ifBlank { "{}" }
                events += com.neuron.ai.core.provider.StreamEvent.ToolCallRequested(
                    callId = buffer.callId,
                    toolId = buffer.name,
                    argumentsJson = com.neuron.ai.data.agent.TextToolCallParser.sanitizeArgumentsJson(rawArgs)
                )
            }
            toolCallBuffers.clear()
            if (!emittedCompleted) {
                emittedCompleted = true
                events += com.neuron.ai.core.provider.StreamEvent.Completed
            }
        }

        return events
    }

    private class ToolCallBuffer(
        var callId: String,
        var name: String = "",
        val arguments: StringBuilder = StringBuilder(),
        var notifiedPreparing: Boolean = false,
        var notifiedArgsDetail: Boolean = false
    )

    companion object {
        const val DONE = "[DONE]"
        private val PARTIAL_DETAIL_HINT = Regex("""\"(path|file|filePath|command|query|url)\"\s*:\s*\"[^"]+\"""")

        internal fun parseUsage(root: JsonObject): com.neuron.ai.core.provider.StreamEvent.Usage? {
            val usage = runCatching { root["usage"]?.jsonObject }.getOrNull() ?: return null
            val inputTokens = OpenAIWireCodec.safeContent(usage["prompt_tokens"])?.toIntOrNull()
                ?: OpenAIWireCodec.safeContent(usage["input_tokens"])?.toIntOrNull()
            val outputTokens = OpenAIWireCodec.safeContent(usage["completion_tokens"])?.toIntOrNull()
                ?: OpenAIWireCodec.safeContent(usage["output_tokens"])?.toIntOrNull()
            val details = runCatching { usage["prompt_tokens_details"]?.jsonObject }.getOrNull()
            val cachedTokens = OpenAIWireCodec.safeContent(details?.get("cached_tokens"))?.toIntOrNull()
                ?: OpenAIWireCodec.safeContent(usage["cache_read_input_tokens"])?.toIntOrNull()
                ?: OpenAIWireCodec.safeContent(usage["prompt_cache_hit_tokens"])?.toIntOrNull()
            if (inputTokens == null && outputTokens == null && cachedTokens == null) return null
            return com.neuron.ai.core.provider.StreamEvent.Usage(
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                cachedTokens = cachedTokens
            )
        }
    }
}
