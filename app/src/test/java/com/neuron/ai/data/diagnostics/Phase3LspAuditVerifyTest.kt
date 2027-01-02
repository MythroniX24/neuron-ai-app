package com.neuron.ai.data.diagnostics

import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.integration.BrowserInteractiveElement
import com.neuron.ai.core.integration.BrowserPage
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.terminal.LspJsonRpcCodec
import com.neuron.ai.data.terminal.LspTextEditItem
import com.neuron.ai.data.tool.CodeAuditTool
import com.neuron.ai.data.tool.CodingLspTools
import com.neuron.ai.data.tool.LspFallbackEngine
import com.neuron.ai.data.tool.SecurityAuditorEngine
import com.neuron.ai.data.tool.UiVerificationEngine
import com.neuron.ai.data.tool.WorkspaceToolEnv
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class Phase3LspAuditVerifyTest {

    private fun dispatchers() = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private fun tempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "$prefix-${System.nanoTime()}").apply { mkdirs() }

    private fun newWorkspace(root: File): WorkspaceContext = WorkspaceContext(
        Workspace("ws-p3", "p3", root.canonicalPath, 0L, 0L),
        dispatchers()
    )

    // ---- WS5: LSP Codec & Graceful Fallbacks ----

    @Test
    fun `ws5 lsp jsonrpc codec frames and parses UTF-8 Content-Length messages reliably`() {
        val obj = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 7)
            put("method", "textDocument/definition")
            put("note", "unicode_alpha_\u03b1")
        }
        val framed = LspJsonRpcCodec.encodeMessage(obj.toString())
        val parsed = LspJsonRpcCodec.readMessage(ByteArrayInputStream(framed))
        assertEquals(7, parsed?.get("id")?.jsonPrimitive?.content?.toInt())
        assertEquals("textDocument/definition", parsed?.get("method")?.jsonPrimitive?.content)
        assertEquals("unicode_alpha_\u03b1", parsed?.get("note")?.jsonPrimitive?.content)
    }

    @Test
    fun `ws5 lsp tools gracefully fall back when server binary missing and apply WorkspaceEdit offsets cleanly`() = runTest {
        val wsRoot = tempDir("neuron-ws5-lsp")
        File(wsRoot, "engine.neuronlang").writeText(
            """
            fun computeScore(x: Int): Int {
                return x * 2
            }
            fun runDemo() {
                val a = computeScore(5)
                val b = computeScore(a)
            }
            """.trimIndent()
        )
        // Also provide a valid kotlin file so definition/references fallback finds it
        File(wsRoot, "MathHelper.kt").writeText(
            """
            fun computeScore(x: Int): Int {
                return x * 2
            }

            fun runDemo() {
                val a = computeScore(5)
                val b = computeScore(a)
            }
            """.trimIndent()
        )
        val ws = newWorkspace(wsRoot)
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = ws
            override suspend fun terminalEnabled() = false
            override suspend fun terminalSessionKey() = "conv-lsp"
        }

        // 1. Diagnostics runs static check on valid file with 0 errors
        val diagOk = CodingLspTools.Diagnostics(env).execute("""{"path":"MathHelper.kt"}""")
        assertTrue(diagOk is ToolResult.Success)
        assertTrue((diagOk as ToolResult.Success).output.contains("0 diagnostics"))

        // 2. Definition fallback finds computeScore definition from call site on line 6
        val defRes = CodingLspTools.Definition(env).execute("""{"path":"MathHelper.kt","line":6,"character":15}""")
        assertTrue(defRes is ToolResult.Success)
        assertTrue((defRes as ToolResult.Success).output.contains("MathHelper.kt:1"))

        // 3. References fallback finds all occurrences of computeScore
        val refRes = CodingLspTools.References(env).execute("""{"path":"MathHelper.kt","line":6,"character":15}""")
        assertTrue(refRes is ToolResult.Success)
        assertTrue((refRes as ToolResult.Success).output.contains("MathHelper.kt:7"))

        // 4. Rename refuses blind rename when LSP server is unavailable, listing lexical hits instead
        val renameRes = CodingLspTools.Rename(env).execute(
            """{"path":"MathHelper.kt","line":1,"character":5,"newName":"calcScore"}"""
        )
        assertTrue(renameRes is ToolResult.Failure)
        assertTrue((renameRes as ToolResult.Failure).message.contains("LSP server"))

        // 5. LspFallbackEngine.applyLspEdits applies multi-line & same-line TextEdits safely
        val updated = LspFallbackEngine.applyLspEdits(
            "val x = foo + foo\nprintln(foo)",
            listOf(
                LspTextEditItem("a.kt", 0, 8, 0, 11, "barRenamed"),
                LspTextEditItem("a.kt", 0, 14, 0, 17, "barRenamed"),
                LspTextEditItem("a.kt", 1, 8, 1, 11, "barRenamed")
            )
        )
        assertEquals("val x = barRenamed + barRenamed\nprintln(barRenamed)", updated)
    }

    // ---- WS7: Static Security & Diff Auditor ----

    @Test
    fun `ws7 security auditor detects seeded vulnerabilities and masks secret literals`() = runTest {
        val wsRoot = tempDir("neuron-ws7-audit")
        val srcDir = File(wsRoot, "src").apply { mkdirs() }
        val fakeStripeToken = "sk_" + "live_51TestSecretValue987654321"
        val vulnCode = """
            package com.example
            import java.io.ObjectInputStream

            class BadService {
                private val stripeSecret = "$fakeStripeToken"

                fun queryUser(db: Any, name: String) {
                    val sql = "SELECT * FROM users WHERE name = '" + name + "'"
                }

                fun runShell(cmd: String) {
                    Runtime.getRuntime().exec("sh -c " + cmd)
                }

                fun loadData(bytes: ByteArray) {
                    ObjectInputStream(bytes.inputStream())
                }

                fun swallowError() {
                    try {
                        println("work")
                    } catch (e: Exception) { }
                }
            }
        """.trimIndent()
        File(srcDir, "BadService.kt").writeText(vulnCode)
        File(srcDir, "CleanService.kt").writeText(
            """
            package com.example
            class CleanService {
                fun greet(name: String): String = "Hello, " + name
            }
            """.trimIndent()
        )

        val badFindings = SecurityAuditorEngine.scanContent("src/BadService.kt", vulnCode)
        val ruleIds = badFindings.map { it.ruleId }.toSet()
        assertTrue("Expected SEC-SECRET, got $ruleIds", "SEC-SECRET" in ruleIds)
        assertTrue("Expected SEC-SQLI, got $ruleIds", "SEC-SQLI" in ruleIds)
        assertTrue("Expected SEC-CMDI, got $ruleIds", "SEC-CMDI" in ruleIds)
        assertTrue("Expected SEC-DESER, got $ruleIds", "SEC-DESER" in ruleIds)
        assertTrue("Expected REL-SWALLOW, got $ruleIds", "REL-SWALLOW" in ruleIds)

        val cleanFindings = SecurityAuditorEngine.scanContent(
            "src/CleanService.kt",
            File(srcDir, "CleanService.kt").readText()
        )
        assertTrue("Clean file should have 0 findings, got $cleanFindings", cleanFindings.isEmpty())

        val ws = newWorkspace(wsRoot)
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = ws
            override suspend fun terminalEnabled() = false
            override suspend fun terminalSessionKey() = "conv-audit"
        }
        val toolRes = CodeAuditTool(env).execute("""{"paths":["src"],"diffOnly":false}""")
        assertTrue(toolRes is ToolResult.Success)
        val out = (toolRes as ToolResult.Success).output
        assertTrue(out.contains("SEC-SECRET"))
        assertFalse("Raw secret literal must never appear in audit report", out.contains("51TestSecretValue987654321"))
    }

    // ---- WS8: Closed-Loop UI Verification ----

    @Test
    fun `ws8 ui verification engine catches web failures and Android crashes while passing healthy telemetry`() {
        val badWeb = UiVerificationEngine.evaluateWebSnapshot(
            BrowserPage(
                url = "http://127.0.0.1:3000",
                title = "Broken App",
                readableText = "",
                truncated = false,
                elements = emptyList(),
                consoleErrors = listOf("[JS_ERROR] Uncaught TypeError: Cannot read properties of undefined"),
                horizontalOverflowPx = 120,
                failedRequests = listOf("[HTTP 500 sub] http://127.0.0.1:3000/api/items")
            )
        )
        assertFalse(badWeb.passed)
        assertEquals(4, badWeb.issues.size)

        val goodWeb = UiVerificationEngine.evaluateWebSnapshot(
            BrowserPage(
                url = "http://127.0.0.1:3000",
                title = "Shop",
                readableText = "Welcome to Shop",
                truncated = false,
                elements = listOf(BrowserInteractiveElement(1, "button", "button", "Checkout")),
                consoleErrors = emptyList(),
                horizontalOverflowPx = 0,
                failedRequests = emptyList()
            )
        )
        assertTrue(goodWeb.passed)

        val badAndroid = UiVerificationEngine.evaluateAndroidLogsAndHierarchy(
            packageName = "com.example.demo",
            pidOutput = "",
            logcatOutput = "FATAL EXCEPTION: main\nProcess: com.example.demo, PID: 1234\njava.lang.NullPointerException: boom",
            uiXml = "<hierarchy><node text=\"Demo keeps stopping\" /></hierarchy>"
        )
        assertFalse(badAndroid.passed)
        assertTrue(badAndroid.issues.any { it.contains("not running") })
        assertTrue(badAndroid.issues.any { it.contains("Crash/ANR") })
        assertTrue(badAndroid.issues.any { it.contains("crash/ANR dialog") })

        val goodAndroid = UiVerificationEngine.evaluateAndroidLogsAndHierarchy(
            packageName = "com.example.demo",
            pidOutput = "4821",
            logcatOutput = "I/ActivityTaskManager: Displayed com.example.demo/.MainActivity",
            uiXml = "<hierarchy><node class=\"android.widget.FrameLayout\" /><node text=\"Home\" /></hierarchy>"
        )
        assertTrue(goodAndroid.passed)
    }
}
