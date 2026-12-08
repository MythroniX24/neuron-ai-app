package com.neuron.ai.ui.chat.diagram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MindMapLayoutTest {

    private fun sampleTree(): MindMapNode = MindMapNode(
        id = "root",
        label = "Neuron AI Agent",
        badge = "Core",
        children = listOf(
            MindMapNode(
                id = "c1",
                label = "Core Intelligence",
                children = listOf(
                    MindMapNode(id = "c1_1", label = "Personal Memory"),
                    MindMapNode(id = "c1_2", label = "Offline RAG"),
                    MindMapNode(id = "c1_3", label = "Autonomous Tools")
                )
            ),
            MindMapNode(
                id = "c2",
                label = "Device & Android",
                children = listOf(
                    MindMapNode(id = "c2_1", label = "Terminal & Linux"),
                    MindMapNode(id = "c2_2", label = "Notifications")
                )
            ),
            MindMapNode(
                id = "c3",
                label = "Rich UI",
                children = listOf(
                    MindMapNode(id = "c3_1", label = "A2UI Cards"),
                    MindMapNode(id = "c3_2", label = "Interactive Charts")
                )
            )
        )
    )

    @Test
    fun `dp aware horizontal layout avoids overlapping boxes on high density displays`() {
        val nodes = layoutMindMapDpAware(
            root = sampleTree(),
            collapsed = emptyMap(),
            mode = MindMapLayoutMode.HORIZONTAL,
            scale = 1f,
            densityPx = 3f
        )
        assertEquals(11, nodes.size)
        for (i in nodes.indices) {
            for (j in i + 1 until nodes.size) {
                val a = nodes[i]
                val b = nodes[j]
                val overlapsX = a.xPx < b.xPx + b.nodeWidthPx - 1f && a.xPx + a.nodeWidthPx - 1f > b.xPx
                val overlapsY = a.yPx < b.yPx + b.nodeHeightPx - 1f && a.yPx + a.nodeHeightPx - 1f > b.yPx
                assertFalse(
                    "Nodes ${a.node.label} and ${b.node.label} overlapped horizontally/vertically",
                    overlapsX && overlapsY
                )
            }
        }
    }

    @Test
    fun `vertical and radial modes position all nodes cleanly`() {
        val tree = sampleTree()
        val vert = layoutMindMapDpAware(tree, emptyMap(), MindMapLayoutMode.VERTICAL, 1f, 2.75f)
        val radial = layoutMindMapDpAware(tree, emptyMap(), MindMapLayoutMode.RADIAL, 1f, 2.75f)
        assertEquals(11, vert.size)
        assertEquals(11, radial.size)
        assertTrue(vert.all { it.nodeWidthPx > 300f })
        assertTrue(radial.any { it.xPx < radial.first().xPx || it.yPx < radial.first().yPx })
    }
}
