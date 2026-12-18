package com.neuron.ai.ui.chat.diagram

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class PositionedMindNode(
    val node: MindMapNode,
    val depth: Int,
    val xPx: Float,
    val yPx: Float,
    val parentId: String?,
    val nodeWidthPx: Float,
    val nodeHeightPx: Float
)

private val MINDMAP_DEPTH_COLORS = listOf(
    Color(0xFF3B82F6),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFF8B5CF6),
    Color(0xFFEC4899),
    Color(0xFF06B6D4)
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
            canvasHeight = 330.dp,
            isFullscreen = false,
            onToggleFullscreen = { fullscreen = true }
        )
    }

    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            val view = LocalView.current
            val dialogWindow = (view.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                SideEffect {
                    WindowCompat.setDecorFitsSystemWindows(dialogWindow, false)
                    dialogWindow.setLayout(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        parseHexColorOrNull(spec.backgroundColorHex)
                            ?: MaterialTheme.colorScheme.background
                    )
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
    val collapsedIds = remember(spec) {
        mutableStateMapOf<String, Boolean>().apply {
            fun seedCollapsed(n: MindMapNode) {
                if (n.collapsed) put(n.id, true)
                n.children.forEach { seedCollapsed(it) }
            }
            spec.root?.let { seedCollapsed(it) }
            spec.nodes.forEach { seedCollapsed(it) }
        }
    }
    var selectedNode by remember(spec) { mutableStateOf<MindMapNode?>(null) }
    val nodeDragOffsets = remember(spec) { mutableStateMapOf<String, Pair<Float, Float>>() }
    val activeLayout = spec.layout

    fun defaultPan(): Pair<Float, Float> = when (activeLayout) {
        MindMapLayoutMode.RADIAL -> (210f * densityPx) to (165f * densityPx)
        MindMapLayoutMode.FREE -> (24f * densityPx) to (if (isFullscreen) 96f * densityPx else 24f * densityPx)
        else -> (18f * densityPx) to (if (isFullscreen) 96f * densityPx else 24f * densityPx)
    }

    var panX by remember(spec, isFullscreen) { mutableFloatStateOf(defaultPan().first) }
    var panY by remember(spec, isFullscreen) { mutableFloatStateOf(defaultPan().second) }
    var scale by remember(spec) { mutableFloatStateOf(0.92f) }

    val positioned = remember(spec, collapsedIds.toMap(), scale, densityPx) {
        layoutMindMapDpAware(spec, collapsedIds, scale, densityPx)
    }
    val nodeById = remember(positioned) { positioned.associateBy { it.node.id } }

    val canvasBg = parseHexColorOrNull(spec.backgroundColorHex)
        ?: if (isFullscreen) MaterialTheme.colorScheme.background
        else MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
    val gridTint = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
    val defaultLineTint = parseHexColorOrNull(spec.lineColorHex)

    // Precompute both hierarchical parent links and AI custom edges cleanly without duplicates
    val resolvedEdges = remember(spec, positioned) {
        val list = mutableListOf<Pair<PositionedMindNode, Pair<PositionedMindNode, MindMapEdge>>>()
        val seenPairs = HashSet<String>()

        spec.edges.forEach { edge ->
            val from = nodeById[edge.fromId] ?: return@forEach
            val to = nodeById[edge.toId] ?: return@forEach
            seenPairs += "${edge.fromId}->${edge.toId}"
            list += from to (to to edge)
        }
        positioned.forEach { child ->
            val pId = child.parentId ?: return@forEach
            if ("$pId->${child.node.id}" in seenPairs) return@forEach
            val parent = nodeById[pId] ?: return@forEach
            val fallbackEdge = MindMapEdge(
                fromId = pId,
                toId = child.node.id,
                colorHex = child.node.borderColorHex ?: child.node.colorHex,
                style = spec.defaultEdgeStyle,
                curve = spec.defaultEdgeCurve,
                arrow = activeLayout == MindMapLayoutMode.FREE
            )
            list += parent to (child to fallbackEdge)
        }
        list
    }

    val boxModifier = Modifier
        .fillMaxWidth()
        .then(if (canvasHeight != null) Modifier.height(canvasHeight) else Modifier.fillMaxSize())
        .background(canvasBg)
        .clipToBounds()
        .pointerInput(spec) {
            detectTransformGestures { _, pan, zoom, _ ->
                if (zoom != 1f) {
                    scale = (scale * zoom).coerceIn(0.4f, 2.2f)
                }
                panX += pan.x
                panY += pan.y
            }
        }

    val canvasContent: @Composable () -> Unit = {
        Box(modifier = boxModifier) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                // AI-configurable background pattern (`dots`, `grid`, `none`)
                when (spec.gridStyle) {
                    "dots" -> {
                        val step = (24f * scale.coerceAtLeast(0.6f)) * densityPx
                        val startX = ((panX % step) + step) % step
                        val startY = ((panY % step) + step) % step
                        var gx = startX
                        while (gx < size.width) {
                            var gy = startY
                            while (gy < size.height) {
                                drawCircle(gridTint, radius = 1.4.dp.toPx(), center = Offset(gx, gy))
                                gy += step
                            }
                            gx += step
                        }
                    }
                    "grid" -> {
                        val step = (36f * scale.coerceAtLeast(0.6f)) * densityPx
                        val startX = ((panX % step) + step) % step
                        val startY = ((panY % step) + step) % step
                        var gx = startX
                        while (gx < size.width) {
                            drawLine(gridTint.copy(alpha = 0.25f), Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1.dp.toPx())
                            gx += step
                        }
                        var gy = startY
                        while (gy < size.height) {
                            drawLine(gridTint.copy(alpha = 0.25f), Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1.dp.toPx())
                            gy += step
                        }
                    }
                }

                // Draw edges using live node positions + user drag offsets
                resolvedEdges.forEach { (fromNode, toPair) ->
                    val (toNode, edge) = toPair
                    val dFrom = nodeDragOffsets[fromNode.node.id] ?: (0f to 0f)
                    val dTo = nodeDragOffsets[toNode.node.id] ?: (0f to 0f)
                    val fx = fromNode.xPx + panX + dFrom.first
                    val fy = fromNode.yPx + panY + dFrom.second
                    val tx = toNode.xPx + panX + dTo.first
                    val ty = toNode.yPx + panY + dTo.second

                    val lineColor = parseHexColorOrNull(edge.colorHex)
                        ?: defaultLineTint
                        ?: parseHexColorOrNull(toNode.node.borderColorHex ?: toNode.node.colorHex)
                        ?: MINDMAP_DEPTH_COLORS[toNode.depth % MINDMAP_DEPTH_COLORS.size]

                    val startX: Float
                    val startY: Float
                    val endX: Float
                    val endY: Float
                    when (activeLayout) {
                        MindMapLayoutMode.HORIZONTAL -> {
                            startX = fx + fromNode.nodeWidthPx
                            startY = fy + fromNode.nodeHeightPx * 0.5f
                            endX = tx
                            endY = ty + toNode.nodeHeightPx * 0.5f
                        }
                        MindMapLayoutMode.VERTICAL -> {
                            startX = fx + fromNode.nodeWidthPx * 0.5f
                            startY = fy + fromNode.nodeHeightPx
                            endX = tx + toNode.nodeWidthPx * 0.5f
                            endY = ty
                        }
                        MindMapLayoutMode.RADIAL, MindMapLayoutMode.FREE -> {
                            startX = fx + fromNode.nodeWidthPx * 0.5f
                            startY = fy + fromNode.nodeHeightPx * 0.5f
                            endX = tx + toNode.nodeWidthPx * 0.5f
                            endY = ty + toNode.nodeHeightPx * 0.5f
                        }
                    }

                    val path = Path()
                    when (edge.curve) {
                        "straight" -> {
                            path.moveTo(startX, startY)
                            path.lineTo(endX, endY)
                        }
                        "step" -> {
                            val midX = (startX + endX) / 2f
                            path.moveTo(startX, startY)
                            path.lineTo(midX, startY)
                            path.lineTo(midX, endY)
                            path.lineTo(endX, endY)
                        }
                        else -> {
                            if (activeLayout == MindMapLayoutMode.VERTICAL) {
                                val midY = (startY + endY) / 2f
                                path.moveTo(startX, startY)
                                path.cubicTo(startX, midY, endX, midY, endX, endY)
                            } else {
                                val midX = (startX + endX) / 2f
                                path.moveTo(startX, startY)
                                path.cubicTo(midX, startY, midX, endY, endX, endY)
                            }
                        }
                    }

                    val pathEffect = when (edge.style) {
                        "dashed" -> PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                        "dotted" -> PathEffect.dashPathEffect(floatArrayOf(4f, 8f), 0f)
                        else -> null
                    }
                    drawPath(
                        path = path,
                        color = lineColor.copy(alpha = 0.72f),
                        style = Stroke(
                            width = edge.thicknessDp.coerceIn(1f, 5f).dp.toPx(),
                            cap = StrokeCap.Round,
                            pathEffect = pathEffect
                        )
                    )
                    if (edge.arrow) {
                        val angle = atan2((endY - startY).toDouble(), (endX - startX).toDouble())
                        val arrowLen = 9.dp.toPx()
                        val a1 = angle - 0.45
                        val a2 = angle + 0.45
                        val tipX = endX - (endX - startX) * 0.14f
                        val tipY = endY - (endY - startY) * 0.14f
                        val arrowPath = Path().apply {
                            moveTo(tipX, tipY)
                            lineTo((tipX - arrowLen * cos(a1)).toFloat(), (tipY - arrowLen * sin(a1)).toFloat())
                            moveTo(tipX, tipY)
                            lineTo((tipX - arrowLen * cos(a2)).toFloat(), (tipY - arrowLen * sin(a2)).toFloat())
                        }
                        drawPath(
                            arrowPath,
                            color = lineColor.copy(alpha = 0.88f),
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }
            }

            // Custom edge labels rendered crisply between nodes
            resolvedEdges.forEach { (fromNode, toPair) ->
                val (toNode, edge) = toPair
                val lbl = edge.label?.takeIf { it.isNotBlank() } ?: return@forEach
                val dFrom = nodeDragOffsets[fromNode.node.id] ?: (0f to 0f)
                val dTo = nodeDragOffsets[toNode.node.id] ?: (0f to 0f)
                val midX = ((fromNode.xPx + dFrom.first + fromNode.nodeWidthPx * 0.5f) +
                    (toNode.xPx + dTo.first + toNode.nodeWidthPx * 0.5f)) / 2f + panX
                val midY = ((fromNode.yPx + dFrom.second + fromNode.nodeHeightPx * 0.5f) +
                    (toNode.yPx + dTo.second + toNode.nodeHeightPx * 0.5f)) / 2f + panY
                val edgeClr = parseHexColorOrNull(edge.colorHex) ?: MaterialTheme.colorScheme.primary
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    border = BorderStroke(0.75.dp, edgeClr.copy(alpha = 0.45f)),
                    modifier = Modifier.offset {
                        IntOffset((midX - 24f * densityPx).roundToInt(), (midY - 10f * densityPx).roundToInt())
                    }
                ) {
                    Text(
                        text = lbl,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                        color = edgeClr,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }

            // Render AI-styled nodes (draggable in fullscreen!)
            positioned.forEach { pNode ->
                val dragOffset = nodeDragOffsets[pNode.node.id] ?: (0f to 0f)
                val accentColor = parseHexColorOrNull(pNode.node.borderColorHex ?: pNode.node.colorHex)
                    ?: MINDMAP_DEPTH_COLORS[pNode.depth % MINDMAP_DEPTH_COLORS.size]
                val explicitBg = parseHexColorOrNull(pNode.node.bgColorHex)
                    ?: parseHexColorOrNull(pNode.node.colorHex)?.takeIf {
                        pNode.node.bgColorHex == null && pNode.node.shape == "card"
                    }?.copy(alpha = 0.16f)
                val bgColor = when {
                    selectedNode?.id == pNode.node.id -> (explicitBg ?: accentColor.copy(alpha = 0.20f))
                    explicitBg != null -> explicitBg
                    pNode.depth == 0 -> accentColor.copy(alpha = 0.14f)
                    else -> MaterialTheme.colorScheme.surface
                }
                val txtColor = parseHexColorOrNull(pNode.node.textColorHex)
                    ?: MaterialTheme.colorScheme.onSurface
                val isCollapsed = collapsedIds[pNode.node.id] == true
                val hasChildren = pNode.node.children.isNotEmpty()
                val widthDp = (pNode.nodeWidthPx / densityPx).dp
                val nodeShape = shapeForName(pNode.node.shape)
                val borderW = (pNode.node.borderWidthDp ?: if (pNode.depth == 0) 1.8f else 1.15f).dp

                Surface(
                    shape = nodeShape,
                    color = bgColor,
                    border = BorderStroke(
                        borderW,
                        accentColor.copy(alpha = if (pNode.node.dashedBorder) 0.55f else 0.85f)
                    ),
                    shadowElevation = if (pNode.depth == 0) 5.dp else 2.5.dp,
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                (pNode.xPx + panX + dragOffset.first).roundToInt(),
                                (pNode.yPx + panY + dragOffset.second).roundToInt()
                            )
                        }
                        .width(widthDp)
                        .then(
                            if (pNode.node.heightDp != null) {
                                Modifier.height((pNode.node.heightDp * scale).dp)
                            } else Modifier
                        )
                        .pointerInput(pNode.node.id, isFullscreen) {
                            if (isFullscreen) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    val cur = nodeDragOffsets[pNode.node.id] ?: (0f to 0f)
                                    nodeDragOffsets[pNode.node.id] =
                                        (cur.first + drag.x) to (cur.second + drag.y)
                                }
                            }
                        }
                        .clickable {
                            selectedNode = pNode.node
                            if (hasChildren) {
                                collapsedIds[pNode.node.id] = !isCollapsed
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (!pNode.node.icon.isNullOrBlank()) {
                            Text(
                                text = pNode.node.icon,
                                fontSize = (13f * scale).coerceIn(10f, 18f).sp
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            if (!pNode.node.badge.isNullOrBlank()) {
                                Text(
                                    text = pNode.node.badge,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = (9f * scale).coerceIn(7f, 11f).sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = accentColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val baseFont = pNode.node.fontSizeSp ?: if (pNode.depth == 0) 12.5f else 11.5f
                            Text(
                                text = pNode.node.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (pNode.depth == 0) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = (baseFont * scale).coerceIn(8.5f, 18f).sp,
                                    lineHeight = ((baseFont + 2.5f) * scale).coerceIn(11f, 22f).sp
                                ),
                                color = txtColor,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (hasChildren) {
                            Surface(
                                shape = CircleShape,
                                color = accentColor.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = if (isCollapsed) "+${pNode.node.children.size}" else "−",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp
                                    ),
                                    color = accentColor,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        } else if (isFullscreen) {
                            Icon(
                                imageVector = Icons.Outlined.DragIndicator,
                                contentDescription = null,
                                tint = txtColor.copy(alpha = 0.35f),
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (isFullscreen) {
        // True full-bleed edge-to-edge fullscreen canvas with compact floating HUD overlays
        Box(modifier = Modifier.fillMaxSize()) {
            canvasContent()

            Surface(
                shape = RoundedCornerShape(Radius.lg),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                    .fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AccountTree,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = spec.title,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = spec.subtitle ?: "Drag blocks to reposition · Pinch or drag canvas",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { scale = (scale + 0.16f).coerceAtMost(2.2f) },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "Zoom in", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { scale = (scale - 0.16f).coerceAtLeast(0.4f) },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Outlined.Remove, contentDescription = "Zoom out", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = {
                                val def = defaultPan()
                                panX = def.first
                                panY = def.second
                                scale = 0.92f
                                collapsedIds.clear()
                                nodeDragOffsets.clear()
                                selectedNode = null
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Reset layout", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = onToggleFullscreen,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close fullscreen", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = selectedNode != null,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(Spacing.md)
            ) {
                selectedNode?.let { active ->
                    Surface(
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        shadowElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = listOfNotNull(active.icon, active.label).joinToString(" "),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                                val detail = active.note?.takeIf { it.isNotBlank() }
                                    ?: if (active.children.isNotEmpty()) "${active.children.size} branch(es) · tap to collapse/expand · drag to move"
                                    else "Drag block anywhere to arrange"
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { selectedNode = null }, modifier = Modifier.size(26.dp)) {
                                Icon(Icons.Outlined.Close, contentDescription = "Close details", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = 8.dp),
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
                    Column {
                        Text(
                            text = spec.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!spec.subtitle.isNullOrBlank()) {
                            Text(
                                text = spec.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { scale = (scale + 0.15f).coerceAtMost(2.0f) },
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
                            val def = defaultPan()
                            panX = def.first
                            panY = def.second
                            scale = 0.92f
                            collapsedIds.clear()
                            nodeDragOffsets.clear()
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
                            imageVector = Icons.Outlined.Fullscreen,
                            contentDescription = "Expand mind map",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            canvasContent()

            AnimatedVisibility(visible = selectedNode != null) {
                selectedNode?.let { active ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f))
                            .padding(horizontal = Spacing.md, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = listOfNotNull(active.icon, active.label).joinToString(" "),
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
                                text = "${active.children.size} branch(es) · Expand fullscreen to drag blocks",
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

private fun shapeForName(name: String): Shape = when (name) {
    "pill", "circle", "oval" -> CircleShape
    "card" -> RoundedCornerShape(16.dp)
    "box", "square" -> RoundedCornerShape(6.dp)
    "diamond" -> GenericShape { size, _ ->
        moveTo(size.width / 2f, 0f)
        lineTo(size.width, size.height / 2f)
        lineTo(size.width / 2f, size.height)
        lineTo(0f, size.height / 2f)
        close()
    }
    "hexagon" -> GenericShape { size, _ ->
        val inset = (size.width * 0.12f).coerceAtMost(24f)
        moveTo(inset, 0f)
        lineTo(size.width - inset, 0f)
        lineTo(size.width, size.height / 2f)
        lineTo(size.width - inset, size.height)
        lineTo(inset, size.height)
        lineTo(0f, size.height / 2f)
        close()
    }
    else -> RoundedCornerShape(12.dp)
}

internal fun layoutMindMapDpAware(
    root: MindMapNode,
    collapsed: Map<String, Boolean>,
    mode: MindMapLayoutMode,
    scale: Float,
    densityPx: Float
): List<PositionedMindNode> = layoutMindMapDpAware(
    spec = MindMapSpec(title = root.label, layout = mode, root = root),
    collapsed = collapsed,
    scale = scale,
    densityPx = densityPx
)

internal fun layoutMindMapDpAware(
    spec: MindMapSpec,
    collapsed: Map<String, Boolean>,
    scale: Float,
    densityPx: Float
): List<PositionedMindNode> {
    val defaultW = 148f * scale * densityPx
    val defaultH = 46f * scale * densityPx
    val hGap = 42f * scale * densityPx
    val vGap = 18f * scale * densityPx
    val result = mutableListOf<PositionedMindNode>()

    fun nodeW(node: MindMapNode) = (node.widthDp ?: 148f) * scale * densityPx
    fun nodeH(node: MindMapNode) = (node.heightDp ?: 46f) * scale * densityPx

    val flatNodes = spec.nodes
    val root = spec.root

    if (spec.layout == MindMapLayoutMode.FREE || (root == null && flatNodes.isNotEmpty())) {
        val allNodes = buildList {
            if (flatNodes.isNotEmpty()) addAll(flatNodes)
            if (root != null) {
                fun collect(n: MindMapNode) {
                    add(n)
                    if (collapsed[n.id] != true) n.children.forEach { collect(it) }
                }
                collect(root)
            }
        }
        val parentMap = mutableMapOf<String, String?>()
        if (root != null) {
            fun indexParents(n: MindMapNode, p: String?) {
                parentMap[n.id] = p
                n.children.forEach { indexParents(it, n.id) }
            }
            indexParents(root, null)
        }
        val xs = allNodes.mapNotNull { it.x }
        val ys = allNodes.mapNotNull { it.y }
        val minX = xs.minOrNull() ?: 0f
        val minY = ys.minOrNull() ?: 0f
        // Preserve exact AI coordinates while normalizing large positive canvas offsets cleanly near origin
        val shiftX = if (minX > 40f) minX - 16f else 0f
        val shiftY = if (minY > 40f) minY - 16f else 0f
        allNodes.forEachIndexed { idx, node ->
            val col = idx % 3
            val row = idx / 3
            val nx = ((node.x ?: (col * 185f)) - shiftX) * scale * densityPx
            val ny = ((node.y ?: (row * 92f)) - shiftY) * scale * densityPx
            result += PositionedMindNode(
                node = node,
                depth = if (parentMap[node.id] == null && idx == 0) 0 else 1,
                xPx = nx,
                yPx = ny,
                parentId = parentMap[node.id],
                nodeWidthPx = nodeW(node),
                nodeHeightPx = nodeH(node)
            )
        }
        return result
    }

    val effectiveRoot = root ?: return emptyList()

    when (spec.layout) {
        MindMapLayoutMode.HORIZONTAL, MindMapLayoutMode.FREE -> {
            var leafIdx = 0
            fun dfs(node: MindMapNode, depth: Int, parentId: String?): Float {
                val visibleChildren = if (collapsed[node.id] == true) emptyList() else node.children
                val w = nodeW(node)
                val h = nodeH(node)
                val x = if (node.x != null) node.x * scale * densityPx else depth * (defaultW + hGap)
                val y: Float
                if (visibleChildren.isEmpty()) {
                    y = if (node.y != null) node.y * scale * densityPx else leafIdx * (defaultH + vGap)
                    leafIdx++
                    result += PositionedMindNode(node, depth, x, y, parentId, w, h)
                } else {
                    val childYs = visibleChildren.map { c -> dfs(c, depth + 1, node.id) }
                    y = if (node.y != null) node.y * scale * densityPx else (childYs.first() + childYs.last()) / 2f
                    result += PositionedMindNode(node, depth, x, y, parentId, w, h)
                }
                return y
            }
            dfs(effectiveRoot, 0, null)
        }

        MindMapLayoutMode.VERTICAL -> {
            var leafCol = 0
            fun dfs(node: MindMapNode, depth: Int, parentId: String?): Float {
                val visibleChildren = if (collapsed[node.id] == true) emptyList() else node.children
                val w = nodeW(node)
                val h = nodeH(node)
                val y = if (node.y != null) node.y * scale * densityPx else depth * (defaultH + vGap * 2.1f)
                val x: Float
                if (visibleChildren.isEmpty()) {
                    x = if (node.x != null) node.x * scale * densityPx else leafCol * (defaultW + 18f * scale * densityPx)
                    leafCol++
                    result += PositionedMindNode(node, depth, x, y, parentId, w, h)
                } else {
                    val childXs = visibleChildren.map { c -> dfs(c, depth + 1, node.id) }
                    x = if (node.x != null) node.x * scale * densityPx else (childXs.first() + childXs.last()) / 2f
                    result += PositionedMindNode(node, depth, x, y, parentId, w, h)
                }
                return x
            }
            dfs(effectiveRoot, 0, null)
        }

        MindMapLayoutMode.RADIAL -> {
            fun placeRadial(
                node: MindMapNode,
                depth: Int,
                x: Float,
                y: Float,
                parentId: String?,
                startAngle: Double,
                endAngle: Double
            ) {
                val nx = if (node.x != null) node.x * scale * densityPx else x
                val ny = if (node.y != null) node.y * scale * densityPx else y
                result += PositionedMindNode(node, depth, nx, ny, parentId, nodeW(node), nodeH(node))
                val visibleChildren = if (collapsed[node.id] == true) emptyList() else node.children
                if (visibleChildren.isEmpty()) return
                val radius = (170f + depth * 125f) * scale * densityPx
                val step = (endAngle - startAngle) / visibleChildren.size
                visibleChildren.forEachIndexed { idx, child ->
                    val angle = startAngle + step * (idx + 0.5)
                    val cx = (nx + radius * cos(angle)).toFloat()
                    val cy = (ny + radius * sin(angle)).toFloat()
                    placeRadial(
                        node = child,
                        depth = depth + 1,
                        x = cx,
                        y = cy,
                        parentId = node.id,
                        startAngle = startAngle + step * idx,
                        endAngle = startAngle + step * (idx + 1)
                    )
                }
            }
            placeRadial(effectiveRoot, 0, 0f, 0f, null, 0.0, 2.0 * PI)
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
