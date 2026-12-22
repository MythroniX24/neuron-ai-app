package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.diagnostics.CodingEngineTelemetry
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class CodingCoreEngineTest {

    private fun dispatchers() = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Default
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private fun newContext(): Pair<File, WorkspaceContext> {
        val dir = File(System.getProperty("java.io.tmpdir"), "neuron-coding-core-" + System.nanoTime())
            .apply { mkdirs() }
        val ws = WorkspaceContext(
            Workspace(
                id = "ws-core",
                name = "core",
                rootPath = dir.canonicalPath,
                createdAtEpochMs = 0L,
                lastOpenedAtEpochMs = 0L
            ),
            dispatchers()
        )
        return dir to ws
    }

    private class TrackingEnv(
        private val ws: WorkspaceContext
    ) : WorkspaceToolEnv {
        private val seen = ConcurrentHashMap.newKeySet<String>()
        override suspend fun activeWorkspace(): WorkspaceContext = ws
        override suspend fun terminalEnabled(): Boolean = false
        override suspend fun terminalSessionKey(): String = "test-core"
        override fun recordFileRead(path: String) {
            seen += path.trim()
        }
        override fun wasFileRead(path: String): Boolean = path.trim() in seen
    }

    @Test
    fun `CodeEditEngine applies unicode, trimEnd, and flexible indent tiers with auto re-indent`() {
        val unicodeSrc = "val msg = \u201Chello\u201D\n"
        val unicodeRes = CodeEditEngine.applySingle(
            unicodeSrc,
            CodeEditEngine.TextEditSpec(oldText = "val msg = \"hello\"", newText = "val msg = \"world\"")
        )
        assertTrue(unicodeRes is CodeEditEngine.EditOutcome.Success)
        assertEquals(CodeEditEngine.MatchTier.UNICODE_NORMALIZED, (unicodeRes as CodeEditEngine.EditOutcome.Success).tier)
        assertEquals("val msg = \"world\"\n", unicodeRes.updatedContent)

        val trailingSrc = "fun a() {   \n    val x = 1\t\n}\n"
        val trimRes = CodeEditEngine.applySingle(
            trailingSrc,
            CodeEditEngine.TextEditSpec(oldText = "fun a() {\n    val x = 1\n}", newText = "fun a() {\n    val x = 2\n}")
        )
        assertTrue(trimRes is CodeEditEngine.EditOutcome.Success)
        assertEquals(CodeEditEngine.MatchTier.TRIM_END, (trimRes as CodeEditEngine.EditOutcome.Success).tier)
        assertTrue(trimRes.updatedContent.contains("val x = 2"))

        val deepIndentSrc = "class Box {\n    fun render() {\n        draw()\n    }\n}\n"
        val flexRes = CodeEditEngine.applySingle(
            deepIndentSrc,
            CodeEditEngine.TextEditSpec(
                oldText = "  fun render() {\n      draw()\n  }",
                newText = "  fun render() {\n      clear()\n      draw()\n  }"
            )
        )
        assertTrue(flexRes is CodeEditEngine.EditOutcome.Success)
        assertEquals(CodeEditEngine.MatchTier.FLEXIBLE_INDENT, (flexRes as CodeEditEngine.EditOutcome.Success).tier)
        assertTrue(
            flexRes.updatedContent.contains(
                "    fun render() {\n        clear()\n        draw()\n    }"
            )
        )
    }

    @Test
    fun `CodeEditEngine strips accidental line number prefixes and preserves CRLF`() {
        val src = "fun first() = 1\r\nfun second() = 2\r\n"
        val res = CodeEditEngine.applySingle(
            src,
            CodeEditEngine.TextEditSpec(
                oldText = "1: fun first() = 1\n2: fun second() = 2",
                newText = "1: fun first() = 10\n2: fun second() = 20"
            )
        )
        assertTrue(res is CodeEditEngine.EditOutcome.Success)
        assertEquals("fun first() = 10\r\nfun second() = 20\r\n", (res as CodeEditEngine.EditOutcome.Success).updatedContent)
    }

    @Test
    fun `CodeEditEngine supports line range replace, insertLine, replaceAll, batch and missHint`() {
        val src = "line1\nfoo\nfoo\nline4\n"
        val allRes = CodeEditEngine.applySingle(
            src,
            CodeEditEngine.TextEditSpec(oldText = "foo", newText = "bar", replaceAll = true)
        )
        assertTrue(allRes is CodeEditEngine.EditOutcome.Success)
        assertEquals(2, (allRes as CodeEditEngine.EditOutcome.Success).replacements)
        assertEquals("line1\nbar\nbar\nline4\n", allRes.updatedContent)

        val rangeRes = CodeEditEngine.applySingle(
            allRes.updatedContent,
            CodeEditEngine.TextEditSpec(startLine = 2, endLine = 3, newText = "middle")
        )
        assertEquals("line1\nmiddle\nline4\n", (rangeRes as CodeEditEngine.EditOutcome.Success).updatedContent)

        val insertRes = CodeEditEngine.applySingle(
            rangeRes.updatedContent,
            CodeEditEngine.TextEditSpec(insertLine = 2, newText = "inserted")
        )
        assertEquals("line1\ninserted\nmiddle\nline4\n", (insertRes as CodeEditEngine.EditOutcome.Success).updatedContent)

        val miss = CodeEditEngine.applySingle(
            "fun calculateTotal(price: Int) = price * 2\n",
            CodeEditEngine.TextEditSpec(oldText = "fun calculateTotal(cost: Int) = cost * 2", newText = "fun calculateTotal(price: Int) = price * 3")
        )
        assertTrue(miss is CodeEditEngine.EditOutcome.Failure)
        assertTrue((miss as CodeEditEngine.EditOutcome.Failure).emittedMissHint)
        assertTrue(miss.message.contains("Closest match") || miss.message.contains("calculateTotal"))
    }

    @Test
    fun `MultiFilePatchEngine applies OpenCode multi-file patch and rolls back atomically on failure`() = runTest {
        val (dir, ws) = newContext()
        try {
            val env = TrackingEnv(ws)
            ws.writeText("src/A.kt", "package p\nfun alpha() = 1\n")
            ws.writeText("src/Old.kt", "package p\nfun beta() = 2\n")
            ws.writeText("src/Drop.kt", "obsolete")

            // Atomic failure check: 1st op valid, 2nd op missing hunk -> src/A.kt must stay unchanged
            val badPatch = """
                *** Begin Patch
                *** Update File: src/A.kt
                @@
                -fun alpha() = 1
                +fun alpha() = 99
                *** Update File: src/Old.kt
                @@
                -fun nonExistent() = 999
                +fun beta() = 200
                *** End Patch
            """.trimIndent()
            val badArgs = """{"patchText":${kotlinx.serialization.json.JsonPrimitive(badPatch)}}"""
            val badRes = CodingTools.ApplyPatch(env).execute(badArgs)
            assertTrue(badRes is ToolResult.Failure)
            assertEquals("package p\nfun alpha() = 1\n", ws.readText("src/A.kt"))

            // Valid multi-file patch: Add + Update+Move + Delete
            val goodPatch = """
                *** Begin Patch
                *** Add File: src/New.kt
                +package p
                +fun gamma() = 3
                *** Update File: src/A.kt
                @@
                -fun alpha() = 1
                +fun alpha() = 10
                *** Update File: src/Old.kt
                *** Move to: src/Renamed.kt
                @@
                -fun beta() = 2
                +fun beta() = 20
                *** Delete File: src/Drop.kt
                *** End Patch
            """.trimIndent()
            val goodArgs = """{"patchText":${kotlinx.serialization.json.JsonPrimitive(goodPatch)}}"""
            val goodRes = CodingTools.ApplyPatch(env).execute(goodArgs)
            assertTrue(goodRes is ToolResult.Success)
            assertEquals("package p\nfun gamma() = 3", ws.readText("src/New.kt"))
            assertEquals("package p\nfun alpha() = 10\n", ws.readText("src/A.kt"))
            assertEquals("package p\nfun beta() = 20\n", ws.readText("src/Renamed.kt"))
            assertEquals(null, ws.readText("src/Old.kt"))
            assertEquals(null, ws.readText("src/Drop.kt"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `code.glob, code.grep, code.outline, code.read and blind-overwrite guard work together`() = runTest {
        CodingEngineTelemetry.resetForTest()
        val (dir, ws) = newContext()
        try {
            val env = TrackingEnv(ws)
            File(dir, ".git").apply { mkdirs(); File(this, "HEAD").writeText("ref: refs/heads/main\nNeedle\n") }
            File(dir, "build").apply { mkdirs(); File(this, "Generated.kt").writeText("class NeedleGenerated\n") }
            File(dir, "node_modules/pkg").apply { mkdirs(); File(this, "index.js").writeText("const Needle = 1;\n") }
            val bigKotlin = buildString {
                appendLine("package demo")
                appendLine("class Engine {")
                appendLine("    fun Needle() = 77")
                for (i in 1..65) appendLine("    fun helper$i() = $i")
                appendLine("}")
            }
            ws.writeText("src/Engine.kt", bigKotlin)

            val globRes = CodingTools.GlobFiles(env).execute("""{"pattern":"**/*.kt"}""")
            assertTrue(globRes is ToolResult.Success)
            val globOut = (globRes as ToolResult.Success).output
            assertTrue(globOut.contains("src/Engine.kt"))
            assertFalse(globOut.contains("build/Generated.kt"))

            val grepRes = CodingTools.GrepCode(env).execute("""{"pattern":"Needle"}""")
            assertTrue(grepRes is ToolResult.Success)
            val grepOut = (grepRes as ToolResult.Success).output
            assertTrue(grepOut.contains("src/Engine.kt:"))
            assertTrue(grepOut.contains("L3: "))
            assertFalse(grepOut.contains(".git"))
            assertFalse(grepOut.contains("node_modules"))

            val outlineRes = CodingTools.OutlineCode(env).execute("""{"path":"src/Engine.kt"}""")
            assertTrue(outlineRes is ToolResult.Success)
            assertTrue((outlineRes as ToolResult.Success).output.contains("L2 [class]: class Engine"))

            // Blind WriteFile before reading existing 70-line file must fail cleanly
            val blocked = WorkspaceTools.WriteFile(env).execute("""{"path":"src/Engine.kt","content":"// wiped"}""")
            assertTrue(blocked is ToolResult.Failure)
            assertTrue((blocked as ToolResult.Failure).message.contains("blind overwrite", ignoreCase = true))

            // ReadCode tracks read and returns numbered lines
            val read = CodingTools.ReadCode(env).execute("""{"path":"src/Engine.kt","offset":1,"limit":5}""")
            assertTrue(read is ToolResult.Success)
            assertTrue((read as ToolResult.Success).output.contains("3:     fun Needle() = 77"))

            // After reading, surgical EditCode and intentional WriteFile succeed cleanly
            val edited = CodingTools.EditCode(env).execute(
                """{"path":"src/Engine.kt","oldText":"fun Needle() = 77","newText":"fun Needle() = 88"}"""
            )
            assertTrue(edited is ToolResult.Success)
            assertTrue(ws.readText("src/Engine.kt")?.contains("fun Needle() = 88") == true)
        } finally {
            dir.deleteRecursively()
        }
    }
}
