package com.neuron.ai.data.diagnostics

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.diagnostics.AffectedTestTargetResolver
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.permissions.PermissionMode
import com.neuron.ai.core.search.Bm25ChatSearchEngine
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.core.security.SecretOwner
import com.neuron.ai.core.security.SecureCredentialStore
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.permissions.SessionPermissionManager
import com.neuron.ai.data.tool.BuildDetector
import com.neuron.ai.data.tool.CodeSecurityAuditor
import com.neuron.ai.data.tool.SecurityAuditorEngine
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProjectsSearchAndPermissionTest {

    private fun dispatchers() = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private fun logger() = object : Logger {
        override fun d(tag: String, message: String) {}
        override fun w(tag: String, message: String, throwable: Throwable?) {}
        override fun e(tag: String, message: String, throwable: Throwable?) {}
    }

    private fun tempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "$prefix-${System.nanoTime()}").apply { mkdirs() }

    private fun inMemoryStore(): SecureCredentialStore {
        val map = mutableMapOf<String, String>()
        return object : SecureCredentialStore {
            override fun put(key: String, value: String) { map[key] = value }
            override fun get(key: String): String? = map[key]
            override fun remove(key: String) { map.remove(key) }
            override fun clear() { map.clear() }
        }
    }

    @Test
    fun `bm25 chat search finds inside message content, highlights snippets, and filters by project`() {
        val candidates = listOf(
            Bm25ChatSearchEngine.ConversationSearchInput(
                conversationId = "c-auth",
                title = "Backend refactor discussion",
                pinned = false,
                updatedAtEpochMs = 1_000_000L,
                projectId = "proj-1",
                projectName = "Neuron Core",
                projectColorHex = 0xFF2563EBL,
                messages = listOf(
                    Bm25ChatSearchEngine.IndexedMessageDoc(
                        messageId = "m1",
                        role = "USER",
                        content = "We switched OAuth callback validation to PKCE verifier tokens inside Ktor.",
                        createdAtEpochMs = 1_000_000L
                    )
                )
            ),
            Bm25ChatSearchEngine.ConversationSearchInput(
                conversationId = "c-ui",
                title = "Theme color adjustments",
                pinned = true,
                updatedAtEpochMs = 1_000_500L,
                projectId = null,
                projectName = null,
                projectColorHex = null,
                messages = listOf(
                    Bm25ChatSearchEngine.IndexedMessageDoc(
                        messageId = "m2",
                        role = "ASSISTANT",
                        content = "Updated Compose typography and surface contrast for OLED mode.",
                        createdAtEpochMs = 1_000_500L
                    )
                )
            )
        )

        // Matches inside message body even though "PKCE" and "OAuth" are not in title
        val hits = Bm25ChatSearchEngine.rankConversations(
            query = "PKCE verifier",
            candidates = candidates
        )
        assertEquals(1, hits.size)
        assertEquals("c-auth", hits.first().conversationId)
        assertEquals("Neuron Core", hits.first().projectName)
        assertTrue(hits.first().bestSnippet.contains("PKCE"))
        assertEquals("You", hits.first().matchedSpeaker)

        // Project filter scopes results strictly
        val uiInProj1 = Bm25ChatSearchEngine.rankConversations(
            query = "Compose",
            candidates = candidates,
            projectFilterId = "proj-1"
        )
        assertTrue(uiInProj1.isEmpty())

        // FTS4 query sanitization generates valid prefix OR query
        assertEquals("oauth* OR pkce*", Bm25ChatSearchEngine.buildFtsMatchQuery("oauth! pkce?"))
    }

    @Test
    fun `project secrets remain strictly isolated from non-project and sibling project chats`() = runTest {
        val vault = GlobalSecretsVault(tempDir("neuron-proj-sec"), inMemoryStore(), dispatchers(), logger())

        vault.saveSecret("GLOBAL_TOKEN", "global-val-1234", owner = SecretOwner.USER, projectId = null)
        vault.saveSecret("PROJ_A_KEY", "proj-a-secret-9999", owner = SecretOwner.USER, projectId = "proj-a")
        vault.saveSecret("PROJ_B_KEY", "proj-b-secret-7777", owner = SecretOwner.USER, projectId = "proj-b")

        // Project A sees global + Project A secrets ONLY
        val namesInA = vault.listForAi("proj-a").map { it.name }.toSet()
        assertEquals(setOf("GLOBAL_TOKEN", "PROJ_A_KEY"), namesInA)

        // Non-project chat sees ONLY global secrets
        val namesOutside = vault.listForAi(null).map { it.name }.toSet()
        assertEquals(setOf("GLOBAL_TOKEN"), namesOutside)

        // Cross-project resolution is blocked
        assertTrue(vault.existsInDifferentProject("PROJ_A_KEY", null))
        assertTrue(vault.existsInDifferentProject("PROJ_A_KEY", "proj-b"))
        assertNull(vault.resolveSecretValue("PROJ_A_KEY", "proj-b"))
        assertEquals(
            "{{SECRET:PROJ_A_KEY}}",
            vault.resolvePlaceholders("Bearer {{SECRET:PROJ_A_KEY}}", activeProjectId = null)
        )
        assertEquals(
            "Bearer proj-a-secret-9999",
            vault.resolvePlaceholders("Bearer {{SECRET:PROJ_A_KEY}}", activeProjectId = "proj-a")
        )

        // Output redactor scrubs every stored secret regardless of project scope
        val redacted = vault.redact("leak a=proj-a-secret-9999 b=proj-b-secret-7777")
        assertFalse(redacted.contains("proj-a-secret-9999"))
        assertFalse(redacted.contains("proj-b-secret-7777"))

        // Deleting Project A secrets leaves Global + Project B untouched
        vault.deleteSecretsForProject("proj-a")
        assertEquals(setOf("GLOBAL_TOKEN"), vault.listForAi("proj-a").map { it.name }.toSet())
        assertEquals(setOf("GLOBAL_TOKEN", "PROJ_B_KEY"), vault.listForAi("proj-b").map { it.name }.toSet())
    }

    @Test
    fun `permission mode persistence restores previously chosen mode and writes changes`() = runTest {
        var persisted: PermissionMode? = null
        val pm = SessionPermissionManager(
            initialMode = PermissionMode.FULLY_AUTOMATED,
            onModeChanged = { persisted = it }
        )
        assertEquals(PermissionMode.FULLY_AUTOMATED, pm.mode.first())

        pm.setMode(PermissionMode.ASK_EVERY_TIME)
        assertEquals(PermissionMode.ASK_EVERY_TIME, persisted)
        assertEquals(PermissionMode.ASK_EVERY_TIME, pm.mode.first())
    }

    @Test
    fun `python build, unittest fallback, and python security audit rules work cleanly`() {
        val wsRoot = tempDir("neuron-py-audit")
        File(wsRoot, "app.py").writeText("print('ok')\n")
        File(wsRoot, "test_calc.py").writeText("import unittest\n")
        val ws = WorkspaceContext(Workspace("ws-py", "py", wsRoot.canonicalPath, 0L, 0L), dispatchers())

        assertEquals("python3 -m compileall -q .", BuildDetector.buildCommand(ws))
        val pyTestCmd = BuildDetector.testCommand(ws)
        assertTrue(pyTestCmd != null && pyTestCmd.contains("unittest discover"))

        val targetedPy = AffectedTestTargetResolver.resolveTestCommand(ws, explicitTarget = "test_calc.py")
        assertTrue(targetedPy != null && targetedPy.command.contains("unittest") && targetedPy.command.contains("pytest"))

        val findings = SecurityAuditorEngine.scanContent(
            "vuln.py",
            """
            import os
            def run(user_name, rel):
                os.system("echo " + user_name)
                f = open("../" + rel, "r")
                try:
                    pass
                except:
                    pass
            """.trimIndent()
        )
        val rules = findings.map { it.ruleId }.toSet()
        assertTrue("Expected SEC-CMDI", "SEC-CMDI" in rules)
        assertTrue("Expected SEC-PATH", "SEC-PATH" in rules)
        assertTrue("Expected REL-SWALLOW", "REL-SWALLOW" in rules)
    }
}
