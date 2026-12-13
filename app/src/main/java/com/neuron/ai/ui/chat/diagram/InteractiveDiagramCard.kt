package com.neuron.ai.ui.chat.diagram

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatShapes
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalLayoutApi::class)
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

    val points = remember(initialSpec) {
        mutableStateListOf<DiagramPoint>().apply {
            addAll(initialSpec.points.map { it.copy() })
        }
    }

    var title by remember(initialSpec) { mutableStateOf(initialSpec.title) }
    var displayOptions by remember(initialSpec) { mutableStateOf(initialSpec.options) }
    var showEditDialog by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    val themePrimary = MaterialTheme.colorScheme.primary
    val themeSecondary = MaterialTheme.colorScheme.tertiary
    val primaryColor = remember(displayOptions.primaryColor, themePrimary) {
        parseHexColor(displayOptions.primaryColor) ?: themePrimary
    }
    val secondaryColor = remember(displayOptions.accentColor, themeSecondary) {
        parseHexColor(displayOptions.accentColor) ?: themeSecondary
    }
    val outlineColor = MaterialTheme.colorScheme.outline
    val surfaceColor = MaterialTheme.colorScheme.surface
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    fun resetDiagram() {
        points.clear()
        points.addAll(initialSpec.points.map { it.copy() })
        title = initialSpec.title
        displayOptions = initialSpec.options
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
                    color = primaryColor.copy(alpha = 0.14f),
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
                    val subtitleText = initialSpec.description?.takeIf { it.isNotBlank() }
                        ?: when {
                            initialSpec.type == "tree" -> "Interactive Tree Graph"
                            points.isNotEmpty() && displayOptions.showPointDots -> "Interactive Shape · Drag vertices"
                            else -> "Vector Geometry Shape"
                        }
                    Text(
                        text = subtitleText,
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
                        text = "Interactive",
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
                        contentDescription = "Customize diagram",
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
                    options = displayOptions,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    outlineColor = outlineColor,
                    surfaceColor = surfaceColor,
                    onSurface = onSurface
                )
            }
        }
    }

    // Customize & Edit Dialog
    if (showEditDialog) {
        AlertDialog(
            shape = RoundedCornerShape(18.dp),
            onDismissRequest = { showEditDialog = false },
            title = { Text("Customize Shape") },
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
                        text = "Display Controls:",
                        style = MaterialTheme.typography.labelMedium,
                        color = onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = displayOptions.showGrid,
                            onClick = { displayOptions = displayOptions.copy(showGrid = !displayOptions.showGrid) },
                            label = { Text("Grid") }
                        )
                        FilterChip(
                            selected = displayOptions.showFill,
                            onClick = { displayOptions = displayOptions.copy(showFill = !displayOptions.showFill) },
                            label = { Text("Fill") }
                        )
                        FilterChip(
                            selected = displayOptions.showPointDots,
                            onClick = { displayOptions = displayOptions.copy(showPointDots = !displayOptions.showPointDots) },
                            label = { Text("Points") }
                        )
                        FilterChip(
                            selected = displayOptions.showPointLabels,
                            onClick = { displayOptions = displayOptions.copy(showPointLabels = !displayOptions.showPointLabels) },
                            label = { Text("Point Names") }
                        )
                        FilterChip(
                            selected = displayOptions.showSideLengths,
                            onClick = { displayOptions = displayOptions.copy(showSideLengths = !displayOptions.showSideLengths) },
                            label = { Text("Lengths") }
                        )
                        FilterChip(
                            selected = displayOptions.showAngles,
                            onClick = { displayOptions = displayOptions.copy(showAngles = !displayOptions.showAngles) },
                            label = { Text("Angles") }
                        )
                        FilterChip(
                            selected = displayOptions.showFooter,
                            onClick = { displayOptions = displayOptions.copy(showFooter = !displayOptions.showFooter) },
                            label = { Text("Metrics Bar") }
                        )
                        FilterChip(
                            selected = displayOptions.snapToGrid,
                            onClick = { displayOptions = displayOptions.copy(snapToGrid = !displayOptions.snapToGrid) },
                            label = { Text("Snap") }
                        )
                    }

                    if (points.isNotEmpty()) {
                        Text(
                            text = "Vertices:",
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
                                    label = { Text("Point ${pt.id}") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("(${pt.x.toInt()}, ${pt.y.toInt()})", style = MaterialTheme.typography.bodySmall)
                            }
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

private data class ViewportFit(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float
)

private fun computeInitialBounds(
    spec: DiagramSpec,
    initialPoints: List<DiagramPoint>
): Rect {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY

    fun include(x: Float, y: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
    }

    val initMap = initialPoints.associateBy { it.id }
    initialPoints.forEach { include(it.x, it.y) }

    val allCircles = if (spec.circles.isNotEmpty()) spec.circles else listOfNotNull(spec.circle)
    allCircles.forEach { c ->
        val cpt = initMap[c.center] ?: initialPoints.firstOrNull()
        val cx = c.cx ?: cpt?.x ?: 170f
        val cy = c.cy ?: cpt?.y ?: 155f
        val rx = c.radius
        val ry = c.radiusY ?: c.radius
        include(cx - rx, cy - ry)
        include(cx + rx, cy + ry)
    }

    spec.arcs.forEach { a ->
        val cpt = a.center?.let { initMap[it] }
        val cx = a.cx ?: cpt?.x ?: 170f
        val cy = a.cy ?: cpt?.y ?: 155f
        val rx = a.radius
        val ry = a.radiusY ?: a.radius
        include(cx - rx, cy - ry)
        include(cx + rx, cy + ry)
    }

    spec.polygons.forEach { poly ->
        poly.vertices.forEach { (vx, vy) -> include(vx, vy) }
        poly.pointIds.forEach { pid -> initMap[pid]?.let { include(it.x, it.y) } }
    }

    spec.paths.forEach { vp ->
        parseSvgNumbersBounds(vp.d).forEach { (px, py) -> include(px, py) }
    }

    if (!minX.isFinite() || !minY.isFinite() || !maxX.isFinite() || !maxY.isFinite()) {
        return Rect(40f, 40f, 300f, 260f)
    }
    if (maxX - minX < 10f) {
        minX -= 40f
        maxX += 40f
    }
    if (maxY - minY < 10f) {
        minY -= 40f
        maxY += 40f
    }
    return Rect(minX, minY, maxX, maxY)
}

@Composable
private fun GeometryCanvas(
    spec: DiagramSpec,
    points: androidx.compose.runtime.snapshots.SnapshotStateList<DiagramPoint>,
    options: DiagramDisplayOptions,
    primaryColor: Color,
    secondaryColor: Color,
    outlineColor: Color,
    surfaceColor: Color,
    onSurface: Color
) {
    var draggedPointIndex by remember { mutableStateOf<Int?>(null) }
    val density = LocalDensity.current
    val baseScale = density.density.coerceAtLeast(1f)

    // Keep bounds fixed based on initialSpec so dragging doesn't shift the whole viewport camera
    val initialBounds = remember(spec) { computeInitialBounds(spec, spec.points) }

    val onSurfaceArgb = onSurface.toArgb()
    val secondaryArgb = secondaryColor.toArgb()
    val haloArgb = surfaceColor.copy(alpha = 0.86f).toArgb()
    val labelSizePx = with(density) { 11.5.sp.toPx() }
    val angleSizePx = with(density) { 10.5.sp.toPx() }
    val pointSizePx = with(density) { 12.sp.toPx() }

    val labelPaint = remember(onSurfaceArgb, labelSizePx) {
        Paint().apply {
            color = onSurfaceArgb
            textSize = labelSizePx
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }
    val anglePaint = remember(secondaryArgb, angleSizePx) {
        Paint().apply {
            color = secondaryArgb
            textSize = angleSizePx
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }
    val pointPaint = remember(onSurfaceArgb, pointSizePx) {
        Paint().apply {
            color = onSurfaceArgb
            textSize = pointSizePx
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }
    val haloPaint = remember(haloArgb) {
        Paint().apply {
            color = haloArgb
            style = Paint.Style.FILL
            isAntiAlias = true
        }
    }

    val pointMap = remember(points.map { "${it.id}_${it.x}_${it.y}" }) {
        points.associateBy { it.id }
    }

    var latestFit by remember { mutableStateOf(ViewportFit(baseScale, 0f, 0f)) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(310.dp)
                .background(Color.Black.copy(alpha = 0.045f))
                .pointerInput(points, options.showPointDots, options.snapToGrid) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (!options.showPointDots || points.isEmpty()) return@detectDragGestures
                            val fit = latestFit
                            val touchRadiusPx = 30f * baseScale
                            val foundIndex = points.indexOfFirst { pt ->
                                val sx = pt.x * fit.scale + fit.offsetX
                                val sy = pt.y * fit.scale + fit.offsetY
                                hypot(sx - offset.x, sy - offset.y) <= touchRadiusPx
                            }
                            if (foundIndex != -1) {
                                draggedPointIndex = foundIndex
                            }
                        },
                        onDrag = { change, dragAmount ->
                            draggedPointIndex?.let { index ->
                                change.consume()
                                val fit = latestFit
                                val pt = points[index]
                                val dx = dragAmount.x / fit.scale
                                val dy = dragAmount.y / fit.scale
                                val rawX = pt.x + dx
                                val rawY = pt.y + dy
                                val minLogX = (18f * baseScale - fit.offsetX) / fit.scale
                                val maxLogX = (size.width - 18f * baseScale - fit.offsetX) / fit.scale
                                val minLogY = (18f * baseScale - fit.offsetY) / fit.scale
                                val maxLogY = (size.height - 18f * baseScale - fit.offsetY) / fit.scale
                                var nx = rawX.coerceIn(minOf(minLogX, maxLogX), maxOf(minLogX, maxLogX))
                                var ny = rawY.coerceIn(minOf(minLogY, maxLogY), maxOf(minLogY, maxLogY))
                                if (options.snapToGrid) {
                                    nx = (nx / 10f).roundToInt() * 10f
                                    ny = (ny / 10f).roundToInt() * 10f
                                }
                                points[index] = pt.copy(x = nx, y = ny)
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
                val pad = 34f * baseScale
                val availW = (canvasWidth - pad * 2f).coerceAtLeast(40f)
                val availH = (canvasHeight - pad * 2f).coerceAtLeast(40f)
                val boundsW = initialBounds.width.coerceAtLeast(20f)
                val boundsH = initialBounds.height.coerceAtLeast(20f)
                val fitScale = minOf(availW / boundsW, availH / boundsH)
                val centerWorldX = (initialBounds.left + initialBounds.right) / 2f
                val centerWorldY = (initialBounds.top + initialBounds.bottom) / 2f
                val fit = ViewportFit(
                    scale = fitScale,
                    offsetX = canvasWidth / 2f - centerWorldX * fitScale,
                    offsetY = canvasHeight / 2f - centerWorldY * fitScale
                )
                latestFit = fit

                fun toScreen(x: Float, y: Float): Offset =
                    Offset(x * fit.scale + fit.offsetX, y * fit.scale + fit.offsetY)

                // 1. Subtle Grid
                if (options.showGrid) {
                    val gridSpacing = 24f * baseScale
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
                }

                // Optional Coordinate Axes
                if (options.showAxes) {
                    val axColor = outlineColor.copy(alpha = 0.45f)
                    drawLine(axColor, Offset(12f, canvasHeight / 2f), Offset(canvasWidth - 12f, canvasHeight / 2f), 1.4f * baseScale)
                    drawLine(axColor, Offset(canvasWidth / 2f, 12f), Offset(canvasWidth / 2f, canvasHeight - 12f), 1.4f * baseScale)
                }

                // Compute shape centroid in screen coordinates for smart outward label projection
                val screenPts = points.map { toScreen(it.x, it.y) }
                val centroid = if (screenPts.isNotEmpty()) {
                    Offset(
                        screenPts.sumOf { it.x.toDouble() }.toFloat() / screenPts.size,
                        screenPts.sumOf { it.y.toDouble() }.toFloat() / screenPts.size
                    )
                } else {
                    Offset(canvasWidth / 2f, canvasHeight / 2f)
                }

                // Collision registry for all text labels on canvas
                val placedLabels = mutableListOf<RectF>()
                fun drawNonOverlappingLabel(
                    text: String,
                    anchorX: Float,
                    anchorY: Float,
                    paint: Paint,
                    dirX: Float = 0f,
                    dirY: Float = -1f
                ) {
                    if (text.isBlank()) return
                    val textW = paint.measureText(text)
                    val fm = paint.fontMetrics
                    val textH = (fm.descent - fm.ascent).coerceAtLeast(12f)
                    val padH = 5f * baseScale
                    val padV = 2.5f * baseScale

                    var cx = anchorX
                    var cy = anchorY
                    val box = RectF()
                    for (attempt in 0..8) {
                        val halfW = textW / 2f + padH
                        val top = cy - textH / 2f - padV
                        val bottom = cy + textH / 2f + padV
                        box.set(cx - halfW, top, cx + halfW, bottom)
                        val collides = placedLabels.any { RectF.intersects(it, box) }
                        if (!collides) break
                        val step = 14f * baseScale * (if (attempt % 2 == 0) 1 else -1)
                        val nLen = hypot(dirX, dirY).coerceAtLeast(0.01f)
                        cx += (dirX / nLen) * abs(step) * 0.55f
                        cy += (dirY / nLen) * abs(step) + (if (attempt % 2 == 1) step else 0f)
                        cx = cx.coerceIn(halfW + 4f, canvasWidth - halfW - 4f)
                        cy = cy.coerceIn(textH / 2f + 4f, canvasHeight - textH / 2f - 4f)
                    }
                    placedLabels += RectF(box)
                    drawContext.canvas.nativeCanvas.drawRoundRect(
                        box,
                        6f * baseScale,
                        6f * baseScale,
                        haloPaint
                    )
                    val baseline = cy - (fm.ascent + fm.descent) / 2f
                    drawContext.canvas.nativeCanvas.drawText(text, cx, baseline, paint)
                }

                // 2. Draw Polygons
                spec.polygons.forEach { poly ->
                    val polyScreenVerts = if (poly.pointIds.isNotEmpty()) {
                        poly.pointIds.mapNotNull { pid -> pointMap[pid]?.let { toScreen(it.x, it.y) } }
                    } else {
                        poly.vertices.map { (vx, vy) -> toScreen(vx, vy) }
                    }
                    if (polyScreenVerts.size >= 3) {
                        val path = Path().apply {
                            moveTo(polyScreenVerts.first().x, polyScreenVerts.first().y)
                            for (i in 1 until polyScreenVerts.size) {
                                lineTo(polyScreenVerts[i].x, polyScreenVerts[i].y)
                            }
                            close()
                        }
                        val fillCol = parseHexColor(poly.fillColor) ?: primaryColor
                        val strokeCol = parseHexColor(poly.strokeColor) ?: primaryColor
                        if (poly.filled && options.showFill) {
                            drawPath(path = path, color = fillCol.copy(alpha = 0.22f))
                        }
                        drawPath(
                            path = path,
                            color = strokeCol,
                            style = Stroke(width = poly.strokeWidth * baseScale, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                }

                // 3. Draw Custom SVG Vector Paths (e.g., crescent moon, heart, parabolas, cutouts)
                spec.paths.forEach { vp ->
                    val vectorPath = buildTransformedSvgPath(vp.d, fit, vp.evenOdd)
                    val fillCol = parseHexColor(vp.fillColor) ?: primaryColor
                    val strokeCol = parseHexColor(vp.strokeColor) ?: primaryColor
                    if (vp.filled && options.showFill) {
                        drawPath(path = vectorPath, color = fillCol.copy(alpha = 0.28f))
                    }
                    drawPath(
                        path = vectorPath,
                        color = strokeCol,
                        style = Stroke(width = vp.strokeWidth * baseScale, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // 4. Draw Circles / Ellipses / Rings
                val allCircles = if (spec.circles.isNotEmpty()) spec.circles else listOfNotNull(spec.circle)
                allCircles.forEach { c ->
                    val cpt = pointMap[c.center] ?: points.firstOrNull()
                    val ccx = c.cx
                    val ccy = c.cy
                    val centerScreen = when {
                        ccx != null && ccy != null -> toScreen(ccx, ccy)
                        cpt != null -> toScreen(cpt.x, cpt.y)
                        else -> Offset(canvasWidth / 2f, canvasHeight / 2f)
                    }
                    val rxPx = c.radius * fit.scale
                    val ryPx = (c.radiusY ?: c.radius) * fit.scale
                    val fillCol = if (c.cutout) surfaceColor else (parseHexColor(c.fillColor) ?: primaryColor)
                    val strokeCol = parseHexColor(c.strokeColor) ?: primaryColor
                    val dashEffect = if (c.isDashed) PathEffect.dashPathEffect(floatArrayOf(8f * baseScale, 5f * baseScale)) else null

                    if (c.filled && options.showFill) {
                        drawOval(
                            color = if (c.cutout) surfaceColor.copy(alpha = 0.96f) else fillCol.copy(alpha = 0.16f),
                            topLeft = Offset(centerScreen.x - rxPx, centerScreen.y - ryPx),
                            size = Size(rxPx * 2f, ryPx * 2f)
                        )
                    }
                    drawOval(
                        color = strokeCol,
                        topLeft = Offset(centerScreen.x - rxPx, centerScreen.y - ryPx),
                        size = Size(rxPx * 2f, ryPx * 2f),
                        style = Stroke(width = 2.1f * baseScale, pathEffect = dashEffect)
                    )
                    if (c.showRadius && !c.cutout && options.showSideLengths && points.size < 2 && !c.radiusLabel.isNullOrBlank()) {
                        val endPt = Offset(centerScreen.x + rxPx, centerScreen.y)
                        drawLine(strokeCol, centerScreen, endPt, strokeWidth = 1.8f * baseScale)
                        drawNonOverlappingLabel(
                            text = c.radiusLabel!!,
                            anchorX = (centerScreen.x + endPt.x) / 2f,
                            anchorY = centerScreen.y - 14f * baseScale,
                            paint = labelPaint,
                            dirX = 0f,
                            dirY = -1f
                        )
                    }
                }

                // 5. Draw Arcs / Sectors
                spec.arcs.forEach { arc ->
                    val cpt = arc.center?.let { pointMap[it] }
                    val centerScreen = when {
                        arc.cx != null && arc.cy != null -> toScreen(arc.cx, arc.cy)
                        cpt != null -> toScreen(cpt.x, cpt.y)
                        else -> Offset(canvasWidth / 2f, canvasHeight / 2f)
                    }
                    val rxPx = arc.radius * fit.scale
                    val ryPx = (arc.radiusY ?: arc.radius) * fit.scale
                    val arcCol = parseHexColor(arc.color) ?: primaryColor
                    val dashEffect = if (arc.isDashed) PathEffect.dashPathEffect(floatArrayOf(8f * baseScale, 5f * baseScale)) else null
                    if (arc.filled && options.showFill) {
                        drawArc(
                            color = arcCol.copy(alpha = 0.22f),
                            startAngle = arc.startAngle,
                            sweepAngle = arc.sweepAngle,
                            useCenter = arc.useCenter,
                            topLeft = Offset(centerScreen.x - rxPx, centerScreen.y - ryPx),
                            size = Size(rxPx * 2f, ryPx * 2f)
                        )
                    }
                    drawArc(
                        color = arcCol,
                        startAngle = arc.startAngle,
                        sweepAngle = arc.sweepAngle,
                        useCenter = arc.useCenter,
                        topLeft = Offset(centerScreen.x - rxPx, centerScreen.y - ryPx),
                        size = Size(rxPx * 2f, ryPx * 2f),
                        style = Stroke(width = 2.1f * baseScale, pathEffect = dashEffect, cap = StrokeCap.Round)
                    )
                    if (!arc.label.isNullOrBlank()) {
                        val midRad = (arc.startAngle + arc.sweepAngle / 2f) * PI / 180.0
                        val lx = centerScreen.x + (rxPx * 0.72f) * cos(midRad).toFloat()
                        val ly = centerScreen.y + (ryPx * 0.72f) * sin(midRad).toFloat()
                        drawNonOverlappingLabel(arc.label, lx, ly, labelPaint, cos(midRad).toFloat(), sin(midRad).toFloat())
                    }
                }

                // 6. Draw Lines with outward-projected collision-free midpoint labels
                spec.lines.forEach { line ->
                    val p1 = pointMap[line.from]
                    val p2 = pointMap[line.to]
                    if (p1 != null && p2 != null) {
                        val s1 = toScreen(p1.x, p1.y)
                        val s2 = toScreen(p2.x, p2.y)
                        val lineCol = parseHexColor(line.color) ?: primaryColor
                        val pathEffect = if (line.isDashed) {
                            PathEffect.dashPathEffect(floatArrayOf(8f * baseScale, 5f * baseScale))
                        } else null
                        drawLine(
                            color = lineCol,
                            start = s1,
                            end = s2,
                            strokeWidth = 2.2f * baseScale,
                            cap = StrokeCap.Round,
                            pathEffect = pathEffect
                        )

                        if (options.showSideLengths) {
                            val midX = (s1.x + s2.x) / 2f
                            val midY = (s1.y + s2.y) / 2f
                            val dx = s2.x - s1.x
                            val dy = s2.y - s1.y
                            val segLen = hypot(dx, dy).coerceAtLeast(1f)
                            // Perpendicular normal pointing away from shape centroid
                            var nx = -dy / segLen
                            var ny = dx / segLen
                            val toMidX = midX - centroid.x
                            val toMidY = midY - centroid.y
                            if (nx * toMidX + ny * toMidY < 0f) {
                                nx = -nx
                                ny = -ny
                            } else if (hypot(toMidX, toMidY) < 6f && ny > 0f) {
                                // Horizontal radius on centroid -> place cleanly ABOVE the radius line
                                nx = 0f
                                ny = -1f
                            }
                            val dist = hypot(p2.x - p1.x, p2.y - p1.y) / 10f
                            val labelText = line.length ?: line.label ?: String.format(Locale.US, "%.1f", dist)
                            drawNonOverlappingLabel(
                                text = labelText,
                                anchorX = midX + nx * 15f * baseScale,
                                anchorY = midY + ny * 15f * baseScale,
                                paint = labelPaint,
                                dirX = nx,
                                dirY = ny
                            )
                        }
                    }
                }

                // 7. Draw Vectors (Directed Arrows)
                spec.vectors.forEach { vec ->
                    val p1 = pointMap[vec.from]
                    val p2 = pointMap[vec.to]
                    if (p1 != null && p2 != null) {
                        val s1 = toScreen(p1.x, p1.y)
                        val s2 = toScreen(p2.x, p2.y)
                        val vecCol = parseHexColor(vec.color) ?: secondaryColor
                        drawArrow(s1, s2, vecCol, 2.4f * baseScale)
                        if (!vec.label.isNullOrBlank()) {
                            val midX = (s1.x + s2.x) / 2f
                            val midY = (s1.y + s2.y) / 2f
                            drawNonOverlappingLabel(vec.label, midX, midY - 14f * baseScale, labelPaint, 0f, -1f)
                        }
                    }
                }

                // 8. Draw Angle Arcs & Degree Values
                if (options.showAngles) {
                    spec.angles.forEach { angle ->
                        val v = pointMap[angle.vertex]
                        val p1 = pointMap[angle.p1]
                        val p2 = pointMap[angle.p2]
                        if (v != null && p1 != null && p2 != null) {
                            val sv = toScreen(v.x, v.y)
                            val sp1 = toScreen(p1.x, p1.y)
                            val sp2 = toScreen(p2.x, p2.y)
                            val deg = DiagramParser.calculateAngle(v, p1, p2)
                            val startAngle1 = (atan2(sp1.y - sv.y, sp1.x - sv.x) * 180.0 / PI).toFloat()
                            val startAngle2 = (atan2(sp2.y - sv.y, sp2.x - sv.x) * 180.0 / PI).toFloat()

                            var sweep = startAngle2 - startAngle1
                            if (sweep < 0f) sweep += 360f
                            if (sweep > 180f) sweep -= 360f

                            val arcRadius = 21f * baseScale
                            drawArc(
                                color = secondaryColor.copy(alpha = 0.85f),
                                startAngle = startAngle1,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = Offset(sv.x - arcRadius, sv.y - arcRadius),
                                size = Size(arcRadius * 2, arcRadius * 2),
                                style = Stroke(width = 1.8f * baseScale)
                            )

                            val midAngleRad = (startAngle1 + sweep / 2f) * (PI / 180.0)
                            val dirX = cos(midAngleRad).toFloat()
                            val dirY = sin(midAngleRad).toFloat()
                            val textX = sv.x + (arcRadius + 15f * baseScale) * dirX
                            val textY = sv.y + (arcRadius + 15f * baseScale) * dirY
                            drawNonOverlappingLabel(
                                text = "${deg.toInt()}°",
                                anchorX = textX,
                                anchorY = textY,
                                paint = anglePaint,
                                dirX = dirX,
                                dirY = dirY
                            )
                        }
                    }
                }

                // 9. Draw Draggable Points & Outward Vertex Labels last so dots stay crisp on top
                if (options.showPointDots || options.showPointLabels) {
                    points.forEachIndexed { idx, pt ->
                        val isDragged = idx == draggedPointIndex
                        val sc = toScreen(pt.x, pt.y)
                        val ptCol = parseHexColor(pt.color) ?: primaryColor

                        if (options.showPointDots) {
                            if (isDragged) {
                                drawCircle(
                                    color = ptCol.copy(alpha = 0.25f),
                                    radius = 18f * baseScale,
                                    center = sc
                                )
                            }
                            drawCircle(
                                color = Color.White,
                                radius = 7f * baseScale,
                                center = sc
                            )
                            drawCircle(
                                color = ptCol,
                                radius = 5f * baseScale,
                                center = sc
                            )
                        }

                        if (options.showPointLabels && pt.label.isNotBlank()) {
                            var rx = sc.x - centroid.x
                            var ry = sc.y - centroid.y
                            val rLen = hypot(rx, ry)
                            if (rLen < 6f) {
                                // Center point (like circle center O) -> place cleanly below-left away from horizontal radius
                                rx = -0.6f
                                ry = 1.0f
                            } else {
                                rx /= rLen
                                ry /= rLen
                            }
                            drawNonOverlappingLabel(
                                text = pt.label,
                                anchorX = sc.x + rx * 16f * baseScale,
                                anchorY = sc.y + ry * 16f * baseScale,
                                paint = pointPaint,
                                dirX = rx,
                                dirY = ry
                            )
                        }
                    }
                }
            }
        }

        // Live measurements summary bar (controlled by AI/user displayOptions.showFooter)
        if (options.showFooter && (spec.lines.isNotEmpty() || spec.angles.isNotEmpty())) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (options.showSideLengths) {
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
                                    text = "${p1.label}–${p2.label} = ${String.format(Locale.US, "%.1f", dist)} cm",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = onSurface,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                if (options.showAngles) {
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
    }
}

private fun DrawScope.drawArrow(
    start: Offset,
    end: Offset,
    color: Color,
    strokeWidth: Float
) {
    drawLine(
        color = color,
        start = start,
        end = end,
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
    val angle = atan2(end.y - start.y, end.x - start.x)
    val headLen = strokeWidth * 5f
    val spread = PI / 6.0
    val p1 = Offset(
        end.x - headLen * cos(angle - spread).toFloat(),
        end.y - headLen * sin(angle - spread).toFloat()
    )
    val p2 = Offset(
        end.x - headLen * cos(angle + spread).toFloat(),
        end.y - headLen * sin(angle + spread).toFloat()
    )
    val head = Path().apply {
        moveTo(end.x, end.y)
        lineTo(p1.x, p1.y)
        lineTo(p2.x, p2.y)
        close()
    }
    drawPath(head, color = color)
}

private fun parseHexColor(raw: String?): Color? {
    val clean = raw?.trim()?.takeIf { it.startsWith("#") } ?: return null
    return runCatching { Color(android.graphics.Color.parseColor(clean)) }.getOrNull()
}

private val svgNumberRegex = Regex("""[-+]?(?:\d*\.\d+|\d+)""")
private val svgTokenRegex = Regex("""[MmLlHhVvQqCcZz]|[-+]?(?:\d*\.\d+|\d+)""")

private fun parseSvgNumbersBounds(d: String): List<Pair<Float, Float>> {
    val nums = svgNumberRegex.findAll(d).mapNotNull { it.value.toFloatOrNull() }.toList()
    val pts = mutableListOf<Pair<Float, Float>>()
    var i = 0
    while (i + 1 < nums.size) {
        pts += nums[i] to nums[i + 1]
        i += 2
    }
    return pts
}

private fun buildTransformedSvgPath(
    d: String,
    fit: ViewportFit,
    evenOdd: Boolean
): Path {
    val path = Path().apply {
        fillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
    }
    val tokens = svgTokenRegex.findAll(d).map { it.value }.toList()
    var i = 0
    var curX = 0f
    var curY = 0f
    var startX = 0f
    var startY = 0f
    var cmd = 'M'

    fun sx(x: Float) = x * fit.scale + fit.offsetX
    fun sy(y: Float) = y * fit.scale + fit.offsetY
    fun nextFloat(): Float? = tokens.getOrNull(i)?.toFloatOrNull()?.also { i++ }

    while (i < tokens.size) {
        val tok = tokens[i]
        if (tok.length == 1 && tok[0].isLetter()) {
            cmd = tok[0]
            i++
            if (cmd == 'Z' || cmd == 'z') {
                path.close()
                curX = startX
                curY = startY
                continue
            }
        }
        when (cmd) {
            'M', 'm' -> {
                val nx = nextFloat() ?: break
                val ny = nextFloat() ?: break
                curX = if (cmd == 'm') curX + nx else nx
                curY = if (cmd == 'm') curY + ny else ny
                startX = curX
                startY = curY
                path.moveTo(sx(curX), sy(curY))
                cmd = if (cmd == 'm') 'l' else 'L'
            }
            'L', 'l' -> {
                val nx = nextFloat() ?: break
                val ny = nextFloat() ?: break
                curX = if (cmd == 'l') curX + nx else nx
                curY = if (cmd == 'l') curY + ny else ny
                path.lineTo(sx(curX), sy(curY))
            }
            'H', 'h' -> {
                val nx = nextFloat() ?: break
                curX = if (cmd == 'h') curX + nx else nx
                path.lineTo(sx(curX), sy(curY))
            }
            'V', 'v' -> {
                val ny = nextFloat() ?: break
                curY = if (cmd == 'v') curY + ny else ny
                path.lineTo(sx(curX), sy(curY))
            }
            'Q', 'q' -> {
                val x1 = nextFloat() ?: break
                val y1 = nextFloat() ?: break
                val x2 = nextFloat() ?: break
                val y2 = nextFloat() ?: break
                val ax1 = if (cmd == 'q') curX + x1 else x1
                val ay1 = if (cmd == 'q') curY + y1 else y1
                val ax2 = if (cmd == 'q') curX + x2 else x2
                val ay2 = if (cmd == 'q') curY + y2 else y2
                path.quadraticTo(sx(ax1), sy(ay1), sx(ax2), sy(ay2))
                curX = ax2
                curY = ay2
            }
            'C', 'c' -> {
                val x1 = nextFloat() ?: break
                val y1 = nextFloat() ?: break
                val x2 = nextFloat() ?: break
                val y2 = nextFloat() ?: break
                val x3 = nextFloat() ?: break
                val y3 = nextFloat() ?: break
                val ax1 = if (cmd == 'c') curX + x1 else x1
                val ay1 = if (cmd == 'c') curY + y1 else y1
                val ax2 = if (cmd == 'c') curX + x2 else x2
                val ay2 = if (cmd == 'c') curY + y2 else y2
                val ax3 = if (cmd == 'c') curX + x3 else x3
                val ay3 = if (cmd == 'c') curY + y3 else y3
                path.cubicTo(sx(ax1), sy(ay1), sx(ax2), sy(ay2), sx(ax3), sy(ay3))
                curX = ax3
                curY = ay3
            }
            else -> i++
        }
    }
    return path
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

private fun DrawScope.drawTreeNode(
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

    drawRoundRect(
        color = primaryColor,
        topLeft = Offset(center.x - nodeWidth / 2, center.y - nodeHeight / 2),
        size = Size(nodeWidth, nodeHeight),
        cornerRadius = CornerRadius(8f * scale, 8f * scale),
        style = Stroke(width = 1.8f * scale)
    )

    drawRoundRect(
        color = surfaceColor,
        topLeft = Offset(center.x - nodeWidth / 2 + scale, center.y - nodeHeight / 2 + scale),
        size = Size(nodeWidth - 2f * scale, nodeHeight - 2f * scale),
        cornerRadius = CornerRadius(7f * scale, 7f * scale)
    )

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
