package com.neuron.ai.data.agent

import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.data.provider.AntigravityAuth
import com.neuron.ai.data.provider.AntigravityProvider
import com.neuron.ai.data.provider.OpenAIWireCodec
import com.neuron.ai.data.provider.SseChunkParser
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.security.SecureCredentialStore
import com.neuron.ai.data.tool.CommandGuard
import com.neuron.ai.data.tool.WorkspaceToolEnv
import com.neuron.ai.data.tool.WorkspaceTools
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReasoningAndBoundaryPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `OpenAIWireCodec extracts reasoning across reasoning_content, reasoning_details, google thought and content array`() {
        val parser = SseChunkParser(json)

        val r1 = parser.parse(
            """{"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.text","text":"step one "}]}}]}"""
        )
        assertEquals(listOf(StreamEvent.ReasoningDelta("step one ")), r1)

        val r2 = parser.parse(
            """{"choices":[{"delta":{"extra_content":{"google":{"thought":"step two"}}}}]}"""
        )
        assertEquals(listOf(StreamEvent.ReasoningDelta("step two")), r2)

        val r3 = parser.parse(
            """{"choices":[{"delta":{"content":[{"type":"thinking","thinking":"inner"},{"type":"text","text":"answer"}]}}]}"""
        )
        assertEquals(2, r3.size)
        assertEquals(StreamEvent.ReasoningDelta("inner"), r3[0])
        assertEquals(StreamEvent.Delta("answer"), r3[1])
    }

    @Test
    fun `OpenAIWireCodec requests thoughts for Gemini and OpenRouter gateways when enabled`() {
        val codec = OpenAIWireCodec(json)
        val req = CompletionRequest(
            model = Model(id = "gemini-2.5-pro", displayName = "Gemini 2.5 Pro"),
            messages = listOf(ChatMessage(ChatMessage.Role.USER, "hi"))
        )

        val geminiObj = codec.encodeRequest(
            request = req,
            enableReasoning = true,
            baseUrlHint = "https://generativelanguage.googleapis.com/v1beta/openai"
        )
        val includeThoughts = geminiObj["extra_body"]?.jsonObject
            ?.get("google")?.jsonObject
            ?.get("thinking_config")?.jsonObject
            ?.get("include_thoughts")?.jsonPrimitive?.content
        assertEquals("true", includeThoughts)

        val openRouterObj = codec.encodeRequest(
            request = req,
            enableReasoning = true,
            baseUrlHint = "https://openrouter.ai/api/v1"
        )
        assertEquals("true", openRouterObj["include_reasoning"]?.jsonPrimitive?.content)
    }

    @Test
    fun `CommandGuard flags external storage references outside workspace`() {
        val wsDir = tempFolder.newFolder("my_project")
        assertNull(CommandGuard.findDisallowedExternalReference("python3 main.py", wsDir))
        assertNotNull(CommandGuard.findDisallowedExternalReference("cat /sdcard/secret.txt", wsDir))
        assertNotNull(CommandGuard.findDisallowedExternalReference("ls /storage/emulated/0/Download", wsDir))
    }

    @Test
    fun `WorkspaceTools Move blocks external target when policy forbids outside access`() = runBlocking {
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = null
            override suspend fun resolveWorkspaceForPath(
                targetPath: String?,
                isWrite: Boolean
            ) = if (targetPath?.startsWith("/sdcard") == true) {
                null to "Access blocked: '$targetPath' is outside workspace."
            } else {
                null to null
            }

            override suspend fun terminalEnabled() = true
            override suspend fun terminalSessionKey() = "c1"
        }

        val move = WorkspaceTools.Move(env)
        val result = move.execute("""{"from":"a.txt","toDir":"/sdcard/Download"}""")
        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("Access blocked"))
    }

    @Test
    fun `AntigravityProvider enables thinkingConfig and parses both thought and text chunks`() = runBlocking {
        val creds = object : SecureCredentialStore {
            override fun put(key: String, value: String) {}
            override fun get(key: String): String? = null
            override fun remove(key: String) {}
        }
        val provider = AntigravityProvider(
            id = "antigravity",
            config = ProviderConfig(
                id = "antigravity",
                kind = ProviderConfig.Kind.ANTIGRAVITY,
                displayName = "Antigravity",
                baseUrl = AntigravityAuth.ANTIGRAVITY_ENDPOINT,
                credentialKey = "ag-k"
            ),
            credentials = creds
        )
        val claudeReq = CompletionRequest(
            model = Model(id = "claude-sonnet-4-6", displayName = "Claude Sonnet 4.6"),
            messages = listOf(ChatMessage(ChatMessage.Role.USER, "hello"))
        )
        val wrapped = provider.buildWrappedRequestJson(claudeReq, "p1")
        assertTrue(wrapped.contains("\"thinkingConfig\""))

        val thoughts = mutableListOf<String>()
        val texts = mutableListOf<String>()
        provider.parseSseChunk(
            rawPayload = """{"response":{"candidates":[{"content":{"parts":[{"thought":true,"text":"checking tree"},{"text":"Here is the answer"}]}}]}}""",
            sanitizedToOriginal = emptyMap(),
            onThoughtDelta = { thoughts += it },
            onDelta = { texts += it },
            onToolCall = {},
            onUsage = { _, _, _ -> },
            onError = {}
        )
        assertEquals(listOf("checking tree"), thoughts)
        assertEquals(listOf("Here is the answer"), texts)
    }
}
