package com.neuron.ai.ui.chat.diagram

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

private val CHART_PALETTE = listOf(
    Color(0xFF3B82F6),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFF8B5CF6),
    Color(0xFFEC4899),
    Color(0xFF06B6D4),
    Color(0xFFEF4444)
)

@Composable
fun InteractiveChartCard(
    typeHint: String,
    rawJson: String,
    modifier: Modifier = Modifier
) {
    val spec = remember(typeHint, rawJson) {
        ChartAndMindMapParser.parseChart(typeHint, rawJson)
    }
    if (spec == null) {
        Text(
            text = rawJson,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    var activeKind by remember(spec) { mutableStateOf(spec.kind) }
    var selectedIdx by remember(spec) { mutableIntStateOf(-1) }
    val animProgress = remember(spec, activeKind) { Animatable(0f) }

    LaunchedEffect(spec, activeKind) {
        animProgress.snapTo(0f)
        animProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing)
        )
    }

    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)

    Surface(
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = spec.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row {
                    IconButton(
                        onClick = { activeKind = ChartKind.BAR },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            Icons.Outlined.BarChart,
                            contentDescription = "Bar chart",
                            tint = if (activeKind == ChartKind.BAR) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { activeKind = ChartKind.LINE },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            Icons.Outlined.ShowChart,
                            contentDescription = "Line chart",
                            tint = if (activeKind == ChartKind.LINE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (spec.series.size == 1) {
                        IconButton(
                            onClick = {
                                activeKind = if (activeKind == ChartKind.DONUT) ChartKind.PIE else ChartKind.DONUT
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Outlined.DonutLarge,
                                contentDescription = "Donut chart",
                                tint = if (activeKind == ChartKind.PIE || activeKind == ChartKind.DONUT) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            if (selectedIdx in spec.labels.indices) {
                val lbl = spec.labels[selectedIdx]
                val details = spec.series.joinToString(" · ") { s ->
                    val v = s.values.getOrNull(selectedIdx) ?: 0f
                    val formatted = formatChartVal(v, spec.unit)
                    if (spec.series.size > 1) "${s.name}: $formatted" else formatted
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
                ) {
                    Text(
                        text = "$lbl — $details",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            } else {
                Spacer(Modifier.height(6.dp))
            }

            when (activeKind) {
                ChartKind.BAR -> {
                    BarChartCanvas(
                        spec = spec,
                        progress = animProgress.value,
                        selectedIdx = selectedIdx,
                        labelColorArgb = labelColor,
                        gridColor = gridColor,
                        onSelect = { idx -> selectedIdx = if (selectedIdx == idx) -1 else idx }
                    )
                }
                ChartKind.LINE -> {
                    LineChartCanvas(
                        spec = spec,
                        progress = animProgress.value,
                        selectedIdx = selectedIdx,
                        labelColorArgb = labelColor,
                        gridColor = gridColor,
                        onSelect = { idx -> selectedIdx = if (selectedIdx == idx) -1 else idx }
                    )
                }
                ChartKind.PIE, ChartKind.DONUT -> {
                    PieOrDonutCanvas(
                        spec = spec,
                        isDonut = activeKind == ChartKind.DONUT,
                        progress = animProgress.value,
                        selectedIdx = selectedIdx,
                        onSelect = { idx -> selectedIdx = if (selectedIdx == idx) -1 else idx }
                    )
                }
            }

            // Legend
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (activeKind == ChartKind.PIE || activeKind == ChartKind.DONUT) {
                    val vals = spec.series.firstOrNull()?.values.orEmpty()
                    val total = vals.sum().takeIf { it > 0f } ?: 1f
                    spec.labels.forEachIndexed { idx, lbl ->
                        val color = CHART_PALETTE[idx % CHART_PALETTE.size]
                        val pct = ((vals.getOrNull(idx) ?: 0f) / total * 100f).toInt()
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                            Text("$lbl ($pct%)", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                } else {
                    spec.series.forEachIndexed { idx, s ->
                        val color = CHART_PALETTE[idx % CHART_PALETTE.size]
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                            Text(s.name, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BarChartCanvas(
    spec: ChartSpec,
    progress: Float,
    selectedIdx: Int,
    labelColorArgb: Int,
    gridColor: Color,
    onSelect: (Int) -> Unit
) {
    val maxVal = spec.series.flatMap { it.values }.maxOrNull()?.coerceAtLeast(1f) ?: 1f
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .pointerInput(spec) {
                detectTapGestures { offset ->
                    val count = spec.labels.size.coerceAtLeast(1)
                    val idx = ((offset.x / size.width) * count).toInt().coerceIn(0, count - 1)
                    onSelect(idx)
                }
            }
    ) {
        val leftPad = 14.dp.toPx()
        val bottomPad = 26.dp.toPx()
        val topPad = 12.dp.toPx()
        val plotW = size.width - leftPad * 2
        val plotH = size.height - bottomPad - topPad

        for (i in 0..3) {
            val y = topPad + (plotH * i / 3f)
            drawLine(gridColor, Offset(leftPad, y), Offset(size.width - leftPad, y), strokeWidth = 1.dp.toPx())
        }

        val count = spec.labels.size.coerceAtLeast(1)
        val groupW = plotW / count
        val sCount = spec.series.size.coerceAtLeast(1)
        val barGap = 4.dp.toPx()
        val barW = ((groupW * 0.72f) - barGap * (sCount - 1)).coerceAtLeast(6.dp.toPx()) / sCount

        val textPaint = Paint().apply {
            color = labelColorArgb
            textSize = 10.sp.toPx()
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }

        spec.labels.forEachIndexed { idx, lbl ->
            val groupStart = leftPad + idx * groupW + groupW * 0.14f
            spec.series.forEachIndexed { sIdx, s ->
                val v = s.values.getOrNull(idx) ?: 0f
                val h = ((v / maxVal).coerceIn(0f, 1f)) * plotH * progress
                val x = groupStart + sIdx * (barW + barGap)
                val y = topPad + plotH - h
                val baseColor = CHART_PALETTE[(if (sCount == 1) idx else sIdx) % CHART_PALETTE.size]
                val alpha = if (selectedIdx == -1 || selectedIdx == idx) 1f else 0.4f
                drawRoundRect(
                    color = baseColor.copy(alpha = alpha),
                    topLeft = Offset(x, y),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                )
            }
            val cx = leftPad + idx * groupW + groupW / 2f
            drawContext.canvas.nativeCanvas.drawText(
                lbl.take(8),
                cx,
                size.height - 6.dp.toPx(),
                textPaint
            )
        }
    }
}

@Composable
private fun LineChartCanvas(
    spec: ChartSpec,
    progress: Float,
    selectedIdx: Int,
    labelColorArgb: Int,
    gridColor: Color,
    onSelect: (Int) -> Unit
) {
    val maxVal = spec.series.flatMap { it.values }.maxOrNull()?.coerceAtLeast(1f) ?: 1f
    val minVal = spec.series.flatMap { it.values }.minOrNull()?.coerceAtMost(0f) ?: 0f
    val span = (maxVal - minVal).coerceAtLeast(1f)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .pointerInput(spec) {
                detectTapGestures { offset ->
                    val count = spec.labels.size.coerceAtLeast(1)
                    val idx = ((offset.x / size.width) * count).toInt().coerceIn(0, count - 1)
                    onSelect(idx)
                }
            }
    ) {
        val padH = 20.dp.toPx()
        val bottomPad = 26.dp.toPx()
        val topPad = 14.dp.toPx()
        val plotW = size.width - padH * 2
        val plotH = size.height - bottomPad - topPad

        for (i in 0..3) {
            val y = topPad + (plotH * i / 3f)
            drawLine(gridColor, Offset(padH, y), Offset(size.width - padH, y), strokeWidth = 1.dp.toPx())
        }

        val count = spec.labels.size.coerceAtLeast(1)
        val stepX = if (count > 1) plotW / (count - 1) else 0f

        spec.series.forEachIndexed { sIdx, s ->
            val color = CHART_PALETTE[sIdx % CHART_PALETTE.size]
            val pts = s.values.mapIndexed { idx, v ->
                val x = padH + idx * stepX
                val ratio = ((v - minVal) / span).coerceIn(0f, 1f) * progress
                val y = topPad + plotH - ratio * plotH
                Offset(x, y)
            }
            if (pts.size >= 2) {
                val path = Path().apply {
                    moveTo(pts.first().x, pts.first().y)
                    for (i in 1 until pts.size) {
                        val prev = pts[i - 1]
                        val curr = pts[i]
                        val cx = (prev.x + curr.x) / 2f
                        cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
                    }
                }
                drawPath(path, color = color, style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round))

                if (spec.series.size == 1) {
                    val fillPath = Path().apply {
                        addPath(path)
                        lineTo(pts.last().x, topPad + plotH)
                        lineTo(pts.first().x, topPad + plotH)
                        close()
                    }
                    drawPath(
                        fillPath,
                        brush = Brush.verticalGradient(listOf(color.copy(alpha = 0.25f), Color.Transparent))
                    )
                }
            }
            pts.forEachIndexed { idx, p ->
                val radius = if (selectedIdx == idx) 6.dp.toPx() else 4.dp.toPx()
                drawCircle(color, radius = radius, center = p)
                drawCircle(Color.White, radius = radius * 0.45f, center = p)
            }
        }

        val textPaint = Paint().apply {
            color = labelColorArgb
            textSize = 10.sp.toPx()
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }
        val stride = maxOf(1, count / 6)
        spec.labels.forEachIndexed { idx, lbl ->
            if (idx % stride == 0 || idx == count - 1) {
                val x = if (count > 1) padH + idx * stepX else size.width / 2f
                drawContext.canvas.nativeCanvas.drawText(lbl.take(7), x, size.height - 6.dp.toPx(), textPaint)
            }
        }
    }
}

@Composable
private fun PieOrDonutCanvas(
    spec: ChartSpec,
    isDonut: Boolean,
    progress: Float,
    selectedIdx: Int,
    onSelect: (Int) -> Unit
) {
    val values = spec.series.firstOrNull()?.values.orEmpty()
    val total = values.sum().takeIf { it > 0f } ?: 1f

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .pointerInput(spec) {
                detectTapGestures { offset ->
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val dx = offset.x - cx
                    val dy = offset.y - cy
                    if (hypot(dx, dy) > min(cx, cy)) return@detectTapGestures
                    var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
                    if (deg < 0f) deg += 360f
                    var acc = 0f
                    values.forEachIndexed { idx, v ->
                        val sweep = (v / total) * 360f
                        if (deg in acc..(acc + sweep)) {
                            onSelect(idx)
                            return@detectTapGestures
                        }
                        acc += sweep
                    }
                }
            }
    ) {
        val diameter = min(size.width, size.height) * 0.8f
        val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
        var startAngle = -90f
        values.forEachIndexed { idx, v ->
            val sweep = (v / total) * 360f * progress
            val color = CHART_PALETTE[idx % CHART_PALETTE.size]
            val expand = if (selectedIdx == idx) 8.dp.toPx() else 0f
            val alpha = if (selectedIdx == -1 || selectedIdx == idx) 1f else 0.45f
            if (isDonut) {
                drawArc(
                    color = color.copy(alpha = alpha),
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(topLeft.x - expand / 2f, topLeft.y - expand / 2f),
                    size = Size(diameter + expand, diameter + expand),
                    style = Stroke(width = 34.dp.toPx(), cap = StrokeCap.Butt)
                )
            } else {
                drawArc(
                    color = color.copy(alpha = alpha),
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = true,
                    topLeft = Offset(topLeft.x - expand / 2f, topLeft.y - expand / 2f),
                    size = Size(diameter + expand, diameter + expand)
                )
            }
            startAngle += sweep
        }
    }
}

private fun formatChartVal(value: Float, unit: String): String {
    val num = if (value % 1f == 0f) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
    return if (unit.isNotBlank()) "$num$unit" else num
}
