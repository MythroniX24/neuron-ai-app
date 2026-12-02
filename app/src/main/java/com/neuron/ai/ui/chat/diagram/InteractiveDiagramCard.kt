package com.neuron.ai.ui.chat.diagram

import android.graphics.Paint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatShapes
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.ui.theme.Spacing
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Composable
fun InteractiveDiagramCard(
    typeHint: String,
    rawContent: String,
    modifier: Modifier = Modifier
) {
    val initialSpec = remember(rawContent) {
        DiagramParser.parse(typeHint, rawContent)
    }

    if (initialSpec == null) {
        Text(
            text = rawContent,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    // Mutable state for live drag and editing
    val points = remember(initialSpec) {
        mutableStateListOf<DiagramPoint>().apply {
            addAll(initialSpec.points.map { it.copy() })
        }
    }

    var title by remember(initialSpec) { mutableStateOf(initialSpec.title) }
    var showEditDialog by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.tertiary
    val outlineColor = MaterialTheme.colorScheme.outline
    val surfaceColor = MaterialTheme.colorScheme.surface
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    fun resetDiagram() {
        points.clear()
        points.addAll(initialSpec.points.map { it.copy() })
        title = initialSpec.title
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xs),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = primaryColor.copy(alpha = 0.12f),
                    modifier = Modifier.size(32.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (initialSpec.type == "tree") Icons.Outlined.AccountTree else Icons.Outlined.FormatShapes,
                            contentDescription = null,
                            tint = primaryColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(Modifier.width(Spacing.sm))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (initialSpec.type == "tree") "Interactive Tree Graph" else "Interactive Geometry (Drag Vertices)",
                        style = MaterialTheme.typography.labelSmall,
                        color = onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = primaryColor.copy(alpha = 0.1f),
                    modifier = Modifier.padding(end = 4.dp)
                ) {
                    Text(
                        text = "Editable",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = primaryColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                IconButton(
                    onClick = { showEditDialog = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Edit diagram",
                        tint = onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                IconButton(
                    onClick = { resetDiagram() },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Reset",
                        tint = onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                IconButton(
                    onClick = { clipboard.setText(AnnotatedString(rawContent)) },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Copy spec",
                        tint = onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Canvas Content
            if (initialSpec.type == "tree" && initialSpec.treeRoot != null) {
                TreeCanvas(
                    root = initialSpec.treeRoot,
                    primaryColor = primaryColor,
                    textColor = onSurface,
                    surfaceColor = surfaceColor
                )
            } else {
                GeometryCanvas(
                    spec = initialSpec,
                    points = points,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    outlineColor = outlineColor,
                    onSurface = onSurface
                )
            }
        }
    }

    // Edit Dialog
    if (showEditDialog) {
        AlertDialog(
            shape = RoundedCornerShape(18.dp),
            onDismissRequest = { showEditDialog = false },
            title = { Text("Edit Diagram") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = "Vertex Labels & Coordinates:",
                        style = MaterialTheme.typography.labelMedium,
                        color = onSurfaceVariant
                    )

                    points.forEachIndexed { index, pt ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            OutlinedTextField(
                                value = pt.label,
                                onValueChange = { newLabel ->
                                    points[index] = pt.copy(label = newLabel)
                                },
                                label = { Text("Point") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Text("(${pt.x.toInt()}, ${pt.y.toInt()})", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showEditDialog = false }) {
                    Text("Done")
                }
            }
        )
    }
}

@Composable
private fun GeometryCanvas(
    spec: DiagramSpec,
    points: androidx.compose.runtime.snapshots.SnapshotStateList<DiagramPoint>,
    primaryColor: Color,
    secondaryColor: Color,
    outlineColor: Color,
    onSurface: Color
) {
    var draggedPointIndex by remember { mutableStateOf<Int?>(null) }
    val density = LocalDensity.current
    val scale = density.density.coerceAtLeast(1f)

    val onSurfaceArgb = onSurface.toArgb()
    val secondaryArgb = secondaryColor.toArgb()
    val labelSizePx = with(density) { 12.sp.toPx() }
    val angleSizePx = with(density) { 11.sp.toPx() }
    val pointSizePx = with(density) { 13.sp.toPx() }
    val labelPaint = remember(onSurfaceArgb, labelSizePx) {
        Paint().apply {
            color = onSurfaceArgb
            textSize = labelSizePx
            isAntiAlias = true
            isFakeBoldText = true
        }
    }
    val anglePaint = remember(secondaryArgb, angleSizePx) {
        Paint().apply {
            color = secondaryArgb
            textSize = angleSizePx
            isAntiAlias = true
            isFakeBoldText = true
        }
    }
    val pointPaint = remember(onSurfaceArgb, pointSizePx) {
        Paint().apply {
            color = onSurfaceArgb
            textSize = pointSizePx
            isAntiAlias = true
            isFakeBoldText = true
        }
    }

    // Live calculated stats
    val pointMap = remember(points.map { "${it.id}_${it.x}_${it.y}" }) {
        points.associateBy { it.id }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .background(Color.Black.copy(alpha = 0.08f))
                .pointerInput(points, scale) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            val touchRadius = 28f * scale
                            val logicalX = offset.x / scale
                            val logicalY = offset.y / scale
                            val foundIndex = points.indexOfFirst { pt ->
                                hypot((pt.x - logicalX) * scale, (pt.y - logicalY) * scale) <= touchRadius
                            }
                            if (foundIndex != -1) {
                                draggedPointIndex = foundIndex
                            }
                        },
                        onDrag = { change, dragAmount ->
                            draggedPointIndex?.let { index ->
                                change.consume()
                                val pt = points[index]
                                val maxW = (size.width / scale) - 16f
                                val maxH = (size.height / scale) - 16f
                                val newX = (pt.x + dragAmount.x / scale).coerceIn(16f, maxW.coerceAtLeast(32f))
                                val newY = (pt.y + dragAmount.y / scale).coerceIn(16f, maxH.coerceAtLeast(32f))
                                points[index] = pt.copy(x = newX, y = newY)
                            }
                        },
                        onDragEnd = { draggedPointIndex = null },
                        onDragCancel = { draggedPointIndex = null }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val canvasWidth = size.width
                val canvasHeight = size.height

                // 1. Draw subtle grid
                val gridSpacing = 24f * scale
                for (x in 0..(canvasWidth / gridSpacing).toInt()) {
                    drawLine(
                        color = Color.Gray.copy(alpha = 0.12f),
                        start = Offset(x * gridSpacing, 0f),
                        end = Offset(x * gridSpacing, canvasHeight),
                        strokeWidth = 1f
                    )
                }
                for (y in 0..(canvasHeight / gridSpacing).toInt()) {
                    drawLine(
                        color = Color.Gray.copy(alpha = 0.12f),
                        start = Offset(0f, y * gridSpacing),
                        end = Offset(canvasWidth, y * gridSpacing),
                        strokeWidth = 1f
                    )
                }

                // 2. Draw Circle if present
                spec.circle?.let { c ->
                    val centerPt = pointMap[c.center] ?: points.firstOrNull()
                    if (centerPt != null) {
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.15f),
                            radius = c.radius * scale,
                            center = Offset(centerPt.x * scale, centerPt.y * scale)
                        )
                        drawCircle(
                            color = primaryColor,
                            radius = c.radius * scale,
                            center = Offset(centerPt.x * scale, centerPt.y * scale),
                            style = Stroke(width = 2f * scale)
                        )
                    }
                }

                // 3. Draw Lines between points
                spec.lines.forEach { line ->
                    val p1 = pointMap[line.from]
                    val p2 = pointMap[line.to]
                    if (p1 != null && p2 != null) {
                        val pathEffect = if (line.isDashed) {
                            PathEffect.dashPathEffect(floatArrayOf(8f * scale, 5f * scale))
                        } else null
                        drawLine(
                            color = primaryColor,
                            start = Offset(p1.x * scale, p1.y * scale),
                            end = Offset(p2.x * scale, p2.y * scale),
                            strokeWidth = 2.2f * scale,
                            cap = StrokeCap.Round,
                            pathEffect = pathEffect
                        )

                        // Midpoint label
                        val midX = ((p1.x + p2.x) / 2f) * scale
                        val midY = ((p1.y + p2.y) / 2f) * scale
                        val dist = hypot(p2.x - p1.x, p2.y - p1.y) / 10f
                        val labelText = line.label ?: line.length ?: String.format(Locale.US, "%.1f", dist)

                        drawContext.canvas.nativeCanvas.drawText(
                            labelText,
                            midX + 6f * scale,
                            midY - 6f * scale,
                            labelPaint
                        )
                    }
                }

                // 4. Draw Angle Arcs & Degree Values
                spec.angles.forEach { angle ->
                    val v = pointMap[angle.vertex]
                    val p1 = pointMap[angle.p1]
                    val p2 = pointMap[angle.p2]
                    if (v != null && p1 != null && p2 != null) {
                        val deg = DiagramParser.calculateAngle(v, p1, p2)
                        val startAngle1 = (atan2(p1.y - v.y, p1.x - v.x) * 180.0 / Math.PI).toFloat()
                        val startAngle2 = (atan2(p2.y - v.y, p2.x - v.x) * 180.0 / Math.PI).toFloat()

                        var sweep = startAngle2 - startAngle1
                        if (sweep < 0f) sweep += 360f
                        if (sweep > 180f) sweep -= 360f

                        val arcRadius = 22f * scale
                        val vx = v.x * scale
                        val vy = v.y * scale
                        drawArc(
                            color = secondaryColor.copy(alpha = 0.8f),
                            startAngle = startAngle1,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(vx - arcRadius, vy - arcRadius),
                            size = Size(arcRadius * 2, arcRadius * 2),
                            style = Stroke(width = 1.8f * scale)
                        )

                        val midAngleRad = (startAngle1 + sweep / 2) * (Math.PI / 180.0)
                        val textX = (vx + (arcRadius + 10f * scale) * cos(midAngleRad)).toFloat()
                        val textY = (vy + (arcRadius + 10f * scale) * sin(midAngleRad)).toFloat()

                        val angleLabel = angle.label?.let { "$it: " } ?: ""
                        drawContext.canvas.nativeCanvas.drawText(
                            "$angleLabel${deg.toInt()}°",
                            textX,
                            textY,
                            anglePaint
                        )
                    }
                }

                // 5. Draw Draggable Points
                points.forEachIndexed { idx, pt ->
                    val isDragged = idx == draggedPointIndex
                    val px = pt.x * scale
                    val py = pt.y * scale

                    if (isDragged) {
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.25f),
                            radius = 18f * scale,
                            center = Offset(px, py)
                        )
                    }

                    // Outer stroke
                    drawCircle(
                        color = Color.White,
                        radius = 7f * scale,
                        center = Offset(px, py)
                    )

                    // Inner dot
                    drawCircle(
                        color = primaryColor,
                        radius = 5f * scale,
                        center = Offset(px, py)
                    )

                    // Point Label
                    drawContext.canvas.nativeCanvas.drawText(
                        pt.label,
                        px + 9f * scale,
                        py - 9f * scale,
                        pointPaint
                    )
                }
            }
        }

        // Live measurements summary bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            spec.lines.forEach { line ->
                val p1 = pointMap[line.from]
                val p2 = pointMap[line.to]
                if (p1 != null && p2 != null) {
                    val dist = hypot(p2.x - p1.x, p2.y - p1.y) / 10f
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = "${p1.label}${p2.label} = ${String.format("%.1f", dist)} cm",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = onSurface,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            spec.angles.forEach { angle ->
                val v = pointMap[angle.vertex]
                val p1 = pointMap[angle.p1]
                val p2 = pointMap[angle.p2]
                if (v != null && p1 != null && p2 != null) {
                    val deg = DiagramParser.calculateAngle(v, p1, p2).toInt()
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = secondaryColor.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = "∠${v.label} = $deg°",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = secondaryColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun treeDepth(node: DiagramTreeNode): Int =
    if (node.children.isEmpty()) 1 else 1 + (node.children.maxOfOrNull { treeDepth(it) } ?: 0)

private fun treeLeafCount(node: DiagramTreeNode): Int =
    if (node.children.isEmpty()) 1 else node.children.sumOf { treeLeafCount(it) }

@Composable
private fun TreeCanvas(
    root: DiagramTreeNode,
    primaryColor: Color,
    textColor: Color,
    surfaceColor: Color
) {
    val depth = remember(root) { treeDepth(root) }
    val leaves = remember(root) { treeLeafCount(root) }
    val minCanvasWidthDp = maxOf(340f, leaves * 96f).dp
    val canvasHeightDp = (depth * 84 + 48).coerceIn(240, 520).dp
    val density = LocalDensity.current
    val scale = density.density.coerceAtLeast(1f)
    val textArgb = textColor.toArgb()
    val textSizePx = with(density) { 12.sp.toPx() }
    val textPaint = remember(textArgb, textSizePx) {
        Paint().apply {
            color = textArgb
            textSize = textSizePx
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .height(canvasHeightDp)
            .background(Color.Black.copy(alpha = 0.05f))
    ) {
        Canvas(modifier = Modifier.size(width = minCanvasWidthDp, height = canvasHeightDp)) {
            val canvasWidth = size.width

            // Render root at top center, children spaced horizontally
            val rootPos = Offset(canvasWidth / 2, 36f * scale)
            drawTreeNode(
                node = root,
                center = rootPos,
                availableWidth = canvasWidth,
                level = 0,
                scale = scale,
                primaryColor = primaryColor,
                surfaceColor = surfaceColor,
                textPaint = textPaint
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTreeNode(
    node: DiagramTreeNode,
    center: Offset,
    availableWidth: Float,
    level: Int,
    scale: Float,
    primaryColor: Color,
    surfaceColor: Color,
    textPaint: Paint
) {
    val nodeWidth = maxOf(72f * scale, textPaint.measureText(node.label) + 20f * scale)
    val nodeHeight = 32f * scale

    // Draw node card
    drawRoundRect(
        color = primaryColor,
        topLeft = Offset(center.x - nodeWidth / 2, center.y - nodeHeight / 2),
        size = Size(nodeWidth, nodeHeight),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f * scale, 8f * scale),
        style = Stroke(width = 1.8f * scale)
    )

    drawRoundRect(
        color = surfaceColor,
        topLeft = Offset(center.x - nodeWidth / 2 + scale, center.y - nodeHeight / 2 + scale),
        size = Size(nodeWidth - 2f * scale, nodeHeight - 2f * scale),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(7f * scale, 7f * scale)
    )

    // Node text
    val textOffsetY = -(textPaint.ascent() + textPaint.descent()) / 2f
    drawContext.canvas.nativeCanvas.drawText(
        node.label,
        center.x,
        center.y + textOffsetY,
        textPaint
    )

    val childrenCount = node.children.size
    if (childrenCount > 0) {
        val childY = center.y + 72f * scale
        val sliceWidth = availableWidth / childrenCount

        node.children.forEachIndexed { i, child ->
            val childX = (center.x - availableWidth / 2) + (sliceWidth * i) + (sliceWidth / 2)
            val childPos = Offset(childX, childY)

            // Draw branch line
            drawLine(
                color = primaryColor.copy(alpha = 0.6f),
                start = Offset(center.x, center.y + nodeHeight / 2),
                end = Offset(childPos.x, childPos.y - nodeHeight / 2),
                strokeWidth = 1.6f * scale,
                cap = StrokeCap.Round
            )

            drawTreeNode(
                node = child,
                center = childPos,
                availableWidth = sliceWidth,
                level = level + 1,
                scale = scale,
                primaryColor = primaryColor,
                surfaceColor = surfaceColor,
                textPaint = textPaint
            )
        }
    }
}
