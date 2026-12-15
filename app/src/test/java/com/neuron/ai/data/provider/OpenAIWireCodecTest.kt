package com.neuron.ai.data.provider

import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.provider.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protocol-level tests for the OpenAI-compatible wire codec and SSE parser.
 * Pure Kotlin — no Android dependencies.
 */
class OpenAIWireCodecTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val codec = OpenAIWireCodec(json)

    // ---- Request encoding ------------------------------------------------------------

    @Test
    fun `encodeRequest includes model, messages and stream flag`() {
        val request = CompletionRequest(
            model = Model(id = "gpt-test", displayName = "gpt-test"),
            messages = listOf(
                ChatMessage(role = ChatMessage.Role.SYSTEM, content = "You are helpful."),
                ChatMessage(role = ChatMessage.Role.USER, content = "Hello")
            )
        )

        val encoded = codec.encodeRequest(request).jsonObject

        assertEquals("gpt-test", encoded["model"]!!.jsonPrimitive.content)
        assertEquals(true, encoded["stream"]!!.jsonPrimitive.content.toBooleanStrictOrNull()
            ?: (encoded["stream"]!!.jsonPrimitive.content == "true"))
        val messages = encoded["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("Hello", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `encodeRequest encodes tools with JSON schemas`() {
        val request = CompletionRequest(
            model = Model(id = "m", displayName = "m"),
            messages = listOf(ChatMessage(role = ChatMessage.Role.USER, content = "hi")),
            tools = listOf(
                ToolSpec(
                    id = "math.evaluate",
                    description = "Evaluates arithmetic",
                    parametersSchemaJson = """{"type":"object","properties":{"expression":{"type":"string"}}}"""
                )
            )
        )

        val encoded = codec.encodeRequest(request).jsonObject
        val tools = encoded["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        val function = tools[0].jsonObject["function"]!!.jsonObject
        assertEquals("math.evaluate", function["name"]!!.jsonPrimitive.content)
        assertNotNull(function["parameters"]!!.jsonObject["properties"])
    }

    @Test
    fun `encodeRequest emits max_tokens only when set`() {
        val base = CompletionRequest(
            model = Model(id = "m", displayName = "m"),
            messages = emptyList()
        )
        val without = codec.encodeRequest(base).jsonObject
        assertTrue(without["max_tokens"] == null)

        val with = codec.encodeRequest(base.copy(maxOutputTokens = 256)).jsonObject
        assertEquals(256, with["max_tokens"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `encodeRequest respects stream=false for non-streaming complete calls`() {
        val req = CompletionRequest(
            model = Model(id = "m", displayName = "m"),
            messages = listOf(ChatMessage(role = ChatMessage.Role.USER, content = "hi"))
        )
        val encoded = codec.encodeRequest(req, stream = false).jsonObject
        assertEquals(false, encoded["stream"]!!.jsonPrimitive.content.toBooleanStrict())
    }

    @Test
    fun `assistant tool calls round-trip through the wire format`() {
        val message = ChatMessage(
            role = ChatMessage.Role.ASSISTANT,
            content = "",
            toolCalls = listOf(
                com.neuron.ai.core.provider.ProposedToolCall(
                    callId = "call-1",
                    toolId = "time.now",
                    argumentsJson = "{}"
                )
            )
        )

        val encoded = codec.encodeMessage(message).jsonObject
        val calls = encoded["tool_calls"]!!.jsonArray
        assertEquals(1, calls.size)
        assertEquals("call-1", calls[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(
            "time.now",
            calls[0].jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content
        )
    }

    // ---- SSE parsing ------------------------------------------------------------------

    @Test
    fun `parser emits deltas for content chunks`() {
        val parser = SseChunkParser(json)
        val events = parser.parse(
            """{"choices":[{"delta":{"content":"Hel"}}]}"""
        )

        assertEquals(1, events.size)
        val delta = events[0] as StreamEvent.Delta
        assertEquals("Hel", delta.text)
    }

    @Test
    fun `parser assembles tool call fragments across chunks`() {
        val parser = SseChunkParser(json)

        // Built programmatically so the JSON escaping of embedded argument
        // fragments is guaranteed correct — the concatenation below must
        // yield the arguments string {"expression":"1+2"}.
        parser.parse(toolCallChunk(callId = "call-9", name = "math.evaluate", arguments = "{\"expr"))
        parser.parse(toolCallChunk(callId = null, name = null, arguments = "ession\":\"1+2\"}"))
        val events = parser.parse("""{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""")

        val call = events.filterIsInstance<StreamEvent.ToolCallRequested>().single()
        assertEquals("call-9", call.callId)
        assertEquals("math.evaluate", call.toolId)
        // Contract: assembled arguments must be valid JSON with the expression field.
        val parsed = json.parseToJsonElement(call.argumentsJson).jsonObject
        assertEquals("1+2", parsed["expression"]?.jsonPrimitive?.content)
    }

    private fun toolCallChunk(
        callId: String?,
        name: String?,
        arguments: String
    ): String = buildJsonObject {
        put("choices", buildJsonArray {
            add(buildJsonObject {
                put("delta", buildJsonObject {
                    put("tool_calls", buildJsonArray {
                        add(buildJsonObject {
                            put("index", "0")
                            callId?.let { put("id", it) }
                            put("function", buildJsonObject {
                                name?.let { put("name", it) }
                                put("arguments", arguments)
                            })
                        })
                    })
                })
            })
        })
    }.toString()

    @Test
    fun `parser emits Completed on DONE sentinel`() {
        val parser = SseChunkParser(json)
        val events = parser.parse("[DONE]")
        assertEquals(listOf<StreamEvent>(StreamEvent.Completed), events)
    }

    @Test
    fun `JSON null content is never streamed as the literal word null`() {
        val parser = SseChunkParser(json)
        // Real-world tool-call turn: the model streams "content": null
        // alongside tool_calls. JsonNull.content returns the literal string
        // "null" — the old parser streamed it into the chat.
        val payload = buildJsonObject {
            put("choices", buildJsonArray {
                add(buildJsonObject {
                    put("delta", buildJsonObject {
                        put("content", kotlinx.serialization.json.JsonNull)
                        put("tool_calls", buildJsonArray {
                            add(buildJsonObject {
                                put("index", "0")
                                put("id", "call-nullcheck")
                                put("function", buildJsonObject {
                                    put("name", "time.now")
                                    put("arguments", "{}")
                                })
                            })
                        })
                    })
                    put("finish_reason", "tool_calls")
                })
            })
        }.toString()

        val events = parser.parse(payload)
        val deltas = events.filterIsInstance<StreamEvent.Delta>()
        assertTrue("no text deltas may be emitted for JSON null content", deltas.isEmpty())
        assertTrue(events.any { it is StreamEvent.ToolCallRequested })
    }

    @Test
    fun `non-null content still streams normally next to tool calls`() {
        val parser = SseChunkParser(json)
        val payload = buildJsonObject {
            put("choices", buildJsonArray {
                add(buildJsonObject {
                    put("delta", buildJsonObject {
                        put("content", "thinking aloud")
                    })
                })
            })
        }.toString()
        val events = parser.parse(payload)
        assertEquals(1, events.filterIsInstance<StreamEvent.Delta>().size)
    }

    @Test
    fun `parser surfaces provider error objects as Failed events`() {
        val parser = SseChunkParser(json)
        val events = parser.parse("""{"error":{"message":"quota exceeded"}}""")

        val failed = events.filterIsInstance<StreamEvent.Failed>().single()
        assertTrue(failed.error.message.contains("quota exceeded"))
    }

    @Test
    fun `parser ignores malformed and empty payloads`() {
        val parser = SseChunkParser(json)
        assertTrue(parser.parse("not json").isEmpty())
        assertTrue(parser.parse("").isEmpty())
        assertTrue(parser.parse("""{"choices":[]}""").isEmpty())
    }

    // ---- HTTP error mapping ------------------------------------------------------------

    @Test
    fun `mapHttpError produces user-friendly errors per status`() {
        val cases = mapOf(
            401 to "Invalid or missing API key.",
            403 to "Access denied by the provider.",
            404 to "Model or endpoint not found. Check the model id and base URL.",
            429 to "Rate limit reached. Wait a moment and try again.",
            503 to "Provider server error. Try again shortly."
        )
        cases.forEach { (code, expected) ->
            val error = OpenAIWireCodec.mapHttpError(null, code)
            assertEquals("HTTP $code", expected, error.message)
            assertTrue("HTTP $code should be a Provider error", error is NeuronError.Provider)
        }
    }

    @Test
    fun `mapHttpError prefers the remote error message for unmapped codes`() {
        val body = """{"error":{"message":"custom upstream failure"}}"""
        val error = OpenAIWireCodec.mapHttpError(body, 418)

        // Remote detail is appended after the generic reason — never dropped.
        assertTrue(error.message.contains("custom upstream failure"))
        assertTrue(error.message.contains("HTTP 418"))
    }

    @Test
    fun `encodeRequest adds prompt_cache_key, include_usage and ephemeral cache_control when enabled`() {
        val longSys = "System instructions. ".repeat(25)
        val req = CompletionRequest(
            model = Model(id = "anthropic/claude-3.5-sonnet", displayName = "Claude"),
            messages = listOf(
                ChatMessage(ChatMessage.Role.SYSTEM, longSys),
                ChatMessage(ChatMessage.Role.USER, "Hi")
            ),
            promptCacheKey = "neuron:conv-123"
        )
        val encoded = codec.encodeRequest(
            request = req,
            stream = true,
            promptCacheEnabled = true,
            explicitCacheControl = true
        )
        assertEquals("neuron:conv-123", encoded["prompt_cache_key"]!!.jsonPrimitive.content)
        assertEquals("true", encoded["stream_options"]!!.jsonObject["include_usage"]!!.jsonPrimitive.content)
        val sysMsg = encoded["messages"]!!.jsonArray[0].jsonObject
        val cacheCtrl = sysMsg["content"]!!.jsonArray[0].jsonObject["cache_control"]!!.jsonObject
        assertEquals("ephemeral", cacheCtrl["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `SseChunkParser extracts prompt_tokens and cached_tokens from usage chunk`() {
        val parser = SseChunkParser(json)
        val usagePayload = """
            {
              "choices": [],
              "usage": {
                "prompt_tokens": 2400,
                "completion_tokens": 120,
                "prompt_tokens_details": { "cached_tokens": 1900 }
              }
            }
        """.trimIndent()
        val events = parser.parse(usagePayload)
        val usage = events.filterIsInstance<StreamEvent.Usage>().single()
        assertEquals(2400, usage.inputTokens)
        assertEquals(120, usage.outputTokens)
        assertEquals(1900, usage.cachedTokens)
    }

    @Test
    fun `SseChunkParser strips leaked value delimiter tags from tool_calls arguments`() {
        val parser = SseChunkParser(json)
        val deltaChunk = """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call-term-1","type":"function","function":{"name":"terminal.run","arguments":"{\"command\":\"<value#62ac10dc>\\necho ok && pwd\"}"}}]}}]}"""
        val finishChunk = """{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}"""
        parser.parse(deltaChunk)
        val events = parser.parse(finishChunk)
        val call = events.filterIsInstance<StreamEvent.ToolCallRequested>().single()
        assertEquals("terminal.run", call.toolId)
        val args = json.parseToJsonElement(call.argumentsJson).jsonObject
        assertEquals("echo ok && pwd", args["command"]!!.jsonPrimitive.content)
    }

    @Test
    fun `encodeRequest forwards user-selected reasoningEffort on OpenAI and OpenRouter`() {
        val req = CompletionRequest(
            model = Model("o3", "o3"),
            messages = listOf(ChatMessage(ChatMessage.Role.USER, "solve this")),
            reasoningEffort = "high"
        )
        val openaiJson = codec.encodeRequest(
            request = req,
            enableReasoning = true,
            baseUrlHint = "https://api.openai.com/v1"
        )
        assertEquals("high", openaiJson["reasoning_effort"]!!.jsonPrimitive.content)

        val openrouterJson = codec.encodeRequest(
            request = req,
            enableReasoning = true,
            baseUrlHint = "https://openrouter.ai/api/v1"
        )
        assertEquals("high", openrouterJson["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
    }
}
