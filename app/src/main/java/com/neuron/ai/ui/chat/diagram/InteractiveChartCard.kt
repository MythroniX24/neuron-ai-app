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
import androidx.compose.ui.graphics.PathEffect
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
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val CHART_PALETTE = listOf(
    Color(0xFF3B82F6),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFF8B5CF6),
    Color(0xFFEC4899),
    Color(0xFF06B6D4),
    Color(0xFFEF4444)
)

private fun parseChartColor(hex: String?, fallbackIdx: Int): Color {
    val clean = hex?.trim()?.removePrefix("#")?.takeIf { it.length == 6 || it.length == 8 }
    if (clean != null) {
        val parsed = clean.toLongOrNull(16)
        if (parsed != null) {
            val argb = if (clean.length == 6) (0xFF000000L or parsed) else parsed
            return Color(argb.toInt())
        }
    }
    return CHART_PALETTE[fallbackIdx % CHART_PALETTE.size]
}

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
            animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing)
        )
    }

    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val strongTextColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLow
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val chartHeight = (spec.heightDp ?: if (activeKind == ChartKind.HORIZONTAL_BAR) {
        (spec.labels.size * 38 + 44).coerceIn(190, 380)
    } else 224).dp

    Surface(
        shape = RoundedCornerShape(Radius.lg),
        color = surfaceColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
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
                if (activeKind in setOf(ChartKind.BAR, ChartKind.LINE, ChartKind.AREA, ChartKind.PIE, ChartKind.DONUT)) {
                    Row {
                        IconButton(
                            onClick = { activeKind = ChartKind.BAR },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Outlined.BarChart,
                                contentDescription = "Bar chart",
                                tint = if (activeKind == ChartKind.BAR) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                activeKind = if (spec.kind == ChartKind.AREA) ChartKind.AREA else ChartKind.LINE
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Outlined.ShowChart,
                                contentDescription = "Line chart",
                                tint = if (activeKind == ChartKind.LINE || activeKind == ChartKind.AREA) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        if (spec.series.size == 1) {
                            IconButton(
                                onClick = {
                                    activeKind = if (activeKind == ChartKind.DONUT) ChartKind.PIE else ChartKind.DONUT
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.DonutLarge,
                                    contentDescription = "Pie or donut chart",
                                    tint = if (activeKind == ChartKind.PIE || activeKind == ChartKind.DONUT) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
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
                    modifier = Modifier.padding(top = 6.dp, bottom = 6.dp)
                ) {
                    Text(
                        text = "$lbl — $details",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }

            when (activeKind) {
                ChartKind.BAR, ChartKind.STACKED_BAR -> {
                    BarChartCanvas(
                        spec = spec,
                        stacked = activeKind == ChartKind.STACKED_BAR,
                        heightDp = chartHeight,
                        progress = animProgress.value,
                        selectedIdx = selectedIdx,
                        labelColorArgb = labelColor,
                        strongTextArgb = strongTextColor,
                        gridColor = gridColor,
                        onSelect = { idx -> selectedIdx = if (selectedIdx == idx) -1 else idx }
                    )
                }
                ChartKind.HORIZONTAL_BAR -> {
                    HorizontalBarChartCanvas(
                        spec = spec,
                        heightDp = chartHeight,
                        progress = animProgress.value,
                        selectedIdx = selectedIdx,
                        labelColorArgb = labelColor,
                        strongTextArgb = strongTextColor,
                        gridColor = gridColor,
                        onSelect = { idx -> selectedIdx = if (selectedIdx == idx) -1 else idx }
                    )
                }
                ChartKind.LINE, ChartKind.AREA -> {
                    LineOrAreaChartCanvas(
                        spec = spec,
                        fillArea = activeKind == ChartKind.AREA || spec.series.size == 1,
                        heightDp = chartHeight,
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
                        heightDp = chartHeight,
                        progress = animProgress.value,
                        selectedIdx = selectedIdx,
                        surfaceColor = surfaceColor,
                        strongTextArgb = strongTextColor,
                        labelColorArgb = labelColor,
                        onSelect = { idx -> selectedIdx = if (selectedIdx == idx) -1 else idx }
                    )
                }
                ChartKind.RADAR -> {
                    RadarChartCanvas(
                        spec = spec,
                        heightDp = chartHeight,
                        progress = animProgress.value,
                        labelColorArgb = labelColor,
                        gridColor = gridColor
                    )
                }
                ChartKind.SCATTER -> {
                    ScatterChartCanvas(
                        spec = spec,
                        heightDp = chartHeight,
                        progress = animProgress.value,
                        selectedIdx = selectedIdx,
                        labelColorArgb = labelColor,
                        gridColor = gridColor,
                        onSelect = { idx -> selectedIdx = if (selectedIdx == idx) -1 else idx }
                    )
                }
            }

            if (spec.xLabel != null || spec.yLabel != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = spec.yLabel?.let { "Y: $it" }.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = spec.xLabel?.let { "X: $it" }.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (spec.showLegend) {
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
                            val color = parseChartColor(spec.pointColors.getOrNull(idx), idx)
                            val pct = ((vals.getOrNull(idx) ?: 0f) / total * 100f).toInt()
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                                Text("$lbl ($pct%)", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    } else {
                        spec.series.forEachIndexed { idx, s ->
                            val color = parseChartColor(s.colorHex, idx)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                                Text(s.name, style = MaterialTheme.typography.labelSmall)
                            }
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
    stacked: Boolean,
    heightDp: androidx.compose.ui.unit.Dp,
    progress: Float,
    selectedIdx: Int,
    labelColorArgb: Int,
    strongTextArgb: Int,
    gridColor: Color,
    onSelect: (Int) -> Unit
) {
    val count = spec.labels.size.coerceAtLeast(1)
    val rawMax = if (stacked) {
        (0 until count).maxOfOrNull { idx ->
            spec.series.sumOf { (it.values.getOrNull(idx) ?: 0f).toDouble() }.toFloat()
        } ?: 1f
    } else {
        spec.series.flatMap { it.values }.maxOrNull() ?: 1f
    }
    val maxVal = (spec.maxValue ?: rawMax).coerceAtLeast(1f)
    val minVal = (spec.minValue ?: 0f).coerceAtMost(0f)
    val span = (maxVal - minVal).coerceAtLeast(1f)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
            .pointerInput(spec) {
                detectTapGestures { offset ->
                    val leftPad = 40.dp.toPx()
                    val rightPad = 10.dp.toPx()
                    val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                    val relX = (offset.x - leftPad).coerceIn(0f, plotW - 1f)
                    val idx = ((relX / plotW) * count).toInt().coerceIn(0, count - 1)
                    onSelect(idx)
                }
            }
    ) {
        val leftPad = 40.dp.toPx()
        val rightPad = 10.dp.toPx()
        val bottomPad = 26.dp.toPx()
        val topPad = if (spec.showValues) 20.dp.toPx() else 12.dp.toPx()
        val plotW = size.width - leftPad - rightPad
        val plotH = size.height - bottomPad - topPad

        val yPaint = Paint().apply {
            color = labelColorArgb
            textSize = 9.5.sp.toPx()
            textAlign = Paint.Align.RIGHT
            isAntiAlias = true
        }
        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
        for (i in 0..3) {
            val frac = i / 3f
            val y = topPad + plotH * frac
            if (spec.showGrid) {
                drawLine(
                    color = gridColor,
                    start = Offset(leftPad, y),
                    end = Offset(size.width - rightPad, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = if (i < 3) dashEffect else null
                )
            }
            val tickVal = maxVal - span * frac
            drawContext.canvas.nativeCanvas.drawText(
                formatCompactTick(tickVal, spec.unit),
                leftPad - 5.dp.toPx(),
                y + 3.dp.toPx(),
                yPaint
            )
        }

        val groupW = plotW / count
        val sCount = spec.series.size.coerceAtLeast(1)
        val xPaint = Paint().apply {
            color = labelColorArgb
            textSize = 10.sp.toPx()
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }
        val valPaint = Paint().apply {
            color = strongTextArgb
            textSize = 9.5.sp.toPx()
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            isAntiAlias = true
        }

        if (stacked) {
            val barW = (groupW * 0.56f).coerceIn(10.dp.toPx(), 42.dp.toPx())
            spec.labels.forEachIndexed { idx, lbl ->
                val x = leftPad + idx * groupW + (groupW - barW) / 2f
                val alpha = if (selectedIdx == -1 || selectedIdx == idx) 1f else 0.42f
                var curTopY = topPad + plotH
                var totalVal = 0f
                spec.series.forEachIndexed { sIdx, s ->
                    val v = (s.values.getOrNull(idx) ?: 0f).coerceAtLeast(0f)
                    totalVal += v
                    val h = ((v / span).coerceIn(0f, 1f)) * plotH * progress
                    val baseColor = parseChartColor(s.colorHex, sIdx)
                    curTopY -= h
                    drawRoundRect(
                        color = baseColor.copy(alpha = alpha),
                        topLeft = Offset(x, curTopY),
                        size = Size(barW, h),
                        cornerRadius = if (sIdx == spec.series.lastIndex) CornerRadius(4.dp.toPx(), 4.dp.toPx()) else CornerRadius.Zero
                    )
                }
                if (spec.showValues && progress > 0.85f) {
                    drawContext.canvas.nativeCanvas.drawText(
                        formatChartVal(totalVal, spec.unit),
                        x + barW / 2f,
                        (curTopY - 4.dp.toPx()).coerceAtLeast(10.dp.toPx()),
                        valPaint
                    )
                }
                val maxChars = max(4, (groupW / 7.dp.toPx()).toInt())
                drawContext.canvas.nativeCanvas.drawText(
                    lbl.take(maxChars),
                    leftPad + idx * groupW + groupW / 2f,
                    size.height - 6.dp.toPx(),
                    xPaint
                )
            }
        } else {
            val barGap = 4.dp.toPx()
            val barW = (((groupW * 0.72f) - barGap * (sCount - 1)).coerceAtLeast(6.dp.toPx()) / sCount)
                .coerceAtMost(36.dp.toPx())
            val groupTotalW = barW * sCount + barGap * (sCount - 1)
            spec.labels.forEachIndexed { idx, lbl ->
                val groupStart = leftPad + idx * groupW + (groupW - groupTotalW) / 2f
                val alpha = if (selectedIdx == -1 || selectedIdx == idx) 1f else 0.4f
                spec.series.forEachIndexed { sIdx, s ->
                    val v = s.values.getOrNull(idx) ?: 0f
                    val h = (((v - minVal) / span).coerceIn(0f, 1f)) * plotH * progress
                    val x = groupStart + sIdx * (barW + barGap)
                    val y = topPad + plotH - h
                    val baseColor = if (sCount == 1) {
                        parseChartColor(spec.pointColors.getOrNull(idx) ?: s.colorHex, idx)
                    } else {
                        parseChartColor(s.colorHex, sIdx)
                    }
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            listOf(baseColor.copy(alpha = alpha), baseColor.copy(alpha = alpha * 0.78f))
                        ),
                        topLeft = Offset(x, y),
                        size = Size(barW, h),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    if (spec.showValues && progress > 0.85f && sCount <= 2) {
                        drawContext.canvas.nativeCanvas.drawText(
                            formatChartVal(v, ""),
                            x + barW / 2f,
                            (y - 4.dp.toPx()).coerceAtLeast(10.dp.toPx()),
                            valPaint
                        )
                    }
                }
                val maxChars = max(4, (groupW / 7.dp.toPx()).toInt())
                drawContext.canvas.nativeCanvas.drawText(
                    lbl.take(maxChars),
                    leftPad + idx * groupW + groupW / 2f,
                    size.height - 6.dp.toPx(),
                    xPaint
                )
            }
        }

        // Optional AI reference threshold line
        spec.referenceLine?.let { ref ->
            val ratio = ((ref.value - minVal) / span).coerceIn(0f, 1f)
            val ry = topPad + plotH - ratio * plotH
            val refColor = parseChartColor(ref.colorHex, 6)
            drawLine(
                color = refColor,
                start = Offset(leftPad, ry),
                end = Offset(size.width - rightPad, ry),
                strokeWidth = 1.6.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
            )
            ref.label?.let { rl ->
                drawContext.canvas.nativeCanvas.drawText(
                    rl,
                    size.width - rightPad - 4.dp.toPx(),
                    ry - 4.dp.toPx(),
                    Paint().apply {
                        color = refColor.toArgb()
                        textSize = 9.sp.toPx()
                        textAlign = Paint.Align.RIGHT
                        isFakeBoldText = true
                        isAntiAlias = true
                    }
                )
            }
        }
    }
}

@Composable
private fun HorizontalBarChartCanvas(
    spec: ChartSpec,
    heightDp: androidx.compose.ui.unit.Dp,
    progress: Float,
    selectedIdx: Int,
    labelColorArgb: Int,
    strongTextArgb: Int,
    gridColor: Color,
    onSelect: (Int) -> Unit
) {
    val count = spec.labels.size.coerceAtLeast(1)
    val maxVal = (spec.maxValue ?: spec.series.flatMap { it.values }.maxOrNull() ?: 1f).coerceAtLeast(1f)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
            .pointerInput(spec) {
                detectTapGestures { offset ->
                    val topPad = 8.dp.toPx()
                    val plotH = (size.height - topPad - 12.dp.toPx()).coerceAtLeast(1f)
                    val idx = (((offset.y - topPad) / plotH) * count).toInt().coerceIn(0, count - 1)
                    onSelect(idx)
                }
            }
    ) {
        val labelColW = 78.dp.toPx()
        val rightValPad = 42.dp.toPx()
        val topPad = 8.dp.toPx()
        val plotW = (size.width - labelColW - rightValPad).coerceAtLeast(24f)
        val rowH = (size.height - topPad - 12.dp.toPx()) / count

        val lblPaint = Paint().apply {
            color = labelColorArgb
            textSize = 10.sp.toPx()
            textAlign = Paint.Align.RIGHT
            isAntiAlias = true
        }
        val valPaint = Paint().apply {
            color = strongTextArgb
            textSize = 10.sp.toPx()
            textAlign = Paint.Align.LEFT
            isFakeBoldText = true
            isAntiAlias = true
        }

        if (spec.showGrid) {
            for (i in 0..3) {
                val x = labelColW + plotW * (i / 3f)
                drawLine(gridColor, Offset(x, topPad), Offset(x, size.height - 10.dp.toPx()), strokeWidth = 1.dp.toPx())
            }
        }

        val vals = spec.series.firstOrNull()?.values.orEmpty()
        spec.labels.forEachIndexed { idx, lbl ->
            val v = vals.getOrNull(idx) ?: 0f
            val cy = topPad + idx * rowH + rowH * 0.5f
            val barH = (rowH * 0.56f).coerceIn(10.dp.toPx(), 24.dp.toPx())
            val w = ((v / maxVal).coerceIn(0f, 1f)) * plotW * progress
            val clr = parseChartColor(spec.pointColors.getOrNull(idx) ?: spec.series.firstOrNull()?.colorHex, idx)
            val alpha = if (selectedIdx == -1 || selectedIdx == idx) 1f else 0.42f

            drawContext.canvas.nativeCanvas.drawText(
                lbl.take(12),
                labelColW - 8.dp.toPx(),
                cy + 3.5.dp.toPx(),
                lblPaint
            )
            drawRoundRect(
                color = clr.copy(alpha = alpha),
                topLeft = Offset(labelColW, cy - barH / 2f),
                size = Size(w, barH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )
            if (progress > 0.7f) {
                drawContext.canvas.nativeCanvas.drawText(
                    formatChartVal(v, spec.unit),
                    labelColW + w + 6.dp.toPx(),
                    cy + 3.5.dp.toPx(),
                    valPaint
                )
            }
        }
    }
}

@Composable
private fun LineOrAreaChartCanvas(
    spec: ChartSpec,
    fillArea: Boolean,
    heightDp: androidx.compose.ui.unit.Dp,
    progress: Float,
    selectedIdx: Int,
    labelColorArgb: Int,
    gridColor: Color,
    onSelect: (Int) -> Unit
) {
    val maxVal = (spec.maxValue ?: spec.series.flatMap { it.values }.maxOrNull() ?: 1f).coerceAtLeast(1f)
    val minVal = spec.minValue ?: (spec.series.flatMap { it.values }.minOrNull()?.coerceAtMost(0f) ?: 0f)
    val span = (maxVal - minVal).coerceAtLeast(1f)
    val count = spec.labels.size.coerceAtLeast(1)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
            .pointerInput(spec) {
                detectTapGestures { offset ->
                    val leftPad = 40.dp.toPx()
                    val rightPad = 14.dp.toPx()
                    val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                    val relX = (offset.x - leftPad).coerceIn(0f, plotW)
                    val idx = if (count > 1) ((relX / plotW) * (count - 1) + 0.5f).toInt().coerceIn(0, count - 1) else 0
                    onSelect(idx)
                }
            }
    ) {
        val leftPad = 40.dp.toPx()
        val rightPad = 14.dp.toPx()
        val bottomPad = 26.dp.toPx()
        val topPad = 14.dp.toPx()
        val plotW = size.width - leftPad - rightPad
        val plotH = size.height - bottomPad - topPad

        val yPaint = Paint().apply {
            color = labelColorArgb
            textSize = 9.5.sp.toPx()
            textAlign = Paint.Align.RIGHT
            isAntiAlias = true
        }
        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
        for (i in 0..3) {
            val frac = i / 3f
            val y = topPad + plotH * frac
            if (spec.showGrid) {
                drawLine(gridColor, Offset(leftPad, y), Offset(size.width - rightPad, y), strokeWidth = 1.dp.toPx(), pathEffect = if (i < 3) dashEffect else null)
            }
            val tickVal = maxVal - span * frac
            drawContext.canvas.nativeCanvas.drawText(
                formatCompactTick(tickVal, spec.unit),
                leftPad - 5.dp.toPx(),
                y + 3.dp.toPx(),
                yPaint
            )
        }

        val stepX = if (count > 1) plotW / (count - 1) else 0f

        if (selectedIdx in 0 until count) {
            val gx = if (count > 1) leftPad + selectedIdx * stepX else leftPad + plotW / 2f
            drawLine(
                color = gridColor.copy(alpha = 0.85f),
                start = Offset(gx, topPad),
                end = Offset(gx, topPad + plotH),
                strokeWidth = 1.2.dp.toPx(),
                pathEffect = dashEffect
            )
        }

        spec.series.forEachIndexed { sIdx, s ->
            val color = parseChartColor(s.colorHex, sIdx)
            val pts = s.values.mapIndexed { idx, v ->
                val x = if (count > 1) leftPad + idx * stepX else leftPad + plotW / 2f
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
                        if (spec.smooth) {
                            val cx = (prev.x + curr.x) / 2f
                            cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
                        } else {
                            lineTo(curr.x, curr.y)
                        }
                    }
                }
                drawPath(
                    path,
                    color = color,
                    style = Stroke(
                        width = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f) else null
                    )
                )

                if (fillArea) {
                    val fillPath = Path().apply {
                        addPath(path)
                        lineTo(pts.last().x, topPad + plotH)
                        lineTo(pts.first().x, topPad + plotH)
                        close()
                    }
                    drawPath(
                        fillPath,
                        brush = Brush.verticalGradient(listOf(color.copy(alpha = if (spec.series.size == 1) 0.28f else 0.14f), Color.Transparent))
                    )
                }
            }
            pts.forEachIndexed { idx, p ->
                val radius = if (selectedIdx == idx) 6.dp.toPx() else 3.8.dp.toPx()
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
                val x = if (count > 1) leftPad + idx * stepX else leftPad + plotW / 2f
                drawContext.canvas.nativeCanvas.drawText(lbl.take(8), x, size.height - 6.dp.toPx(), textPaint)
            }
        }
    }
}

@Composable
private fun PieOrDonutCanvas(
    spec: ChartSpec,
    isDonut: Boolean,
    heightDp: androidx.compose.ui.unit.Dp,
    progress: Float,
    selectedIdx: Int,
    surfaceColor: Color,
    strongTextArgb: Int,
    labelColorArgb: Int,
    onSelect: (Int) -> Unit
) {
    val values = spec.series.firstOrNull()?.values.orEmpty()
    val total = values.sum().takeIf { it > 0f } ?: 1f

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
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
        val diameter = min(size.width, size.height) * 0.80f
        val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
        val gapDeg = if (values.size > 1) 2.2f else 0f
        var startAngle = -90f
        values.forEachIndexed { idx, v ->
            val rawSweep = (v / total) * 360f * progress
            val sweep = (rawSweep - gapDeg).coerceAtLeast(1f)
            val color = parseChartColor(spec.pointColors.getOrNull(idx), idx)
            val expand = if (selectedIdx == idx) 8.dp.toPx() else 0f
            val alpha = if (selectedIdx == -1 || selectedIdx == idx) 1f else 0.42f
            if (isDonut) {
                drawArc(
                    color = color.copy(alpha = alpha),
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(topLeft.x - expand / 2f, topLeft.y - expand / 2f),
                    size = Size(diameter + expand, diameter + expand),
                    style = Stroke(width = 32.dp.toPx(), cap = StrokeCap.Butt)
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
                drawArc(
                    color = surfaceColor,
                    startAngle = startAngle,
                    sweepAngle = rawSweep,
                    useCenter = true,
                    topLeft = Offset(topLeft.x - expand / 2f, topLeft.y - expand / 2f),
                    size = Size(diameter + expand, diameter + expand),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }
            startAngle += rawSweep
        }

        if (isDonut) {
            val centerMain = if (selectedIdx in values.indices) {
                "${((values[selectedIdx] / total) * 100f).toInt()}%"
            } else {
                formatCompactTick(total, spec.unit)
            }
            val centerSub = if (selectedIdx in spec.labels.indices) {
                spec.labels[selectedIdx].take(12)
            } else {
                "Total"
            }
            drawContext.canvas.nativeCanvas.drawText(
                centerMain,
                size.width / 2f,
                size.height / 2f + 3.dp.toPx(),
                Paint().apply {
                    color = strongTextArgb
                    textSize = 15.sp.toPx()
                    textAlign = Paint.Align.CENTER
                    isFakeBoldText = true
                    isAntiAlias = true
                }
            )
            drawContext.canvas.nativeCanvas.drawText(
                centerSub,
                size.width / 2f,
                size.height / 2f + 17.dp.toPx(),
                Paint().apply {
                    color = labelColorArgb
                    textSize = 10.sp.toPx()
                    textAlign = Paint.Align.CENTER
                    isAntiAlias = true
                }
            )
        }
    }
}

@Composable
private fun RadarChartCanvas(
    spec: ChartSpec,
    heightDp: androidx.compose.ui.unit.Dp,
    progress: Float,
    labelColorArgb: Int,
    gridColor: Color
) {
    val count = spec.labels.size.coerceAtLeast(3)
    val maxVal = (spec.maxValue ?: spec.series.flatMap { it.values }.maxOrNull() ?: 1f).coerceAtLeast(1f)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = (min(size.width, size.height) * 0.36f)
        val lblPaint = Paint().apply {
            color = labelColorArgb
            textSize = 10.sp.toPx()
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }

        for (ring in 1..4) {
            val r = radius * (ring / 4f)
            val webPath = Path()
            for (i in 0 until count) {
                val angle = -PI / 2.0 + (2.0 * PI * i / count)
                val px = (cx + r * cos(angle)).toFloat()
                val py = (cy + r * sin(angle)).toFloat()
                if (i == 0) webPath.moveTo(px, py) else webPath.lineTo(px, py)
            }
            webPath.close()
            drawPath(webPath, gridColor, style = Stroke(width = 1.dp.toPx()))
        }

        for (i in 0 until count) {
            val angle = -PI / 2.0 + (2.0 * PI * i / count)
            val ex = (cx + radius * cos(angle)).toFloat()
            val ey = (cy + radius * sin(angle)).toFloat()
            drawLine(gridColor, Offset(cx, cy), Offset(ex, ey), strokeWidth = 1.dp.toPx())
            val lx = (cx + (radius + 16.dp.toPx()) * cos(angle)).toFloat()
            val ly = (cy + (radius + 14.dp.toPx()) * sin(angle)).toFloat() + 3.dp.toPx()
            val lbl = spec.labels.getOrNull(i).orEmpty()
            drawContext.canvas.nativeCanvas.drawText(lbl.take(10), lx, ly, lblPaint)
        }

        spec.series.forEachIndexed { sIdx, s ->
            val color = parseChartColor(s.colorHex, sIdx)
            val poly = Path()
            val pts = (0 until count).map { i ->
                val v = s.values.getOrNull(i) ?: 0f
                val ratio = (v / maxVal).coerceIn(0f, 1f) * progress
                val angle = -PI / 2.0 + (2.0 * PI * i / count)
                Offset((cx + radius * ratio * cos(angle)).toFloat(), (cy + radius * ratio * sin(angle)).toFloat())
            }
            pts.forEachIndexed { idx, pt ->
                if (idx == 0) poly.moveTo(pt.x, pt.y) else poly.lineTo(pt.x, pt.y)
            }
            poly.close()
            drawPath(poly, color = color.copy(alpha = 0.22f))
            drawPath(poly, color = color, style = Stroke(width = 2.2.dp.toPx()))
            pts.forEach { pt -> drawCircle(color, radius = 3.5.dp.toPx(), center = pt) }
        }
    }
}

@Composable
private fun ScatterChartCanvas(
    spec: ChartSpec,
    heightDp: androidx.compose.ui.unit.Dp,
    progress: Float,
    selectedIdx: Int,
    labelColorArgb: Int,
    gridColor: Color,
    onSelect: (Int) -> Unit
) {
    val allPoints = spec.series.flatMapIndexed { sIdx, s ->
        s.points ?: s.values.mapIndexed { i, y -> i.toFloat() to y }
    }
    val minX = allPoints.minOfOrNull { it.first } ?: 0f
    val maxX = (allPoints.maxOfOrNull { it.first } ?: 1f).let { if (it == minX) minX + 1f else it }
    val minY = spec.minValue ?: (allPoints.minOfOrNull { it.second }?.coerceAtMost(0f) ?: 0f)
    val maxY = (spec.maxValue ?: allPoints.maxOfOrNull { it.second } ?: 1f).let { if (it == minY) minY + 1f else it }
    val count = spec.labels.size.coerceAtLeast(1)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
            .pointerInput(spec) {
                detectTapGestures { offset ->
                    val leftPad = 40.dp.toPx()
                    val plotW = (size.width - leftPad - 14.dp.toPx()).coerceAtLeast(1f)
                    val idx = (((offset.x - leftPad) / plotW) * count).toInt().coerceIn(0, count - 1)
                    onSelect(idx)
                }
            }
    ) {
        val leftPad = 40.dp.toPx()
        val rightPad = 14.dp.toPx()
        val bottomPad = 24.dp.toPx()
        val topPad = 12.dp.toPx()
        val plotW = size.width - leftPad - rightPad
        val plotH = size.height - bottomPad - topPad
        val yPaint = Paint().apply {
            color = labelColorArgb
            textSize = 9.5.sp.toPx()
            textAlign = Paint.Align.RIGHT
            isAntiAlias = true
        }
        for (i in 0..3) {
            val frac = i / 3f
            val y = topPad + plotH * frac
            if (spec.showGrid) drawLine(gridColor, Offset(leftPad, y), Offset(size.width - rightPad, y), 1.dp.toPx())
            drawContext.canvas.nativeCanvas.drawText(
                formatCompactTick(maxY - (maxY - minY) * frac, spec.unit),
                leftPad - 5.dp.toPx(),
                y + 3.dp.toPx(),
                yPaint
            )
        }
        spec.series.forEachIndexed { sIdx, s ->
            val clr = parseChartColor(s.colorHex, sIdx)
            val pts = s.points ?: s.values.mapIndexed { idx, v -> idx.toFloat() to v }
            pts.forEachIndexed { pIdx, (px, py) ->
                val nx = ((px - minX) / (maxX - minX)).coerceIn(0f, 1f)
                val ny = ((py - minY) / (maxY - minY)).coerceIn(0f, 1f) * progress
                val cx = leftPad + nx * plotW
                val cy = topPad + plotH - ny * plotH
                val r = if (selectedIdx == pIdx) 7.dp.toPx() else 5.dp.toPx()
                drawCircle(clr.copy(alpha = 0.22f), radius = r * 1.7f, center = Offset(cx, cy))
                drawCircle(clr, radius = r, center = Offset(cx, cy))
            }
        }
    }
}

private fun formatCompactTick(value: Float, unit: String): String {
    val body = when {
        kotlin.math.abs(value) >= 1_000_000f -> String.format(Locale.US, "%.1fM", value / 1_000_000f)
        kotlin.math.abs(value) >= 10_000f -> String.format(Locale.US, "%.0fk", value / 1_000f)
        value % 1f == 0f -> value.toInt().toString()
        else -> String.format(Locale.US, "%.1f", value)
    }
    return if (unit.length <= 2) "$body$unit" else body
}

private fun formatChartVal(value: Float, unit: String): String {
    val num = if (value % 1f == 0f) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
    return if (unit.isNotBlank()) "$num$unit" else num
}
