package com.neuron.ai.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.neuron.ai.ui.theme.LocalAppDarkMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Neuron-AI motion primitives — ONE shared language for the whole app:
 * quick decelerating springs, full-bleed transitions, zero GPU-layer leaks.
 *
 * Everything runs through `Modifier.Node` / `graphicsLayer` / placement / draw phases so
 * animating never recomposes or re-measures the content behind it.
 */
object NeuronMotion {
    const val NAV_ENTER_MS = 300
    const val NAV_EXIT_MS = 300
    val NavEnterEasing = CubicBezierEasing(0.18f, 0.94f, 0.22f, 1.0f)
    val NavExitEasing = CubicBezierEasing(0.20f, 0.92f, 0.24f, 1.0f)
    val PanelEnterEasing = CubicBezierEasing(0.16f, 1.0f, 0.30f, 1.0f)

    fun floatingPanelEnter(
        transformOrigin: TransformOrigin = TransformOrigin(0.5f, 0f)
    ): EnterTransition =
        fadeIn(tween(160, easing = FastOutSlowInEasing)) +
            scaleIn(
                animationSpec = tween(250, easing = PanelEnterEasing),
                initialScale = 0.88f,
                transformOrigin = transformOrigin
            ) +
            slideInVertically(tween(240, easing = PanelEnterEasing)) { -it / 8 }

    fun floatingPanelExit(
        transformOrigin: TransformOrigin = TransformOrigin(0.5f, 0f)
    ): ExitTransition =
        fadeOut(tween(150, easing = FastOutSlowInEasing)) +
            scaleOut(
                animationSpec = tween(175, easing = FastOutSlowInEasing),
                targetScale = 0.91f,
                transformOrigin = transformOrigin
            ) +
            slideOutVertically(tween(175, easing = FastOutSlowInEasing)) { -it / 10 }
}

private val PressScaleSpring = spring<Float>(
    dampingRatio = 0.85f,
    stiffness = 550f
)

private val StaggeredSpring = spring<Float>(dampingRatio = 0.90f, stiffness = 460f)

private val DefaultAnimatedGradientColors = listOf(
    Color(0xFF8B5CF6), // Purple
    Color(0xFF06B6D4), // Cyan
    Color(0xFF3B82F6), // Blue
    Color(0xFFEC4899), // Pink
    Color(0xFF8B5CF6)  // Loop
)

/**
 * Pre-baked smooth white radial alpha sprite (192x192 ARGB_8888, ~144 KB total) used to draw
 * dynamic multi-hue aurora clouds via hardware-filtered `drawImage` + `ColorFilter.tint`,
 * eliminating Skia `RadialGradient` allocations on every animation frame.
 */
internal object AuroraGlowSprite {
    private const val SIZE = 192
    val bitmap: ImageBitmap by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val pixels = IntArray(SIZE * SIZE)
        val half = (SIZE - 1) / 2f
        val invHalf = 1f / half
        for (y in 0 until SIZE) {
            val dy = (y - half) * invHalf
            val rowOffset = y * SIZE
            for (x in 0 until SIZE) {
                val dx = (x - half) * invHalf
                val r = sqrt(dx * dx + dy * dy).coerceIn(0f, 1f)
                val a = if (r >= 0.99f) {
                    0f
                } else {
                    val inv = 1f - r
                    val smooth = inv * inv * (3f - 2f * inv)
                    (0.55f * smooth + 0.45f * (inv * inv * inv)).coerceIn(0f, 1f)
                }
                val alphaByte = (a * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[rowOffset + x] = (alphaByte shl 24) or 0x00FFFFFF
            }
        }
        Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}

/** Draws a hardware-filtered, tinted radial glow cloud without allocating a shader. */
internal fun DrawScope.drawAuroraBlob(
    center: Offset,
    radius: Float,
    color: Color,
    alpha: Float
) {
    val clampedAlpha = alpha.coerceIn(0f, 1f)
    if (clampedAlpha <= 0.002f || radius <= 1f) return
    val diameter = (radius * 2f + 0.5f).toInt().coerceAtLeast(1)
    translate(left = center.x - radius, top = center.y - radius) {
        drawImage(
            image = AuroraGlowSprite.bitmap,
            dstSize = IntSize(diameter, diameter),
            alpha = clampedAlpha,
            colorFilter = ColorFilter.tint(color)
        )
    }
}

/**
 * Press feedback: scales to [pressedScale] while the pointer is down and
 * springs back on release. Share the SAME [interactionSource] you pass to
 * the clickable/Surface so it tracks real presses with zero `composed` overhead.
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.96f
): Modifier = this.then(PressScaleElement(interactionSource, pressedScale))

/** No-op overload kept for binary/source callers; pass a shared [MutableInteractionSource] for tactile press feedback. */
fun Modifier.pressScale(pressedScale: Float = 0.96f): Modifier = this

private data class PressScaleElement(
    val interactionSource: MutableInteractionSource,
    val pressedScale: Float
) : ModifierNodeElement<PressScaleNode>() {
    override fun create(): PressScaleNode = PressScaleNode(interactionSource, pressedScale)

    override fun update(node: PressScaleNode) {
        node.updateParams(interactionSource, pressedScale)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "pressScale"
        properties["pressedScale"] = pressedScale
    }
}

private class PressScaleNode(
    private var interactionSource: MutableInteractionSource,
    private var pressedScale: Float
) : Modifier.Node(), LayoutModifierNode {
    private val scaleAnim = Animatable(1f)
    private var observeJob: Job? = null
    private var animateJob: Job? = null

    override fun onAttach() {
        startObserving()
    }

    override fun onDetach() {
        observeJob?.cancel()
        observeJob = null
        animateJob?.cancel()
        animateJob = null
    }

    fun updateParams(newSource: MutableInteractionSource, newPressedScale: Float) {
        pressedScale = newPressedScale
        if (interactionSource !== newSource) {
            interactionSource = newSource
            if (isAttached) startObserving()
        }
    }

    private fun startObserving() {
        observeJob?.cancel()
        val src = interactionSource
        observeJob = coroutineScope.launch {
            val activePresses = ArrayList<PressInteraction.Press>(2)
            src.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> activePresses.add(interaction)
                    is PressInteraction.Release -> activePresses.remove(interaction.press)
                    is PressInteraction.Cancel -> activePresses.remove(interaction.press)
                }
                val target = if (activePresses.isNotEmpty()) pressedScale else 1f
                animateJob?.cancel()
                animateJob = coroutineScope.launch {
                    scaleAnim.animateTo(target, PressScaleSpring)
                }
            }
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val s = scaleAnim.value
            if (scaleAnim.isRunning || s != 1f) {
                placeable.placeWithLayer(0, 0) {
                    scaleX = s
                    scaleY = s
                }
            } else {
                placeable.place(0, 0)
            }
        }
    }
}

private enum class EntranceKind {
    POP,
    MESSAGE_END,
    MESSAGE_BOTTOM,
    STAGGERED,
    SCREEN
}

/**
 * One-shot entrance: pops from 85% scale/transparent to full, with an
 * optional stagger [delayMs]. [enabled] = false skips attaching any animation
 * node altogether so scrolled/recycled items pay zero overhead.
 */
fun Modifier.entrancePop(delayMs: Int = 0, enabled: Boolean = true): Modifier =
    if (!enabled) this
    else this.then(
        EntranceLayerElement(
            kind = EntranceKind.POP,
            delayMs = delayMs,
            offsetDp = 0f
        )
    )

/**
 * Directional message entrance. [fromEnd] = user bubble slides in from the
 * right; otherwise the assistant reply rises slightly and fades in.
 * [enabled] = false renders statically (recycled items never re-animate).
 */
fun Modifier.messageEntrance(fromEnd: Boolean, enabled: Boolean = true): Modifier =
    if (!enabled) this
    else this.then(
        EntranceLayerElement(
            kind = if (fromEnd) EntranceKind.MESSAGE_END else EntranceKind.MESSAGE_BOTTOM,
            delayMs = 0,
            offsetDp = 0f
        )
    )

/** Draw-time shimmer sweep via lightweight Modifier.Node (zero composed{} / recomposition overhead). */
fun Modifier.shimmer(): Modifier = this.then(ShimmerElement)

private data object ShimmerElement : ModifierNodeElement<ShimmerNode>() {
    override fun create(): ShimmerNode = ShimmerNode()
    override fun update(node: ShimmerNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
        name = "shimmer"
    }
}

private class ShimmerNode : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val progress = Animatable(0f)
    private var job: Job? = null
    private var cachedWidth = -1f
    private var cachedHeight = -1f
    private var cachedFg: Color = Color.Unspecified
    private var cachedBrush: Brush? = null

    override fun onAttach() {
        job?.cancel()
        job = coroutineScope.launch {
            while (true) {
                progress.snapTo(0f)
                progress.animateTo(1f, tween(durationMillis = 1200, easing = LinearEasing)) {
                    invalidateDraw()
                }
            }
        }
    }

    override fun onDetach() {
        job?.cancel()
        job = null
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val fg = currentValueOf(androidx.compose.material3.LocalContentColor)
        val w = size.width
        val h = size.height
        if (w > 0f) {
            val brush = if (cachedBrush != null && cachedWidth == w && cachedHeight == h && cachedFg == fg) {
                cachedBrush!!
            } else {
                val base = Color.Transparent
                val highlight = fg.copy(alpha = 0.14f)
                Brush.linearGradient(
                    colors = listOf(base, highlight, base),
                    start = Offset.Zero,
                    end = Offset(w * 0.6f, h)
                ).also {
                    cachedWidth = w
                    cachedHeight = h
                    cachedFg = fg
                    cachedBrush = it
                }
            }
            val p = progress.value
            val start = -w + (2f * w + 80f) * p
            clipRect {
                translate(left = start, top = 0f) {
                    drawRect(brush, topLeft = Offset(-start, 0f), size = size)
                }
            }
        }
    }
}

/**
 * "Neuron pulse" — a lightweight breathing halo behind active status icons.
 * Runs via Modifier.Node without `composed{}` or `rememberInfiniteTransition`.
 */
fun Modifier.neuronPulse(enabled: Boolean): Modifier =
    if (!enabled) this else this.then(NeuronPulseElement)

private data object NeuronPulseElement : ModifierNodeElement<NeuronPulseNode>() {
    override fun create(): NeuronPulseNode = NeuronPulseNode()
    override fun update(node: NeuronPulseNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
        name = "neuronPulse"
    }
}

private class NeuronPulseNode : Modifier.Node(), DrawModifierNode {
    private val phase = Animatable(0f)
    private var job: Job? = null

    override fun onAttach() {
        job?.cancel()
        job = coroutineScope.launch {
            while (true) {
                phase.animateTo(1f, tween(durationMillis = 900, easing = FastOutSlowInEasing)) {
                    invalidateDraw()
                }
                phase.animateTo(0f, tween(durationMillis = 900, easing = FastOutSlowInEasing)) {
                    invalidateDraw()
                }
            }
        }
    }

    override fun onDetach() {
        job?.cancel()
        job = null
    }

    override fun ContentDrawScope.draw() {
        val p = phase.value
        val minDim = size.minDimension
        val radius = minDim * (0.52f + 0.22f * p)
        drawCircle(Color(0xFF6366F1).copy(alpha = 0.12f + 0.08f * p), radius)
        drawContent()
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
 * Continuous 0..1 progress state for animated gradients without recomposing on each tick
 * when read only in the draw phase.
 */
@Composable
fun rememberAnimatedGradientProgress(durationMs: Int = 4500): State<Float> {
    val transition = rememberInfiniteTransition(label = "animatedGradientBrush")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "gradientOffset"
    )
}

/**
 * Dynamic, smoothly animated linear gradient brush.
 * Sweeps colors continuously to produce a shimmering, breathing iridescent look.
 */
@Composable
fun rememberAnimatedGradientBrush(
    colors: List<Color> = DefaultAnimatedGradientColors,
    durationMs: Int = 4500
): Brush {
    return remember(colors) {
        Brush.linearGradient(
            colors = colors,
            start = Offset.Zero,
            end = Offset(1200f, 840f)
        )
    }
}

/**
 * No-op pass-through: eliminates per-frame `CompositingStrategy.Offscreen` + `BlendMode.SrcIn` FBO passes.
 * Use native `TextStyle(brush = ...)` for gradient typography.
 */
@Suppress("UNUSED_PARAMETER")
fun Modifier.animatedGradientForeground(
    colors: List<Color> = DefaultAnimatedGradientColors,
    durationMs: Int = 4500
): Modifier = this

/**
 * Subtle staggered list/card entrance without bouncy overshoot or long waits.
 * When [enabled] is false, returns the receiver unchanged with zero allocation.
 */
fun Modifier.staggeredEntrance(
    index: Int = 0,
    stepDelayMs: Int = 20,
    maxDelayMs: Int = 100,
    offsetDp: Float = 10f,
    enabled: Boolean = true
): Modifier =
    if (!enabled) this
    else this.then(
        EntranceLayerElement(
            kind = EntranceKind.STAGGERED,
            delayMs = (index * stepDelayMs).coerceAtMost(maxDelayMs),
            offsetDp = offsetDp
        )
    )

/**
 * Crisp sequential card/section glide for settings, hubs, and hero blocks.
 */
fun Modifier.sectionEntrance(index: Int = 0, enabled: Boolean = true): Modifier =
    staggeredEntrance(
        index = index,
        stepDelayMs = 20,
        maxDelayMs = 100,
        offsetDp = 10f,
        enabled = enabled
    )

/**
 * Smooth screen-body appearing animation: gently settles the screen content (+10dp vertical glide,
 * 0.988->1.0 scale, 0.36->1.0 alpha) without blank flashes or lingering GPU layers.
 */
fun Modifier.screenContentEntrance(enabled: Boolean = true): Modifier =
    if (!enabled) this
    else this.then(
        EntranceLayerElement(
            kind = EntranceKind.SCREEN,
            delayMs = 24,
            offsetDp = 10f
        )
    )

private data class EntranceLayerElement(
    val kind: EntranceKind,
    val delayMs: Int,
    val offsetDp: Float
) : ModifierNodeElement<EntranceLayerNode>() {
    override fun create(): EntranceLayerNode = EntranceLayerNode(kind, delayMs, offsetDp)

    override fun update(node: EntranceLayerNode) {
        node.updateParams(kind, delayMs, offsetDp)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "entranceLayer"
        properties["kind"] = kind
        properties["delayMs"] = delayMs
    }
}

private class EntranceLayerNode(
    private var kind: EntranceKind,
    private var delayMs: Int,
    private var offsetDp: Float
) : Modifier.Node(), LayoutModifierNode, CompositionLocalConsumerModifierNode {
    private val anim = Animatable(0f)
    private var animJob: Job? = null
    private var hasStarted = false

    override fun onAttach() {
        if (!hasStarted) {
            hasStarted = true
            startAnimation()
        }
    }

    override fun onDetach() {
        animJob?.cancel()
        animJob = null
    }

    fun updateParams(newKind: EntranceKind, newDelayMs: Int, newOffsetDp: Float) {
        kind = newKind
        delayMs = newDelayMs
        offsetDp = newOffsetDp
    }

    private fun startAnimation() {
        animJob?.cancel()
        animJob = coroutineScope.launch {
            if (delayMs > 0) delay(delayMs.toLong())
            when (kind) {
                EntranceKind.POP -> anim.animateTo(
                    1f,
                    tween(durationMillis = 200, easing = NeuronMotion.NavEnterEasing)
                )
                EntranceKind.MESSAGE_END,
                EntranceKind.MESSAGE_BOTTOM -> anim.animateTo(
                    1f,
                    tween(durationMillis = 190, easing = NeuronMotion.NavEnterEasing)
                )
                EntranceKind.STAGGERED -> anim.animateTo(
                    1f,
                    tween(durationMillis = 220, easing = NeuronMotion.NavEnterEasing)
                )
                EntranceKind.SCREEN -> anim.animateTo(
                    1f,
                    tween(durationMillis = 225, easing = NeuronMotion.NavEnterEasing)
                )
            }
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        val pxPerDp = currentValueOf(LocalDensity).density
        return layout(placeable.width, placeable.height) {
            val raw = anim.value
            if (anim.isRunning || raw < 0.999f) {
                placeable.placeWithLayer(0, 0) {
                    val v = raw.coerceIn(0f, 1f)
                    when (kind) {
                        EntranceKind.POP -> {
                            val s = 0.91f + 0.09f * v
                            scaleX = s
                            scaleY = s
                            alpha = 0.12f + 0.88f * v
                        }
                        EntranceKind.MESSAGE_END -> {
                            alpha = 0.15f + 0.85f * v
                            translationX = (1f - v) * (16f * pxPerDp)
                        }
                        EntranceKind.MESSAGE_BOTTOM -> {
                            alpha = 0.15f + 0.85f * v
                            translationY = (1f - v) * (10f * pxPerDp)
                        }
                        EntranceKind.STAGGERED -> {
                            alpha = 0.28f + 0.72f * v
                            val s = 0.984f + 0.016f * v
                            scaleX = s
                            scaleY = s
                            translationY = (1f - v) * (offsetDp * pxPerDp)
                        }
                        EntranceKind.SCREEN -> {
                            alpha = 0.38f + 0.62f * v
                            val s = 0.988f + 0.012f * v
                            scaleX = s
                            scaleY = s
                            translationY = (1f - v) * (offsetDp * pxPerDp)
                        }
                    }
                }
            } else {
                placeable.place(0, 0)
            }
        }
    }
}

private val SwitchProgressSpring = spring<Float>(dampingRatio = 0.68f, stiffness = 460f)

/**
 * Smooth spring-animated pill switch with glowing track + sliding thumb + morphing width.
 * Single animation driver rendered in the draw phase (zero layout passes during toggle).
 */
@Composable
fun NeuronAnimatedSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true
) {
    val progressState = animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = SwitchProgressSpring,
        label = "switchProgress"
    )
    val uncheckedTrack = MaterialTheme.colorScheme.surfaceVariant
    val uncheckedBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    val checkedBorder = accentColor.copy(alpha = 0.85f)
    val uncheckedThumb = MaterialTheme.colorScheme.onSurfaceVariant
    val trackAlpha = if (enabled) 1f else 0.45f

    Box(
        modifier = modifier
            .width(46.dp)
            .height(26.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .drawBehind {
                val p = progressState.value
                val colorT = p.coerceIn(0f, 1f)
                val trackColor = lerp(uncheckedTrack, accentColor, colorT).copy(alpha = trackAlpha)
                val borderColor = lerp(uncheckedBorder, checkedBorder, colorT)
                val thumbColor = lerp(uncheckedThumb, Color.White, colorT)

                val corner = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(color = trackColor, cornerRadius = corner)

                val strokePx = 1.dp.toPx()
                val inset = strokePx / 2f
                drawRoundRect(
                    color = borderColor,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = corner,
                    style = Stroke(width = strokePx)
                )

                val thumbLeftPx = lerp(3.dp.toPx(), 22.dp.toPx(), p)
                val thumbSizePx = lerp(16.dp.toPx(), 20.dp.toPx(), colorT)
                val radius = thumbSizePx / 2f
                drawCircle(
                    color = thumbColor,
                    radius = radius,
                    center = Offset(thumbLeftPx + radius, size.height / 2f)
                )
            }
    )
}

/**
 * Shared spring-gliding segmented pill bar used across multi-tab headers
 * (Setup Step Switcher, Device Control mode selector, Permission Bar) without
 * `BoxWithConstraints` (`SubcomposeLayout`) or per-frame recomposition.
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
    val safeCount = segmentCount.coerceAtLeast(1)
    val safeIndex = selectedIndex.coerceIn(0, safeCount - 1)
    val animatedIndexState = animateFloatAsState(
        targetValue = safeIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.82f,
            stiffness = 380f
        ),
        label = "neuronSlidingPillIndex"
    )
    Surface(
        shape = RoundedCornerShape(cornerRadius),
        color = trackColor,
        border = border,
        modifier = modifier.fillMaxWidth()
    ) {
        Layout(
            modifier = Modifier
                .fillMaxWidth()
                .padding(trackPadding),
            content = {
                Surface(
                    shape = RoundedCornerShape(pillCornerRadius),
                    color = pillColor,
                    shadowElevation = 0.dp,
                    modifier = Modifier.height(pillHeight)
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
        ) { measurables, constraints ->
            val maxW = constraints.maxWidth.coerceAtLeast(safeCount)
            val gapPx = segmentGap.roundToPx()
            val heightPx = pillHeight.roundToPx()
            val totalGapPx = gapPx * (safeCount - 1)
            val segWidthPx = ((maxW - totalGapPx) / safeCount).coerceAtLeast(1)

            val pillPlaceable = measurables[0].measure(
                androidx.compose.ui.unit.Constraints.fixed(segWidthPx, heightPx)
            )
            val rowPlaceable = measurables[1].measure(
                constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = heightPx, maxHeight = heightPx)
            )
            layout(maxW, heightPx) {
                val offsetPx = ((segWidthPx + gapPx) * animatedIndexState.value).toInt()
                pillPlaceable.placeRelative(offsetPx, 0)
                rowPlaceable.placeRelative(0, 0)
            }
        }
    }
}

/**
 * Unified full-bleed horizontal slide + depth parallax transition matching `NavHost` routes,
 * so multi-pane screens (`LocalAiScreen`, `WorkspaceScreen`, `AdbWirelessScreen`, `OnboardingScreen`,
 * `ModelIntelligenceScreen`) feel identical to navigation pushes/pops.
 */
fun AnimatedContentTransitionScope<*>.neuronScreenPaneTransition(
    forward: Boolean = true
): ContentTransform {
    val enter = if (forward) {
        slideInHorizontally(tween(NeuronMotion.NAV_ENTER_MS, easing = NeuronMotion.NavEnterEasing)) { it }
    } else {
        slideInHorizontally(tween(NeuronMotion.NAV_ENTER_MS, easing = NeuronMotion.NavEnterEasing)) {
            -(it * 0.24f).toInt()
        } + fadeIn(tween(NeuronMotion.NAV_ENTER_MS, easing = NeuronMotion.NavEnterEasing), initialAlpha = 0.88f)
    }
    val exit = if (forward) {
        slideOutHorizontally(tween(NeuronMotion.NAV_EXIT_MS, easing = NeuronMotion.NavExitEasing)) {
            -(it * 0.24f).toInt()
        } + fadeOut(tween(NeuronMotion.NAV_EXIT_MS, easing = NeuronMotion.NavExitEasing), targetAlpha = 0.88f)
    } else {
        slideOutHorizontally(tween(NeuronMotion.NAV_EXIT_MS, easing = NeuronMotion.NavExitEasing)) { it }
    }
    return (enter togetherWith exit) using SizeTransform(clip = false)
}

/**
 * Shared directional horizontal slide transition for multi-step/tab pages — unified with
 * [neuronScreenPaneTransition] for consistent app-wide motion.
 */
@Suppress("UNUSED_PARAMETER")
fun AnimatedContentTransitionScope<*>.neuronHorizontalStepTransition(
    forward: Boolean,
    slideFraction: Float = 0.24f
): ContentTransform = neuronScreenPaneTransition(forward = forward)

/**
 * Fullscreen modal `Dialog` with smooth slide-up + scale settle on open AND animated reverse
 * collapse when closed (either via [requestDismiss] or system back press).
 */
@Composable
fun NeuronFullscreenDialog(
    onDismissRequest: () -> Unit,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = false,
    decorFitsSystemWindows: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.background,
    content: @Composable (requestDismiss: () -> Unit) -> Unit
) {
    val visibleState = remember { MutableTransitionState(false).apply { targetState = true } }
    var dismissDispatched by remember { mutableStateOf(false) }

    val triggerDismiss: () -> Unit = remember(onDismissRequest) {
        {
            if (visibleState.targetState) {
                visibleState.targetState = false
            }
        }
    }

    LaunchedEffect(visibleState.isIdle, visibleState.currentState, visibleState.targetState) {
        if (visibleState.isIdle && !visibleState.currentState && !visibleState.targetState && !dismissDispatched) {
            dismissDispatched = true
            onDismissRequest()
        }
    }

    Dialog(
        onDismissRequest = { if (dismissOnBackPress) triggerDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = dismissOnClickOutside,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = decorFitsSystemWindows
        )
    ) {
        ConfigureFullscreenDialogWindow(Color.Transparent)
        BackHandler(enabled = dismissOnBackPress) { triggerDismiss() }

        val scrimAlpha by animateFloatAsState(
            targetValue = if (visibleState.targetState) 0.42f else 0f,
            animationSpec = tween(220, easing = NeuronMotion.NavEnterEasing),
            label = "fullscreenModalScrim"
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
        ) {
            AnimatedVisibility(
                visibleState = visibleState,
                enter = fadeIn(tween(190, easing = NeuronMotion.NavEnterEasing)) +
                    scaleIn(tween(260, easing = NeuronMotion.NavEnterEasing), initialScale = 0.95f) +
                    slideInVertically(tween(260, easing = NeuronMotion.NavEnterEasing)) { it / 16 },
                exit = fadeOut(tween(160, easing = NeuronMotion.NavExitEasing)) +
                    scaleOut(tween(180, easing = NeuronMotion.NavExitEasing), targetScale = 0.96f) +
                    slideOutVertically(tween(180, easing = NeuronMotion.NavExitEasing)) { it / 18 },
                modifier = Modifier.fillMaxSize()
            ) {
                Surface(
                    color = containerColor,
                    modifier = Modifier.fillMaxSize()
                ) {
                    content(triggerDismiss)
                }
            }
        }
    }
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
 * Mutually-prime harmonic periods prevent any visible loop seam or repetition,
 * rendered via hardware-tinted pre-baked radial sprites (zero shader allocs/frame).
 */
fun Modifier.ambientNeuralGlow(enabled: Boolean = true): Modifier =
    if (!enabled) this
    else composed {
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
            val cx = size.width / 2f
            val cy = size.height / 2f
            onDrawWithContent {
                val da = driftA
                val db = driftB
                val p = pulse

                val p1 = Offset(cx + cos(da) * baseRadius * 0.34f, cy + sin(db) * baseRadius * 0.28f)
                val p2 = Offset(cx - cos(db) * baseRadius * 0.36f, cy - sin(da) * baseRadius * 0.30f)
                val p3 = Offset(
                    cx + sin(da + db * 0.5f) * baseRadius * 0.24f,
                    cy + cos(db - da * 0.5f) * baseRadius * 0.22f
                )

                val r1 = baseRadius * (1.05f + 0.18f * p)
                val r2 = baseRadius * (0.98f + 0.16f * (1f - p))
                val r3 = baseRadius * (0.92f + 0.14f * sin(da * 0.5f + 1.2f))

                withTransform({
                    rotate(degrees = (da * 180f / PI.toFloat()), pivot = p1)
                    scale(scaleX = 1.55f, scaleY = 0.80f, pivot = p1)
                }) {
                    drawAuroraBlob(center = p1, radius = r1, color = violet, alpha = 0.28f)
                }
                withTransform({
                    rotate(degrees = -(db * 180f / PI.toFloat()) * 0.7f, pivot = p2)
                    scale(scaleX = 1.48f, scaleY = 0.84f, pivot = p2)
                }) {
                    drawAuroraBlob(center = p2, radius = r2, color = cyan, alpha = 0.25f)
                }
                drawAuroraBlob(center = p3, radius = r3 * 1.05f, color = pink, alpha = 0.10f)
                drawAuroraBlob(center = p3, radius = r3 * 0.78f, color = azure, alpha = 0.18f)
                drawContent()
            }
        }
    }
