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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.neuron.ai.ui.components.drawAuroraBlob
import com.neuron.ai.ui.components.entrancePop
import com.neuron.ai.ui.components.pressScale
import com.neuron.ai.ui.components.sectionEntrance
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

private val DarkAuroraPalette = listOf(
    Color(0xFF0EA5E9), // Sky Cyan
    Color(0xFF3B82F6), // Electric Blue
    Color(0xFF6366F1), // Indigo
    Color(0xFF9333EA), // Vivid Purple
    Color(0xFFEC4899), // Magenta Pink
    Color(0xFF14B8A6)  // Teal
)

private val LightAuroraPalette = listOf(
    Color(0xFF06B6D4), // Cyan
    Color(0xFF3B82F6), // Blue
    Color(0xFF6366F1), // Indigo
    Color(0xFF8B5CF6), // Violet
    Color(0xFFF43F5E), // Coral Rose / Pink
    Color(0xFF10B981)  // Emerald Mint
)

private val HeadlineGradientColors = listOf(
    Color(0xFF8B5CF6), // Royal Purple
    Color(0xFF06B6D4), // Electric Cyan
    Color(0xFF3B82F6), // Vibrant Blue
    Color(0xFFEC4899), // Neon Pink
    Color(0xFF8B5CF6)  // Loop
)

/**
 * Smooth multi-stop cyclic color palette across vibrant aura hues without sudden jumps.
 */
private fun auroraSpectrumColor(phase: Float, isDark: Boolean): Color {
    val palette = if (isDark) DarkAuroraPalette else LightAuroraPalette
    val sizeF = palette.size.toFloat()
    val wrapped = ((phase % sizeF) + sizeF) % sizeF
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
    externalPulseState: androidx.compose.runtime.IntState? = null,
    onAuraTapped: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isDark = LocalAppDarkMode.current
    var localTapPulse by remember { mutableIntStateOf(0) }
    var tapNormalized by remember { mutableStateOf<Offset?>(null) }

    val pulseProgress = remember { Animatable(1f) }
    val combinedPulse = localTapPulse + (externalPulseState?.intValue ?: externalPulse)
    LaunchedEffect(combinedPulse) {
        if (combinedPulse > 0) {
            pulseProgress.snapTo(0f)
            pulseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing)
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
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
        // Cached atmospheric aurora canvas: zero idle ticks at 0 FPS; animates only during explicit 620ms tap ripple.
        Canvas(modifier = Modifier.matchParentSize()) {
            val rippleVal = pulseProgress.value
            val rippleBoost = if (rippleVal < 0.99f) sin(rippleVal * PI.toFloat()) else 0f

            val intensity = (if (isDark) 0.96f else 0.86f) * (1f + 0.34f * rippleBoost)
            val cyan = auroraSpectrumColor(0.25f, isDark)
            val violet = auroraSpectrumColor(2.15f, isDark)
            val teal = auroraSpectrumColor(4.85f, isDark)

            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h * 0.40f

            val c1 = Offset(x = cx - w * 0.14f, y = h * 0.24f)
            val r1 = maxOf(w * 0.48f, h * 0.50f) * (0.95f + 0.05f * rippleBoost)
            withTransform({
                rotate(degrees = 14f, pivot = c1)
                scale(scaleX = 1.45f, scaleY = 0.96f, pivot = c1)
            }) {
                drawAuroraBlob(
                    center = c1,
                    radius = r1,
                    color = cyan,
                    alpha = (0.26f * intensity).coerceAtMost(0.55f)
                )
            }

            val c2 = Offset(x = cx + w * 0.16f, y = cy - h * 0.04f)
            val r2 = maxOf(w * 0.46f, h * 0.48f)
            withTransform({
                rotate(degrees = -18f, pivot = c2)
                scale(scaleX = 1.40f, scaleY = 0.98f, pivot = c2)
            }) {
                drawAuroraBlob(
                    center = c2,
                    radius = r2 * 0.90f,
                    color = violet,
                    alpha = (0.24f * intensity).coerceAtMost(0.50f)
                )
            }

            val emblemCenter = Offset(cx, h * 0.25f)
            val coreRadius = minOf(w, h) * (0.34f + 0.05f * rippleBoost)
            drawAuroraBlob(
                center = emblemCenter,
                radius = coreRadius,
                color = lerp(cyan, teal, 0.35f),
                alpha = (0.22f * intensity).coerceAtMost(0.45f)
            )

            if (rippleBoost > 0.01f) {
                val origin = tapNormalized?.let { Offset(w * it.x, h * it.y) } ?: Offset(cx, h * 0.25f)
                val ringRadius = (minOf(w, h) * 0.68f) * rippleVal.coerceAtLeast(0.05f)
                drawAuroraBlob(
                    center = origin,
                    radius = ringRadius * 0.85f,
                    color = cyan,
                    alpha = 0.20f * rippleBoost
                )
                drawCircle(
                    color = cyan.copy(alpha = 0.28f * rippleBoost * (1f - rippleVal)),
                    radius = ringRadius,
                    center = origin,
                    style = Stroke(width = 2.5f + 3.5f * (1f - rippleVal))
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xl)
        ) {
            Spacer(Modifier.height(Spacing.lg))

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(132.dp)
                    .entrancePop(delayMs = 0)
            ) {
                Image(
                    painter = painterResource(R.drawable.brand_logo),
                    contentDescription = "Neuron AI Brand Logo",
                    modifier = Modifier
                        .size(72.dp)
                        .graphicsLayer {
                            val rv = pulseProgress.value
                            val rb = if (rv < 0.99f) sin(rv * PI.toFloat()) else 0f
                            val s = 1f + 0.07f * rb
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
                modifier = Modifier.sectionEntrance(index = 0)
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
                    val greetingText = remember { greeting().uppercase() }
                    Text(
                        text = greetingText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            letterSpacing = 2.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(Modifier.height(Spacing.sm))

            val headlineBrush = remember { Brush.linearGradient(HeadlineGradientColors) }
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
                    .sectionEntrance(index = 1)
            )

            Spacer(Modifier.height(Spacing.xs))

            Text(
                text = "Ask questions, write code, or explore ideas with your on-device AI.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .sectionEntrance(index = 2)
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
                DefaultSuggestions.forEachIndexed { idx, suggestion ->
                    SuggestionCard(
                        suggestion = suggestion,
                        modifier = Modifier.sectionEntrance(index = 3 + idx),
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
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, suggestion.accentColor.copy(alpha = 0.35f)),
        tonalElevation = 1.dp,
        modifier = modifier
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
 * behind the transparent system navigation bar. Cached in Compose DisplayList when idle (0 FPS)
 * and smoothly ripples once for 620ms on composer tap/focus unless paused during gestures.
 */
@Composable
internal fun ComposerBottomAura(
    focusEngaged: Boolean,
    interactionPulse: Int = 0,
    interactionPulseState: androidx.compose.runtime.IntState? = null,
    hasMessages: Boolean = false,
    paused: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppDarkMode.current
    val pulseProgress = remember { Animatable(1f) }
    val pulseTrigger = interactionPulseState?.intValue ?: interactionPulse
    LaunchedEffect(pulseTrigger, paused) {
        if (pulseTrigger > 0 && !paused) {
            pulseProgress.snapTo(0f)
            pulseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing)
            )
        } else if (paused && pulseProgress.isRunning) {
            pulseProgress.snapTo(1f)
        }
    }

    val engagementBoostState = animateFloatAsState(
        targetValue = if (focusEngaged) 1f else 0f,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "composerFocusAura"
    )
    val chatDimFactorState = animateFloatAsState(
        targetValue = if (hasMessages) 0.42f else 0.78f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "composerChatDim"
    )

    Canvas(modifier = modifier) {
        val engagementBoost = engagementBoostState.value
        val chatDimFactor = chatDimFactorState.value
        val rippleVal = pulseProgress.value
        val rippleWave = if (rippleVal < 0.99f) sin(rippleVal * PI.toFloat()) else 0f
        val baseAlpha = chatDimFactor * (if (isDark) 0.90f else 0.88f) *
            (1f + 0.24f * engagementBoost + 0.36f * rippleWave)

        val leftPrimary = auroraSpectrumColor(0.35f, isDark)
        val rightPrimary = auroraSpectrumColor(2.90f, isDark)

        val w = size.width
        val h = size.height
        val baseY = h * 0.84f

        val cLeft = Offset(x = w * 0.30f, y = baseY - h * 0.10f)
        val rLeft = maxOf(w * 0.50f, h * 0.66f) * (0.96f + 0.08f * rippleWave)
        withTransform({ scale(scaleX = 1.45f, scaleY = 0.72f, pivot = cLeft) }) {
            drawAuroraBlob(
                center = cLeft,
                radius = rLeft * 0.88f,
                color = leftPrimary,
                alpha = (0.26f * baseAlpha).coerceAtMost(0.38f)
            )
        }

        val cRight = Offset(x = w * 0.72f, y = baseY - h * 0.08f)
        val rRight = maxOf(w * 0.48f, h * 0.64f) * (0.96f + 0.08f * rippleWave)
        withTransform({ scale(scaleX = 1.45f, scaleY = 0.72f, pivot = cRight) }) {
            drawAuroraBlob(
                center = cRight,
                radius = rRight * 0.88f,
                color = rightPrimary,
                alpha = (0.24f * baseAlpha).coerceAtMost(0.36f)
            )
        }

        if (rippleWave > 0.01f) {
            val waveCenter = Offset(w * 0.5f, h * 0.64f)
            val waveRadius = w * (0.34f + 0.46f * rippleVal)
            withTransform({ scale(scaleX = 1.40f, scaleY = 0.60f, pivot = waveCenter) }) {
                drawAuroraBlob(
                    center = waveCenter,
                    radius = waveRadius * 0.80f,
                    color = leftPrimary,
                    alpha = 0.20f * rippleWave * chatDimFactor
                )
            }
        }
    }
}

/**
 * Edge-to-edge top ambient aurora sitting directly behind the transparent status bar
 * and floating top controls. Cached in DisplayList when idle (0 FPS) with bounded interaction ripple.
 */
@Composable
internal fun TopHeaderAura(
    interactionPulse: Int = 0,
    interactionPulseState: androidx.compose.runtime.IntState? = null,
    hasMessages: Boolean = false,
    paused: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppDarkMode.current
    val pulseProgress = remember { Animatable(1f) }
    val pulseTrigger = interactionPulseState?.intValue ?: interactionPulse
    LaunchedEffect(pulseTrigger, paused) {
        if (pulseTrigger > 0 && !paused) {
            pulseProgress.snapTo(0f)
            pulseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing)
            )
        } else if (paused && pulseProgress.isRunning) {
            pulseProgress.snapTo(1f)
        }
    }
    val dimFactorState = animateFloatAsState(
        targetValue = if (hasMessages) 0.40f else 0.84f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "topAuraDim"
    )

    Canvas(modifier = modifier) {
        val dimFactor = dimFactorState.value
        val rippleVal = pulseProgress.value
        val rippleWave = if (rippleVal < 0.99f) sin(rippleVal * PI.toFloat()) else 0f
        val intensity = dimFactor * (if (isDark) 0.88f else 0.90f) * (1f + 0.26f * rippleWave)

        val leftHue = auroraSpectrumColor(0.45f, isDark)
        val rightHue = auroraSpectrumColor(2.95f, isDark)

        val w = size.width
        val h = size.height
        val topLeft = Offset(w * 0.34f, h * 0.16f)
        val r1 = maxOf(w * 0.50f, h * 0.60f)
        withTransform({ scale(scaleX = 1.48f, scaleY = 0.90f, pivot = topLeft) }) {
            drawAuroraBlob(
                center = topLeft,
                radius = r1 * 0.86f,
                color = leftHue,
                alpha = (0.24f * intensity).coerceAtMost(0.35f)
            )
        }
        val topRight = Offset(w * 0.68f, h * 0.18f)
        val r2 = maxOf(w * 0.48f, h * 0.56f)
        withTransform({ scale(scaleX = 1.45f, scaleY = 0.92f, pivot = topRight) }) {
            drawAuroraBlob(
                center = topRight,
                radius = r2 * 0.86f,
                color = rightHue,
                alpha = (0.22f * intensity).coerceAtMost(0.32f)
            )
        }
    }
}
