package com.neuron.ai.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.sin

/**
 * Animated live audio waveform visualizer bars responding in real time to microphone audio input levels.
 *
 * Design:
 * - Symmetric bar weights for a balanced look
 * - Smooth exponential moving average (EMA) on audio level to prevent jitter
 * - Clean idle state: bars rest at minimum height with a subtle breathing animation
 * - Tween-based animation (no bouncy overshoot) for smooth, professional motion
 * - Gradient color from activeColor to a lighter variant
 */
@Composable
fun AudioWaveformVisualizer(
    audioLevel: Float,
    modifier: Modifier = Modifier,
    barCount: Int = 7,
    activeColor: Color = MaterialTheme.colorScheme.primary
) {
    // Smooth the audio level with an exponential moving average to prevent jitter
    // from rapid RMS callbacks. Use a low-pass filter coefficient.
    val smoothedLevel = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(audioLevel) {
        // EMA: 0.3 = fast response, 0.7 = smooth. Use 0.35 for a good balance.
        smoothedLevel.floatValue = smoothedLevel.floatValue * 0.65f + audioLevel * 0.35f
    }

    // Idle breathing animation — only runs when audio level is low
    val infiniteTransition = rememberInfiniteTransition(label = "waveform_idle")
    val idlePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "waveform_phase"
    )

    // Symmetric bar weights: center bar is tallest, edges taper
    val barWeights = listOf(0.35f, 0.6f, 0.85f, 1.0f, 0.85f, 0.6f, 0.35f)
        .take(barCount)
        .let { weights ->
            if (weights.size < barCount) weights + List(barCount - weights.size) { 0.5f }
            else weights
        }

    val isActive = smoothedLevel.floatValue > 0.05f

    Row(
        modifier = modifier.height(32.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until barCount) {
            val weight = barWeights.getOrElse(i) { 0.5f }
            val idleOscillation = if (isActive) 0f else ((sin(idlePhase + i * 0.9f) + 1f) / 2f) * 0.15f

            val levelFactor = (smoothedLevel.floatValue * weight + idleOscillation).coerceIn(0.06f, 1f)
            val baseMinHeight = 4.dp
            val targetHeight = baseMinHeight + (24.dp * levelFactor)

            val animatedHeight by animateDpAsState(
                targetValue = targetHeight,
                animationSpec = tween(
                    durationMillis = 80,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing
                ),
                label = "bar_height_$i"
            )

            val alpha = (0.4f + smoothedLevel.floatValue * 0.6f).coerceIn(0.4f, 1f)

            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(animatedHeight)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                activeColor.copy(alpha = alpha),
                                activeColor.copy(alpha = (alpha * 0.6f).coerceIn(0.2f, 1f))
                            )
                        ),
                        shape = RoundedCornerShape(50)
                    )
            )
        }
    }
}
