package com.neuron.ai.ui.chat.diagram

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.roundToInt

private data class PositionedMindNode(
    val node: MindMapNode,
    val depth: Int,
    val xPx: Float,
    val yPx: Float,
    val parentX: Float?,
    val parentY: Float?
)

private val MINDMAP_DEPTH_COLORS = listOf(
    Color(0xFF3B82F6),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFF8B5CF6),
    Color(0xFFEC4899)
)

@Composable
fun InteractiveMindMapCard(
    rawJson: String,
    modifier: Modifier = Modifier
) {
    val spec = remember(rawJson) { ChartAndMindMapParser.parseMindMap(rawJson) }
    if (spec == null) {
        Text(
            text = rawJson,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val collapsedIds = remember(spec) { mutableStateMapOf<String, Boolean>() }
    var selectedNode by remember(spec) { mutableStateOf<MindMapNode?>(null) }
    var panX by remember(spec) { mutableFloatStateOf(30f) }
    var panY by remember(spec) { mutableFloatStateOf(40f) }
    var scale by remember(spec) { mutableFloatStateOf(1f) }

    val positioned = remember(spec, collapsedIds.toMap(), scale) {
        layoutMindMap(spec.root, collapsedIds, scale)
    }

    Surface(
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccountTree,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = spec.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row {
                    IconButton(
                        onClick = { scale = (scale + 0.15f).coerceAtMost(1.8f) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "Zoom in", modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = { scale = (scale - 0.15f).coerceAtLeast(0.55f) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Outlined.Remove, contentDescription = "Zoom out", modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = {
                            panX = 30f
                            panY = 40f
                            scale = 1f
                            collapsedIds.clear()
                            selectedNode = null
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Reset mind map", modifier = Modifier.size(16.dp))
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(290.dp)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                    .clipToBounds()
                    .pointerInput(spec) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            panX += drag.x
                            panY += drag.y
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    positioned.forEach { pNode ->
                        val px = pNode.parentX
                        val py = pNode.parentY
                        if (px != null && py != null) {
                            val x1 = px + panX + 95f * scale
                            val y1 = py + panY + 28f * scale
                            val x2 = pNode.xPx + panX
                            val y2 = pNode.yPx + panY + 28f * scale
                            val midX = (x1 + x2) / 2f
                            val path = Path().apply {
                                moveTo(x1, y1)
                                cubicTo(midX, y1, midX, y2, x2, y2)
                            }
                            val lineColor = MINDMAP_DEPTH_COLORS[pNode.depth % MINDMAP_DEPTH_COLORS.size]
                            drawPath(
                                path = path,
                                color = lineColor.copy(alpha = 0.65f),
                                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }
                }

                positioned.forEach { pNode ->
                    val tint = MINDMAP_DEPTH_COLORS[pNode.depth % MINDMAP_DEPTH_COLORS.size]
                    val isCollapsed = collapsedIds[pNode.node.id] == true
                    val hasChildren = pNode.node.children.isNotEmpty()
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selectedNode?.id == pNode.node.id) {
                            tint.copy(alpha = 0.24f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(1.2.dp, tint.copy(alpha = 0.7f)),
                        shadowElevation = 2.dp,
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (pNode.xPx + panX).roundToInt(),
                                    (pNode.yPx + panY).roundToInt()
                                )
                            }
                            .widthIn(max = (165 * scale).dp)
                            .clickable {
                                selectedNode = pNode.node
                                if (hasChildren) {
                                    collapsedIds[pNode.node.id] = !isCollapsed
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = pNode.node.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (pNode.depth == 0) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = (12f * scale).coerceIn(9f, 15f).sp
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (hasChildren) {
                                Text(
                                    text = if (isCollapsed) "+${pNode.node.children.size}" else "−",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = tint
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = selectedNode != null) {
                val active = selectedNode
                if (active != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f))
                            .padding(horizontal = Spacing.md, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = active.label,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                        if (!active.note.isNullOrBlank()) {
                            Text(
                                text = active.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (active.children.isNotEmpty()) {
                            Text(
                                text = "${active.children.size} branch(es) — tap node to toggle expand/collapse",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun layoutMindMap(
    root: MindMapNode,
    collapsed: Map<String, Boolean>,
    scale: Float
): List<PositionedMindNode> {
    val result = mutableListOf<PositionedMindNode>()
    var leafRow = 0

    fun dfs(node: MindMapNode, depth: Int, parentX: Float?, parentY: Float?): Float {
        val visibleChildren = if (collapsed[node.id] == true) emptyList() else node.children
        val x = depth * 250f * scale
        val y: Float
        if (visibleChildren.isEmpty()) {
            y = leafRow * 92f * scale
            leafRow++
            result += PositionedMindNode(node, depth, x, y, parentX, parentY)
        } else {
            val childYs = visibleChildren.map { child -> dfs(child, depth + 1, x, null) }
            y = (childYs.first() + childYs.last()) / 2f
            result += PositionedMindNode(node, depth, x, y, parentX, parentY)
            // Update parentY on direct children
            for (i in result.indices) {
                val item = result[i]
                if (item.node in visibleChildren) {
                    result[i] = item.copy(parentY = y)
                }
            }
        }
        return y
    }

    dfs(root, 0, null, null)
    return result
}
