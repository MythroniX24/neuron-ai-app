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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class PositionedMindNode(
    val node: MindMapNode,
    val depth: Int,
    val xPx: Float,
    val yPx: Float,
    val parentX: Float?,
    val parentY: Float?,
    val nodeWidthPx: Float,
    val nodeHeightPx: Float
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

    var fullscreen by remember(spec) { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier.fillMaxWidth()
    ) {
        MindMapCanvasBody(
            spec = spec,
            canvasHeight = 320.dp,
            isFullscreen = false,
            onToggleFullscreen = { fullscreen = true }
        )
    }

    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
            ) {
                MindMapCanvasBody(
                    spec = spec,
                    canvasHeight = null,
                    isFullscreen = true,
                    onToggleFullscreen = { fullscreen = false }
                )
            }
        }
    }
}

@Composable
private fun MindMapCanvasBody(
    spec: MindMapSpec,
    canvasHeight: Dp?,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit
) {
    val densityPx = LocalDensity.current.density
    val collapsedIds = remember(spec) { mutableStateMapOf<String, Boolean>() }
    var selectedNode by remember(spec) { mutableStateOf<MindMapNode?>(null) }
    var activeLayout by remember(spec) { mutableStateOf(spec.layout) }
    var panX by remember(spec, activeLayout) {
        mutableFloatStateOf(if (activeLayout == MindMapLayoutMode.RADIAL) 240f * densityPx else 16f * densityPx)
    }
    var panY by remember(spec, activeLayout) {
        mutableFloatStateOf(if (activeLayout == MindMapLayoutMode.RADIAL) 160f * densityPx else 20f * densityPx)
    }
    var scale by remember(spec) { mutableFloatStateOf(0.92f) }

    val positioned = remember(spec, collapsedIds.toMap(), scale, activeLayout, densityPx) {
        layoutMindMapDpAware(spec.root, collapsedIds, activeLayout, scale, densityPx)
    }

    Column(modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { scale = (scale + 0.15f).coerceAtMost(1.8f) },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = "Zoom in", modifier = Modifier.size(16.dp))
                }
                IconButton(
                    onClick = { scale = (scale - 0.15f).coerceAtLeast(0.45f) },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Outlined.Remove, contentDescription = "Zoom out", modifier = Modifier.size(16.dp))
                }
                IconButton(
                    onClick = {
                        panX = if (activeLayout == MindMapLayoutMode.RADIAL) 240f * densityPx else 16f * densityPx
                        panY = if (activeLayout == MindMapLayoutMode.RADIAL) 160f * densityPx else 20f * densityPx
                        scale = 0.92f
                        collapsedIds.clear()
                        selectedNode = null
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Reset", modifier = Modifier.size(16.dp))
                }
                IconButton(
                    onClick = onToggleFullscreen,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = if (isFullscreen) Icons.Outlined.Close else Icons.Outlined.Fullscreen,
                        contentDescription = if (isFullscreen) "Close fullscreen" else "Expand mind map",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Layout switcher bar so users can switch between Flow, Tree, and Radial views smoothly
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                MindMapLayoutMode.HORIZONTAL to "Flow",
                MindMapLayoutMode.VERTICAL to "Tree",
                MindMapLayoutMode.RADIAL to "Radial"
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = activeLayout == mode,
                    onClick = { activeLayout = mode },
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (canvasHeight != null) Modifier.height(canvasHeight) else Modifier.weight(1f))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                .clipToBounds()
                .pointerInput(spec, activeLayout) {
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
                        val lineColor = parseHexColorOrNull(pNode.node.colorHex)
                            ?: MINDMAP_DEPTH_COLORS[pNode.depth % MINDMAP_DEPTH_COLORS.size]
                        val path = Path()
                        when (activeLayout) {
                            MindMapLayoutMode.HORIZONTAL -> {
                                val x1 = px + panX + pNode.nodeWidthPx
                                val y1 = py + panY + pNode.nodeHeightPx * 0.5f
                                val x2 = pNode.xPx + panX
                                val y2 = pNode.yPx + panY + pNode.nodeHeightPx * 0.5f
                                val midX = (x1 + x2) / 2f
                                path.moveTo(x1, y1)
                                path.cubicTo(midX, y1, midX, y2, x2, y2)
                            }
                            MindMapLayoutMode.VERTICAL -> {
                                val x1 = px + panX + pNode.nodeWidthPx * 0.5f
                                val y1 = py + panY + pNode.nodeHeightPx
                                val x2 = pNode.xPx + panX + pNode.nodeWidthPx * 0.5f
                                val y2 = pNode.yPx + panY
                                val midY = (y1 + y2) / 2f
                                path.moveTo(x1, y1)
                                path.cubicTo(x1, midY, x2, midY, x2, y2)
                            }
                            MindMapLayoutMode.RADIAL -> {
                                val x1 = px + panX + pNode.nodeWidthPx * 0.5f
                                val y1 = py + panY + pNode.nodeHeightPx * 0.5f
                                val x2 = pNode.xPx + panX + pNode.nodeWidthPx * 0.5f
                                val y2 = pNode.yPx + panY + pNode.nodeHeightPx * 0.5f
                                path.moveTo(x1, y1)
                                path.lineTo(x2, y2)
                            }
                        }
                        drawPath(
                            path = path,
                            color = lineColor.copy(alpha = 0.65f),
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }
            }

            positioned.forEach { pNode ->
                val tint = parseHexColorOrNull(pNode.node.colorHex)
                    ?: MINDMAP_DEPTH_COLORS[pNode.depth % MINDMAP_DEPTH_COLORS.size]
                val isCollapsed = collapsedIds[pNode.node.id] == true
                val hasChildren = pNode.node.children.isNotEmpty()
                val pillWidthDp = (146f * scale).dp
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selectedNode?.id == pNode.node.id) {
                        tint.copy(alpha = 0.22f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    border = BorderStroke(
                        if (pNode.depth == 0) 1.8.dp else 1.1.dp,
                        tint.copy(alpha = 0.78f)
                    ),
                    shadowElevation = if (pNode.depth == 0) 4.dp else 2.dp,
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                (pNode.xPx + panX).roundToInt(),
                                (pNode.yPx + panY).roundToInt()
                            )
                        }
                        .width(pillWidthDp)
                        .clickable {
                            selectedNode = pNode.node
                            if (hasChildren) {
                                collapsedIds[pNode.node.id] = !isCollapsed
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (!pNode.node.badge.isNullOrBlank()) {
                                Text(
                                    text = pNode.node.badge,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = (9f * scale).coerceIn(7f, 11f).sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = tint,
                                    maxLines = 1
                                )
                            }
                            Text(
                                text = pNode.node.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (pNode.depth == 0) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = (11.5f * scale).coerceIn(8.5f, 14f).sp,
                                    lineHeight = (14f * scale).coerceIn(11f, 17f).sp
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
                            text = "${active.children.size} sub-branch(es) — tap node to collapse/expand",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

internal fun layoutMindMapDpAware(
    root: MindMapNode,
    collapsed: Map<String, Boolean>,
    mode: MindMapLayoutMode,
    scale: Float,
    densityPx: Float
): List<PositionedMindNode> {
    val nodeW = 146f * scale * densityPx
    val nodeH = 44f * scale * densityPx
    val hGap = 42f * scale * densityPx
    val vGap = 16f * scale * densityPx
    val result = mutableListOf<PositionedMindNode>()

    when (mode) {
        MindMapLayoutMode.HORIZONTAL -> {
            var leafIdx = 0
            fun dfs(node: MindMapNode, depth: Int, parentX: Float?): Float {
                val visibleChildren = if (collapsed[node.id] == true) emptyList() else node.children
                val x = depth * (nodeW + hGap)
                val y: Float
                if (visibleChildren.isEmpty()) {
                    y = leafIdx * (nodeH + vGap)
                    leafIdx++
                    result += PositionedMindNode(node, depth, x, y, parentX, null, nodeW, nodeH)
                } else {
                    val childYs = visibleChildren.map { c -> dfs(c, depth + 1, x) }
                    y = (childYs.first() + childYs.last()) / 2f
                    result += PositionedMindNode(node, depth, x, y, parentX, null, nodeW, nodeH)
                    for (i in result.indices) {
                        if (result[i].node in visibleChildren) {
                            result[i] = result[i].copy(parentY = y)
                        }
                    }
                }
                return y
            }
            dfs(root, 0, null)
        }

        MindMapLayoutMode.VERTICAL -> {
            var leafCol = 0
            fun dfs(node: MindMapNode, depth: Int, parentY: Float?): Float {
                val visibleChildren = if (collapsed[node.id] == true) emptyList() else node.children
                val y = depth * (nodeH + vGap * 2.2f)
                val x: Float
                if (visibleChildren.isEmpty()) {
                    x = leafCol * (nodeW + 18f * scale * densityPx)
                    leafCol++
                    result += PositionedMindNode(node, depth, x, y, null, parentY, nodeW, nodeH)
                } else {
                    val childXs = visibleChildren.map { c -> dfs(c, depth + 1, y) }
                    x = (childXs.first() + childXs.last()) / 2f
                    result += PositionedMindNode(node, depth, x, y, null, parentY, nodeW, nodeH)
                    for (i in result.indices) {
                        if (result[i].node in visibleChildren) {
                            result[i] = result[i].copy(parentX = x)
                        }
                    }
                }
                return x
            }
            dfs(root, 0, null)
        }

        MindMapLayoutMode.RADIAL -> {
            fun placeRadial(
                node: MindMapNode,
                depth: Int,
                x: Float,
                y: Float,
                px: Float?,
                py: Float?,
                startAngle: Double,
                endAngle: Double
            ) {
                result += PositionedMindNode(node, depth, x, y, px, py, nodeW, nodeH)
                val visibleChildren = if (collapsed[node.id] == true) emptyList() else node.children
                if (visibleChildren.isEmpty()) return
                val radius = (170f + depth * 125f) * scale * densityPx
                val step = (endAngle - startAngle) / visibleChildren.size
                visibleChildren.forEachIndexed { idx, child ->
                    val angle = startAngle + step * (idx + 0.5)
                    val cx = (x + radius * cos(angle)).toFloat()
                    val cy = (y + radius * sin(angle)).toFloat()
                    placeRadial(
                        node = child,
                        depth = depth + 1,
                        x = cx,
                        y = cy,
                        px = x,
                        py = y,
                        startAngle = startAngle + step * idx,
                        endAngle = startAngle + step * (idx + 1)
                    )
                }
            }
            placeRadial(root, 0, 0f, 0f, null, null, 0.0, 2.0 * PI)
        }
    }
    return result
}

private fun parseHexColorOrNull(hex: String?): Color? {
    val clean = hex?.trim()?.removePrefix("#")?.takeIf { it.length == 6 || it.length == 8 } ?: return null
    val parsed = clean.toLongOrNull(16) ?: return null
    val argb = if (clean.length == 6) (0xFF000000L or parsed) else parsed
    return Color(argb.toInt())
}
