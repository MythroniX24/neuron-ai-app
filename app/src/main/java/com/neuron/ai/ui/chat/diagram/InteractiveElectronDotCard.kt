package com.neuron.ai.ui.chat.diagram

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextMeasurer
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
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.neuron.ai.core.chemistry.DotAtom
import com.neuron.ai.core.chemistry.DotBond
import com.neuron.ai.core.chemistry.ElectronDotDiagram
import com.neuron.ai.core.chemistry.ElectronDotElement
import com.neuron.ai.core.chemistry.ElectronDotParser
import com.neuron.ai.core.chemistry.ElectronKind
import com.neuron.ai.core.chemistry.ElectronMark
import com.neuron.ai.core.chemistry.ElectronTransfer
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Composable
fun InteractiveElectronDotCard(
    rawInput: String,
    modifier: Modifier = Modifier
) {
    val diagram = remember(rawInput) { ElectronDotParser.parse(rawInput) }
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

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Subtle header only when title/subtitle exists or fullscreen affordance helps
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Science,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = diagram.title?.takeIf { it.isNotBlank() } ?: "Electron Dot Structure",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    diagram.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = { showFullscreen = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fullscreen,
                        contentDescription = "Expand Electron Dot Structure",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                ElectronDotDiagramCanvas(
                    diagram = diagram,
                    unitDp = 64.dp
                )
            }

            diagram.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                )
            }
        }
    }

    if (showFullscreen) {
        FullscreenElectronDotDialog(
            diagram = diagram,
            onDismiss = { showFullscreen = false }
        )
    }
}

@Composable
fun ElectronDotDiagramCanvas(
    diagram: ElectronDotDiagram,
    unitDp: Dp = 64.dp,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppDarkMode.current
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    val primaryTextColor = MaterialTheme.colorScheme.onSurface
    val dotColor = if (isDark) Color(0xFF60A5FA) else Color(0xFF2563EB)
    val crossColor = if (isDark) Color(0xFFFB7185) else Color(0xFFDC2626)
    val shellStrokeColor = if (isDark) Color(0xFF94A3B8).copy(alpha = 0.55f) else Color(0xFF475569).copy(alpha = 0.45f)
    val bracketColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    val transferColor = if (isDark) Color(0xFF34D399) else Color(0xFF059669)
    val captionColor = MaterialTheme.colorScheme.onSurfaceVariant

    val unitPx = with(density) { unitDp.toPx() }
    val atomFontSize = (unitDp.value * 0.31f).coerceIn(15f, 28f).sp
    val chargeFontSize = (unitDp.value * 0.19f).coerceIn(10f, 18f).sp
    val captionFontSize = (unitDp.value * 0.18f).coerceIn(10f, 16f).sp
    val opFontSize = (unitDp.value * 0.34f).coerceIn(17f, 30f).sp

    data class MeasuredSpecies(
        val element: ElectronDotElement,
        val widthPx: Float,
        val heightPx: Float,
        val minX: Float,
        val minY: Float,
        val hasTransfers: Boolean,
        val hasCaption: Boolean
    )

    val measuredElements = remember(diagram, unitPx) {
        val padSide = unitPx * 0.92f
        val padTopExtra = unitPx * 0.38f
        diagram.elements.map { el ->
            when (el) {
                is ElectronDotElement.Operator -> {
                    MeasuredSpecies(
                        element = el,
                        widthPx = unitPx * 0.72f,
                        heightPx = unitPx * 1.4f,
                        minX = 0f,
                        minY = 0f,
                        hasTransfers = false,
                        hasCaption = false
                    )
                }
                is ElectronDotElement.Molecule -> {
                    val xs = el.atoms.map { it.x }
                    val ys = el.atoms.map { it.y }
                    val minX = xs.minOrNull() ?: 0f
                    val maxX = xs.maxOrNull() ?: 0f
                    val minY = ys.minOrNull() ?: 0f
                    val maxY = ys.maxOrNull() ?: 0f
                    val hasT = el.transfers.isNotEmpty()
                    val hasC = !el.caption.isNullOrBlank()
                    val spanX = ((maxX - minX) * unitPx) + padSide * 2f
                    val spanY = ((maxY - minY) * unitPx) + padSide * 2f +
                        (if (hasT) padTopExtra else 0f) +
                        (if (hasC) unitPx * 0.42f else 0f)
                    MeasuredSpecies(
                        element = el,
                        widthPx = spanX.coerceAtLeast(unitPx * 1.75f),
                        heightPx = spanY.coerceAtLeast(unitPx * 1.75f),
                        minX = minX,
                        minY = minY,
                        hasTransfers = hasT,
                        hasCaption = hasC
                    )
                }
            }
        }
    }

    val totalWidthPx = measuredElements.sumOf { it.widthPx.toDouble() }.toFloat() +
        ((measuredElements.size - 1).coerceAtLeast(0) * unitPx * 0.15f)
    val maxHeightPx = (measuredElements.maxOfOrNull { it.heightPx } ?: (unitPx * 2f))

    val widthDp = with(density) { totalWidthPx.toDp() }
    val heightDp = with(density) { maxHeightPx.toDp() }

    Canvas(modifier = modifier.size(width = widthDp, height = heightDp)) {
        var cursorX = 0f
        val gapX = unitPx * 0.15f

        measuredElements.forEach { ms ->
            val slotLeft = cursorX
            val verticalCenter = size.height / 2f
            when (val el = ms.element) {
                is ElectronDotElement.Operator -> {
                    val opResult = textMeasurer.measure(
                        text = el.symbol,
                        style = TextStyle(
                            fontSize = opFontSize,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryTextColor
                        )
                    )
                    drawText(
                        textLayoutResult = opResult,
                        topLeft = Offset(
                            slotLeft + (ms.widthPx - opResult.size.width) / 2f,
                            verticalCenter - opResult.size.height / 2f
                        )
                    )
                }
                is ElectronDotElement.Molecule -> {
                    val maxY = el.atoms.maxOfOrNull { it.y } ?: 0f
                    val transferTopOffset = if (ms.hasTransfers) unitPx * 0.18f else 0f
                    val captionBottomOffset = if (ms.hasCaption) unitPx * 0.18f else 0f
                    val graphCenterX = slotLeft + ms.widthPx / 2f
                    val graphMidWorldX = ((el.atoms.minOf { it.x } + el.atoms.maxOf { it.x }) / 2f)
                    val graphMidWorldY = ((el.atoms.minOf { it.y } + maxY) / 2f)
                    val graphCenterY = verticalCenter + transferTopOffset - captionBottomOffset

                    val atomPos = el.atoms.associate { atom ->
                        atom.id to Offset(
                            graphCenterX + (atom.x - graphMidWorldX) * unitPx,
                            graphCenterY + (atom.y - graphMidWorldY) * unitPx
                        )
                    }

                    // 1) Optional overlapping Bohr valence shell circles
                    val shellRadius = unitPx * 0.86f
                    el.atoms.forEach { atom ->
                        if (atom.showShell || el.showShells) {
                            val center = atomPos[atom.id] ?: return@forEach
                            drawCircle(
                                color = shellStrokeColor,
                                radius = shellRadius,
                                center = center,
                                style = Stroke(width = 1.6f.dp.toPx())
                            )
                        }
                    }

                    // 2) Bonds & shared electron pairs
                    el.bonds.forEach { bond ->
                        val p1 = atomPos[bond.fromId] ?: return@forEach
                        val p2 = atomPos[bond.toId] ?: return@forEach
                        drawSharedBond(
                            p1 = p1,
                            p2 = p2,
                            bond = bond,
                            unitPx = unitPx,
                            hasShells = el.showShells,
                            dotColor = dotColor,
                            crossColor = crossColor,
                            lineColor = shellStrokeColor
                        )
                    }

                    // 3) Atoms, non-bonding lone pairs, ionic brackets, charges & coefficients
                    el.atoms.forEach { atom ->
                        val center = atomPos[atom.id] ?: return@forEach
                        drawAtomNode(
                            atom = atom,
                            center = center,
                            unitPx = unitPx,
                            textMeasurer = textMeasurer,
                            atomFontSize = atomFontSize,
                            chargeFontSize = chargeFontSize,
                            primaryTextColor = primaryTextColor,
                            bracketColor = bracketColor,
                            dotColor = dotColor,
                            crossColor = crossColor
                        )
                    }

                    // 4) Curved electron-transfer arrows (for ionic/redox diagrams)
                    el.transfers.forEach { tr ->
                        val p1 = atomPos[tr.fromId] ?: return@forEach
                        val p2 = atomPos[tr.toId] ?: return@forEach
                        drawTransferArrow(
                            from = p1,
                            to = p2,
                            transfer = tr,
                            unitPx = unitPx,
                            textMeasurer = textMeasurer,
                            captionFontSize = captionFontSize,
                            defaultColor = transferColor
                        )
                    }

                    // 5) Optional species caption below
                    el.caption?.takeIf { it.isNotBlank() }?.let { cap ->
                        val capLayout = textMeasurer.measure(
                            text = cap,
                            style = TextStyle(
                                fontSize = captionFontSize,
                                fontWeight = FontWeight.Medium,
                                color = captionColor
                            )
                        )
                        drawText(
                            textLayoutResult = capLayout,
                            topLeft = Offset(
                                slotLeft + (ms.widthPx - capLayout.size.width) / 2f,
                                size.height - capLayout.size.height - 2.dp.toPx()
                            )
                        )
                    }
                }
            }
            cursorX += ms.widthPx + gapX
        }
    }
}

private fun DrawScope.drawAtomNode(
    atom: DotAtom,
    center: Offset,
    unitPx: Float,
    textMeasurer: TextMeasurer,
    atomFontSize: androidx.compose.ui.unit.TextUnit,
    chargeFontSize: androidx.compose.ui.unit.TextUnit,
    primaryTextColor: Color,
    bracketColor: Color,
    dotColor: Color,
    crossColor: Color
) {
    val atomTint = parseHexColor(atom.colorHex) ?: primaryTextColor
    val symLayout = textMeasurer.measure(
        text = atom.symbol,
        style = TextStyle(
            fontSize = atomFontSize,
            fontWeight = FontWeight.Bold,
            color = atomTint
        )
    )
    val symTopLeft = Offset(
        center.x - symLayout.size.width / 2f,
        center.y - symLayout.size.height / 2f
    )
    drawText(symLayout, topLeft = symTopLeft)

    val halfW = max(symLayout.size.width / 2f, unitPx * 0.19f)
    val halfH = max(symLayout.size.height / 2f, unitPx * 0.19f)
    val orbitDistX = halfW + unitPx * 0.18f
    val orbitDistY = halfH + unitPx * 0.18f
    val pairSpacing = unitPx * 0.14f

    // Top electrons
    drawEdgeMarks(
        marks = atom.top,
        anchor = Offset(center.x, center.y - orbitDistY),
        horizontal = true,
        spacing = pairSpacing,
        unitPx = unitPx,
        dotColor = dotColor,
        crossColor = crossColor
    )
    // Bottom electrons
    drawEdgeMarks(
        marks = atom.bottom,
        anchor = Offset(center.x, center.y + orbitDistY),
        horizontal = true,
        spacing = pairSpacing,
        unitPx = unitPx,
        dotColor = dotColor,
        crossColor = crossColor
    )
    // Left electrons
    drawEdgeMarks(
        marks = atom.left,
        anchor = Offset(center.x - orbitDistX, center.y),
        horizontal = false,
        spacing = pairSpacing,
        unitPx = unitPx,
        dotColor = dotColor,
        crossColor = crossColor
    )
    // Right electrons
    drawEdgeMarks(
        marks = atom.right,
        anchor = Offset(center.x + orbitDistX, center.y),
        horizontal = false,
        spacing = pairSpacing,
        unitPx = unitPx,
        dotColor = dotColor,
        crossColor = crossColor
    )

    // Ionic square brackets + charge + stoichiometric coefficient
    if (atom.bracket || !atom.charge.isNullOrBlank()) {
        val hasSideDots = atom.left.isNotEmpty() || atom.right.isNotEmpty()
        val hasTopBottomDots = atom.top.isNotEmpty() || atom.bottom.isNotEmpty()
        val bHalfW = (if (hasSideDots) orbitDistX + unitPx * 0.15f else halfW + unitPx * 0.18f)
        val bHalfH = (if (hasTopBottomDots) orbitDistY + unitPx * 0.15f else halfH + unitPx * 0.18f)
        val hook = unitPx * 0.12f
        val strokeW = 1.8f.dp.toPx()

        val leftX = center.x - bHalfW
        val rightX = center.x + bHalfW
        val topY = center.y - bHalfH
        val botY = center.y + bHalfH

        val bracketPath = Path().apply {
            // Left `[`
            moveTo(leftX + hook, topY)
            lineTo(leftX, topY)
            lineTo(leftX, botY)
            lineTo(leftX + hook, botY)
            // Right `]`
            moveTo(rightX - hook, topY)
            lineTo(rightX, topY)
            lineTo(rightX, botY)
            lineTo(rightX - hook, botY)
        }
        drawPath(bracketPath, color = bracketColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))

        atom.coefficient?.takeIf { it.isNotBlank() }?.let { coeff ->
            val coeffLayout = textMeasurer.measure(
                text = coeff,
                style = TextStyle(fontSize = atomFontSize * 0.85f, fontWeight = FontWeight.SemiBold, color = atomTint)
            )
            drawText(
                coeffLayout,
                topLeft = Offset(
                    leftX - coeffLayout.size.width - unitPx * 0.06f,
                    center.y - coeffLayout.size.height / 2f
                )
            )
        }

        atom.charge?.takeIf { it.isNotBlank() }?.let { charge ->
            val cLayout = textMeasurer.measure(
                text = charge,
                style = TextStyle(fontSize = chargeFontSize, fontWeight = FontWeight.Bold, color = atomTint)
            )
            drawText(
                cLayout,
                topLeft = Offset(
                    rightX + unitPx * 0.04f,
                    topY - cLayout.size.height * 0.35f
                )
            )
        }
    }
}

private fun DrawScope.drawEdgeMarks(
    marks: List<ElectronMark>,
    anchor: Offset,
    horizontal: Boolean,
    spacing: Float,
    unitPx: Float,
    dotColor: Color,
    crossColor: Color
) {
    if (marks.isEmpty()) return
    val count = marks.size
    val totalSpan = spacing * (count - 1)
    marks.forEachIndexed { idx, mark ->
        val delta = -totalSpan / 2f + idx * spacing
        val pos = if (horizontal) Offset(anchor.x + delta, anchor.y) else Offset(anchor.x, anchor.y + delta)
        drawElectronMark(mark, pos, unitPx, dotColor, crossColor)
    }
}

private fun DrawScope.drawSharedBond(
    p1: Offset,
    p2: Offset,
    bond: DotBond,
    unitPx: Float,
    hasShells: Boolean,
    dotColor: Color,
    crossColor: Color,
    lineColor: Color
) {
    val dx = p2.x - p1.x
    val dy = p2.y - p1.y
    val dist = hypot(dx, dy).coerceAtLeast(1f)
    val ux = dx / dist
    val uy = dy / dist
    // Perpendicular unit vector
    val px = -uy
    val py = ux

    val mid = Offset((p1.x + p2.x) / 2f, (p1.y + p2.y) / 2f)
    val marks = bond.sharedMarks.ifEmpty {
        List(bond.order * 2) { i -> ElectronMark(if (i % 2 == 0) ElectronKind.DOT else ElectronKind.CROSS) }
    }

    if (bond.dative) {
        val start = Offset(p1.x + ux * (unitPx * 0.30f), p1.y + uy * (unitPx * 0.30f))
        val end = Offset(p2.x - ux * (unitPx * 0.30f), p2.y - uy * (unitPx * 0.30f))
        drawLine(lineColor, start, end, strokeWidth = 1.8f.dp.toPx(), cap = StrokeCap.Round)
        val angle = atan2(dy, dx)
        val arrowLen = unitPx * 0.14f
        val leftHead = Offset(end.x - cos(angle - 0.5f) * arrowLen, end.y - sin(angle - 0.5f) * arrowLen)
        val rightHead = Offset(end.x - cos(angle + 0.5f) * arrowLen, end.y - sin(angle + 0.5f) * arrowLen)
        drawLine(lineColor, end, leftHead, strokeWidth = 1.8f.dp.toPx(), cap = StrokeCap.Round)
        drawLine(lineColor, end, rightHead, strokeWidth = 1.8f.dp.toPx(), cap = StrokeCap.Round)
    }

    // Group marks into pairs of 2: stack multiple pairs perpendicularly across the shared bond zone
    val pairs = marks.chunked(2)
    val stackSpacing = unitPx * 0.18f
    val pairGap = unitPx * 0.13f
    val totalStack = stackSpacing * (pairs.size - 1)

    pairs.forEachIndexed { pairIdx, pair ->
        val stackOffset = -totalStack / 2f + pairIdx * stackSpacing
        val rowCenter = Offset(mid.x + px * stackOffset, mid.y + py * stackOffset)
        if (pair.size == 1) {
            drawElectronMark(pair[0], rowCenter, unitPx, dotColor, crossColor)
        } else {
            // Place pair slightly along the bond axis so `• ×` clearly reads as a shared pair (or stacked nicely)
            val m0 = Offset(rowCenter.x - ux * (pairGap * 0.5f), rowCenter.y - uy * (pairGap * 0.5f))
            val m1 = Offset(rowCenter.x + ux * (pairGap * 0.5f), rowCenter.y + uy * (pairGap * 0.5f))
            drawElectronMark(pair[0], m0, unitPx, dotColor, crossColor)
            drawElectronMark(pair[1], m1, unitPx, dotColor, crossColor)
        }
    }

    if (!hasShells && !bond.showSharedLoop) {
        // Subtle faint bond guide beneath shared pairs when shells aren't drawn
        val s1 = Offset(p1.x + ux * (unitPx * 0.28f), p1.y + uy * (unitPx * 0.28f))
        val s2 = Offset(p2.x - ux * (unitPx * 0.28f), p2.y - uy * (unitPx * 0.28f))
        drawLine(
            color = lineColor.copy(alpha = 0.25f),
            start = s1,
            end = s2,
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f))
        )
    }
}

private fun DrawScope.drawElectronMark(
    mark: ElectronMark,
    pos: Offset,
    unitPx: Float,
    defaultDotColor: Color,
    defaultCrossColor: Color
) {
    val radius = (unitPx * 0.052f).coerceIn(2.6f, 6.2f)
    when (mark.kind) {
        ElectronKind.DOT -> {
            val col = parseHexColor(mark.colorHex) ?: defaultDotColor
            drawCircle(color = col, radius = radius, center = pos)
        }
        ElectronKind.CROSS -> {
            val col = parseHexColor(mark.colorHex) ?: defaultCrossColor
            val r = radius * 1.15f
            val stroke = (radius * 0.62f).coerceIn(1.6f, 3.2f)
            drawLine(col, Offset(pos.x - r, pos.y - r), Offset(pos.x + r, pos.y + r), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(col, Offset(pos.x - r, pos.y + r), Offset(pos.x + r, pos.y - r), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

private fun DrawScope.drawTransferArrow(
    from: Offset,
    to: Offset,
    transfer: ElectronTransfer,
    unitPx: Float,
    textMeasurer: TextMeasurer,
    captionFontSize: androidx.compose.ui.unit.TextUnit,
    defaultColor: Color
) {
    val col = parseHexColor(transfer.colorHex) ?: defaultColor
    val start = Offset(from.x, from.y - unitPx * 0.48f)
    val end = Offset(to.x, to.y - unitPx * 0.48f)
    val ctrlY = min(start.y, end.y) - unitPx * 0.55f
    val ctrl = Offset((start.x + end.x) / 2f, ctrlY)

    val path = Path().apply {
        moveTo(start.x, start.y)
        quadraticBezierTo(ctrl.x, ctrl.y, end.x, end.y)
    }
    drawPath(
        path = path,
        color = col,
        style = Stroke(width = 1.8f.dp.toPx(), cap = StrokeCap.Round)
    )
    val angle = atan2(end.y - ctrl.y, end.x - ctrl.x)
    val headLen = unitPx * 0.13f
    drawLine(
        col,
        end,
        Offset(end.x - cos(angle - 0.55f) * headLen, end.y - sin(angle - 0.55f) * headLen),
        strokeWidth = 1.8f.dp.toPx(),
        cap = StrokeCap.Round
    )
    drawLine(
        col,
        end,
        Offset(end.x - cos(angle + 0.55f) * headLen, end.y - sin(angle + 0.55f) * headLen),
        strokeWidth = 1.8f.dp.toPx(),
        cap = StrokeCap.Round
    )

    transfer.label?.takeIf { it.isNotBlank() }?.let { lbl ->
        val layout = textMeasurer.measure(
            text = lbl,
            style = TextStyle(fontSize = captionFontSize, fontWeight = FontWeight.Bold, color = col)
        )
        drawText(
            layout,
            topLeft = Offset(ctrl.x - layout.size.width / 2f, ctrl.y + unitPx * 0.12f - layout.size.height)
        )
    }
}

private fun parseHexColor(hex: String?): Color? {
    val clean = hex?.trim()?.removePrefix("#") ?: return null
    val parsed = clean.toLongOrNull(16) ?: return null
    return when (clean.length) {
        6 -> Color(0xFF000000L or parsed)
        8 -> Color(parsed)
        else -> null
    }
}

@Composable
private fun FullscreenElectronDotDialog(
    diagram: ElectronDotDiagram,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val view = LocalView.current
        SideEffect {
            val win = (view.parent as? DialogWindowProvider)?.window
            if (win != null) {
                WindowCompat.setDecorFitsSystemWindows(win, false)
                win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            }
        }
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.Outlined.Science,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = diagram.title?.takeIf { it.isNotBlank() } ?: "Electron Dot Structure",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close")
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ElectronDotDiagramCanvas(
                        diagram = diagram,
                        unitDp = 88.dp
                    )
                }
                diagram.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                    Text(
                        text = notes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                    )
                }
            }
        }
    }
}
