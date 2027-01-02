package com.neuron.ai.data.diagnostics

import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.tool.CodingTools
import com.neuron.ai.data.tool.WorkspaceToolEnv
import com.neuron.ai.data.tool.WorkspaceTools
import com.neuron.ai.data.workspace.RepoMapIndexer
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase2EditAndRepoMapTest {

    private fun dispatchers() = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private fun tempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "$prefix-${System.nanoTime()}").apply { mkdirs() }

    private fun newWorkspace(root: File): WorkspaceContext = WorkspaceContext(
        Workspace("ws-p2", "p2", root.canonicalPath, 0L, 0L),
        dispatchers()
    )

    // ---- WS3: Pre-Save Syntax Guard & Post-Edit Auto-Formatter ----

    @Test
    fun `ws3 pre-save syntax guard rejects malformed JSON, XML, and runtime syntax errors without corrupting disk`() = runTest {
        val wsRoot = tempDir("neuron-ws3-guard")
        File(wsRoot, "config.json").writeText("""{"name": "neuron", "v": 2}""")
        File(wsRoot, "layout.xml").writeText("<root><item>ok</item></root>")
        File(wsRoot, "app.py").writeText("def ok():\n    return 1\n")

        val ws = newWorkspace(wsRoot)
        var stagedCheckedFile: File? = null
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = ws
            override suspend fun terminalEnabled() = false
            override suspend fun terminalSessionKey() = "conv-p2"
            override fun wasFileRead(path: String) = true
            override suspend fun runRuntimeSyntaxCheck(hostFile: File, workingDir: File?): String? {
                stagedCheckedFile = hostFile
                val txt = hostFile.readText()
                return if (txt.contains("x = 1 2")) {
                    "SyntaxError: invalid syntax (staged_file, line 2)"
                } else null
            }
        }

        // 1. JSON error aborted cleanly before touching config.json
        val badJson = CodingTools.EditCode(env).execute(
            """{"path":"config.json","oldText":"\"v\": 2","newText":"\"v\": "}"""
        )
        assertTrue("Broken JSON should be rejected pre-save", badJson is ToolResult.Failure)
        assertEquals("""{"name": "neuron", "v": 2}""", File(wsRoot, "config.json").readText())

        // 2. XML error aborted cleanly before touching layout.xml
        val badXml = CodingTools.EditCode(env).execute(
            """{"path":"layout.xml","oldText":"</item>","newText":"</wrong_tag>"}"""
        )
        assertTrue("Broken XML should be rejected pre-save", badXml is ToolResult.Failure)
        assertEquals("<root><item>ok</item></root>", File(wsRoot, "layout.xml").readText())

        // 3. Runtime syntax check runs on staged copy, NEVER on app.py directly, and keeps app.py clean
        val badPy = CodingTools.EditCode(env).execute(
            """{"path":"app.py","oldText":"def ok():\n    return 1","newText":"def broken():\n    x = 1 2"}"""
        )
        assertTrue("Runtime compiler syntax failure should reject before saving", badPy is ToolResult.Failure)
        assertEquals("def ok():\n    return 1\n", File(wsRoot, "app.py").readText())
        assertTrue(stagedCheckedFile?.path?.contains(".neuron") == true)
    }

    @Test
    fun `ws3 multi-file patch is atomic against syntax errors across any file in batch`() = runTest {
        val wsRoot = tempDir("neuron-ws3-multifile")
        File(wsRoot, "a.json").writeText("""{"a": 1}""")
        File(wsRoot, "b.json").writeText("""{"b": 2}""")
        val ws = newWorkspace(wsRoot)
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = ws
            override suspend fun terminalEnabled() = false
            override suspend fun terminalSessionKey() = "conv-mf"
            override fun wasFileRead(path: String) = true
        }

        val patch = """
            *** Begin Patch
            *** Update File: a.json
            @@
            -{"a": 1}
            +{"a": 99}
            *** Update File: b.json
            @@
            -{"b": 2}
            +{"b": 
            *** End Patch
        """.trimIndent()

        val res = CodingTools.ApplyPatch(env).execute("""{"patchText":${org.json.JSONObject.quote(patch)}}""")
        assertTrue(res is ToolResult.Failure)
        // Crucial: a.json MUST remain untouched too because b.json failed pre-save validation!
        assertEquals("""{"a": 1}""", File(wsRoot, "a.json").readText())
        assertEquals("""{"b": 2}""", File(wsRoot, "b.json").readText())
    }

    @Test
    fun `ws3 post-edit formatter applies editorconfig rules and falls back cleanly when binary absent`() = runTest {
        val wsRoot = tempDir("neuron-ws3-fmt")
        File(wsRoot, ".editorconfig").writeText(
            """
            root = true
            [*]
            trim_trailing_whitespace = true
            insert_final_newline = true
            """.trimIndent()
        )
        val ws = newWorkspace(wsRoot)
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = ws
            override suspend fun terminalEnabled() = false
            override suspend fun terminalSessionKey() = "conv-fmt"
            override fun wasFileRead(path: String) = true
        }

        val writeRes = WorkspaceTools.WriteFile(env).execute(
            """{"path":"hello.kt","content":"fun hi() = 1   \nfun two() = 2   "}"""
        )
        assertTrue(writeRes is ToolResult.Success)
        assertEquals("fun hi() = 1\nfun two() = 2\n", File(wsRoot, "hello.kt").readText())
    }

    // ---- WS6: Persistent Incremental Repo Map & code.repo_map ----

    @Test
    fun `ws6 repo map indexes project structure, symbols, imports, and refreshes incrementally on edit`() = runTest {
        val wsRoot = tempDir("neuron-ws6-repomap")
        File(wsRoot, ".git/info").mkdirs()
        File(wsRoot, "gradlew").writeText("#!/bin/sh\n")
        File(wsRoot, "app/src").mkdirs()
        File(wsRoot, "app/src/MainActivity.kt").writeText(
            """
            import com.example.EngineCore
            class MainActivity {
                fun onCreate() = EngineCore().start()
            }
            """.trimIndent()
        )
        File(wsRoot, "app/src/EngineCore.kt").writeText(
            """
            class EngineCore {
                fun start() = "running"
            }
            """.trimIndent()
        )

        val ws = newWorkspace(wsRoot)
        val env = object : WorkspaceToolEnv {
            override suspend fun activeWorkspace() = ws
            override suspend fun terminalEnabled() = false
            override suspend fun terminalSessionKey() = "conv-rm"
            override fun wasFileRead(path: String) = true
        }

        val res = CodingTools.RepoMap(env).execute("""{"maxTokens":800}""") as ToolResult.Success
        assertTrue(res.output.contains("gradle-kotlin-android"))
        assertTrue(res.output.contains("MainActivity.kt"))
        assertTrue(res.output.contains("EngineCore"))
        assertTrue(File(wsRoot, ".neuron/repo_map.json").exists())
        assertTrue(File(wsRoot, ".git/info/exclude").readText().contains(".neuron/"))

        // Edit EngineCore.kt to add a new symbol and verify incremental notification updates index immediately
        assertTrue(
            CodingTools.EditCode(env).execute(
                """{"path":"app/src/EngineCore.kt","oldText":"fun start() = \"running\"","newText":"fun start() = \"running\"\n    fun shutdownEngine() = Unit"}"""
            ) is ToolResult.Success
        )

        val updatedIndex = RepoMapIndexer.refreshIfNeeded(ws)
        val entry = updatedIndex.files["app/src/EngineCore.kt"]
        assertTrue(entry != null && entry.symbols.any { it.contains("shutdownEngine") })
        assertFalse(RepoMapIndexer.renderCompactSummary(updatedIndex).contains("repo_map.json"))
    }
}
