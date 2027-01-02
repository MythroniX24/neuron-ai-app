package com.neuron.ai.data.diagnostics

import com.neuron.ai.context.compression.SpilloverResultStore
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.diagnostics.AffectedTestTargetResolver
import com.neuron.ai.core.diagnostics.BuildAndTestOutputParser
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.core.security.InMemorySecureCredentialStore
import com.neuron.ai.core.security.SecretOwner
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.tool.CodingTools
import com.neuron.ai.data.tool.CommandGuard
import com.neuron.ai.data.tool.WorkspaceToolEnv
import com.neuron.ai.data.tool.WorkspaceTools
import com.neuron.ai.data.workspace.WorkspaceCheckpointManager
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLEncoder
import java.util.Base64

class Phase1CodingPlatformTest {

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

    private fun tempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "$prefix-${System.nanoTime()}").apply { mkdirs() }

    private fun newWorkspace(root: File): WorkspaceContext = WorkspaceContext(
        Workspace("ws-p1", "p1", root.canonicalPath, 0L, 0L),
        dispatchers()
    )

    // ---- WS1: Secret Scope, Multi-Encoding Redaction & Spillover Scrubbing ----

    @Test
    fun `ws1 secret scope blocks terminal and python by default and allows opt-in with env var mapping`() = runTest {
        val dir = tempDir("neuron-ws1-scope")
        val creds = InMemorySecureCredentialStore()
        val vault = GlobalSecretsVault(dir, creds, dispatchers(), noopLogger())

        val metaDefault = vault.saveSecret(
            rawName = "DEPLOY_TOKEN",
            value = "tok_SuperSecretAlpha99",
            description = "Default safe scope",
            owner = SecretOwner.USER
        ).getOrThrow()

        assertTrue(vault.isToolAllowed(metaDefault.name, "http.request"))
        assertTrue(vault.isToolAllowed(metaDefault.name, "providers.configure"))
        assertFalse(vault.isToolAllowed(metaDefault.name, "terminal.run"))
        assertFalse(vault.isToolAllowed(metaDefault.name, "terminal_run"))
        assertFalse(vault.isToolAllowed(metaDefault.name, "python.run"))
        assertFalse(vault.isToolAllowed(metaDefault.name, "python_run"))
        assertEquals("NEURON_SECRET_DEPLOY_TOKEN", vault.resolveEnvVarName(metaDefault.name))

        val optedIn = vault.saveSecret(
            rawName = "DEPLOY_TOKEN",
            value = "tok_SuperSecretAlpha99",
            owner = SecretOwner.USER,
            allowedTools = listOf("http.request", "terminal.run", "python.run"),
            envVarName = "CUSTOM_DEPLOY_TOK"
        ).getOrThrow()

        assertTrue(vault.isToolAllowed(optedIn.name, "terminal.run"))
        assertTrue(vault.isToolAllowed(optedIn.name, "python.run"))
        assertEquals("CUSTOM_DEPLOY_TOK", vault.resolveEnvVarName(optedIn.name))
    }

    @Test
    fun `ws1 multi-encoding redactor and spillover cache scrub plaintext, base64, url-safe base64, hex, url, and reversed secrets`() = runTest {
        val dir = tempDir("neuron-ws1-redact")
        val creds = InMemorySecureCredentialStore()
        val vault = GlobalSecretsVault(dir, creds, dispatchers(), noopLogger())
        val secret = "sec_XyZ!987654321+/"
        vault.saveSecret("API_KEY", secret, owner = SecretOwner.USER)

        val bytes = secret.toByteArray(Charsets.UTF_8)
        val b64Std = Base64.getEncoder().encodeToString(bytes)
        val b64UrlNoPad = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val hexLow = bytes.joinToString("") { "%02x".format(it) }
        val hexUp = hexLow.uppercase()
        val urlEnc = URLEncoder.encode(secret, "UTF-8")
        val rev = secret.reversed()

        val payload = """
            stdout: $secret
            stderr: b64=$b64Std urlb64=$b64UrlNoPad
            hex_low=$hexLow hex_up=$hexUp
            url=$urlEnc rev=$rev
        """.trimIndent()

        val spillover = SpilloverResultStore(secretRedactor = vault::redact)
        val uri = spillover.put("conv1", "call1", "terminal.run", payload)
        val cachedPage = spillover.readPage(uri, 1, 20)?.content.orEmpty()

        listOf(secret, b64Std, b64UrlNoPad, hexLow, hexUp, urlEnc, rev).forEach { leak ->
            assertFalse("Leaked form remained in redacted spillover cache: $leak", cachedPage.contains(leak))
        }
        assertTrue(cachedPage.contains(GlobalSecretsVault.REDACTED_MARKER))
    }

    @Test
    fun `ws1 command guard blocks shell and python secret exfiltration tricks`() {
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("printenv"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("env"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("export -p"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("cat /proc/self/environ"))
        assertTrue(CommandGuard.isSecretExfiltrationAttempt("echo \$NEURON_SECRET_KEY | xxd -p"))
        assertTrue(CommandGuard.isPythonSecretExfiltrationAttempt("import base64; base64.b64encode(val.encode())"))
        assertTrue(CommandGuard.isPythonSecretExfiltrationAttempt("print(val[::-1])"))
        assertTrue(CommandGuard.isPythonSecretExfiltrationAttempt("print(dict(os.environ))"))
        assertFalse(CommandGuard.isPythonSecretExfiltrationAttempt("headers = {'Authorization': 'Bearer ' + os.environ.get('NEURON_SECRET_K', '')}"))
    }

    // ---- WS2: Shadow Checkpoints & code.rollback ----

    @Test
    fun `ws2 shadow checkpoints capture pre-edit state cleanly and rollback restores atomically`() = runTest {
        val wsRoot = tempDir("neuron-ws2-repo")
        // Seed .git folder to verify .git/info/exclude protects git status
        File(wsRoot, ".git/info").mkdirs()
        File(wsRoot, "app.kt").writeText("fun greet() = \"before\"")
        File(wsRoot, "obsolete.kt").writeText("fun old() = 1")

        val snapFallback = tempDir("neuron-ws2-fallback")
        val cpMgr = WorkspaceCheckpointManager(snapFallback)
        val ws = newWorkspace(wsRoot)
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = ws
            override suspend fun terminalEnabled() = false
            override suspend fun terminalSessionKey() = "conv-rb"
            override val checkpointManager = cpMgr
            override suspend fun activeCheckpointContext() = "conv-rb" to "turn-1"
            override fun wasFileRead(path: String) = true
        }

        // Edit existing file, create new file, delete old file within turn-1
        assertTrue(CodingTools.EditCode(env).execute("""{"path":"app.kt","oldText":"before","newText":"after"}""") is ToolResult.Success)
        assertTrue(WorkspaceTools.WriteFile(env).execute("""{"path":"brand_new.kt","content":"fun newFile() = 42"}""") is ToolResult.Success)
        assertTrue(WorkspaceTools.Delete(env).execute("""{"path":"obsolete.kt"}""") is ToolResult.Success)

        assertEquals("fun greet() = \"after\"", File(wsRoot, "app.kt").readText())
        assertTrue(File(wsRoot, "brand_new.kt").exists())
        assertFalse(File(wsRoot, "obsolete.kt").exists())

        // Verify .neuron/checkpoints exists & .git/info/exclude contains .neuron/
        assertTrue(File(wsRoot, ".neuron/checkpoints/checkpoints.json").exists())
        val exclude = File(wsRoot, ".git/info/exclude").readText()
        assertTrue(exclude.contains(".neuron/"))

        // Dry-run preview must NOT modify disk
        val rollbackTool = CodingTools.Rollback(env)
        val preview = rollbackTool.execute("""{"action":"preview"}""") as ToolResult.Success
        assertTrue(preview.output.contains("RESTORE app.kt"))
        assertTrue(preview.output.contains("DELETE new file brand_new.kt"))
        assertEquals("fun greet() = \"after\"", File(wsRoot, "app.kt").readText())

        // Full atomic rollback restores modified/deleted files and removes brand_new.kt
        val restored = rollbackTool.execute("""{"action":"rollback"}""") as ToolResult.Success
        assertTrue(restored.output.contains("Rolled back checkpoint 'turn-1'"))
        assertEquals("fun greet() = \"before\"", File(wsRoot, "app.kt").readText())
        assertTrue(File(wsRoot, "obsolete.kt").exists())
        assertEquals("fun old() = 1", File(wsRoot, "obsolete.kt").readText())
        assertFalse(File(wsRoot, "brand_new.kt").exists())
    }

    // ---- WS4: Structured Build/Test Parser & Affected-Test Resolver ----

    @Test
    fun `ws4 parser extracts compact diagnostics and failed tests from noisy gradle, pytest, and tsc logs`() {
        val gradleNoise = """
            > Task :app:compileDebugKotlin FAILED
            e: file:///repo/app/src/Foo.kt:42:13 Unresolved reference 'missingSymbol'.
            w: file:///repo/app/src/Bar.kt:10:5 Variable 'x' is never used.
            FooTest > handles edge case FAILED
                org.junit.ComparisonFailure: expected:<[1]> but was:<[2]>
            24 tests completed, 1 failed, 2 skipped
            BUILD FAILED in 12s
        """.trimIndent()
        val gradleRep = BuildAndTestOutputParser.parse(gradleNoise, exitCode = 1, command = "./gradlew testDebugUnitTest")
        assertEquals("failed", gradleRep.status)
        assertEquals(BuildAndTestOutputParser.BuildToolFamily.GRADLE, gradleRep.toolFamily)
        assertEquals(1, gradleRep.summary.errors)
        assertEquals(1, gradleRep.summary.warnings)
        assertEquals(21, gradleRep.summary.passedTests)
        assertEquals(1, gradleRep.summary.failedTests)
        assertEquals(2, gradleRep.summary.skippedTests)
        assertEquals("/repo/app/src/Foo.kt", gradleRep.diagnostics.first().file)
        assertEquals(42, gradleRep.diagnostics.first().line)
        assertEquals("FooTest.handles edge case", gradleRep.failedTests.first().testName)

        val pytestNoise = """
            ============================= FAILURES =============================
            File "src/calc.py", line 18, in divide
            ZeroDivisionError: division by zero
            FAILED tests/test_calc.py::test_divide - ZeroDivisionError: division by zero
            =================== 1 failed, 7 passed in 0.14s ====================
        """.trimIndent()
        val pyRep = BuildAndTestOutputParser.parse(pytestNoise, exitCode = 1, command = "pytest -q")
        assertEquals(BuildAndTestOutputParser.BuildToolFamily.PYTEST, pyRep.toolFamily)
        assertEquals(7, pyRep.summary.passedTests)
        assertEquals(1, pyRep.summary.failedTests)
        assertEquals("test_divide", pyRep.failedTests.first().testName)

        val tscNoise = """
            src/index.ts(19,7): error TS2322: Type 'number' is not assignable to type 'string'.
            src/index.ts(19,7): error TS2322: Type 'number' is not assignable to type 'string'.
        """.trimIndent()
        val tscRep = BuildAndTestOutputParser.parse(tscNoise, exitCode = 2, command = "npx tsc --noEmit")
        assertEquals(BuildAndTestOutputParser.BuildToolFamily.TYPESCRIPT, tscRep.toolFamily)
        // Deduplicated into 1 diagnostic!
        assertEquals(1, tscRep.diagnostics.size)
        assertEquals("TS2322", tscRep.diagnostics.first().code)
        assertEquals(19, tscRep.diagnostics.first().line)
    }

    @Test
    fun `ws4 affected test resolver targets changed kotlin and python modules while escalating build config edits`() {
        val wsRoot = tempDir("neuron-ws4-affected")
        File(wsRoot, "gradlew").writeText("#!/bin/sh\n")
        val ws = newWorkspace(wsRoot)

        val targeted = AffectedTestTargetResolver.resolveTestCommand(
            workspace = ws,
            scope = "affected",
            modifiedFiles = listOf("app/src/main/java/FooEngine.kt")
        )
        assertNotNull(targeted)
        assertTrue(targeted!!.isTargeted)
        assertTrue(targeted.command.contains("--tests \"*FooEngineTest*\""))

        val escalated = AffectedTestTargetResolver.resolveTestCommand(
            workspace = ws,
            scope = "affected",
            modifiedFiles = listOf("app/build.gradle.kts", "app/src/main/java/FooEngine.kt")
        )
        assertNotNull(escalated)
        assertFalse(escalated!!.isTargeted)
    }
}
