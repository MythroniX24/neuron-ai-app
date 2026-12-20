package com.neuron.ai.ui.components

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.neuron.ai.ui.theme.LocalAppDarkMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Neuron-AI motion primitives — ONE shared language for the whole app:
 * quick springs, subtle movement, nothing bouncy-cartoonish.
 *
 * Everything runs through `graphicsLayer`/draw phases so animating never
 * recomposes the content behind it.
 */

/**
 * Press feedback: scales to [pressedScale] while the pointer is down and
 * springs back on release. Share the SAME [interactionSource] you pass to
 * the clickable/Surface so it tracks real presses.
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.96f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pressScale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Convenience overload that owns its interaction source. */
fun Modifier.pressScale(pressedScale: Float = 0.96f): Modifier = composed {
    pressScale(remember { MutableInteractionSource() }, pressedScale)
}

/**
 * One-shot entrance: pops from 85% scale/transparent to full, with an
 * optional stagger [delayMs]. [enabled] = false renders statically — used
 * to avoid replaying the pop for recycled (scrolled-back) list items.
 */
fun Modifier.entrancePop(delayMs: Int = 0, enabled: Boolean = true): Modifier = composed {
    if (!enabled) return@composed Modifier
    val anim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(delayMs.toLong())
        anim.animateTo(1f, spring(dampingRatio = 0.65f, stiffness = 380f))
    }
    graphicsLayer {
        val v = anim.value
        scaleX = 0.85f + 0.15f * v
        scaleY = 0.85f + 0.15f * v
        alpha = v
    }
}

/**
 * Directional message entrance. [fromEnd] = user bubble slides in from the
 * right; otherwise the assistant reply rises slightly and fades in.
 * [enabled] = false renders statically (recycled items never re-animate).
 */
fun Modifier.messageEntrance(fromEnd: Boolean, enabled: Boolean = true): Modifier = composed {
    if (!enabled) return@composed Modifier
    val anim = remember { Animatable(0f) }
    val density = LocalDensity.current
    LaunchedEffect(Unit) {
        anim.animateTo(1f, tween(durationMillis = 260, easing = FastOutSlowInEasing))
    }
    graphicsLayer {
        val v = anim.value
        alpha = v
        with(density) {
            if (fromEnd) translationX = (1f - v) * 24.dp.toPx()
            else translationY = (1f - v) * 10.dp.toPx()
        }
    }
}

/** Draw-time shimmer sweep used by skeletons and the streaming placeholder. */
fun Modifier.shimmer(): Modifier = composed {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmerProgress"
    )
    val base = MaterialTheme.colorScheme.surfaceVariant
    val highlight = MaterialTheme.colorScheme.surface
    drawWithCache {
        val start = -size.width + (2f * size.width + 80f) * progress
        val brush = Brush.linearGradient(
            colors = listOf(base, highlight.copy(alpha = 0.7f), base),
            start = Offset(start, 0f),
            end = Offset(start + size.width * 0.6f, size.height)
        )
        onDrawBehind { drawRect(brush) }
    }
}

/**
 * "Neuron pulse" — a slow breathing halo behind the brand mark. This is the
 * signature: the app visibly breathes while the agent is thinking.
 */
fun Modifier.neuronPulse(enabled: Boolean): Modifier = composed {
    if (!enabled) return@composed Modifier
    val transition = rememberInfiniteTransition(label = "neuronPulse")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulsePhase"
    )
    val glow = MaterialTheme.colorScheme.primary
    drawWithCache {
        val radius = size.minDimension * (0.55f + 0.25f * phase)
        onDrawWithContent {
            drawCircle(glow.copy(alpha = 0.10f + 0.08f * phase), radius)
            drawContent()
        }
    }
}

/** Skeleton bar for loading placeholders. */
@Composable
fun SkeletonBar(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .shimmer()
    )
}

/**
 * Dynamic, smoothly animated linear gradient brush.
 * Sweeps colors continuously to produce a shimmering, breathing iridescent look.
 */
@Composable
fun rememberAnimatedGradientBrush(
    colors: List<Color> = listOf(
        Color(0xFF8B5CF6), // Purple
        Color(0xFF06B6D4), // Cyan
        Color(0xFF3B82F6), // Blue
        Color(0xFFEC4899), // Pink
        Color(0xFF8B5CF6)  // Loop
    ),
    durationMs: Int = 4500
): Brush {
    val transition = rememberInfiniteTransition(label = "animatedGradientBrush")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "gradientOffset"
    )
    val width = 1200f
    val xOffset = width * progress
    return Brush.linearGradient(
        colors = colors,
        start = Offset(xOffset, 0f),
        end = Offset(xOffset + width, width * 0.7f)
    )
}

/**
 * Staggered list/card entrance with smooth spring translation + subtle scale + fade.
 */
fun Modifier.staggeredEntrance(
    index: Int = 0,
    stepDelayMs: Int = 38,
    maxDelayMs: Int = 300,
    offsetDp: Float = 18f,
    enabled: Boolean = true
): Modifier = composed {
    if (!enabled) return@composed Modifier
    val anim = remember { Animatable(0f) }
    val density = LocalDensity.current
    LaunchedEffect(Unit) {
        val delayMs = (index * stepDelayMs).coerceAtMost(maxDelayMs)
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs.toLong())
        anim.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f)
        )
    }
    graphicsLayer {
        val v = anim.value.coerceIn(0f, 1.15f)
        alpha = v.coerceIn(0f, 1f)
        val scale = 0.965f + 0.035f * v
        scaleX = scale
        scaleY = scale
        with(density) {
            translationY = (1f - v) * offsetDp.dp.toPx()
        }
    }
}

/**
 * Whole-screen content appearance animation (gentle vertical rise + soft scale).
 */
fun Modifier.screenContentEntrance(enabled: Boolean = true): Modifier = composed {
    if (!enabled) return@composed Modifier
    val anim = remember { Animatable(0f) }
    val density = LocalDensity.current
    LaunchedEffect(Unit) {
        anim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing)
        )
    }
    graphicsLayer {
        val v = anim.value
        alpha = v
        val scale = 0.985f + 0.015f * v
        scaleX = scale
        scaleY = scale
        with(density) {
            translationY = (1f - v) * 14.dp.toPx()
        }
    }
}

/**
 * Smooth spring-animated pill switch with glowing track + sliding thumb + morphing width.
 */
@Composable
fun NeuronAnimatedSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) accentColor else MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "switchTrackColor"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) accentColor.copy(alpha = 0.85f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
        animationSpec = tween(240),
        label = "switchBorderColor"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 3.dp,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 460f),
        label = "switchThumbOffset"
    )
    val thumbSize by animateDpAsState(
        targetValue = if (checked) 20.dp else 16.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 460f),
        label = "switchThumbSize"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(220),
        label = "switchThumbColor"
    )

    Surface(
        shape = CircleShape,
        color = trackColor.copy(alpha = if (enabled) 1f else 0.45f),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .width(46.dp)
            .height(26.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
    ) {
        Box(contentAlignment = Alignment.CenterStart) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(thumbColor)
            )
        }
    }
}

/**
 * Shared spring-gliding segmented pill bar used across multi-tab headers
 * (Setup Step Switcher, Device Control mode selector) for fluid non-snapping transitions.
 */
@Composable
fun NeuronSlidingPillTrack(
    segmentCount: Int,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    trackColor: Color = MaterialTheme.colorScheme.surface,
    border: BorderStroke? = null,
    pillColor: Color = MaterialTheme.colorScheme.primary,
    trackPadding: Dp = 4.dp,
    segmentGap: Dp = 6.dp,
    pillHeight: Dp = 40.dp,
    cornerRadius: Dp = 14.dp,
    pillCornerRadius: Dp = 10.dp,
    content: @Composable RowScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(cornerRadius),
        color = trackColor,
        border = border,
        modifier = modifier.fillMaxWidth()
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(trackPadding)
        ) {
            val safeCount = segmentCount.coerceAtLeast(1)
            val safeIndex = selectedIndex.coerceIn(0, safeCount - 1)
            val segWidth = ((maxWidth - segmentGap * (safeCount - 1)) / safeCount).coerceAtLeast(1.dp)
            val indicatorOffset by animateDpAsState(
                targetValue = (segWidth + segmentGap) * safeIndex,
                animationSpec = spring(
                    dampingRatio = 0.80f,
                    stiffness = 340f
                ),
                label = "neuronSlidingPillOffset"
            )
            Surface(
                shape = RoundedCornerShape(pillCornerRadius),
                color = pillColor,
                shadowElevation = 2.dp,
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(segWidth)
                    .height(pillHeight)
            ) {}
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(pillHeight),
                horizontalArrangement = Arrangement.spacedBy(segmentGap),
                verticalAlignment = Alignment.CenterVertically,
                content = content
            )
        }
    }
}

/**
 * Shared directional horizontal slide + cross-fade transition for multi-step/tab pages.
 */
fun AnimatedContentTransitionScope<*>.neuronHorizontalStepTransition(
    forward: Boolean,
    slideFraction: Float = 0.28f
): ContentTransform {
    val slideIn = slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { width ->
        val dist = (width * slideFraction).toInt()
        if (forward) dist else -dist
    } + fadeIn(tween(260, easing = FastOutSlowInEasing))
    val slideOut = slideOutHorizontally(tween(280, easing = FastOutSlowInEasing)) { width ->
        val dist = (width * (slideFraction * 0.7f)).toInt()
        if (forward) -dist else dist
    } + fadeOut(tween(180, easing = FastOutSlowInEasing))
    return (slideIn togetherWith slideOut) using SizeTransform(
        clip = false,
        sizeAnimationSpec = { _, _ -> tween(300, easing = FastOutSlowInEasing) }
    )
}

/**
 * Configures a Compose fullscreen `Dialog` window so edge-to-edge system bars are truly
 * transparent with matching light/dark status icons and zero black status-bar strip on Android 15.
 */
@Composable
fun ConfigureFullscreenDialogWindow(backgroundColor: Color = MaterialTheme.colorScheme.background) {
    val view = LocalView.current
    val isDark = LocalAppDarkMode.current
    val bgInt = backgroundColor.toArgb()
    SideEffect {
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(dialogWindow, false)
        dialogWindow.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialogWindow.setBackgroundDrawable(ColorDrawable(bgInt))
        @Suppress("DEPRECATION")
        dialogWindow.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        dialogWindow.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            dialogWindow.isStatusBarContrastEnforced = false
            dialogWindow.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dialogWindow.attributes = dialogWindow.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.getInsetsController(dialogWindow, dialogWindow.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }
}

/**
 * Organic multi-layer ambient aurora aura without hard circular boundaries.
 * Mutually-prime harmonic periods prevent any visible loop seam or repetition.
 */
fun Modifier.ambientNeuralGlow(enabled: Boolean = true): Modifier = composed {
    if (!enabled) return@composed Modifier
    val transition = rememberInfiniteTransition(label = "ambientNeuralGlow")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val driftA by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 19700, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "driftA"
    )
    val driftB by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 29300, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "driftB"
    )

    val violet = Color(0xFF8B5CF6)
    val cyan = Color(0xFF06B6D4)
    val azure = Color(0xFF3B82F6)
    val pink = Color(0xFFEC4899)

    drawWithCache {
        val baseRadius = size.minDimension * 0.78f
        onDrawWithContent {
            val cx = size.width / 2f
            val cy = size.height / 2f

            val p1 = Offset(cx + cos(driftA) * baseRadius * 0.34f, cy + sin(driftB) * baseRadius * 0.28f)
            val p2 = Offset(cx - cos(driftB) * baseRadius * 0.36f, cy - sin(driftA) * baseRadius * 0.30f)
            val p3 = Offset(cx + sin(driftA + driftB * 0.5f) * baseRadius * 0.24f, cy + cos(driftB - driftA * 0.5f) * baseRadius * 0.22f)

            val r1 = baseRadius * (1.05f + 0.18f * pulse)
            val r2 = baseRadius * (0.98f + 0.16f * (1f - pulse))
            val r3 = baseRadius * (0.92f + 0.14f * sin(driftA * 0.5f + 1.2f))

            withTransform({
                rotate(degrees = (driftA * 180f / PI.toFloat()), pivot = p1)
                scale(scaleX = 1.55f, scaleY = 0.80f, pivot = p1)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to violet.copy(alpha = 0.26f),
                        0.45f to violet.copy(alpha = 0.12f),
                        1f to Color.Transparent,
                        center = p1,
                        radius = r1
                    ),
                    radius = r1,
                    center = p1
                )
            }
            withTransform({
                rotate(degrees = -(driftB * 180f / PI.toFloat()) * 0.7f, pivot = p2)
                scale(scaleX = 1.48f, scaleY = 0.84f, pivot = p2)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to cyan.copy(alpha = 0.24f),
                        0.45f to cyan.copy(alpha = 0.11f),
                        1f to Color.Transparent,
                        center = p2,
                        radius = r2
                    ),
                    radius = r2,
                    center = p2
                )
            }
            drawCircle(
                brush = Brush.radialGradient(
                    0f to azure.copy(alpha = 0.20f),
                    0.45f to pink.copy(alpha = 0.08f),
                    1f to Color.Transparent,
                    center = p3,
                    radius = r3
                ),
                radius = r3,
                center = p3
            )
            drawContent()
        }
    }
}
