package com.neuron.ai.data.workspace

import com.neuron.ai.core.editor.CodeIdeIntelligence
import com.neuron.ai.core.editor.EditorLanguage
import com.neuron.ai.core.editor.EditorThemePreset
import com.neuron.ai.core.editor.ExplorerSortOrder
import com.neuron.ai.ui.workspace.CodeSyntaxHighlighter
import com.neuron.ai.ui.workspace.EditorColorSchemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CodeEditorAndFileOpsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `language detection supports all required formats`() {
        assertEquals(EditorLanguage.KOTLIN, EditorLanguage.fromFileName("MainActivity.kt"))
        assertEquals(EditorLanguage.KOTLIN, EditorLanguage.fromFileName("Script.kts"))
        assertEquals(EditorLanguage.GRADLE, EditorLanguage.fromFileName("build.gradle.kts"))
        assertEquals(EditorLanguage.GRADLE, EditorLanguage.fromFileName("settings.gradle"))
        assertEquals(EditorLanguage.JAVA, EditorLanguage.fromFileName("Main.java"))
        assertEquals(EditorLanguage.JAVASCRIPT, EditorLanguage.fromFileName("index.js"))
        assertEquals(EditorLanguage.TYPESCRIPT, EditorLanguage.fromFileName("app.tsx"))
        assertEquals(EditorLanguage.PYTHON, EditorLanguage.fromFileName("train.py"))
        assertEquals(EditorLanguage.HTML, EditorLanguage.fromFileName("index.html"))
        assertEquals(EditorLanguage.CSS, EditorLanguage.fromFileName("styles.css"))
        assertEquals(EditorLanguage.JSON, EditorLanguage.fromFileName("package.json"))
        assertEquals(EditorLanguage.XML, EditorLanguage.fromFileName("AndroidManifest.xml"))
        assertEquals(EditorLanguage.MARKDOWN, EditorLanguage.fromFileName("README.md"))
        assertEquals(EditorLanguage.YAML, EditorLanguage.fromFileName("workflow.yml"))
        assertEquals(EditorLanguage.TEXT, EditorLanguage.fromFileName("notes.txt"))
    }

    @Test
    fun `tree builder supports nested folders expand collapse and search`() {
        val root = tempFolder.newFolder("MyProject")
        val src = WorkspaceFileOperations.createNewFolder(root, "src").getOrThrow()
        val mainFile = WorkspaceFileOperations.createNewFile(src, "Main.kt").getOrThrow()
        WorkspaceFileOperations.createNewFile(root, "README.md").getOrThrow()

        val collapsed = WorkspaceFileOperations.buildFileTree(root, emptySet())
        assertEquals(1, collapsed.size)
        assertFalse(collapsed.first().isExpanded)

        val rootExpanded = WorkspaceFileOperations.buildFileTree(root, setOf(root.absolutePath))
        assertEquals(3, rootExpanded.size) // MyProject, src, README.md
        assertEquals("src", rootExpanded[1].name)

        val bothExpanded = WorkspaceFileOperations.buildFileTree(root, setOf(root.absolutePath, src.absolutePath))
        assertEquals(4, bothExpanded.size)
        assertTrue(bothExpanded.any { it.path == mainFile.absolutePath && it.depth == 2 })

        val searchHits = WorkspaceFileOperations.buildFileTree(root, emptySet(), searchQuery = "Main")
        assertEquals(1, searchHits.size)
        assertEquals("Main.kt", searchHits.first().name)
    }

    @Test
    fun `file operations rename duplicate copy move delete inspect and write read`() {
        val root = tempFolder.newFolder("Project")
        val folderA = WorkspaceFileOperations.createNewFolder(root, "dirA").getOrThrow()
        val folderB = WorkspaceFileOperations.createNewFolder(root, "dirB").getOrThrow()
        val file = WorkspaceFileOperations.createNewFile(folderA, "App.kt").getOrThrow()

        WorkspaceFileOperations.writeFileText(file, "class App {\n    val x = 1\n}").getOrThrow()
        assertEquals("class App {\n    val x = 1\n}", WorkspaceFileOperations.readFileText(file).getOrThrow())

        val duplicate = WorkspaceFileOperations.duplicateEntry(file).getOrThrow()
        assertTrue(duplicate.exists())
        assertTrue(duplicate.name.contains("copy"))

        val copied = WorkspaceFileOperations.copyEntry(file, folderB).getOrThrow()
        assertTrue(copied.exists())
        assertEquals(folderB.absolutePath, copied.parentFile?.absolutePath)

        val renamed = WorkspaceFileOperations.renameEntry(copied, "AppRenamed.kt").getOrThrow()
        assertEquals("AppRenamed.kt", renamed.name)
        assertFalse(copied.exists())

        val moved = WorkspaceFileOperations.moveEntry(duplicate, folderB).getOrThrow()
        assertEquals(folderB.absolutePath, moved.parentFile?.absolutePath)
        assertFalse(duplicate.exists())

        // Self-containment guard must fail cleanly
        val selfMove = WorkspaceFileOperations.moveEntry(root, folderA)
        assertTrue(selfMove.isFailure)

        val info = WorkspaceFileOperations.inspectInfo(renamed)
        assertEquals("Kotlin", info.languageLabel)
        assertTrue(info.sizeBytes > 0)

        WorkspaceFileOperations.deleteEntry(moved).getOrThrow()
        assertFalse(moved.exists())
    }

    @Test
    fun `readFileText rejects binary files safely`() {
        val root = tempFolder.newFolder("BinaryCheck")
        val bin = File(root, "image.png")
        bin.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01))
        val res = WorkspaceFileOperations.readFileText(bin)
        assertTrue(res.isFailure)
    }

    @Test
    fun `syntax highlighter applies span styles for keywords strings and find highlights`() {
        val palette = EditorColorSchemes.forPreset(EditorThemePreset.LIGHT_DEFAULT)
        val kotlinCode = "package com.neuron.ai\nclass Demo { val msg = \"hello\" }"
        val annotated = CodeSyntaxHighlighter.highlight(
            text = kotlinCode,
            language = EditorLanguage.KOTLIN,
            enabled = true,
            palette = palette,
            findQuery = "Demo"
        )
        assertTrue(annotated.spanStyles.isNotEmpty())
        assertTrue(annotated.spanStyles.any { it.item.color == palette.keyword })
        assertTrue(annotated.spanStyles.any { it.item.color == palette.string })
        assertTrue(annotated.spanStyles.any { it.item.background == palette.findHighlightBg })

        val disabled = CodeSyntaxHighlighter.highlight(
            text = kotlinCode,
            language = EditorLanguage.KOTLIN,
            enabled = false,
            palette = palette
        )
        assertTrue(disabled.spanStyles.isEmpty())

        val cachedSecond = CodeSyntaxHighlighter.highlight(
            text = kotlinCode,
            language = EditorLanguage.KOTLIN,
            enabled = true,
            palette = palette,
            findQuery = "Demo"
        )
        assertTrue("Identical highlight call should reuse cached AnnotatedString", annotated === cachedSecond)

        val huge = ("val x = 123\n").repeat(14_000) + "// FINDME_MARKER"
        val hugeHighlighted = CodeSyntaxHighlighter.highlight(
            text = huge,
            language = EditorLanguage.KOTLIN,
            enabled = true,
            palette = palette,
            findQuery = "FINDME_MARKER"
        )
        assertTrue(hugeHighlighted.spanStyles.any { it.item.background == palette.findHighlightBg })
        assertTrue(hugeHighlighted.spanStyles.none { it.item.color == palette.keyword })
    }

    @Test
    fun `ide intelligence extracts symbols checks brackets formats and edits lines`() {
        val sample = "class Alpha {\nfun run() {\nval msg = \"}\"\n}\n"
        val symbols = CodeIdeIntelligence.extractSymbols(sample, EditorLanguage.KOTLIN)
        assertEquals(2, symbols.size)
        assertEquals("Alpha", symbols[0].name)
        assertEquals("run", symbols[1].name)

        // Missing closing '}' for class Alpha -> must flag unclosed brace on line 1
        val diags = CodeIdeIntelligence.analyzeDiagnostics(sample, EditorLanguage.KOTLIN)
        assertEquals(1, diags.size)
        assertEquals(1, diags[0].lineNumber)

        val (commented, _) = CodeIdeIntelligence.toggleLineComment("val a = 1", 0, 0, EditorLanguage.KOTLIN)
        assertEquals("// val a = 1", commented)
        val (uncommented, _) = CodeIdeIntelligence.toggleLineComment(commented, 0, 0, EditorLanguage.KOTLIN)
        assertEquals("val a = 1", uncommented)

        val (duped, _) = CodeIdeIntelligence.duplicateLine("line1\nline2", 1)
        assertEquals("line1\nline1\nline2", duped)

        val jsonFormatted = CodeIdeIntelligence.formatCode("{\"a\":1,\"b\":2}", EditorLanguage.JSON, 2)
        assertTrue(jsonFormatted.contains("\n"))
    }

    @Test
    fun `copyEntry into same directory produces copy name and sort filter works`() {
        val root = tempFolder.newFolder("SameDirCopy")
        val f = WorkspaceFileOperations.createNewFile(root, "App.kt", "fun main() {}").getOrThrow()
        WorkspaceFileOperations.createNewFile(root, ".env", "SECRET=1").getOrThrow()

        val pastedSameDir = WorkspaceFileOperations.copyEntry(f, root).getOrThrow()
        assertTrue(pastedSameDir.name.contains("copy"))

        val visibleWithHidden = WorkspaceFileOperations.buildFileTree(
            root = root,
            expandedPaths = setOf(root.absolutePath),
            sortOrder = ExplorerSortOrder.NAME,
            showHiddenFiles = true
        )
        assertTrue(visibleWithHidden.any { it.name == ".env" })

        val hiddenFiltered = WorkspaceFileOperations.buildFileTree(
            root = root,
            expandedPaths = setOf(root.absolutePath),
            sortOrder = ExplorerSortOrder.NAME,
            showHiddenFiles = false
        )
        assertFalse(hiddenFiltered.any { it.name == ".env" })
    }
}
