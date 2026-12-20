package com.neuron.ai.ui.chat.diagram

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.neuron.ai.core.chemistry.ChemBondOrder
import com.neuron.ai.core.chemistry.ChemEquationItem
import com.neuron.ai.core.chemistry.ChemStructureDiagram
import com.neuron.ai.core.chemistry.ChemStructureParser
import com.neuron.ai.ui.components.ConfigureFullscreenDialogWindow
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

@Composable
fun InteractiveChemStructureCard(
    rawInput: String,
    modifier: Modifier = Modifier
) {
    val diagram = remember(rawInput) { ChemStructureParser.parse(rawInput) }
    var showFullscreen by remember { mutableStateOf(false) }

    if (diagram == null) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(Radius.md),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Text(
                text = rawInput,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.padding(Spacing.md)
            )
        }
        return
    }

    val shape = RoundedCornerShape(Radius.md)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
    ) {
        val innerMaxWidth = (maxWidth - Spacing.md * 2).coerceAtLeast(1.dp)
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    diagram.title?.takeIf { it.isNotBlank() }?.let { title ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = Spacing.md, end = 38.dp, top = Spacing.sm)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(
                                start = Spacing.md,
                                end = 34.dp,
                                top = if (diagram.title.isNullOrBlank()) Spacing.md else Spacing.xs,
                                bottom = Spacing.md
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Spacer(Modifier.weight(1f, fill = false))
                        ChemStructureCanvas(
                            diagram = diagram,
                            unitDp = 42.dp,
                            containerWidthHint = innerMaxWidth
                        )
                    }
                }
                IconButton(
                    onClick = { showFullscreen = true },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp)
                        .size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fullscreen,
                        contentDescription = "Expand chemical structure",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            diagram.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.sm)
                )
            }
        }
    }

    if (showFullscreen) {
        Dialog(
            onDismissRequest = { showFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            ConfigureFullscreenDialogWindow(MaterialTheme.colorScheme.background)
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.sm, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { showFullscreen = false }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close")
                        }
                        Text(
                            text = diagram.title?.takeIf { it.isNotBlank() } ?: "Chemical Structure",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ChemStructureCanvas(diagram = diagram, unitDp = 62.dp)
                    }
                }
            }
        }
    }
}

private data class ChemSlot(
    val item: ChemEquationItem,
    val wPx: Float,
    val hPx: Float,
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float
)

@Composable
fun ChemStructureCanvas(
    diagram: ChemStructureDiagram,
    unitDp: Dp = 42.dp,
    containerWidthHint: Dp = 320.dp,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppDarkMode.current
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val inkColor = MaterialTheme.colorScheme.onSurface
    val cardBg = MaterialTheme.colorScheme.surfaceVariant
    val accentColor = if (isDark) Color(0xFF60A5FA) else Color(0xFF2563EB)
    val heteroColor = if (isDark) Color(0xFFFB7185) else Color(0xFFDC2626)
    val nitrogenColor = if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)

    val unitPx = with(density) { unitDp.toPx() }
    val labelFont = (unitDp.value * 0.34f).coerceIn(13f, 22f).sp
    val smallFont = (unitDp.value * 0.24f).coerceIn(10f, 16f).sp
    val arrowFont = (unitDp.value * 0.44f).coerceIn(18f, 28f).sp

    val slots: List<ChemSlot> = remember(diagram, unitPx) {
        val pad = unitPx * 0.85f
        diagram.items.map { item ->
            when (item) {
                is ChemEquationItem.Operator -> {
                    val hasReagent = !item.above.isNullOrBlank() || !item.below.isNullOrBlank()
                    ChemSlot(item, if (hasReagent) unitPx * 2.1f else unitPx * 0.9f, unitPx * 1.4f, 0f, 0f, 0f, 0f)
                }
                is ChemEquationItem.Molecule -> {
                    val xs = item.nodes.map { it.x } + item.rings.flatMap { listOf(it.cx - it.radius, it.cx + it.radius) }
                    val ys = item.nodes.map { it.y } + item.rings.flatMap { listOf(it.cy - it.radius, it.cy + it.radius) }
                    val minX = xs.minOrNull() ?: -0.5f
                    val maxX = xs.maxOrNull() ?: 0.5f
                    val minY = ys.minOrNull() ?: -0.5f
                    val maxY = ys.maxOrNull() ?: 0.5f
                    val w = ((maxX - minX) * unitPx + pad * 2f).coerceAtLeast(unitPx * 1.8f)
                    val h = ((maxY - minY) * unitPx + pad * 2f + (if (!item.label.isNullOrBlank()) unitPx * 0.45f else 0f))
                        .coerceAtLeast(unitPx * 1.7f)
                    ChemSlot(item, w, h, minX, maxX, minY, maxY)
                }
            }
        }
    }

    val rawTotalW = slots.sumOf { it.wPx.toDouble() }.toFloat() + ((slots.size - 1).coerceAtLeast(0) * unitPx * 0.15f)
    val hintPx = with(density) { containerWidthHint.toPx() }
    val widthDp = with(density) { maxOf(rawTotalW, hintPx * 0.55f).toDp() }
    val heightDp = with(density) { (slots.maxOfOrNull { it.hPx } ?: (unitPx * 2f)).toDp() }

    Canvas(modifier = modifier.size(width = widthDp, height = heightDp)) {
        var cursorX = ((size.width - rawTotalW).coerceAtLeast(0f)) / 2f
        val gap = unitPx * 0.15f

        slots.forEach { slot ->
            val midY = size.height / 2f
            when (val item = slot.item) {
                is ChemEquationItem.Operator -> {
                    val cx = cursorX + slot.wPx / 2f
                    if (item.symbol == "→" || item.symbol == "⇌") {
                        val half = slot.wPx * 0.38f
                        drawLine(inkColor, Offset(cx - half, midY), Offset(cx + half, midY), strokeWidth = 1.8f.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(inkColor, Offset(cx + half, midY), Offset(cx + half - 6.dp.toPx(), midY - 4.dp.toPx()), strokeWidth = 1.8f.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(inkColor, Offset(cx + half, midY), Offset(cx + half - 6.dp.toPx(), midY + 4.dp.toPx()), strokeWidth = 1.8f.dp.toPx(), cap = StrokeCap.Round)
                        val above = item.above
                        if (!above.isNullOrBlank()) {
                            val r = textMeasurer.measure(above, TextStyle(fontSize = smallFont, color = accentColor, fontWeight = FontWeight.Medium))
                            drawText(r, topLeft = Offset(cx - r.size.width / 2f, midY - r.size.height - 5.dp.toPx()))
                        }
                        val below = item.below
                        if (!below.isNullOrBlank()) {
                            val r = textMeasurer.measure(below, TextStyle(fontSize = smallFont, color = inkColor.copy(alpha = 0.78f)))
                            drawText(r, topLeft = Offset(cx - r.size.width / 2f, midY + 6.dp.toPx()))
                        }
                    } else {
                        val res = textMeasurer.measure(item.symbol, TextStyle(fontSize = arrowFont, fontWeight = FontWeight.SemiBold, color = inkColor))
                        drawText(res, topLeft = Offset(cx - res.size.width / 2f, midY - res.size.height / 2f))
                    }
                }
                is ChemEquationItem.Molecule -> {
                    val centerOffsetY = if (!item.label.isNullOrBlank()) -unitPx * 0.18f else 0f
                    val ox = cursorX + slot.wPx / 2f - ((slot.minX + slot.maxX) / 2f) * unitPx
                    val oy = midY + centerOffsetY - ((slot.minY + slot.maxY) / 2f) * unitPx
                    val posById = item.nodes.associate { it.id to Offset(ox + it.x * unitPx, oy + it.y * unitPx) }
                    val molCenter = if (posById.isNotEmpty()) {
                        Offset(
                            posById.values.map { it.x }.average().toFloat(),
                            posById.values.map { it.y }.average().toFloat()
                        )
                    } else Offset(ox, oy)

                    // 1) Aromatic circles inside rings
                    item.rings.forEach { ring ->
                        if (ring.aromatic) {
                            drawCircle(
                                color = inkColor.copy(alpha = 0.78f),
                                radius = ring.radius * unitPx * 0.58f,
                                center = Offset(ox + ring.cx * unitPx, oy + ring.cy * unitPx),
                                style = Stroke(width = 1.6f.dp.toPx())
                            )
                        }
                    }

                    // 2) Bonds (trimmed neatly around labeled hetero atoms)
                    item.bonds.forEach { bond ->
                        val p1 = posById[bond.fromId] ?: return@forEach
                        val p2 = posById[bond.toId] ?: return@forEach
                        val n1 = item.nodes.firstOrNull { it.id == bond.fromId }
                        val n2 = item.nodes.firstOrNull { it.id == bond.toId }
                        val bCol = parseHexChemColor(bond.colorHex) ?: inkColor
                        drawChemBond(
                            p1 = p1,
                            p2 = p2,
                            trimStart = if (n1 != null && n1.label.isNotBlank()) unitPx * 0.25f else 0f,
                            trimEnd = if (n2 != null && n2.label.isNotBlank()) unitPx * 0.25f else 0f,
                            order = bond.order,
                            color = bCol,
                            inwardHint = molCenter
                        )
                    }

                    // 3) Curved mechanism arrows
                    item.arrows.forEach { arr ->
                        val p1 = posById[arr.fromId] ?: return@forEach
                        val p2 = posById[arr.toId] ?: return@forEach
                        val mx = (p1.x + p2.x) / 2f
                        val my = min(p1.y, p2.y) - unitPx * 0.65f
                        val path = Path().apply {
                            moveTo(p1.x, p1.y - unitPx * 0.18f)
                            quadraticBezierTo(mx, my, p2.x, p2.y - unitPx * 0.18f)
                        }
                        drawPath(path, color = accentColor, style = Stroke(width = 1.6f.dp.toPx(), cap = StrokeCap.Round))
                    }

                    // 4) Atom/Group Labels (with background halo so bond lines stay clean)
                    item.nodes.forEach { node ->
                        if (node.label.isBlank()) return@forEach
                        val c = posById[node.id] ?: return@forEach
                        val col = parseHexChemColor(node.colorHex) ?: when {
                            node.label.startsWith("O") || node.label.startsWith("F") || node.label.startsWith("Cl") || node.label.startsWith("Br") -> heteroColor
                            node.label.startsWith("N") -> nitrogenColor
                            else -> inkColor
                        }
                        val fullText = node.label + (node.charge?.let { " $it" } ?: "")
                        val layout = textMeasurer.measure(
                            text = fullText,
                            style = TextStyle(fontSize = labelFont, fontWeight = FontWeight.Bold, color = col)
                        )
                        drawCircle(
                            color = cardBg,
                            radius = maxOf(layout.size.width, layout.size.height) * 0.56f,
                            center = c
                        )
                        drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y - layout.size.height / 2f))
                    }

                    // 5) Species Caption
                    val lbl = item.label
                    if (!lbl.isNullOrBlank()) {
                        val lay = textMeasurer.measure(
                            text = lbl,
                            style = TextStyle(fontSize = smallFont, fontWeight = FontWeight.Medium, color = inkColor.copy(alpha = 0.72f))
                        )
                        drawText(lay, topLeft = Offset(cursorX + (slot.wPx - lay.size.width) / 2f, size.height - lay.size.height - 2.dp.toPx()))
                    }
                }
            }
            cursorX += slot.wPx + gap
        }
    }
}

private fun DrawScope.drawChemBond(
    p1: Offset,
    p2: Offset,
    trimStart: Float,
    trimEnd: Float,
    order: ChemBondOrder,
    color: Color,
    inwardHint: Offset? = null
) {
    val dx = p2.x - p1.x
    val dy = p2.y - p1.y
    val dist = hypot(dx, dy).coerceAtLeast(1f)
    val ux = dx / dist
    val uy = dy / dist
    val px = -uy
    val py = ux

    val s = Offset(p1.x + ux * trimStart, p1.y + uy * trimStart)
    val e = Offset(p2.x - ux * trimEnd, p2.y - uy * trimEnd)
    val strokeW = 1.85f.dp.toPx()

    when (order) {
        ChemBondOrder.SINGLE -> drawLine(color, s, e, strokeWidth = strokeW, cap = StrokeCap.Round)
        ChemBondOrder.DOUBLE -> {
            if (inwardHint != null && trimStart == 0f && trimEnd == 0f) {
                // Keep outer skeletal vertex lines seamless & tuck the second line cleanly toward the ring interior
                drawLine(color, s, e, strokeWidth = strokeW, cap = StrokeCap.Round)
                val midX = (s.x + e.x) / 2f
                val midY = (s.y + e.y) / 2f
                val dot = px * (inwardHint.x - midX) + py * (inwardHint.y - midY)
                val sign = if (dot >= 0f) 1f else -1f
                val insetDist = 4.2.dp.toPx() * sign
                val endInset = dist * 0.14f
                val s2 = Offset(s.x + ux * endInset + px * insetDist, s.y + uy * endInset + py * insetDist)
                val e2 = Offset(e.x - ux * endInset + px * insetDist, e.y - uy * endInset + py * insetDist)
                drawLine(color, s2, e2, strokeWidth = strokeW * 0.9f, cap = StrokeCap.Round)
            } else {
                val off = 2.6.dp.toPx()
                drawLine(color, Offset(s.x + px * off, s.y + py * off), Offset(e.x + px * off, e.y + py * off), strokeWidth = strokeW * 0.9f, cap = StrokeCap.Round)
                drawLine(color, Offset(s.x - px * off, s.y - py * off), Offset(e.x - px * off, e.y - py * off), strokeWidth = strokeW * 0.9f, cap = StrokeCap.Round)
            }
        }
        ChemBondOrder.TRIPLE -> {
            val off = 3.4.dp.toPx()
            drawLine(color, s, e, strokeWidth = strokeW * 0.85f, cap = StrokeCap.Round)
            drawLine(color, Offset(s.x + px * off, s.y + py * off), Offset(e.x + px * off, e.y + py * off), strokeWidth = strokeW * 0.85f, cap = StrokeCap.Round)
            drawLine(color, Offset(s.x - px * off, s.y - py * off), Offset(e.x - px * off, e.y - py * off), strokeWidth = strokeW * 0.85f, cap = StrokeCap.Round)
        }
        ChemBondOrder.AROMATIC -> {
            val off = 2.6.dp.toPx()
            drawLine(color, s, e, strokeWidth = strokeW, cap = StrokeCap.Round)
            drawLine(
                color.copy(alpha = 0.78f),
                Offset(s.x + px * off, s.y + py * off),
                Offset(e.x + px * off, e.y + py * off),
                strokeWidth = strokeW * 0.8f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))
            )
        }
        ChemBondOrder.WEDGE -> {
            val halfW = 4.2.dp.toPx()
            val path = Path().apply {
                moveTo(s.x, s.y)
                lineTo(e.x + px * halfW, e.y + py * halfW)
                lineTo(e.x - px * halfW, e.y - py * halfW)
                close()
            }
            drawPath(path, color = color)
        }
        ChemBondOrder.DASH -> {
            val steps = 6
            for (k in 1..steps) {
                val t = k.toFloat() / steps
                val halfW = 4.2.dp.toPx() * t
                val cx = s.x + (e.x - s.x) * t
                val cy = s.y + (e.y - s.y) * t
                drawLine(
                    color,
                    Offset(cx + px * halfW, cy + py * halfW),
                    Offset(cx - px * halfW, cy - py * halfW),
                    strokeWidth = 1.6.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
        ChemBondOrder.DATIVE -> {
            drawLine(color, s, e, strokeWidth = strokeW, cap = StrokeCap.Round)
            val ang = atan2(e.y - s.y, e.x - s.x)
            val hl = 7.dp.toPx()
            drawLine(color, e, Offset(e.x - cos(ang - 0.5f) * hl, e.y - sin(ang - 0.5f) * hl), strokeWidth = strokeW, cap = StrokeCap.Round)
            drawLine(color, e, Offset(e.x - cos(ang + 0.5f) * hl, e.y - sin(ang + 0.5f) * hl), strokeWidth = strokeW, cap = StrokeCap.Round)
        }
    }
}

private fun parseHexChemColor(hex: String?): Color? {
    val clean = hex?.trim()?.removePrefix("#") ?: return null
    val parsed = clean.toLongOrNull(16) ?: return null
    return when (clean.length) {
        6 -> Color(0xFF000000L or parsed)
        8 -> Color(parsed)
        else -> null
    }
}
