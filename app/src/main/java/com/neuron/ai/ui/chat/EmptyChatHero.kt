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

    val intensity = if (isDark) 1.05f else 0.88f
    val cyan = Color(0xFF06B6D4)
    val violet = Color(0xFF8B5CF6)
    val indigo = Color(0xFF4F46E5)
    val blue = Color(0xFF3B82F6)
    val magenta = Color(0xFFEC4899)
    val teal = Color(0xFF2DD4BF)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .entrancePop()
    ) {
        // Full-hero organic aurora canvas spanning behind the emblem, greeting badge, AND heading
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            // Anchor vertical aura center between emblem and headline so glow reaches cleanly down past the heading
            val cy = h * 0.42f

            val c1 = Offset(
                x = cx + sin(phaseA + cos(phaseC) * 0.4f) * (w * 0.24f),
                y = cy + cos(phaseB + sin(phaseC) * 0.5f) * (h * 0.16f)
            )
            val r1 = maxOf(w * 0.48f, h * 0.52f) * (0.94f + 0.08f * breath)
            withTransform({
                rotate(degrees = (phaseA * 180f / PI.toFloat()) * 0.35f + sin(phaseC) * 20f, pivot = c1)
                scale(scaleX = 1.65f, scaleY = 1.05f, pivot = c1)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to cyan.copy(alpha = 0.32f * intensity),
                        0.40f to cyan.copy(alpha = 0.17f * intensity),
                        0.74f to cyan.copy(alpha = 0.05f * intensity),
                        1.0f to Color.Transparent,
                        center = c1,
                        radius = r1
                    ),
                    radius = r1,
                    center = c1
                )
            }

            val c2 = Offset(
                x = cx - cos(phaseB + 0.7f) * (w * 0.26f),
                y = cy + h * 0.10f - sin(phaseC + phaseA * 0.3f) * (h * 0.15f)
            )
            val r2 = maxOf(w * 0.46f, h * 0.50f) * (0.94f + 0.08f * (1f - breath))
            withTransform({
                rotate(degrees = -(phaseB * 180f / PI.toFloat()) * 0.45f + 42f, pivot = c2)
                scale(scaleX = 1.55f, scaleY = 1.08f, pivot = c2)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to violet.copy(alpha = 0.30f * intensity),
                        0.42f to indigo.copy(alpha = 0.16f * intensity),
                        0.78f to violet.copy(alpha = 0.05f * intensity),
                        1.0f to Color.Transparent,
                        center = c2,
                        radius = r2
                    ),
                    radius = r2,
                    center = c2
                )
            }

            val c3 = Offset(
                x = cx + sin(phaseC * 1.1f + 1.8f) * (w * 0.22f),
                y = cy + h * 0.18f + cos(phaseA + 0.9f) * (h * 0.14f)
            )
            val r3 = maxOf(w * 0.42f, h * 0.44f) * (0.92f + 0.07f * breath)
            withTransform({
                rotate(degrees = 24f + sin(phaseB) * 34f, pivot = c3)
                scale(scaleX = 1.50f, scaleY = 1.02f, pivot = c3)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to magenta.copy(alpha = 0.22f * intensity),
                        0.44f to magenta.copy(alpha = 0.10f * intensity),
                        0.80f to Color.Transparent,
                        1.0f to Color.Transparent,
                        center = c3,
                        radius = r3
                    ),
                    radius = r3,
                    center = c3
                )
            }

            val c4 = Offset(
                x = cx + cos(phaseA * 0.6f + phaseC) * (w * 0.18f),
                y = cy - sin(phaseB * 0.9f) * (h * 0.14f)
            )
            val r4 = maxOf(w * 0.44f, h * 0.48f) * (0.93f + 0.08f * (1f - breath))
            withTransform({
                rotate(degrees = -18f + cos(phaseC) * 30f, pivot = c4)
                scale(scaleX = 1.48f, scaleY = 1.12f, pivot = c4)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to blue.copy(alpha = 0.28f * intensity),
                        0.46f to teal.copy(alpha = 0.14f * intensity),
                        0.82f to blue.copy(alpha = 0.04f * intensity),
                        1.0f to Color.Transparent,
                        center = c4,
                        radius = r4
                    ),
                    radius = r4,
                    center = c4
                )
            }

            // Wide soft lower veil flowing smoothly right through the greeting pill and heading
            val headingGlowCenter = Offset(cx + sin(phaseC) * 20f, h * 0.56f + cos(phaseB) * 12f)
            val headingMistRadius = maxOf(w * 0.55f, h * 0.56f) * (0.96f + 0.06f * sin(phaseC))
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to violet.copy(alpha = 0.16f * intensity),
                    0.45f to cyan.copy(alpha = 0.10f * intensity),
                    0.78f to blue.copy(alpha = 0.04f * intensity),
                    1.0f to Color.Transparent,
                    center = headingGlowCenter,
                    radius = headingMistRadius
                ),
                radius = headingMistRadius,
                center = headingGlowCenter
            )

            // Luminous soft center bloom behind the floating N emblem
            val emblemCenter = Offset(cx, h * 0.24f)
            val coreRadius = minOf(w, h) * (0.34f + 0.04f * breath)
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to Color.White.copy(alpha = if (isDark) 0.14f else 0.58f),
                    0.48f to cyan.copy(alpha = 0.20f * intensity),
                    1.0f to Color.Transparent,
                    center = emblemCenter,
                    radius = coreRadius
                ),
                radius = coreRadius,
                center = emblemCenter
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xl)
        ) {
            Spacer(Modifier.height(Spacing.lg))

            val logoScale = 1f + 0.04f * breath
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(132.dp)
            ) {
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

            Spacer(Modifier.height(Spacing.md))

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
                    .padding(horizontal = Spacing.lg)
                    .entrancePop(delayMs = 180)
            )

            Spacer(Modifier.height(Spacing.xl))

            // Exactly 3 clean, uncluttered suggestion capsules
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm)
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
