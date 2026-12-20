package com.neuron.ai.ui.chat.diagram

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.neuron.ai.core.chemistry.AtomShellSpec
import com.neuron.ai.core.chemistry.AtomStructureParser
import com.neuron.ai.ui.components.ConfigureFullscreenDialogWindow
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun InteractiveAtomStructureCard(
    rawInput: String,
    modifier: Modifier = Modifier
) {
    val spec = remember(rawInput) { AtomStructureParser.parse(rawInput) }
    var showFullscreen by remember { mutableStateOf(false) }

    if (spec == null) {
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
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AtomBohrCanvas(spec = spec, diameterDp = 216.dp)
            Spacer(Modifier.size(4.dp))
            Text(
                text = buildString {
                    append("${spec.name} (${spec.symbol}${spec.charge.orEmpty()}) · Z=${spec.atomicNumber}")
                    append(" · Shells: ${spec.shells.joinToString(", ")}")
                },
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            spec.orbitalConfig?.takeIf { it.isNotBlank() }?.let { cfg ->
                Text(
                    text = "Config: $cfg · ${spec.atomicNumber}p⁺, ${spec.neutrons}n⁰",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                )
            }
            spec.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.padding(top = 4.dp)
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
                contentDescription = "Expand atomic structure",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp)
            )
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
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.sm, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(onClick = { showFullscreen = false }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close")
                        }
                        Text(
                            text = "${spec.name} (${spec.symbol}) — Bohr Model",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.size(12.dp))
                    AtomBohrCanvas(spec = spec, diameterDp = 330.dp)
                    Spacer(Modifier.size(14.dp))
                    Text(
                        text = "Protons: ${spec.atomicNumber}   Neutrons: ${spec.neutrons}   Electrons: ${spec.shells.sum()}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Shells (K, L, M…): ${spec.shells.joinToString(", ")}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    spec.orbitalConfig?.let {
                        Text(
                            text = "Electronic Configuration: $it",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AtomBohrCanvas(
    spec: AtomShellSpec,
    diameterDp: Dp = 216.dp,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppDarkMode.current
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    val nucleusColor = if (isDark) Color(0xFFF59E0B) else Color(0xFFD97706)
    val coreOrbitColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.40f)
    val innerElectronColor = if (isDark) Color(0xFF60A5FA) else Color(0xFF2563EB)
    val valenceElectronColor = if (isDark) Color(0xFF34D399) else Color(0xFF059669)
    val onNucleusColor = Color.White

    val diameterPx = with(density) { diameterDp.toPx() }
    val nucFontSize = (diameterDp.value * 0.088f).coerceIn(13f, 24f).sp
    val subFontSize = (diameterDp.value * 0.048f).coerceIn(8f, 13f).sp

    Canvas(modifier = modifier.size(diameterDp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = (minOf(size.width, size.height) / 2f) - 10.dp.toPx()
        val nucRadius = (maxRadius * 0.21f).coerceIn(18.dp.toPx(), 34.dp.toPx())

        val shellCount = spec.shells.size.coerceAtLeast(1)
        val ringStep = (maxRadius - nucRadius - 6.dp.toPx()) / shellCount

        // Draw shells & electrons from inner K-shell out to valence shell
        spec.shells.forEachIndexed { sIdx, count ->
            val r = nucRadius + ringStep * (sIdx + 1)
            val isValence = sIdx == spec.shells.lastIndex
            drawCircle(
                color = if (isValence) valenceElectronColor.copy(alpha = 0.55f) else coreOrbitColor,
                radius = r,
                center = center,
                style = Stroke(width = if (isValence) 1.6.dp.toPx() else 1.2.dp.toPx())
            )
            val electronRadius = (diameterPx * 0.022f).coerceIn(3.dp.toPx(), 5.8.dp.toPx())
            val eColor = if (isValence) valenceElectronColor else innerElectronColor
            val startAngle = -PI / 2.0 + (sIdx * 0.35)
            for (k in 0 until count) {
                val ang = startAngle + (2.0 * PI * k / count.coerceAtLeast(1))
                val ex = center.x + (r * cos(ang)).toFloat()
                val ey = center.y + (r * sin(ang)).toFloat()
                drawCircle(color = eColor, radius = electronRadius, center = Offset(ex, ey))
                drawCircle(
                    color = Color.White.copy(alpha = 0.7f),
                    radius = electronRadius * 0.36f,
                    center = Offset(ex - electronRadius * 0.22f, ey - electronRadius * 0.22f)
                )
            }
        }

        // Central nucleus badge
        drawCircle(color = nucleusColor, radius = nucRadius, center = center)
        val symLayout = textMeasurer.measure(
            text = spec.symbol,
            style = TextStyle(fontSize = nucFontSize, fontWeight = FontWeight.Bold, color = onNucleusColor)
        )
        val pnLayout = textMeasurer.measure(
            text = "${spec.atomicNumber}p⁺",
            style = TextStyle(fontSize = subFontSize, fontWeight = FontWeight.SemiBold, color = onNucleusColor.copy(alpha = 0.92f))
        )
        val totalH = symLayout.size.height + pnLayout.size.height * 0.8f
        drawText(symLayout, topLeft = Offset(center.x - symLayout.size.width / 2f, center.y - totalH / 2f))
        drawText(pnLayout, topLeft = Offset(center.x - pnLayout.size.width / 2f, center.y + totalH / 2f - pnLayout.size.height))
    }
}
