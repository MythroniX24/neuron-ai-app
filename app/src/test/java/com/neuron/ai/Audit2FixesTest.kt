package com.neuron.ai

import com.neuron.ai.context.compression.ToolResultProcessor
import com.neuron.ai.context.model.ToolNameNormalizer
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.doc.DocumentFormat
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.tool.DocumentStudioTools
import com.neuron.ai.data.workspace.WorkspaceContext
import com.neuron.ai.ui.chat.ChatFeedChunker
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Audit2FixesTest {

    @Test
    fun `ToolNameNormalizer maps Historical_Message_Retrieval, Presenting_file, and presented_3d_card`() {
        assertEquals("search_messages", ToolNameNormalizer.normalize("Historical_Message_Retrieval"))
        assertEquals("search_messages", ToolNameNormalizer.normalize("historical message retrieval"))
        assertEquals("ui.present", ToolNameNormalizer.normalize("Presenting_file"))
        assertEquals("studio3d.present", ToolNameNormalizer.normalize("presented_3d_card"))
    }

    @Test
    fun `ToolResultProcessor strips trailing Call studio3d boilerplate footers`() {
        val raw = "Built 3D scene 'rocket' internally.\n\nCall `studio3d.inspect(stage='render')` and call `studio3d.present` when finalized."
        val cleaned = ToolResultProcessor.stripBoilerplateFooters(raw)
        assertEquals("Built 3D scene 'rocket' internally.", cleaned)
    }

    @Test
    fun `DocumentStudioTools preserves leading underscores and parses headers and rows aliases`() {
        assertEquals("_audit_report", DocumentStudioTools.sanitizeFileStem("_audit_report.csv"))
        assertEquals("nested_name", DocumentStudioTools.sanitizeFileStem("...---nested_name.pdf"))

        val spec = DocumentStudioTools.parseSpec(
            """
            {
              "format": "csv",
              "title": "Sales",
              "sections": [
                {
                  "heading": "Q1",
                  "headers": ["Region", "Units"],
                  "rows": [["North", "42"], ["South", "19"]]
                }
              ]
            }
            """.trimIndent()
        )
        assertNotNull(spec)
        assertEquals(DocumentFormat.CSV, spec!!.format)
        assertEquals(listOf("Region", "Units"), spec.sections.single().tableHeaders)
        assertEquals(2, spec.sections.single().tableRows.size)
    }

    @Test
    fun `WorkspaceContext glob matches nested files reliably with depth bounds`() = runTest {
        val root = Files.createTempDirectory("ws_glob_audit").toFile()
        try {
            File(root, "src/Main.kt").apply { parentFile!!.mkdirs(); writeText("fun main() {}") }
            File(root, "docs/_summary.md").apply { parentFile!!.mkdirs(); writeText("# Hi") }
            val ws = Workspace(
                id = "w1",
                name = "Test",
                rootPath = root.absolutePath,
                createdAtEpochMs = 1L,
                lastOpenedAtEpochMs = 1L
            )
            val ctx = WorkspaceContext(ws, TestDispatchers)
            val ktFiles = ctx.glob("**/*.kt").matches.map { it.relativePath }
            assertEquals(listOf("src/Main.kt"), ktFiles)
            val mdFiles = ctx.glob("*.md").matches.map { it.relativePath }
            assertEquals(listOf("docs/_summary.md"), mdFiles)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `ChatFeedChunker precomputes isFirstItemOfMessage cleanly for O(1) LazyColumn rendering`() {
        ChatFeedChunker.clearCache()
        val m1 = Message(
            id = "m-first-1",
            conversationId = "c1",
            role = Message.Role.ASSISTANT,
            content = "Paragraph one.\n\n```kotlin\nval x = 1\n```\n\nParagraph two.",
            createdAtEpochMs = 100L,
            metadata = MessageMetadata(
                agentSteps = listOf(
                    AgentStepRecord(
                        stepId = "s1",
                        type = AgentStepRecord.TYPE_COMMAND,
                        label = "Running",
                        status = AgentStepRecord.STATUS_DONE
                    )
                )
            )
        )
        val items = ChatFeedChunker.buildItems(listOf(m1))
        val firsts = items.filter { it.isFirstItemOfMessage }
        assertEquals(1, firsts.size)
        assertTrue(items.first().isFirstItemOfMessage)
        assertFalse(items.last().isFirstItemOfMessage)
    }
}
