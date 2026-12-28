package com.neuron.ai.ui.chat

import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.ui.markdown.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFeedChunkerTest {

    @Test
    fun `chunkMarkdownBlocks isolates heavy blocks and groups short prose`() {
        val blocks = listOf(
            MdBlock.Paragraph("Intro line 1"),
            MdBlock.Paragraph("Intro line 2"),
            MdBlock.CodeBlock("kotlin", "println(1)\nprintln(2)", "Main.kt"),
            MdBlock.Heading(2, "Next Section"),
            MdBlock.Paragraph("Section body"),
            MdBlock.LatexBlock("E = mc^2"),
            MdBlock.Paragraph("Tail note")
        )

        val chunks = ChatFeedChunker.chunkMarkdownBlocks(blocks)
        assertEquals(5, chunks.size)
        assertEquals("md_prose", chunks[0].contentType)
        assertEquals(2, chunks[0].blocks.size)

        assertEquals("md_code", chunks[1].contentType)
        assertEquals(1, chunks[1].blocks.size)

        assertEquals("md_prose", chunks[2].contentType)
        assertEquals(2, chunks[2].blocks.size)

        assertEquals("md_latex", chunks[3].contentType)
        assertEquals(1, chunks[3].blocks.size)

        assertEquals("md_prose", chunks[4].contentType)
        assertEquals(1, chunks[4].blocks.size)
    }

    @Test
    fun `buildItems emits virtualized assistant chunks with message boundary gap and shared studio files`() {
        val userMsg = Message(
            id = "m1",
            conversationId = "c1",
            role = Message.Role.USER,
            content = "Show me Kotlin code",
            createdAtEpochMs = 1_000L
        )
        val assistantMsg = Message(
            id = "m2",
            conversationId = "c1",
            role = Message.Role.ASSISTANT,
            content = "Here is code:\n\n```kotlin\nfun hi() = 1\n```\n\nDone.",
            createdAtEpochMs = 2_000L,
            metadata = MessageMetadata(
                agentSteps = listOf(
                    AgentStepRecord(
                        stepId = "s1",
                        type = AgentStepRecord.TYPE_COMMAND,
                        label = "Running command",
                        status = AgentStepRecord.STATUS_DONE
                    )
                )
            )
        )

        val items = ChatFeedChunker.buildItems(listOf(userMsg, assistantMsg))
        assertTrue(items[0] is ChatFeedChunker.UserMessageItem)
        assertFalse(items[0].topGapMessageBoundary)

        val work = items[1] as ChatFeedChunker.AssistantWorkHeaderItem
        assertTrue(work.topGapMessageBoundary)

        val mdChunks = items.filterIsInstance<ChatFeedChunker.AssistantMarkdownChunkItem>()
        assertEquals(3, mdChunks.size)
        mdChunks.forEach { chunk ->
            assertFalse(chunk.topGapMessageBoundary)
            assertEquals(1, chunk.studioFiles.size)
            assertEquals("file_1.kt", chunk.studioFiles[0].name)
        }
        assertEquals("md_code", mdChunks[1].contentType)

        assertTrue(items.last() is ChatFeedChunker.AssistantFooterItem)
        assertFalse(items.last().topGapMessageBoundary)
    }

    @Test
    fun `resolveLocalTtsHighlight accurately maps global occurrences across chunks`() {
        val p1 = MdBlock.Paragraph("Alpha beta alpha")
        val code = MdBlock.CodeBlock("txt", "alpha") // code is not TTS matched
        val p2 = MdBlock.Paragraph("Gamma alpha delta alpha")

        val firstHitInChunk2 = ChatFeedChunker.resolveLocalTtsHighlight(
            precedingTextBlocks = listOf(p1),
            chunkBlocks = listOf(p2),
            highlightWord = "alpha",
            globalOccurrence = 2
        )
        assertEquals("alpha" to 0, firstHitInChunk2)

        val secondHitInChunk2 = ChatFeedChunker.resolveLocalTtsHighlight(
            precedingTextBlocks = listOf(p1),
            chunkBlocks = listOf(p2),
            highlightWord = "alpha",
            globalOccurrence = 3
        )
        assertEquals("alpha" to 1, secondHitInChunk2)

        val hitOutsideChunk2 = ChatFeedChunker.resolveLocalTtsHighlight(
            precedingTextBlocks = listOf(p1),
            chunkBlocks = listOf(p2),
            highlightWord = "alpha",
            globalOccurrence = 1
        )
        assertNull(hitOutsideChunk2.first)
    }

    @Test
    fun `buildItems memoizes unchanged messages and invalidates when content or clearCache changes`() {
        ChatFeedChunker.clearCache()
        val user = Message(
            id = "u-cache-1",
            conversationId = "c1",
            role = Message.Role.USER,
            content = "Hello",
            createdAtEpochMs = 1L
        )
        val assistant = Message(
            id = "a-cache-1",
            conversationId = "c1",
            role = Message.Role.ASSISTANT,
            content = "First paragraph.\n\nSecond paragraph.",
            createdAtEpochMs = 2L
        )
        val firstRun = ChatFeedChunker.buildItems(listOf(user, assistant))
        val secondRun = ChatFeedChunker.buildItems(listOf(user, assistant))
        assertEquals(firstRun.size, secondRun.size)
        for (i in firstRun.indices) {
            assertEquals(firstRun[i].key, secondRun[i].key)
            assertTrue("Expected cached item instance reuse at index $i", firstRun[i] === secondRun[i])
        }

        val editedAssistant = assistant.copy(content = "Updated content only.")
        val updatedRun = ChatFeedChunker.buildItems(listOf(user, editedAssistant))
        assertTrue("Expected unchanged user item instance reused", updatedRun[0] === firstRun[0])
        assertTrue("Expected edited assistant chunk rebuilt", updatedRun[1] !== firstRun[1])

        ChatFeedChunker.clearCache()
        val freshRun = ChatFeedChunker.buildItems(listOf(user, assistant))
        assertTrue("Expected new instance after clearCache()", freshRun[0] !== firstRun[0])
    }
}
