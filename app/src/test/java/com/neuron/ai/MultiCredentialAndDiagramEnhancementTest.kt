package com.neuron.ai

import android.content.ContextWrapper
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.security.InMemorySecureCredentialStore
import com.neuron.ai.data.provider.AntigravityAuth
import com.neuron.ai.data.provider.AntigravityProvider
import com.neuron.ai.data.provider.AntigravityTokenBundle
import com.neuron.ai.data.provider.OpenAICompatibleProvider
import com.neuron.ai.data.provider.ProviderRepository
import com.neuron.ai.ui.chat.diagram.DiagramParser
import com.neuron.ai.ui.chat.diagram.Geometry3DEngine
import com.neuron.ai.ui.chat.diagram.Part3DSpec
import com.neuron.ai.ui.chat.diagram.Scene3DSpec
import com.neuron.ai.ui.chat.diagram.Vec3
import com.neuron.ai.ui.markdown.MarkdownParser
import com.neuron.ai.ui.markdown.MdBlock
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MultiCredentialAndDiagramEnhancementTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private val testLogger = object : Logger {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) = Unit
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }

    private fun fakeContext(): android.content.Context {
        val dir = tempDir.newFolder("app")
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getApplicationContext() = this
        }
    }

    @Test
    fun `ProviderRepository persists and cleans fallback API keys and Antigravity account pool`() = runBlocking {
        val creds = InMemorySecureCredentialStore()
        val repo = ProviderRepository(fakeContext(), creds, TestDispatchers, testLogger)
        val cfg = ProviderConfig(
            id = "prov-1",
            kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
            displayName = "Test Gateway",
            baseUrl = "https://api.example.com/v1",
            credentialKey = "cred-prov-1",
            enabled = true
        )
        repo.save(
            config = cfg,
            apiKey = "sk-primary",
            fallbackKeys = listOf("sk-backup-1", "sk-primary", "sk-backup-2", "")
        )
        assertEquals("sk-primary", creds.get("cred-prov-1"))
        assertEquals(listOf("sk-backup-1", "sk-backup-2"), repo.fallbackApiKeys("cred-prov-1"))

        val acc1 = AntigravityTokenBundle(refreshToken = "rt-1", accessToken = "at-1", expiresAtMs = Long.MAX_VALUE, projectId = "p1", email = "one@gmail.com")
        val acc2 = AntigravityTokenBundle(refreshToken = "rt-2", accessToken = "at-2", expiresAtMs = Long.MAX_VALUE, projectId = "p2", email = "two@gmail.com")
        repo.saveAntigravityAccounts("cred-ag", listOf(acc1, acc2))
        assertEquals(2, repo.antigravityAccounts("cred-ag").size)

        repo.delete("prov-1")
        assertTrue(repo.fallbackApiKeys("cred-prov-1").isEmpty())
    }

    @Test
    fun `OpenAICompatibleProvider automatically fails over to backup API key on 429`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"rate limit exceeded"}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"data":[{"id":"gpt-4.1-mini","name":"GPT-4.1 Mini"}]}"""
                )
            )
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid key"}"""))
            server.enqueue(
                MockResponse()
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(
                        "data: {\"choices\":[{\"delta\":{\"content\":\"Hello from backup\"},\"finish_reason\":\"stop\"}]}\n\n" +
                            "data: [DONE]\n\n"
                    )
            )

            val creds = InMemorySecureCredentialStore()
            creds.put("cred-k", "sk-bad")
            ProviderRepository(fakeContext(), creds, TestDispatchers, testLogger)
                .saveFallbackApiKeys("cred-k", listOf("sk-good"))

            val cfg = ProviderConfig(
                id = "oai",
                kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
                displayName = "Test",
                baseUrl = server.url("/v1").toString(),
                credentialKey = "cred-k",
                enabled = true
            )
            val provider = OpenAICompatibleProvider("oai", cfg, creds)

            val models = provider.listModels()
            assertEquals(listOf("gpt-4.1-mini"), models.map { it.id })
            assertEquals("Bearer sk-bad", server.takeRequest().getHeader("Authorization"))
            assertEquals("Bearer sk-good", server.takeRequest().getHeader("Authorization"))

            val events = provider.stream(
                CompletionRequest(
                    model = Model("gpt-4.1-mini", "GPT-4.1 Mini"),
                    messages = listOf(ChatMessage(ChatMessage.Role.USER, "hi"))
                )
            ).toList()
            val text = events.filterIsInstance<StreamEvent.Delta>().joinToString("") { it.text }
            assertEquals("Hello from backup", text)
            assertEquals("Bearer sk-bad", server.takeRequest().getHeader("Authorization"))
            assertEquals("Bearer sk-good", server.takeRequest().getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `AntigravityProvider seamlessly fails over to second OAuth account on quota exhausted`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"RESOURCE_EXHAUSTED"}"""))
            server.enqueue(
                MockResponse()
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(
                        "data: {\"response\":{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Recovered via fallback account\"}]},\"finishReason\":\"STOP\"}]}}\n\n"
                    )
            )

            val creds = InMemorySecureCredentialStore()
            val auth = AntigravityAuth()
            val acc1 = AntigravityTokenBundle("rt-1", "at-primary", Long.MAX_VALUE, "proj-1", "primary@gmail.com")
            val acc2 = AntigravityTokenBundle("rt-2", "at-backup", Long.MAX_VALUE, "proj-2", "backup@gmail.com")
            creds.put("cred-ag", auth.encodeBundle(acc1))
            ProviderRepository(fakeContext(), creds, TestDispatchers, testLogger)
                .saveAntigravityAccounts("cred-ag", listOf(acc1, acc2))

            val cfg = ProviderConfig(
                id = "ag",
                kind = ProviderConfig.Kind.ANTIGRAVITY,
                displayName = "Antigravity",
                baseUrl = server.url("").toString().trimEnd('/'),
                credentialKey = "cred-ag",
                enabled = true
            )
            val provider = AntigravityProvider("ag", cfg, creds, auth = auth)
            val events = provider.stream(
                CompletionRequest(
                    model = Model("gemini-2.5-flash", "Gemini 2.5 Flash"),
                    messages = listOf(ChatMessage(ChatMessage.Role.USER, "hi"))
                )
            ).toList()

            val text = events.filterIsInstance<StreamEvent.Delta>().joinToString("") { it.text }
            assertEquals("Recovered via fallback account", text)
            assertEquals("Bearer at-primary", server.takeRequest().getHeader("Authorization"))
            assertEquals("Bearer at-backup", server.takeRequest().getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Geometry3DEngine builds smooth curved and composite shapes without vertex dots`() {
        val capsule = Geometry3DEngine.buildMesh(Scene3DSpec(solidPreset = "capsule", radius = 1f, height = 3f))
        assertTrue(capsule.vertices.size > 32)
        assertTrue(capsule.faces.isNotEmpty())
        assertTrue(capsule.vertices.values.none { it.showDot })

        val hollow = Geometry3DEngine.buildMesh(Scene3DSpec(solidPreset = "hollow_cylinder", radius = 1.5f, innerRadius = 0.7f, height = 2.4f))
        assertTrue(hollow.vertices.size > 64)
        assertTrue(hollow.faces.isNotEmpty())

        val revolve = Geometry3DEngine.buildMesh(
            Scene3DSpec(
                solidPreset = "revolve",
                profile = listOf(0.4f to -1.2f, 1.2f to 0f, 0.3f to 1.2f)
            )
        )
        assertTrue(revolve.faces.isNotEmpty())

        val composite = Geometry3DEngine.buildMesh(
            Scene3DSpec(
                solidPreset = "composite",
                parts = listOf(
                    Part3DSpec(solidPreset = "cylinder", radius = 1f, height = 2f, offsetY = -0.5f),
                    Part3DSpec(solidPreset = "cone", radius = 1f, height = 1.4f, offsetY = 1.2f)
                )
            )
        )
        assertTrue(composite.faces.size >= 40)

        // Ensure custom Vec3 defaults showDot to false unless explicitly enabled
        val parsed = DiagramParser.parse(
            "geometry",
            """{"dimension":"3d","vertices3d":[{"x":0,"y":1,"z":0},{"x":1,"y":0,"z":0}]}"""
        )
        assertNotNull(parsed?.scene3d)
        assertTrue(parsed!!.scene3d!!.vertices.none { it.showDot })
    }

    @Test
    fun `MarkdownParser recovers escaped unfenced 3D JSON and deduplicates html A2UI file card`() {
        val leaked3d = """
            I will create a 3D geometric diagram showing a cylinder with its height clearly marked.

            {\"dimension\":\"3d\",\"solid3d\":\"cylinder\",\"radius\":1.2,\"height\":3,\"showDimensions\":true}
        """.trimIndent()
        val blocks = MarkdownParser.parse(leaked3d)
        val diagram = blocks.filterIsInstance<MdBlock.DiagramBlock>().singleOrNull()
        assertNotNull("Expected un-fenced escaped 3D JSON to be recovered as DiagramBlock", diagram)
        assertNotNull(DiagramParser.parse(diagram!!.type, diagram.content)?.scene3d)

        val htmlWithDupFile = """
            ```html_app
            <!DOCTYPE html><html><body>Hi</body></html>
            ```

            ```a2ui
            {"root":"file_1","components":{"file_1":{"File":{"name":"tic_tac_toe.html","path":"/workspace/tic_tac_toe.html"}}}}
            ```
        """.trimIndent()
        val parsedHtmlTurn = MarkdownParser.parse(htmlWithDupFile)
        assertEquals(1, parsedHtmlTurn.filterIsInstance<MdBlock.HtmlApp>().size)
        assertFalse(parsedHtmlTurn.any { it is MdBlock.A2ui })
    }
}
