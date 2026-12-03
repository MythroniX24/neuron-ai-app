package com.neuron.ai.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.R
import com.neuron.ai.ui.components.entrancePop
import com.neuron.ai.ui.components.pressScale
import com.neuron.ai.ui.components.rememberAnimatedGradientBrush
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** One tappable starter on the empty chat screen. */
internal data class ChatSuggestion(
    val label: String,
    val prompt: String,
    val icon: ImageVector,
    val accentColor: Color = Color(0xFF8B5CF6)
)

private val DefaultSuggestions = listOf(
    ChatSuggestion(
        label = "Explain a topic",
        prompt = "Explain how neural networks learn, with a simple analogy.",
        icon = Icons.Outlined.Lightbulb,
        accentColor = Color(0xFFF59E0B) // Amber
    ),
    ChatSuggestion(
        label = "Search the web",
        prompt = "Search the web for the latest breakthroughs in AI agents.",
        icon = Icons.Outlined.Search,
        accentColor = Color(0xFF06B6D4) // Cyan
    ),
    ChatSuggestion(
        label = "Code & debug",
        prompt = "Help me write and debug clean, idiomatic code.",
        icon = Icons.Outlined.Code,
        accentColor = Color(0xFF8B5CF6) // Purple
    )
)

/**
 * First-open hero for a brand-new chat:
 * - Living Neural Core Emblem with multi-layer breathing sweep aura
 * - Futuristic greeting pill badge
 * - Shimmering animated gradient headline ("How can I help you today?")
 * - Exactly 3 minimal, uncluttered suggestion capsules
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmptyChatHero(
    onSuggestion: (ChatSuggestion) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Spacing.lg, bottom = Spacing.xl)
            .entrancePop()
    ) {
        // Free-flowing, borderless living aurora with drifting gradient waves
        NeuralAuroraLogo()

        Spacer(Modifier.height(Spacing.sm))

        // Futuristic greeting pill badge
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
            modifier = Modifier.entrancePop(delayMs = 60)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
            ) {
                Text(
                    text = "✦",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.padding(end = 6.dp)
                )
                Text(
                    text = greeting().uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 2.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Spacer(Modifier.height(Spacing.sm))

        // Shimmering animated gradient headline
        val headlineBrush = rememberAnimatedGradientBrush(
            colors = listOf(
                Color(0xFF8B5CF6), // Royal Purple
                Color(0xFF06B6D4), // Electric Cyan
                Color(0xFF3B82F6), // Vibrant Blue
                Color(0xFFEC4899), // Neon Pink
                Color(0xFF8B5CF6)  // Loop
            ),
            durationMs = 4500
        )

        Text(
            text = "How can I help you today?",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                brush = headlineBrush
            ),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = Spacing.md)
                .entrancePop(delayMs = 120)
        )

        Spacer(Modifier.height(Spacing.xs))

        Text(
            text = "Ask questions, write code, or explore ideas with your on-device AI.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = Spacing.xl)
                .entrancePop(delayMs = 180)
        )

        Spacer(Modifier.height(Spacing.xl))

        // Exactly 3 clean, uncluttered suggestion capsules
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
        ) {
            DefaultSuggestions.forEachIndexed { index, suggestion ->
                SuggestionCard(
                    suggestion = suggestion,
                    delayMs = 240 + index * 70,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSuggestion(suggestion)
                    }
                )
            }
        }
    }
}

/**
 * Full-width borderless organic aurora behind the floating Neuron AI emblem.
 * Uses multiple drifting, counter-orbiting, stretched radial gradient ribbons that
 * seamlessly dissolve to Color.Transparent with zero hard circular rings.
 */
@Composable
private fun NeuralAuroraLogo(modifier: Modifier = Modifier) {
    val isDark = LocalAppDarkMode.current
    val transition = rememberInfiniteTransition(label = "neuralAurora")
    // Mutually-prime durations eliminate repeating pattern perception.
    val phaseA by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 17300, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phaseA"
    )
    val phaseB by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 26900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phaseB"
    )
    val phaseC by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 37100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phaseC"
    )
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )

    val intensity = if (isDark) 1.05f else 0.85f
    val cyan = Color(0xFF06B6D4)
    val violet = Color(0xFF8B5CF6)
    val indigo = Color(0xFF4F46E5)
    val blue = Color(0xFF3B82F6)
    val magenta = Color(0xFFEC4899)
    val teal = Color(0xFF2DD4BF)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(252.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val h = size.height

            // Wide organic aurora ribbons with non-repeating Lissajous orbits
            val c1 = Offset(
                x = cx + sin(phaseA + cos(phaseC) * 0.4f) * (size.width * 0.24f),
                y = cy + cos(phaseB + sin(phaseC) * 0.5f) * (h * 0.16f)
            )
            val r1 = h * (0.66f + 0.09f * breath)
            withTransform({
                rotate(degrees = (phaseA * 180f / PI.toFloat()) * 0.35f + sin(phaseC) * 20f, pivot = c1)
                scale(scaleX = 2.25f, scaleY = 0.82f, pivot = c1)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to cyan.copy(alpha = 0.34f * intensity),
                        0.38f to cyan.copy(alpha = 0.19f * intensity),
                        0.72f to cyan.copy(alpha = 0.06f * intensity),
                        1.0f to Color.Transparent,
                        center = c1,
                        radius = r1
                    ),
                    radius = r1,
                    center = c1
                )
            }

            val c2 = Offset(
                x = cx - cos(phaseB + 0.7f) * (size.width * 0.26f),
                y = cy - sin(phaseC + phaseA * 0.3f) * (h * 0.18f)
            )
            val r2 = h * (0.64f + 0.09f * (1f - breath))
            withTransform({
                rotate(degrees = -(phaseB * 180f / PI.toFloat()) * 0.45f + 42f, pivot = c2)
                scale(scaleX = 2.05f, scaleY = 0.86f, pivot = c2)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to violet.copy(alpha = 0.34f * intensity),
                        0.40f to indigo.copy(alpha = 0.18f * intensity),
                        0.76f to violet.copy(alpha = 0.05f * intensity),
                        1.0f to Color.Transparent,
                        center = c2,
                        radius = r2
                    ),
                    radius = r2,
                    center = c2
                )
            }

            val c3 = Offset(
                x = cx + sin(phaseC * 1.1f + 1.8f) * (size.width * 0.22f),
                y = cy + cos(phaseA + 0.9f) * (h * 0.17f)
            )
            val r3 = h * (0.58f + 0.07f * breath)
            withTransform({
                rotate(degrees = 24f + sin(phaseB) * 34f, pivot = c3)
                scale(scaleX = 1.90f, scaleY = 0.80f, pivot = c3)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to magenta.copy(alpha = 0.25f * intensity),
                        0.42f to magenta.copy(alpha = 0.11f * intensity),
                        0.78f to Color.Transparent,
                        1.0f to Color.Transparent,
                        center = c3,
                        radius = r3
                    ),
                    radius = r3,
                    center = c3
                )
            }

            val c4 = Offset(
                x = cx + cos(phaseA * 0.6f + phaseC) * (size.width * 0.18f),
                y = cy - sin(phaseB * 0.9f) * (h * 0.14f)
            )
            val r4 = h * (0.60f + 0.08f * (1f - breath))
            withTransform({
                rotate(degrees = -18f + cos(phaseC) * 30f, pivot = c4)
                scale(scaleX = 1.85f, scaleY = 0.92f, pivot = c4)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to blue.copy(alpha = 0.30f * intensity),
                        0.45f to teal.copy(alpha = 0.15f * intensity),
                        0.80f to blue.copy(alpha = 0.04f * intensity),
                        1.0f to Color.Transparent,
                        center = c4,
                        radius = r4
                    ),
                    radius = r4,
                    center = c4
                )
            }

            // Outer gossamer mist extending smoothly without edge cutoff
            val mistRadius = h * (0.72f + 0.06f * sin(phaseC))
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to violet.copy(alpha = 0.12f * intensity),
                    0.50f to cyan.copy(alpha = 0.06f * intensity),
                    1.0f to Color.Transparent,
                    center = Offset(cx + sin(phaseC) * 24f, cy + cos(phaseB) * 14f),
                    radius = mistRadius
                ),
                radius = mistRadius,
                center = Offset(cx + sin(phaseC) * 24f, cy + cos(phaseB) * 14f)
            )

            // Luminous soft center bloom behind emblem
            val coreRadius = h * (0.44f + 0.05f * breath)
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to Color.White.copy(alpha = if (isDark) 0.14f else 0.55f),
                    0.45f to cyan.copy(alpha = 0.18f * intensity),
                    1.0f to Color.Transparent,
                    center = Offset(cx, cy),
                    radius = coreRadius
                ),
                radius = coreRadius,
                center = Offset(cx, cy)
            )
        }

        val logoScale = 1f + 0.04f * breath
        Image(
            painter = painterResource(R.drawable.brand_logo),
            contentDescription = "Neuron AI Brand Logo",
            modifier = Modifier
                .size(72.dp)
                .graphicsLayer {
                    scaleX = logoScale
                    scaleY = logoScale
                }
        )
    }
}

@Composable
private fun SuggestionCard(
    suggestion: ChatSuggestion,
    delayMs: Int,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, suggestion.accentColor.copy(alpha = 0.35f)),
        tonalElevation = 1.dp,
        modifier = Modifier
            .entrancePop(delayMs)
            .pressScale(interaction, pressedScale = 0.94f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(suggestion.accentColor.copy(alpha = 0.15f))
            ) {
                Icon(
                    imageVector = suggestion.icon,
                    contentDescription = null,
                    tint = suggestion.accentColor,
                    modifier = Modifier.size(15.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = suggestion.label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
