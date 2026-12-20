package com.neuron.ai.ui.chat.diagram

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.neuron.ai.core.diagram.NativeTransform
import com.neuron.ai.core.diagram.NativeVectorDiagramParser
import com.neuron.ai.core.diagram.NativeVectorScene
import com.neuron.ai.core.diagram.VectorPrimitive
import com.neuron.ai.ui.components.ConfigureFullscreenDialogWindow
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Seamless native Compose renderer for universal `<svg>` scenes and `mermaid` diagrams.
 * Blends directly with the chat surface palette (dark & light mode aware), with optional
 * fullscreen pinch-free expansion.
 */
@Composable
fun NativeVectorDiagramCard(
    kind: String,
    rawContent: String,
    modifier: Modifier = Modifier
) {
    val scene = remember(kind, rawContent) { NativeVectorDiagramParser.parse(kind, rawContent) }
    var showFullscreen by remember { mutableStateOf(false) }

    if (scene == null) {
        val trimmed = rawContent.trim()
        val isStreaming = trimmed.isNotEmpty() && !trimmed.contains("</svg>", ignoreCase = true)
        if (isStreaming && kind.equals("svg", ignoreCase = true)) {
            Surface(
                modifier = modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.md),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
            ) {
                Text(
                    text = "Drawing diagram…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(Spacing.md)
                )
            }
        }
        return
    }

    val shape = RoundedCornerShape(Radius.md)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f), shape)
    ) {
        val maxW = maxWidth.coerceAtLeast(180.dp)
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                    contentAlignment = Alignment.Center
                ) {
                    NativeVectorCanvas(scene = scene, maxWidthDp = maxW - Spacing.md)
                }
                IconButton(
                    onClick = { showFullscreen = true },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp)
                        .size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fullscreen,
                        contentDescription = "Expand diagram",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            if (!scene.title.isNullOrBlank()) {
                Text(
                    text = scene.title,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Spacing.md, end = Spacing.md, bottom = 8.dp)
                )
            }
        }
    }

    if (showFullscreen) {
        Dialog(
            onDismissRequest = { showFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            ConfigureFullscreenDialogWindow(backgroundColor = MaterialTheme.colorScheme.surface)
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = scene.title ?: "Diagram",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showFullscreen = false }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close")
                        }
                    }
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(Spacing.lg),
                        contentAlignment = Alignment.Center
                    ) {
                        NativeVectorCanvas(
                            scene = scene,
                            maxWidthDp = maxOf(maxWidth, 420.dp),
                            fullscreenScale = 1.45f
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NativeVectorCanvas(
    scene: NativeVectorScene,
    maxWidthDp: Dp,
    fullscreenScale: Float = 1f
) {
    val isDark = LocalAppDarkMode.current
    val inkColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary
    val surfaceColor = MaterialTheme.colorScheme.surface
    val haloColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    val aspect = (scene.viewBoxWidth / max(1f, scene.viewBoxHeight)).coerceIn(0.35f, 3.2f)
    val targetW = (maxWidthDp * fullscreenScale).coerceIn(200.dp, 720.dp)
    val targetH = (targetW / aspect).coerceIn(130.dp, 540.dp * fullscreenScale)

    val parsedPaths = remember(scene) {
        scene.shapes.mapIndexedNotNull { idx, shape ->
            if (shape is VectorPrimitive.PathShape) {
                idx to runCatching { PathParser().parsePathString(shape.d).toPath() }.getOrNull()
            } else null
        }.toMap()
    }

    Canvas(modifier = Modifier.size(width = targetW, height = targetH)) {
        val sx = size.width / max(1f, scene.viewBoxWidth)
        val sy = size.height / max(1f, scene.viewBoxHeight)
        val uniformScale = minOf(sx, sy)
        val offsetX = (size.width - scene.viewBoxWidth * uniformScale) / 2f - scene.viewBoxX * uniformScale
        val offsetY = (size.height - scene.viewBoxHeight * uniformScale) / 2f - scene.viewBoxY * uniformScale

        withTransform({
            translate(left = offsetX, top = offsetY)
            scale(scaleX = uniformScale, scaleY = uniformScale, pivot = Offset.Zero)
        }) {
            scene.shapes.forEachIndexed { idx, prim ->
                fun resolveColor(token: String?): Color? = resolveSvgColor(
                    token = token,
                    isDark = isDark,
                    inkColor = inkColor,
                    mutedColor = mutedColor,
                    accentColor = accentColor,
                    surfaceColor = surfaceColor
                )?.let { it.copy(alpha = (it.alpha * prim.opacity).coerceIn(0f, 1f)) }

                fun strokeStyle(sw: Float, dash: List<Float>): Stroke = Stroke(
                    width = sw.coerceAtLeast(0.8f),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = if (dash.isNotEmpty()) PathEffect.dashPathEffect(dash.toFloatArray(), 0f) else null
                )

                fun applyPrim(tf: NativeTransform, block: DrawScope.() -> Unit) {
                    if (tf == NativeTransform()) {
                        block()
                    } else {
                        withTransform({
                            if (tf.translateX != 0f || tf.translateY != 0f) {
                                translate(tf.translateX, tf.translateY)
                            }
                            if (tf.rotateDeg != 0f) {
                                rotate(tf.rotateDeg, pivot = Offset(tf.rotateCx, tf.rotateCy))
                            }
                            if (tf.scaleX != 1f || tf.scaleY != 1f) {
                                scale(tf.scaleX, tf.scaleY, pivot = Offset.Zero)
                            }
                        }) { block() }
                    }
                }

                when (prim) {
                    is VectorPrimitive.PathShape -> {
                        val path = parsedPaths[idx] ?: return@forEachIndexed
                        applyPrim(prim.transform) {
                            resolveColor(prim.fill)?.let { drawPath(path, color = it, style = Fill) }
                            resolveColor(prim.stroke)?.let {
                                drawPath(path, color = it, style = strokeStyle(prim.strokeWidth, prim.dashArray))
                            }
                        }
                    }

                    is VectorPrimitive.RectShape -> applyPrim(prim.transform) {
                        val tl = Offset(prim.x, prim.y)
                        val sz = Size(prim.width, prim.height)
                        val cr = CornerRadius(prim.rx, prim.ry)
                        resolveColor(prim.fill)?.let {
                            drawRoundRect(color = it, topLeft = tl, size = sz, cornerRadius = cr, style = Fill)
                        }
                        resolveColor(prim.stroke)?.let {
                            drawRoundRect(
                                color = it,
                                topLeft = tl,
                                size = sz,
                                cornerRadius = cr,
                                style = strokeStyle(prim.strokeWidth, prim.dashArray)
                            )
                        }
                    }

                    is VectorPrimitive.CircleShape -> applyPrim(prim.transform) {
                        val c = Offset(prim.cx, prim.cy)
                        resolveColor(prim.fill)?.let { drawCircle(color = it, radius = prim.r, center = c, style = Fill) }
                        resolveColor(prim.stroke)?.let {
                            drawCircle(
                                color = it,
                                radius = prim.r,
                                center = c,
                                style = strokeStyle(prim.strokeWidth, prim.dashArray)
                            )
                        }
                    }

                    is VectorPrimitive.EllipseShape -> applyPrim(prim.transform) {
                        val tl = Offset(prim.cx - prim.rx, prim.cy - prim.ry)
                        val sz = Size(prim.rx * 2f, prim.ry * 2f)
                        resolveColor(prim.fill)?.let { drawOval(color = it, topLeft = tl, size = sz, style = Fill) }
                        resolveColor(prim.stroke)?.let {
                            drawOval(
                                color = it,
                                topLeft = tl,
                                size = sz,
                                style = strokeStyle(prim.strokeWidth, prim.dashArray)
                            )
                        }
                    }

                    is VectorPrimitive.LineShape -> applyPrim(prim.transform) {
                        val col = resolveColor(prim.stroke) ?: inkColor
                        val p1 = Offset(prim.x1, prim.y1)
                        val p2 = Offset(prim.x2, prim.y2)
                        drawLine(
                            color = col,
                            start = p1,
                            end = p2,
                            strokeWidth = prim.strokeWidth.coerceAtLeast(0.8f),
                            cap = StrokeCap.Round,
                            pathEffect = if (prim.dashArray.isNotEmpty()) PathEffect.dashPathEffect(prim.dashArray.toFloatArray(), 0f) else null
                        )
                        if (prim.arrowEnd) {
                            drawArrowHead(p1, p2, col, prim.strokeWidth)
                        }
                    }

                    is VectorPrimitive.PolyShape -> applyPrim(prim.transform) {
                        val path = Path().apply {
                            val first = prim.points.first()
                            moveTo(first.first, first.second)
                            for (i in 1 until prim.points.size) {
                                lineTo(prim.points[i].first, prim.points[i].second)
                            }
                            if (prim.closed) close()
                        }
                        if (prim.closed) {
                            resolveColor(prim.fill)?.let { drawPath(path, color = it, style = Fill) }
                        }
                        resolveColor(prim.stroke)?.let { col ->
                            drawPath(path, color = col, style = strokeStyle(prim.strokeWidth, prim.dashArray))
                            if (prim.arrowEnd && prim.points.size >= 2) {
                                val a = prim.points[prim.points.lastIndex - 1]
                                val b = prim.points.last()
                                drawArrowHead(Offset(a.first, a.second), Offset(b.first, b.second), col, prim.strokeWidth)
                            }
                        }
                    }

                    is VectorPrimitive.TextShape -> applyPrim(prim.transform) {
                        val col = resolveColor(prim.fill) ?: inkColor
                        // Keep viewBox font coordinates crisp regardless of screen density scaling
                        val spSize = with(density) { prim.fontSize.toSp() }
                        val layout = textMeasurer.measure(
                            text = prim.text,
                            style = TextStyle(
                                fontSize = spSize,
                                fontWeight = if (prim.bold) FontWeight.SemiBold else FontWeight.Normal,
                                color = col
                            )
                        )
                        val x = when (prim.anchor) {
                            "middle" -> prim.x - layout.size.width / 2f
                            "end" -> prim.x - layout.size.width
                            else -> prim.x
                        }
                        val y = prim.y - layout.size.height * 0.55f
                        if (prim.text.length <= 4) {
                            drawRoundRect(
                                color = haloColor,
                                topLeft = Offset(x - 3f, y - 1f),
                                size = Size(layout.size.width + 6f, layout.size.height + 2f),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                        }
                        drawText(layout, topLeft = Offset(x, y))
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawArrowHead(from: Offset, to: Offset, color: Color, strokeWidth: Float) {
    val angle = atan2(to.y - from.y, to.x - from.x)
    val len = max(7.5f, strokeWidth * 3.6f)
    val spread = (26.0 * PI / 180.0).toFloat()
    val xA = to.x - len * cos(angle - spread)
    val yA = to.y - len * sin(angle - spread)
    val xB = to.x - len * cos(angle + spread)
    val yB = to.y - len * sin(angle + spread)
    val head = Path().apply {
        moveTo(to.x, to.y)
        lineTo(xA, yA)
        lineTo(xB, yB)
        close()
    }
    drawPath(head, color = color, style = Fill)
}

private fun resolveSvgColor(
    token: String?,
    isDark: Boolean,
    inkColor: Color,
    mutedColor: Color,
    accentColor: Color,
    surfaceColor: Color
): Color? {
    val raw = token?.trim()?.lowercase() ?: return null
    return when (raw) {
        "none", "transparent" -> null
        "currentcolor", "inherit" -> inkColor
        "accent", "primary" -> accentColor
        "muted", "secondary" -> mutedColor
        "surface", "bg" -> surfaceColor
        "black", "#000", "#000000", "#111", "#111827", "#0f172a" -> if (isDark) inkColor else Color(0xFF0F172A)
        "white", "#fff", "#ffffff" -> if (isDark) Color(0xFFE5E7EB) else Color.White
        "red" -> Color(0xFFEF4444)
        "blue" -> Color(0xFF3B82F6)
        "green" -> Color(0xFF10B981)
        "orange" -> Color(0xFFF59E0B)
        "purple" -> Color(0xFF8B5CF6)
        "gray", "grey" -> mutedColor
        else -> if (raw.startsWith("#")) {
            val hex = raw.removePrefix("#")
            val parsed = when (hex.length) {
                3 -> {
                    val r = hex[0]; val g = hex[1]; val b = hex[2]
                    "FF$r$r$g$g$b$b".toLongOrNull(16)
                }
                6 -> "FF$hex".toLongOrNull(16)
                8 -> hex.toLongOrNull(16)
                else -> null
            }
            parsed?.let { Color(it) } ?: inkColor
        } else null
    }
}
