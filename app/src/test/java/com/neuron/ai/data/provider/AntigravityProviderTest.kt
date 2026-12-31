package com.neuron.ai.data.provider

import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProposedToolCall
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.provider.ToolSpec
import com.neuron.ai.core.security.InMemorySecureCredentialStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityProviderTest {

    private val auth = AntigravityAuth()
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `createAuthorizationSession includes PKCE and Antigravity scopes`() {
        val testAppConfig = AntigravityOAuthAppConfig(
            clientId = "unit-test-client-id",
            clientSecret = "unit-test-client-secret"
        )
        val session = auth.createAuthorizationSession(testAppConfig, "test-project")
        assertTrue(session.authUrl.startsWith(AntigravityAuth.AUTH_ENDPOINT))
        assertTrue(session.authUrl.contains("code_challenge_method=S256"))
        assertTrue(session.authUrl.contains("unit-test-client-id"))
        assertTrue(session.verifier.isNotBlank())
        assertTrue(session.state.isNotBlank())

        val parsedManifest = auth.parseAppConfigFromConstants(
            """
            export const ANTIGRAVITY_CLIENT_ID = "abc-client";
            export const ANTIGRAVITY_CLIENT_SECRET = "xyz-secret";
            """.trimIndent()
        )
        assertNotNull(parsedManifest)
        assertEquals("abc-client", parsedManifest!!.clientId)
        assertEquals("xyz-secret", parsedManifest.clientSecret)
    }

    @Test
    fun `parseCallbackInput parses full redirect URL and raw code`() {
        val parsedUrl = AntigravityAuth.parseCallbackInput(
            "http://localhost:51121/oauth-callback?state=abc123&code=4%2F0AfJohXtest&scope=email"
        )
        assertNotNull(parsedUrl)
        assertEquals("4/0AfJohXtest", parsedUrl!!.first)
        assertEquals("abc123", parsedUrl.second)

        val parsedRaw = AntigravityAuth.parseCallbackInput("raw-auth-code-99")
        assertNotNull(parsedRaw)
        assertEquals("raw-auth-code-99", parsedRaw!!.first)
    }

    @Test
    fun `parseAvailableModels filters disabled and embedding entries while preserving sort order`() {
        val payload = """
            {
              "models": {
                "gemini-embedding-001": {"displayName": "Embedding"},
                "disabled-exp": {"displayName": "Old", "disabled": true},
                "gemini-2.5-flash": {"displayName": "Gemini 2.5 Flash", "maxTokens": 1000000, "supportsImages": true},
                "claude-sonnet-4-5": {"displayName": "Claude Sonnet 4.5", "maxTokens": 200000, "supportsImages": true}
              },
              "agentModelSorts": [
                {"groups": [{"modelIds": ["claude-sonnet-4-5", "gemini-2.5-flash"]}]}
              ]
            }
        """.trimIndent()

        val models = auth.parseAvailableModels(payload)
        assertEquals(listOf("claude-sonnet-4-5", "gemini-2.5-flash"), models.map { it.id })
        assertTrue(models.first().supportsTools)
        assertTrue(models.first().supportsVision)
        assertEquals(200_000, models.first().contextWindowTokens)
    }

    @Test
    fun `wrapped request sanitizes dotted tool names and sse parser restores original ids`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )

        val request = CompletionRequest(
            model = Model(id = "gemini-2.5-flash", displayName = "Gemini 2.5 Flash", supportsTools = true),
            messages = listOf(
                ChatMessage(ChatMessage.Role.SYSTEM, "Be helpful"),
                ChatMessage(ChatMessage.Role.USER, "Check alpine"),
                ChatMessage(
                    ChatMessage.Role.ASSISTANT,
                    content = "",
                    toolCalls = listOf(ProposedToolCall("call-1", "terminal.run", """{"command":"uname -a"}"""))
                ),
                ChatMessage(ChatMessage.Role.TOOL, content = "Linux localhost", toolCallId = "call-1")
            ),
            tools = listOf(
                ToolSpec(
                    id = "terminal.run",
                    description = "Run shell command",
                    parametersSchemaJson = """{"type":"object","${"$"}schema":"https://json-schema.org/draft/2020-12/schema","properties":{"command":{"type":"string"}},"additionalProperties":false,"required":["command"]}"""
                )
            ),
            promptCacheKey = "neuron:conv-1"
        )

        val mapping = mapOf("terminal.run" to AntigravityProvider.sanitizeToolName("terminal.run"))
        val wrapped = provider.buildWrappedRequestJson(request, "proj-123", mapping)
        val root = json.parseToJsonElement(wrapped).jsonObject
        assertEquals("proj-123", root["project"]?.jsonPrimitive?.content)
        assertEquals("agent", root["requestType"]?.jsonPrimitive?.content)
        val reqObj = root["request"]!!.jsonObject
        assertEquals("neuron:conv-1", reqObj["sessionId"]?.jsonPrimitive?.content)
        val fnDecl = reqObj["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        assertEquals("terminal_run", fnDecl["name"]?.jsonPrimitive?.content)
        assertFalse(fnDecl["parameters"]!!.jsonObject.containsKey("\$schema"))
        assertFalse(fnDecl["parameters"]!!.jsonObject.containsKey("additionalProperties"))

        // Verify SSE chunk parsing skips thought parts and maps sanitized tool name back.
        val sse = """
            {"response":{"candidates":[{"content":{"parts":[
              {"text":"internal chain of thought","thought":true},
              {"text":"Running check."},
              {"functionCall":{"id":"fc-7","name":"terminal_run","args":{"command":"uname -a"}}}
            ]}}],"usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":30,"cachedContentTokenCount":80}}}
        """.trimIndent()
        val deltas = mutableListOf<String>()
        val thoughts = mutableListOf<String>()
        val calls = mutableListOf<ProposedToolCall>()
        var usageTriple: Triple<Int?, Int?, Int?>? = null
        provider.parseSseChunk(
            rawPayload = sse,
            sanitizedToOriginal = mapOf("terminal_run" to "terminal.run"),
            onThoughtDelta = { thoughts += it },
            onDelta = { deltas += it },
            onToolCall = { calls += it },
            onUsage = { i, o, c -> usageTriple = Triple(i, o, c) },
            onError = {}
        )
        assertEquals(listOf("internal chain of thought"), thoughts)
        assertEquals(listOf("Running check."), deltas)
        assertEquals(1, calls.size)
        assertEquals("terminal.run", calls[0].toolId)
        assertEquals(Triple(120, 30, 80), usageTriple)
    }

    @Test
    fun `wrapped request strips gemini-disallowed schema keywords and auth skips non-selectable models`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag-schema",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag-schema"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )
        val request = CompletionRequest(
            model = Model(id = "gemini-4-hydrogen-medium", displayName = "Gemini 4 Hydrogen Medium", supportsTools = true),
            messages = listOf(ChatMessage(ChatMessage.Role.USER, "Show me photos")),
            tools = listOf(
                ToolSpec(
                    id = "media.show",
                    description = "Show images in chat",
                    parametersSchemaJson = """{"type":"object","properties":{"images":{"type":"array","minItems":1,"maxItems":12,"items":{"type":"string","minLength":1}}},"required":["images"]}"""
                )
            )
        )
        val mapping = mapOf("media.show" to AntigravityProvider.sanitizeToolName("media.show"))
        val wrapped = provider.buildWrappedRequestJson(request, "proj-999", mapping)
        assertFalse(wrapped.contains("minItems"))
        assertFalse(wrapped.contains("maxItems"))
        assertFalse(wrapped.contains("minLength"))
        assertTrue(wrapped.contains("generationConfig"))
        assertTrue(wrapped.contains("thinkingConfig"))
        assertTrue(wrapped.contains("\"mode\":\"AUTO\""))
        assertTrue(wrapped.contains("\"type\":\"OBJECT\""))
        assertTrue(wrapped.contains("\"role\":\"user\""))

        val payload = """
            {
              "models": {
                "gemini-2.5-pro-tiered": {"displayName": "Tiered", "selectable": true},
                "internal-hidden": {"displayName": "Hidden", "selectable": false},
                "gemini-2.5-flash": {"displayName": "Gemini 2.5 Flash", "maxTokens": 1000000}
              }
            }
        """.trimIndent()
        val parsed = auth.parseAvailableModels(payload)
        assertEquals(listOf("gemini-2.5-flash"), parsed.map { it.id })
    }

    @Test
    fun `sse chunk preserves real thoughtSignature for multi-turn functionCall replay`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag-sig",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag-sig"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )
        val sse = """
            {"response":{"candidates":[{"content":{"parts":[
              {"functionCall":{"id":"fc-real-1","name":"terminal_run","args":{"command":"pwd"}},"thoughtSignature":"real_sig_token_abc123"}
            ]}}]}}
        """.trimIndent()
        val calls = mutableListOf<ProposedToolCall>()
        provider.parseSseChunk(
            rawPayload = sse,
            sanitizedToOriginal = mapOf("terminal_run" to "terminal.run"),
            onDelta = {},
            onToolCall = { calls += it },
            onUsage = { _, _, _ -> },
            onError = {}
        )
        assertEquals(1, calls.size)

        val followUp = CompletionRequest(
            model = Model(id = "gemini-3-flash-medium", displayName = "Gemini 3 Flash Medium", supportsTools = true),
            messages = listOf(
                ChatMessage(ChatMessage.Role.USER, "pwd"),
                ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = calls),
                ChatMessage(ChatMessage.Role.TOOL, "/data", toolCallId = "fc-real-1")
            ),
            tools = listOf(ToolSpec("terminal.run", "Run command", """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}"""))
        )
        val wrapped = provider.buildWrappedRequestJson(followUp, "proj-sig", mapOf("terminal_run" to "terminal_run"))
        assertTrue(wrapped.contains("real_sig_token_abc123"))
        assertTrue(wrapped.contains("\"thinkingLevel\":\"medium\""))
    }

    @Test
    fun `wrapped request rewrites dotted tool names in systemInstruction and omits empty params on gemini`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag-rewrite",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag-rewrite"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )
        val request = CompletionRequest(
            model = Model(id = "gemini-4-hydrogen-medium", displayName = "Gemini 4", supportsTools = true),
            messages = listOf(
                ChatMessage(ChatMessage.Role.SYSTEM, "Always invoke terminal.run or time.now directly."),
                ChatMessage(ChatMessage.Role.USER, "Check terminal")
            ),
            tools = listOf(
                ToolSpec("terminal.run", "Use terminal.run to execute shell commands", """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}"""),
                ToolSpec("time.now", "Current time", """{"type":"object","properties":{}}""")
            )
        )
        val mapping = mapOf(
            "terminal.run" to "terminal_run",
            "time.now" to "time_now"
        )
        val wrapped = provider.buildWrappedRequestJson(request, "proj-rw", mapping)
        val root = json.parseToJsonElement(wrapped).jsonObject
        val reqObj = root["request"]!!.jsonObject
        val sysText = reqObj["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(sysText.contains("terminal_run"))
        assertTrue(sysText.contains("time_now"))
        assertFalse(sysText.contains("terminal.run"))

        val decls = reqObj["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        val timeDecl = decls.first { it.jsonObject["name"]!!.jsonPrimitive.content == "time_now" }.jsonObject
        assertFalse(timeDecl.containsKey("parameters"))
    }

    @Test
    fun `wrapped request handles tool schemas that define a property named type`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag-typeprop",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag-typeprop"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )
        val request = CompletionRequest(
            model = Model(id = "gemini-4-hydrogen-medium", displayName = "Gemini 4", supportsTools = true),
            messages = listOf(
                ChatMessage(ChatMessage.Role.USER, "hi")
            ),
            tools = listOf(
                ToolSpec(
                    id = "memory.remember",
                    description = "Save user preference",
                    parametersSchemaJson = """{"type":"object","properties":{"type":{"type":"string","enum":["preference","fact"]},"key":{"type":"string"},"value":{"type":"string"}},"required":["type","key","value"]}"""
                )
            )
        )
        val wrapped = provider.buildWrappedRequestJson(
            request,
            "proj-type",
            mapOf("memory.remember" to "memory_remember")
        )
        val root = json.parseToJsonElement(wrapped).jsonObject
        val decl = root["request"]!!.jsonObject["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        val props = decl["parameters"]!!.jsonObject["properties"]!!.jsonObject
        assertEquals("STRING", props["type"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("STRING", props["key"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `buildWrappedRequestJson honors selected reasoningEffort on Gemini 3 and Claude thinking`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag-effort",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag-effort"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )
        val gemReq = CompletionRequest(
            model = Model(id = "gemini-3-flash", displayName = "Gemini 3 Flash"),
            messages = listOf(ChatMessage(ChatMessage.Role.USER, "reason carefully")),
            reasoningEffort = "high"
        )
        val gemWrapped = json.parseToJsonElement(
            provider.buildWrappedRequestJson(gemReq, "proj-eff", emptyMap())
        ).jsonObject
        val gemThinking = gemWrapped["request"]!!.jsonObject["generationConfig"]!!
            .jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("high", gemThinking["thinkingLevel"]!!.jsonPrimitive.content)

        val claudeReq = CompletionRequest(
            model = Model(id = "claude-sonnet-4-6-thinking", displayName = "Claude Sonnet 4.6"),
            messages = listOf(ChatMessage(ChatMessage.Role.USER, "deep analysis")),
            reasoningEffort = "low"
        )
        val claudeWrapped = json.parseToJsonElement(
            provider.buildWrappedRequestJson(claudeReq, "proj-eff", emptyMap())
        ).jsonObject
        val claudeThinking = claudeWrapped["request"]!!.jsonObject["generationConfig"]!!
            .jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals(4096, claudeThinking["thinking_budget"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `buildWrappedRequestJson downgrades orphaned tool turns and preserves matched tool calls`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag-tool-order",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag-tool-order"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )
        val request = CompletionRequest(
            model = Model(id = "gemini-2.5-flash", displayName = "Gemini 2.5 Flash", supportsTools = true),
            messages = listOf(
                ChatMessage(ChatMessage.Role.USER, "Check first question"),
                // Historical turn where toolCalls were not saved on ASSISTANT, followed by orphaned Role.TOOL
                ChatMessage(ChatMessage.Role.ASSISTANT, content = "Here is the explanation."),
                ChatMessage(ChatMessage.Role.TOOL, content = "stale stdout", toolCallId = "orphan-call-99"),
                // Next turn with dangling functionCall never answered by a tool response
                ChatMessage(ChatMessage.Role.ASSISTANT, content = "Working...", toolCalls = listOf(ProposedToolCall("dangling-1", "python.run", "{}"))),
                ChatMessage(ChatMessage.Role.USER, "More examples please"),
                // Current valid functionCall -> functionResponse pair
                ChatMessage(ChatMessage.Role.ASSISTANT, content = "", toolCalls = listOf(ProposedToolCall("valid-2", "terminal.run", """{"command":"echo ok"}"""))),
                ChatMessage(ChatMessage.Role.TOOL, content = "ok", toolCallId = "valid-2")
            ),
            tools = listOf(
                ToolSpec("terminal.run", "Run shell command", """{"type":"object","properties":{"command":{"type":"string"}}}"""),
                ToolSpec("python.run", "Run python", """{"type":"object","properties":{"code":{"type":"string"}}}""")
            )
        )
        val wrapped = provider.buildWrappedRequestJson(
            request = request,
            projectId = "proj-order",
            originalToSanitized = mapOf("terminal.run" to "terminal_run", "python.run" to "python_run")
        )
        val root = json.parseToJsonElement(wrapped).jsonObject
        val contents = root["request"]!!.jsonObject["contents"]!!.jsonArray

        // Never emit a literal fallback name = "tool" functionResponse or an orphaned functionResponse
        assertFalse(wrapped.contains(""""name":"tool""""))
        assertTrue(wrapped.contains("[Previous tool result]: stale stdout"))

        // Dangling call on earlier assistant turn must be stripped before subsequent USER message
        val serializedBeforeLastTwo = contents.dropLast(2).joinToString(",")
        assertFalse("Dangling functionCall must be stripped", serializedBeforeLastTwo.contains("dangling-1"))

        // Final two turns must be model(functionCall) immediately followed by user(functionResponse)
        val modelTurn = contents[contents.size - 2].jsonObject
        val toolRespTurn = contents[contents.size - 1].jsonObject
        assertEquals("model", modelTurn["role"]!!.jsonPrimitive.content)
        assertTrue(modelTurn["parts"]!!.jsonArray.any { it.jsonObject.containsKey("functionCall") })
        assertEquals("user", toolRespTurn["role"]!!.jsonPrimitive.content)
        val fnResp = toolRespTurn["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("terminal_run", fnResp["name"]!!.jsonPrimitive.content)
        assertEquals("valid-2", fnResp["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `wrapped request never leaves functionCall after model text or merges user text into functionResponse turn`() = runBlocking {
        val config = ProviderConfig(
            id = "prov-ag-invariants",
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            displayName = "Antigravity",
            baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
            credentialKey = "cred-ag-invariants"
        )
        val provider = AntigravityProvider(
            id = config.id,
            config = config,
            credentials = InMemorySecureCredentialStore(),
            auth = auth
        )
        // Reproduces screenshot 400 scenario:
        // 1) Parallel tool batch partially answered (fc1 answered, fc2 interrupted)
        // 2) Vision/continue USER message directly after TOOL turn
        // 3) Interrupted ASSISTANT message right before another ASSISTANT toolCall turn
        val request = CompletionRequest(
            model = Model(id = "gemini-4-hydrogen-medium", displayName = "Gemini 4", supportsTools = true),
            messages = listOf(
                ChatMessage(ChatMessage.Role.USER, "Build spacecraft"),
                ChatMessage(
                    ChatMessage.Role.ASSISTANT,
                    content = "",
                    toolCalls = listOf(
                        ProposedToolCall("fc-1", "studio3d.build_scene", "{}"),
                        ProposedToolCall("fc-2", "studio3d.inspect", "{}")
                    )
                ),
                ChatMessage(ChatMessage.Role.TOOL, "Built spacecraft", toolCallId = "fc-1"),
                ChatMessage(ChatMessage.Role.USER, "Stopped mid-turn — continue checking"),
                ChatMessage(ChatMessage.Role.ASSISTANT, content = "Earlier partial narration."),
                ChatMessage(
                    ChatMessage.Role.ASSISTANT,
                    content = "",
                    toolCalls = listOf(ProposedToolCall("fc-3", "studio3d.inspect", "{}"))
                ),
                ChatMessage(ChatMessage.Role.TOOL, "Inspected frame", toolCallId = "fc-3")
            ),
            tools = listOf(
                ToolSpec("studio3d.build_scene", "Build", """{"type":"object","properties":{}}"""),
                ToolSpec("studio3d.inspect", "Inspect", """{"type":"object","properties":{}}""")
            )
        )
        val wrapped = provider.buildWrappedRequestJson(
            request = request,
            projectId = "proj-inv",
            originalToSanitized = mapOf(
                "studio3d.build_scene" to "studio3d_build_scene",
                "studio3d.inspect" to "studio3d_inspect"
            )
        )
        val root = json.parseToJsonElement(wrapped).jsonObject
        val contents = root["request"]!!.jsonObject["contents"]!!.jsonArray

        // Invariant 1: Never starts with model
        assertEquals("user", contents[0].jsonObject["role"]!!.jsonPrimitive.content)

        // Invariant 2: No user turn mixes functionResponse with text; every functionCall turn
        // comes immediately after a user or pure functionResponse turn and matches next turn's responses.
        contents.forEachIndexed { idx, elem ->
            val obj = elem.jsonObject
            val role = obj["role"]!!.jsonPrimitive.content
            val parts = obj["parts"]!!.jsonArray.map { it.jsonObject }
            val hasFc = parts.any { it.containsKey("functionCall") }
            val hasFr = parts.any { it.containsKey("functionResponse") }
            val hasNonFr = parts.any { !it.containsKey("functionResponse") }
            if (hasFr) {
                assertEquals("user", role)
                assertFalse("functionResponse turn must never mix text/media parts", hasNonFr)
                assertTrue("functionResponse turn cannot be at index 0", idx > 0)
            }
            if (hasFc) {
                assertEquals("model", role)
                assertTrue("functionCall turn cannot be at index 0", idx > 0)
                val prevRole = contents[idx - 1].jsonObject["role"]!!.jsonPrimitive.content
                assertEquals("functionCall turn must follow user/functionResponse turn", "user", prevRole)
                val fcIds = parts.mapNotNull { it["functionCall"]?.jsonObject?.get("id")?.jsonPrimitive?.content }.toSet()
                val nextParts = contents[idx + 1].jsonObject["parts"]!!.jsonArray.map { it.jsonObject }
                val frIds = nextParts.mapNotNull { it["functionResponse"]?.jsonObject?.get("id")?.jsonPrimitive?.content }.toSet()
                assertEquals("Every functionCall must be answered cleanly in next turn", fcIds, frIds)
            }
        }
    }
}
