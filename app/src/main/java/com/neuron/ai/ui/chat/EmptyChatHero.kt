package com.neuron.ai.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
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
 * Monotonic continuous frame clock in seconds. Never wraps or resets to 0,
 * preventing any phase-multiplication jump/jerk in multi-frequency aurora drifts.
 */
@Composable
private fun rememberContinuousTimeSecondsState(
    paused: Boolean = false,
    throttleIdleMs: Long = 0L
): androidx.compose.runtime.State<Float> {
    val elapsed = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(paused, throttleIdleMs) {
        if (paused) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val deltaSec = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.08f)
                    elapsed.floatValue += deltaSec
                }
                lastNanos = frameNanos
            }
            if (throttleIdleMs > 0L) {
                kotlinx.coroutines.delay(throttleIdleMs)
            }
        }
    }
    return elapsed
}

/**
 * Smooth multi-stop cyclic color palette across vibrant aura hues without sudden jumps.
 */
private fun auroraSpectrumColor(phase: Float, isDark: Boolean): Color {
    val palette = if (isDark) {
        listOf(
            Color(0xFF0EA5E9), // Sky Cyan
            Color(0xFF3B82F6), // Electric Blue
            Color(0xFF6366F1), // Indigo
            Color(0xFF9333EA), // Vivid Purple
            Color(0xFFEC4899), // Magenta Pink
            Color(0xFF14B8A6)  // Teal
        )
    } else {
        listOf(
            Color(0xFF06B6D4), // Cyan
            Color(0xFF3B82F6), // Blue
            Color(0xFF6366F1), // Indigo
            Color(0xFF8B5CF6), // Violet
            Color(0xFFF43F5E), // Coral Rose / Pink
            Color(0xFF10B981)  // Emerald Mint
        )
    }
    val wrapped = ((phase % palette.size.toFloat()) + palette.size) % palette.size
    val idx = wrapped.toInt() % palette.size
    val next = (idx + 1) % palette.size
    val frac = wrapped - wrapped.toInt()
    return lerp(palette[idx], palette[next], frac)
}

/**
 * First-open hero for a brand-new chat:
 * - Living Neural Core Emblem with continuous non-repeating organic aurora sweep
 * - Interactive tap-to-ripple energy waves (responds to aura taps & composer focus/taps)
 * - Futuristic greeting pill badge + animated gradient headline + 3 suggestion capsules
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmptyChatHero(
    onSuggestion: (ChatSuggestion) -> Unit,
    externalPulse: Int = 0,
    onAuraTapped: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isDark = LocalAppDarkMode.current
    val timeState = rememberContinuousTimeSecondsState()
    var localTapPulse by remember { mutableIntStateOf(0) }
    var tapNormalized by remember { mutableStateOf<Offset?>(null) }

    val pulseProgress = remember { Animatable(1f) }
    val combinedPulse = localTapPulse + externalPulse
    LaunchedEffect(combinedPulse) {
        if (combinedPulse > 0) {
            pulseProgress.snapTo(0f)
            pulseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 920, easing = FastOutSlowInEasing)
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .entrancePop()
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    tapNormalized = Offset(
                        x = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0.1f, 0.9f),
                        y = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0.1f, 0.9f)
                    )
                    localTapPulse++
                    onAuraTapped()
                }
            }
    ) {
        // Full-hero organic aurora canvas: reads timeState ONLY inside draw phase (0 recompositions/sec)
        Canvas(modifier = Modifier.matchParentSize()) {
            val t = timeState.value
            val driftA = t * 0.68f
            val driftB = t * 0.49f
            val driftC = t * 0.37f
            val driftD = t * 0.24f
            val breath = 0.5f + 0.5f * sin(t * 1.35f + cos(t * 0.45f) * 0.5f)
            val rippleVal = pulseProgress.value
            val rippleBoost = if (rippleVal < 0.99f) sin(rippleVal * PI.toFloat()) else 0f

            val intensity = (if (isDark) 1.08f else 0.94f) * (1f + 0.38f * rippleBoost)
            val colorPhase = t * 0.42f
            val cyan = auroraSpectrumColor(colorPhase, isDark)
            val violet = auroraSpectrumColor(colorPhase + 1.8f, isDark)
            val indigo = auroraSpectrumColor(colorPhase + 2.6f, isDark)
            val blue = auroraSpectrumColor(colorPhase + 0.9f, isDark)
            val magenta = auroraSpectrumColor(colorPhase + 3.4f, isDark)
            val teal = auroraSpectrumColor(colorPhase + 4.9f, isDark)

            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h * 0.42f

            // Wide top-bleeding clouds centered high enough so the aura reaches cleanly
            // behind the floating top buttons and status bar (no mid-screen cutoff).
            val c1 = Offset(
                x = cx + sin(driftA + cos(driftC) * 0.45f) * (w * 0.25f),
                y = h * 0.22f + cos(driftB + sin(driftD) * 0.5f) * (h * 0.14f)
            )
            val r1 = maxOf(w * 0.56f, h * 0.60f) * (0.94f + 0.08f * breath + 0.06f * rippleBoost)
            withTransform({
                rotate(degrees = t * 8.5f + sin(driftC) * 24f, pivot = c1)
                scale(scaleX = 1.65f, scaleY = 1.06f, pivot = c1)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to cyan.copy(alpha = (0.31f * intensity).coerceAtMost(0.65f)),
                        0.40f to cyan.copy(alpha = (0.16f * intensity).coerceAtMost(0.45f)),
                        0.74f to cyan.copy(alpha = 0.05f * intensity),
                        1.0f to cyan.copy(alpha = 0f),
                        center = c1,
                        radius = r1
                    ),
                    radius = r1,
                    center = c1
                )
            }

            val c2 = Offset(
                x = cx - cos(driftB + 0.7f + sin(driftD) * 0.4f) * (w * 0.26f),
                y = cy - h * 0.04f - sin(driftC + driftA * 0.31f) * (h * 0.15f)
            )
            val r2 = maxOf(w * 0.52f, h * 0.56f) * (0.94f + 0.08f * (1f - breath))
            withTransform({
                rotate(degrees = -t * 6.8f + 42f, pivot = c2)
                scale(scaleX = 1.56f, scaleY = 1.08f, pivot = c2)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to violet.copy(alpha = (0.29f * intensity).coerceAtMost(0.60f)),
                        0.42f to indigo.copy(alpha = (0.15f * intensity).coerceAtMost(0.40f)),
                        0.78f to violet.copy(alpha = 0.05f * intensity),
                        1.0f to violet.copy(alpha = 0f),
                        center = c2,
                        radius = r2
                    ),
                    radius = r2,
                    center = c2
                )
            }

            val c3 = Offset(
                x = cx + sin(driftC * 1.13f + 1.8f) * (w * 0.23f),
                y = cy + h * 0.10f + cos(driftA * 0.77f + 0.9f) * (h * 0.14f)
            )
            val r3 = maxOf(w * 0.48f, h * 0.50f) * (0.92f + 0.07f * breath)
            withTransform({
                rotate(degrees = t * 5.2f + sin(driftB) * 32f, pivot = c3)
                scale(scaleX = 1.50f, scaleY = 1.02f, pivot = c3)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to magenta.copy(alpha = (0.22f * intensity).coerceAtMost(0.50f)),
                        0.44f to magenta.copy(alpha = 0.10f * intensity),
                        0.80f to magenta.copy(alpha = 0f),
                        1.0f to magenta.copy(alpha = 0f),
                        center = c3,
                        radius = r3
                    ),
                    radius = r3,
                    center = c3
                )
            }

            val c4 = Offset(
                x = cx + cos(driftA * 0.61f + driftC) * (w * 0.19f),
                y = cy - h * 0.08f - sin(driftB * 0.89f) * (h * 0.14f)
            )
            val r4 = maxOf(w * 0.50f, h * 0.54f) * (0.93f + 0.08f * (1f - breath))
            withTransform({
                rotate(degrees = -t * 4.4f + cos(driftC) * 28f, pivot = c4)
                scale(scaleX = 1.48f, scaleY = 1.12f, pivot = c4)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to blue.copy(alpha = (0.27f * intensity).coerceAtMost(0.55f)),
                        0.46f to teal.copy(alpha = 0.14f * intensity),
                        0.82f to blue.copy(alpha = 0.04f * intensity),
                        1.0f to blue.copy(alpha = 0f),
                        center = c4,
                        radius = r4
                    ),
                    radius = r4,
                    center = c4
                )
            }

            // Wide soft lower veil flowing smoothly right through the greeting pill and heading
            val headingGlowCenter = Offset(cx + sin(driftC) * 22f, h * 0.56f + cos(driftB) * 14f)
            val headingMistRadius = maxOf(w * 0.56f, h * 0.58f) * (0.96f + 0.06f * sin(driftC))
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to violet.copy(alpha = 0.16f * intensity),
                    0.45f to cyan.copy(alpha = 0.10f * intensity),
                    0.78f to blue.copy(alpha = 0.04f * intensity),
                    1.0f to blue.copy(alpha = 0f),
                    center = headingGlowCenter,
                    radius = headingMistRadius
                ),
                radius = headingMistRadius,
                center = headingGlowCenter
            )

            // Interactive luminous energy ripple from user tap / prompt interaction
            if (rippleBoost > 0.01f) {
                val origin = tapNormalized?.let { Offset(w * it.x, h * it.y) } ?: Offset(cx, h * 0.25f)
                val ringRadius = (minOf(w, h) * 0.72f) * rippleVal.coerceAtLeast(0.05f)
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to cyan.copy(alpha = 0.24f * rippleBoost),
                        0.55f to violet.copy(alpha = 0.14f * rippleBoost),
                        1.0f to violet.copy(alpha = 0f),
                        center = origin,
                        radius = ringRadius * 1.15f
                    ),
                    radius = ringRadius * 1.15f,
                    center = origin
                )
                drawCircle(
                    color = cyan.copy(alpha = 0.30f * rippleBoost * (1f - rippleVal)),
                    radius = ringRadius,
                    center = origin,
                    style = Stroke(width = 2.5f + 4f * (1f - rippleVal))
                )
            }

            // Luminous soft center bloom behind the floating N emblem
            val emblemCenter = Offset(cx, h * 0.24f)
            val coreRadius = minOf(w, h) * (0.34f + 0.04f * breath + 0.06f * rippleBoost)
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to Color.White.copy(alpha = if (isDark) 0.16f else 0.62f),
                    0.48f to cyan.copy(alpha = (0.20f * intensity).coerceAtMost(0.45f)),
                    1.0f to cyan.copy(alpha = 0f),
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

            val logoScale = {
                val curT = timeState.value
                val curBreath = 0.5f + 0.5f * sin(curT * 1.35f + cos(curT * 0.45f) * 0.5f)
                val rv = pulseProgress.value
                val rb = if (rv < 0.99f) sin(rv * PI.toFloat()) else 0f
                1f + 0.04f * curBreath + 0.08f * rb
            }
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
                            val s = logoScale()
                            scaleX = s
                            scaleY = s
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

/**
 * Ambient bottom aurora rising beneath the prompt composer and seamlessly passing
 * behind the transparent system navigation bar. Reacts with a smooth luminous pulse
 * whenever the composer is focused or tapped, or when tapped directly.
 */
@Composable
internal fun ComposerBottomAura(
    focusEngaged: Boolean,
    interactionPulse: Int,
    hasMessages: Boolean = false,
    paused: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppDarkMode.current
    val pulseProgress = remember { Animatable(1f) }
    val rippleActive = pulseProgress.value < 0.99f
    val timeState = rememberContinuousTimeSecondsState(
        paused = paused,
        throttleIdleMs = when {
            hasMessages && !rippleActive -> 34L
            rippleActive -> 0L
            else -> 16L
        }
    )

    LaunchedEffect(interactionPulse) {
        if (interactionPulse > 0) {
            pulseProgress.snapTo(0f)
            pulseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 880, easing = FastOutSlowInEasing)
            )
        }
    }

    val engagementBoost by animateFloatAsState(
        targetValue = if (focusEngaged) 1f else 0f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "composerFocusAura"
    )
    // Balanced visibility during active chat so moving colors stay clear & atmospheric
    val chatDimFactor by animateFloatAsState(
        targetValue = if (hasMessages) 0.46f else 0.85f,
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "composerChatDim"
    )

    Canvas(modifier = modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Auto }) {
        val t = timeState.value
        val rippleVal = pulseProgress.value
        val rippleWave = if (rippleVal < 0.99f) sin(rippleVal * PI.toFloat()) else 0f
        val breathe = 0.86f + 0.14f * sin(t * 1.45f)
        val baseAlpha = chatDimFactor * breathe * (if (isDark) 0.96f else 0.95f) *
            (1f + 0.28f * engagementBoost + 0.42f * rippleWave)

        val colorPhase = t * 0.48f
        val leftPrimary = auroraSpectrumColor(colorPhase, isDark)
        val leftSecondary = auroraSpectrumColor(colorPhase + 1.35f, isDark)
        val rightPrimary = auroraSpectrumColor(colorPhase + 2.85f, isDark)
        val centerGlow = auroraSpectrumColor(colorPhase + 4.35f, isDark)

        val w = size.width
        val h = size.height
        val baseY = h * 0.82f

        val drift1 = t * 0.78f
        val drift2 = t * 0.56f
        val drift3 = t * 0.41f

        val cLeft = Offset(
            x = w * (0.28f + 0.22f * sin(drift1 + cos(drift3) * 0.55f)),
            y = baseY - h * (0.12f + 0.09f * cos(drift2))
        )
        val rLeft = maxOf(w * 0.56f, h * 0.72f) * (0.94f + 0.10f * sin(drift2) + 0.10f * rippleWave)
        withTransform({ scale(scaleX = 1.50f, scaleY = 0.74f, pivot = cLeft) }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to leftPrimary.copy(alpha = (0.34f * baseAlpha).coerceAtMost(0.46f)),
                    0.38f to leftSecondary.copy(alpha = (0.18f * baseAlpha).coerceAtMost(0.28f)),
                    0.72f to leftSecondary.copy(alpha = (0.05f * baseAlpha).coerceAtMost(0.10f)),
                    1.0f to Color.Transparent,
                    center = cLeft,
                    radius = rLeft
                ),
                radius = rLeft,
                center = cLeft
            )
        }

        val cRight = Offset(
            x = w * (0.72f - 0.22f * cos(drift2 + sin(drift3) * 0.55f)),
            y = baseY - h * (0.10f + 0.09f * sin(drift1))
        )
        val rRight = maxOf(w * 0.54f, h * 0.70f) * (0.94f + 0.10f * cos(drift3) + 0.10f * rippleWave)
        withTransform({ scale(scaleX = 1.50f, scaleY = 0.74f, pivot = cRight) }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to rightPrimary.copy(alpha = (0.32f * baseAlpha).coerceAtMost(0.44f)),
                    0.38f to leftPrimary.copy(alpha = (0.16f * baseAlpha).coerceAtMost(0.26f)),
                    0.72f to rightPrimary.copy(alpha = (0.05f * baseAlpha).coerceAtMost(0.10f)),
                    1.0f to Color.Transparent,
                    center = cRight,
                    radius = rRight
                ),
                radius = rRight,
                center = cRight
            )
        }

        val cCenter = Offset(
            x = w * (0.50f + 0.16f * sin(drift3)),
            y = h * (0.74f + 0.08f * cos(drift1))
        )
        val rCenter = maxOf(w * 0.50f, h * 0.64f) * (0.96f + 0.06f * engagementBoost + 0.08f * rippleWave)
        withTransform({ scale(scaleX = 1.60f, scaleY = 0.72f, pivot = cCenter) }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to centerGlow.copy(alpha = (0.28f * baseAlpha).coerceAtMost(0.40f)),
                    0.50f to leftPrimary.copy(alpha = (0.12f * baseAlpha).coerceAtMost(0.18f)),
                    1.0f to Color.Transparent,
                    center = cCenter,
                    radius = rCenter
                ),
                radius = rCenter,
                center = cCenter
            )
        }

        if (rippleWave > 0.01f) {
            val waveCenter = Offset(w * 0.5f, h * 0.64f)
            val waveRadius = w * (0.36f + 0.52f * rippleVal)
            withTransform({ scale(scaleX = 1.45f, scaleY = 0.62f, pivot = waveCenter) }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to leftPrimary.copy(alpha = 0.24f * rippleWave * chatDimFactor),
                        0.50f to rightPrimary.copy(alpha = 0.14f * rippleWave * chatDimFactor),
                        1.0f to Color.Transparent,
                        center = waveCenter,
                        radius = waveRadius
                    ),
                    radius = waveRadius,
                    center = waveCenter
                )
            }
        }
    }
}

/**
 * Edge-to-edge top ambient aurora sitting directly behind the transparent status bar
 * and floating top controls, morphing hues & gliding smoothly in both Light and Dark mode.
 */
@Composable
internal fun TopHeaderAura(
    interactionPulse: Int,
    hasMessages: Boolean = false,
    paused: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppDarkMode.current
    val pulseProgress = remember { Animatable(1f) }
    val rippleActive = pulseProgress.value < 0.99f
    val timeState = rememberContinuousTimeSecondsState(
        paused = paused,
        throttleIdleMs = when {
            hasMessages && !rippleActive -> 34L
            rippleActive -> 0L
            else -> 16L
        }
    )
    LaunchedEffect(interactionPulse) {
        if (interactionPulse > 0) {
            pulseProgress.snapTo(0f)
            pulseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 880, easing = FastOutSlowInEasing)
            )
        }
    }
    val dimFactor by animateFloatAsState(
        targetValue = if (hasMessages) 0.42f else 0.92f,
        animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
        label = "topAuraDim"
    )

    Canvas(modifier = modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Auto }) {
        val t = timeState.value
        val rippleVal = pulseProgress.value
        val rippleWave = if (rippleVal < 0.99f) sin(rippleVal * PI.toFloat()) else 0f
        val breathe = 0.88f + 0.12f * cos(t * 1.3f)
        val intensity = dimFactor * (if (isDark) 0.92f else 0.96f) * breathe * (1f + 0.30f * rippleWave)

        val phase = t * 0.46f
        val leftHue = auroraSpectrumColor(phase, isDark)
        val midHue = auroraSpectrumColor(phase + 1.9f, isDark)
        val rightHue = auroraSpectrumColor(phase + 3.8f, isDark)

        val w = size.width
        val h = size.height
        val d1 = t * 0.70f
        val d2 = t * 0.49f
        val topLeft = Offset(w * (0.34f + 0.22f * sin(d1)), h * (0.14f + 0.11f * cos(d2)))
        val r1 = maxOf(w * 0.56f, h * 0.65f)
        withTransform({ scale(scaleX = 1.55f, scaleY = 0.92f, pivot = topLeft) }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to leftHue.copy(alpha = (0.30f * intensity).coerceAtMost(0.42f)),
                    0.45f to midHue.copy(alpha = (0.15f * intensity).coerceAtMost(0.24f)),
                    1.0f to Color.Transparent,
                    center = topLeft,
                    radius = r1
                ),
                radius = r1,
                center = topLeft
            )
        }
        val topRight = Offset(w * (0.68f - 0.21f * cos(d2)), h * (0.18f + 0.10f * sin(d1)))
        val r2 = maxOf(w * 0.52f, h * 0.60f)
        withTransform({ scale(scaleX = 1.50f, scaleY = 0.95f, pivot = topRight) }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to rightHue.copy(alpha = (0.26f * intensity).coerceAtMost(0.38f)),
                    0.48f to midHue.copy(alpha = (0.13f * intensity).coerceAtMost(0.20f)),
                    1.0f to Color.Transparent,
                    center = topRight,
                    radius = r2
                ),
                radius = r2,
                center = topRight
            )
        }
    }
}
