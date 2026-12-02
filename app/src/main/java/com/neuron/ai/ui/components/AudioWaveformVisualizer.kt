package com.neuron.ai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * High-FPS acoustic spectrum waveform visualizer driven by live microphone RMS audio levels.
 *
 * Renders symmetric rounded capsule bars shaped by a smooth Gaussian/raised-sine bell envelope
 * modulated by multi-harmonic traveling waves so the waveform feels organic and responsive.
 */
@Composable
fun AudioWaveformVisualizer(
    audioLevel: Float,
    modifier: Modifier = Modifier,
    barCount: Int = 22,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    accentColor: Color = MaterialTheme.colorScheme.tertiary,
    maxHeight: Dp = 32.dp
) {
    val latestTarget by rememberUpdatedState(audioLevel.coerceIn(0f, 1f))
    val smoothedLevel = remember { mutableFloatStateOf(0f) }
    val phase = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = frameNanos

                val target = latestTarget
                val current = smoothedLevel.floatValue
                // Fast attack when voice rises, smooth natural tail decay when quiet
                val rate = if (target > current) 18f else 7.5f
                val alpha = (dt * rate).coerceIn(0f, 1f)
                smoothedLevel.floatValue = current + (target - current) * alpha

                // Speed up wave travel proportionally with voice energy
                val speed = 2.4f + smoothedLevel.floatValue * 6.5f
                phase.floatValue = (phase.floatValue + dt * speed) % (200f * PI.toFloat())
            }
        }
    }

    val safeBarCount = barCount.coerceAtLeast(5)
    val level = smoothedLevel.floatValue
    val t = phase.floatValue

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(maxHeight)
    ) {
        val totalWidth = size.width
        val totalHeight = size.height
        if (totalWidth <= 0f || totalHeight <= 0f) return@Canvas

        // Fit sleek capsule bars cleanly across the available width
        val slotWidth = totalWidth / safeBarCount
        val barWidth = (slotWidth * 0.52f).coerceIn(2.2.dp.toPx(), 4.5.dp.toPx())
        val minBarH = 3.dp.toPx()
        val usableMaxH = (totalHeight - 2.dp.toPx()).coerceAtLeast(minBarH)
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)

        val brush = Brush.verticalGradient(
            colors = listOf(
                activeColor.copy(alpha = (0.55f + level * 0.45f).coerceIn(0.45f, 1f)),
                accentColor.copy(alpha = (0.45f + level * 0.45f).coerceIn(0.35f, 0.95f))
            )
        )

        for (i in 0 until safeBarCount) {
            val normalizedPos = (i + 0.5f) / safeBarCount.toFloat() // 0..1
            // Smooth raised-sine bell envelope peeking gracefully in the center
            val envelope = sin(normalizedPos * PI.toFloat()).pow(0.85f)

            // Organic dual-harmonic voice modulation
            val harmonic1 = (sin(t * 1.9f + i * 0.62f) + 1f) * 0.5f
            val harmonic2 = (cos(t * 1.15f - i * 0.41f) + 1f) * 0.5f
            val dynamicRipple = 0.45f + 0.55f * (0.65f * harmonic1 + 0.35f * harmonic2)

            // Subtle breathing floor when listening quietly
            val idleFloor = 0.08f + 0.09f * abs(sin(t * 0.8f + i * 0.48f))
            val energy = (level * envelope * dynamicRipple * 1.25f) + idleFloor * envelope

            val barH = (minBarH + (usableMaxH - minBarH) * energy.coerceIn(0f, 1f))
                .coerceIn(minBarH, usableMaxH)

            val centerX = slotWidth * (i + 0.5f)
            val left = centerX - barWidth / 2f
            val top = (totalHeight - barH) / 2f

            drawRoundRect(
                brush = brush,
                topLeft = Offset(left, top),
                size = Size(barWidth, barH),
                cornerRadius = radius
            )
        }
    }
}
