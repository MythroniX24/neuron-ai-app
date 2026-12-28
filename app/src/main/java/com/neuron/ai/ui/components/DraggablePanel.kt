package com.neuron.ai.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Shared draggable panel container for the terminal panel and overlays:
 *
 *  - drag the top strip UP -> panel grows toward FULL SCREEN
 *  - drag DOWN past the close threshold -> dismisses (caller animates it out)
 *  - release anywhere -> springs to the nearest anchor (rest or full)
 *
 * Height transitions run strictly in the layout phase without `BoxWithConstraints`
 * (`SubcomposeLayout`) or composition-phase state reads, avoiding per-frame
 * recomposition during panel open/close and vertical drag settle.
 */
@Composable
fun DraggablePanelContainer(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    restFraction: Float = 0.55f,
    fullFraction: Float = 0.94f,
    content: @Composable () -> Unit
) {
    val scope = rememberCoroutineScope()
    val settled = remember { Animatable(restFraction) }
    val draggingState = remember { mutableStateOf(false) }
    val dragValueState = remember { mutableFloatStateOf(restFraction) }
    val maxHeightPxState = remember { mutableIntStateOf(0) }

    LaunchedEffect(restFraction) {
        draggingState.value = false
        dragValueState.floatValue = restFraction
        if (settled.value < 0.34f || settled.value != restFraction) {
            settled.snapTo(restFraction)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { maxHeightPxState.intValue = it.height }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val maxH = constraints.maxHeight.coerceAtLeast(1)
                    val shown = if (draggingState.value) {
                        dragValueState.floatValue
                    } else {
                        settled.value
                    }
                    val targetH = (maxH * shown).roundToInt().coerceIn(1, maxH)
                    val childConstraints = constraints.copy(
                        minHeight = targetH,
                        maxHeight = targetH
                    )
                    val placeable = measurable.measure(childConstraints)
                    layout(placeable.width, targetH) {
                        placeable.placeRelative(0, 0)
                    }
                }
        ) {
            // Full-width drag strip — generous grab target without recomposing content below.
            Box(
                Modifier
                    .fillMaxWidth()
                    .pointerInput(restFraction, fullFraction) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                draggingState.value = true
                                dragValueState.floatValue = settled.value
                            },
                            onDragEnd = {
                                draggingState.value = false
                                val f = dragValueState.floatValue
                                val target = when {
                                    f < 0.34f -> null
                                    f > 0.72f -> fullFraction
                                    else -> restFraction
                                }
                                scope.launch {
                                    settled.snapTo(dragValueState.floatValue)
                                    if (target == null) {
                                        onDismiss()
                                    } else {
                                        settled.animateTo(
                                            target,
                                            spring(dampingRatio = 0.85f, stiffness = 360f)
                                        )
                                    }
                                }
                            },
                            onDragCancel = {
                                draggingState.value = false
                                scope.launch {
                                    settled.snapTo(dragValueState.floatValue)
                                    settled.animateTo(
                                        restFraction,
                                        spring(dampingRatio = 0.85f, stiffness = 360f)
                                    )
                                }
                            }
                        ) { _, dragAmount ->
                            val maxH = maxHeightPxState.intValue.toFloat()
                            if (maxH > 0f) {
                                dragValueState.floatValue =
                                    (dragValueState.floatValue - dragAmount / maxH)
                                        .coerceIn(0.20f, 1f)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .padding(vertical = 10.dp)
                        .width(44.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
            Box(Modifier.weight(1f)) { content() }
        }
    }
}
