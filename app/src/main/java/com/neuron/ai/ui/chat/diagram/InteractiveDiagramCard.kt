package com.neuron.ai.ui.chat.diagram

import android.graphics.Paint
import android.graphics.RectF
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatShapes
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.neuron.ai.ui.components.ConfigureFullscreenDialogWindow
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InteractiveDiagramCard(
    typeHint: String,
    rawContent: String,
    modifier: Modifier = Modifier
) {
    val initialSpec = remember(rawContent) {
        DiagramParser.parse(typeHint, rawContent)
    }

    if (initialSpec == null) {
        Text(
            text = rawContent,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val is3D = initialSpec.dimension == "3d" && initialSpec.scene3d != null
    val points = remember(initialSpec) {
        mutableStateListOf<DiagramPoint>().apply {
            addAll(initialSpec.points.map { it.copy() })
        }
    }
    val sliderValues = remember(initialSpec) {
        mutableStateMapOf<String, Float>().apply {
            initialSpec.sliders.forEach { put(it.id, it.initial) }
        }
    }

    var title by remember(initialSpec) { mutableStateOf(initialSpec.title) }
    var displayOptions by remember(initialSpec) { mutableStateOf(initialSpec.options) }
    var showEditDialog by remember { mutableStateOf(false) }
    var fullscreen by remember(initialSpec) { mutableStateOf(false) }
    var activeStepIdx by remember(initialSpec) { mutableIntStateOf(0) }

    // 3D camera state (persists across inline <-> fullscreen seamlessly!)
    val yaw3dState = remember(initialSpec) { mutableFloatStateOf(initialSpec.scene3d?.camera?.yawDeg ?: -34f) }
    var pitch3d by remember(initialSpec) { mutableFloatStateOf(initialSpec.scene3d?.camera?.pitchDeg ?: 22f) }
    var zoom3d by remember(initialSpec) { mutableFloatStateOf(initialSpec.scene3d?.camera?.zoom ?: 1.0f) }
    var autoRotatePause by remember(initialSpec) { mutableStateOf(false) }
    var selected3dNote by remember(initialSpec) { mutableStateOf<String?>(null) }

    // 2D camera zoom & pan
    var zoom2d by remember(initialSpec) { mutableFloatStateOf(1f) }
    var pan2dX by remember(initialSpec) { mutableFloatStateOf(0f) }
    var pan2dY by remember(initialSpec) { mutableFloatStateOf(0f) }

    val clipboard = LocalClipboardManager.current
    val themePrimary = MaterialTheme.colorScheme.primary
    val themeSecondary = MaterialTheme.colorScheme.tertiary
    val primaryColor = remember(displayOptions.primaryColor, themePrimary) {
        parseHexColor(displayOptions.primaryColor) ?: themePrimary
    }
    val secondaryColor = remember(displayOptions.accentColor, themeSecondary) {
        parseHexColor(displayOptions.accentColor) ?: themeSecondary
    }
    val outlineColor = MaterialTheme.colorScheme.outline
    val surfaceColor = MaterialTheme.colorScheme.surface
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    fun resetDiagram() {
        points.clear()
        points.addAll(initialSpec.points.map { it.copy() })
        initialSpec.sliders.forEach { sliderValues[it.id] = it.initial }
        title = initialSpec.title
        displayOptions = initialSpec.options
        activeStepIdx = 0
        yaw3dState.floatValue = initialSpec.scene3d?.camera?.yawDeg ?: -34f
        pitch3d = initialSpec.scene3d?.camera?.pitchDeg ?: 22f
        zoom3d = initialSpec.scene3d?.camera?.zoom ?: 1.0f
        autoRotatePause = false
        selected3dNote = null
        zoom2d = 1f
        pan2dX = 0f
        pan2dY = 0f
    }

    LaunchedEffect(is3D, initialSpec.scene3d?.camera?.autoRotate, autoRotatePause) {
        if (is3D && initialSpec.scene3d?.camera?.autoRotate == true && !autoRotatePause) {
            while (true) {
                yaw3dState.floatValue = (yaw3dState.floatValue + 0.7f) % 360f
                delay(32L)
            }
        }
    }

    val canvasBgColor = when (displayOptions.theme) {
        "blueprint" -> Color(0xFF0B2545)
        "dark_lab" -> Color(0xFF0F172A)
        else -> Color.Black.copy(alpha = 0.045f)
    }
    val effectiveOnSurface = if (displayOptions.theme in setOf("blueprint", "dark_lab")) {
        Color(0xFFF1F5F9)
    } else onSurface
    val effectiveHaloColor = if (displayOptions.theme in setOf("blueprint", "dark_lab")) {
        Color(0xFF1E293B).copy(alpha = 0.90f)
    } else surfaceColor.copy(alpha = 0.88f)
    val gridTint = if (displayOptions.theme == "blueprint") {
        Color(0xFF60A5FA).copy(alpha = 0.18f)
    } else Color.Gray.copy(alpha = 0.12f)

    @Composable
    fun RenderCoreCanvas(canvasHeight: Dp?) {
        when {
            initialSpec.type == "tree" && initialSpec.treeRoot != null -> {
                TreeCanvas(
                    root = initialSpec.treeRoot,
                    primaryColor = primaryColor,
                    textColor = onSurface,
                    surfaceColor = surfaceColor
                )
            }
            is3D && initialSpec.scene3d != null -> {
                val yawProvider = remember(yaw3dState) { { yaw3dState.floatValue } }
                Geometry3DCanvas(
                    spec = initialSpec,
                    scene = initialSpec.scene3d,
                    options = displayOptions,
                    sliderValues = sliderValues,
                    yawProvider = yawProvider,
                    pitchDeg = pitch3d,
                    zoom = zoom3d,
                    selectedNote = selected3dNote,
                    canvasHeight = canvasHeight,
                    canvasBg = canvasBgColor,
                    gridColor = gridTint,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    onSurface = effectiveOnSurface,
                    haloColor = effectiveHaloColor,
                    onOrbit = { dYaw, dPitch, dZoom ->
                        autoRotatePause = true
                        yaw3dState.floatValue += dYaw
                        pitch3d = (pitch3d + dPitch).coerceIn(-85f, 85f)
                        if (dZoom != 1f) {
                            zoom3d = (zoom3d * dZoom).coerceIn(0.45f, 2.6f)
                        }
                    },
                    onSelectNote = { selected3dNote = it }
                )
            }
            else -> {
                GeometryCanvas2D(
                    spec = initialSpec,
                    points = points,
                    options = displayOptions,
                    sliderValues = sliderValues,
                    activeHighlightIds = initialSpec.steps.getOrNull(activeStepIdx)?.highlightIds.orEmpty(),
                    canvasHeight = canvasHeight,
                    canvasBg = canvasBgColor,
                    gridColor = gridTint,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    outlineColor = outlineColor,
                    surfaceColor = surfaceColor,
                    onSurface = effectiveOnSurface,
                    haloColor = effectiveHaloColor,
                    zoom = zoom2d,
                    panX = pan2dX,
                    panY = pan2dY,
                    onTransform = { dPanX, dPanY, dZoom ->
                        zoom2d = (zoom2d * dZoom).coerceIn(0.55f, 2.6f)
                        pan2dX += dPanX
                        pan2dY += dPanY
                    }
                )
            }
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xs),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Minimal, clean header — ZERO 2D/3D or style switchers
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = primaryColor.copy(alpha = 0.14f),
                    modifier = Modifier.size(32.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when {
                                is3D -> Icons.Outlined.ViewInAr
                                initialSpec.type == "tree" -> Icons.Outlined.AccountTree
                                else -> Icons.Outlined.FormatShapes
                            },
                            contentDescription = null,
                            tint = primaryColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(Modifier.width(Spacing.sm))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitleText = initialSpec.description?.takeIf { it.isNotBlank() }
                        ?: when {
                            is3D -> "Interactive 3D · Drag to rotate · Pinch to zoom"
                            initialSpec.type == "tree" -> "Interactive Tree Graph"
                            points.isNotEmpty() && displayOptions.showPointDots -> "Interactive · Drag vertices"
                            initialSpec.functions.isNotEmpty() -> "Interactive Function Plot · Drag to pan"
                            else -> "Vector Geometry"
                        }
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.labelSmall,
                        color = onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if ((!is3D && points.isNotEmpty()) || is3D) {
                    IconButton(
                        onClick = { showEditDialog = true },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Customize diagram",
                            tint = onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                IconButton(
                    onClick = { resetDiagram() },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Reset",
                        tint = onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                IconButton(
                    onClick = { clipboard.setText(AnnotatedString(rawContent)) },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Copy spec",
                        tint = onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                IconButton(
                    onClick = { fullscreen = true },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fullscreen,
                        contentDescription = "Expand fullscreen",
                        tint = onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            RenderCoreCanvas(canvasHeight = if (is3D) 320.dp else 310.dp)

            if (is3D && initialSpec.scene3d != null) {
                val scene = initialSpec.scene3d
                val infoLines = buildList {
                    scene.dimensions.forEach { add(it.label) }
                    scene.formulas.forEach { add(it) }
                }
                if (infoLines.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                            .padding(horizontal = Spacing.md, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Measurements & formulas",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = primaryColor
                        )
                        infoLines.take(8).forEach { line ->
                            Text(
                                text = "• $line",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // AI-only Parameter Sliders (shown ONLY when AI specified `"sliders": [...]`)
            if (initialSpec.sliders.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                        .padding(horizontal = Spacing.md, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    initialSpec.sliders.forEach { slider ->
                        val cur = sliderValues[slider.id] ?: slider.initial
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "${slider.label}: ${formatMetricNum(cur)}${slider.unit}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = primaryColor,
                                modifier = Modifier.width(126.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Slider(
                                value = cur.coerceIn(slider.min, slider.max),
                                onValueChange = { v ->
                                    val snapped = if (slider.step > 0f) {
                                        ((v / slider.step).roundToInt() * slider.step).coerceIn(slider.min, slider.max)
                                    } else v
                                    sliderValues[slider.id] = snapped
                                },
                                valueRange = slider.min..slider.max,
                                modifier = Modifier.weight(1f).height(28.dp)
                            )
                        }
                    }
                }
            }

            // AI-only Step-by-Step Proof Bar (shown ONLY when AI specified `"steps": [...]`)
            if (initialSpec.steps.isNotEmpty()) {
                val step = initialSpec.steps[activeStepIdx.coerceIn(0, initialSpec.steps.lastIndex)]
                Surface(
                    color = primaryColor.copy(alpha = 0.08f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = { if (activeStepIdx > 0) activeStepIdx-- },
                            enabled = activeStepIdx > 0,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous step")
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Step ${activeStepIdx + 1}/${initialSpec.steps.size}: ${step.title}",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = primaryColor
                            )
                            if (step.caption.isNotBlank()) {
                                Text(
                                    text = step.caption,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = { if (activeStepIdx < initialSpec.steps.lastIndex) activeStepIdx++ },
                            enabled = activeStepIdx < initialSpec.steps.lastIndex,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next step")
                        }
                    }
                }
            }
        }
    }

    // True Edge-to-Edge Fullscreen Dialog (zero top/bottom blank gaps)
    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            ConfigureFullscreenDialogWindow(
                if (displayOptions.theme in setOf("blueprint", "dark_lab")) canvasBgColor
                else MaterialTheme.colorScheme.background
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (displayOptions.theme in setOf("blueprint", "dark_lab")) canvasBgColor
                        else MaterialTheme.colorScheme.background
                    )
            ) {
                RenderCoreCanvas(canvasHeight = null)

                // Floating Top HUD
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                        .fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (is3D) Icons.Outlined.ViewInAr else Icons.Outlined.FormatShapes,
                                contentDescription = null,
                                tint = primaryColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (is3D) "Drag anywhere to rotate 360° · Pinch to zoom" else "Drag vertices or pan/pinch canvas",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row {
                            IconButton(onClick = { resetDiagram() }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Outlined.Refresh, contentDescription = "Reset view", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { fullscreen = false }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Outlined.Close, contentDescription = "Close fullscreen", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }

                // Floating bottom contextual sliders in fullscreen when AI provided sliders
                if (initialSpec.sliders.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(Spacing.md)
                            .fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            initialSpec.sliders.forEach { slider ->
                                val cur = sliderValues[slider.id] ?: slider.initial
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "${slider.label}: ${formatMetricNum(cur)}${slider.unit}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = primaryColor,
                                        modifier = Modifier.width(120.dp),
                                        maxLines = 1
                                    )
                                    Slider(
                                        value = cur.coerceIn(slider.min, slider.max),
                                        onValueChange = { v ->
                                            val snapped = if (slider.step > 0f) {
                                                ((v / slider.step).roundToInt() * slider.step).coerceIn(slider.min, slider.max)
                                            } else v
                                            sliderValues[slider.id] = snapped
                                        },
                                        valueRange = slider.min..slider.max,
                                        modifier = Modifier.weight(1f).height(28.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        AlertDialog(
            shape = RoundedCornerShape(18.dp),
            onDismissRequest = { showEditDialog = false },
            title = { Text("Customize Shape") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(text = "Annotations:", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = displayOptions.showGrid,
                            onClick = { displayOptions = displayOptions.copy(showGrid = !displayOptions.showGrid) },
                            label = { Text("Grid") }
                        )
                        FilterChip(
                            selected = displayOptions.showSideLengths,
                            onClick = { displayOptions = displayOptions.copy(showSideLengths = !displayOptions.showSideLengths) },
                            label = { Text("Lengths") }
                        )
                        FilterChip(
                            selected = displayOptions.showAngles,
                            onClick = { displayOptions = displayOptions.copy(showAngles = !displayOptions.showAngles) },
                            label = { Text("Angles") }
                        )
                        FilterChip(
                            selected = displayOptions.snapToGrid,
                            onClick = { displayOptions = displayOptions.copy(snapToGrid = !displayOptions.snapToGrid) },
                            label = { Text("Snap") }
                        )
                    }
                    if (points.isNotEmpty()) {
                        Text(text = "Vertices:", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant)
                        points.forEachIndexed { index, pt ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                OutlinedTextField(
                                    value = pt.label,
                                    onValueChange = { newLabel -> points[index] = pt.copy(label = newLabel) },
                                    label = { Text("Point ${pt.id}") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("(${pt.x.toInt()}, ${pt.y.toInt()})", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    if (is3D && initialSpec.scene3d != null) {
                        Text(text = "3D Parameters:", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant)
                        val scene = initialSpec.scene3d
                        val paramDefs = listOf(
                            Triple("radius", "Radius (r)", scene.radius),
                            Triple("height", "Height (h)", scene.height),
                            Triple("width", "Width (w)", scene.width),
                            Triple("depth", "Depth (d)", scene.depth),
                            Triple("topRadius", "Top radius (r2)", scene.topRadius),
                            Triple("tubeRadius", "Tube radius", scene.tubeRadius),
                            Triple("sides", "Sides (n)", scene.sides.toFloat())
                        )
                        paramDefs.forEach { (key, label, def) ->
                            val current = sliderValues[key] ?: def
                            OutlinedTextField(
                                value = if (key == "sides") current.toInt().toString() else String.format(java.util.Locale.US, "%.2f", current),
                                onValueChange = { raw ->
                                    val v = raw.toFloatOrNull() ?: return@OutlinedTextField
                                    sliderValues[key] = if (key == "sides") v.toInt().coerceIn(3, 24).toFloat() else v
                                },
                                label = { Text(label) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        val dims = initialSpec.scene3d.dimensions
                        if (dims.isNotEmpty()) {
                            Text(text = "Measurements:", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant)
                            dims.forEach { dim ->
                                Text(
                                    text = "• ${dim.label}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = onSurfaceVariant
                                )
                            }
                        }
                        if (initialSpec.scene3d.formulas.isNotEmpty()) {
                            Text(text = "Formulas:", style = MaterialTheme.typography.labelMedium, color = onSurfaceVariant)
                            initialSpec.scene3d.formulas.forEach { f ->
                                Text(
                                    text = "• $f",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showEditDialog = false }) { Text("Done") }
            }
        )
    }
}

// =========================================================================================
// Interactive 3D Geometry Canvas (Orbit + Pinch + Directional Shading + Hidden Edges)
// =========================================================================================

@Composable
private fun Geometry3DCanvas(
    spec: DiagramSpec,
    scene: Scene3DSpec,
    options: DiagramDisplayOptions,
    sliderValues: Map<String, Float>,
    yawProvider: () -> Float,
    pitchDeg: Float,
    zoom: Float,
    selectedNote: String?,
    canvasHeight: Dp?,
    canvasBg: Color,
    gridColor: Color,
    primaryColor: Color,
    secondaryColor: Color,
    onSurface: Color,
    haloColor: Color,
    onOrbit: (dYaw: Float, dPitch: Float, dZoom: Float) -> Unit,
    onSelectNote: (String?) -> Unit
) {
    val density = LocalDensity.current
    val baseScale = density.density.coerceAtLeast(1f)
    val snapshotOverrides = sliderValues.toMap()
    val mesh = remember(scene, snapshotOverrides) {
        Geometry3DEngine.buildMesh(scene, snapshotOverrides)
    }
    val metrics = remember(scene, snapshotOverrides) {
        Geometry3DEngine.computeMetrics(scene, snapshotOverrides)
    }

    val onSurfaceArgb = onSurface.toArgb()
    val haloArgb = haloColor.toArgb()
    val labelPaint = remember(onSurfaceArgb, baseScale) {
        Paint().apply {
            color = onSurfaceArgb
            textSize = 11.sp.value * baseScale
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }
    val haloPaint = remember(haloArgb) {
        Paint().apply {
            color = haloArgb
            style = Paint.Style.FILL
            isAntiAlias = true
        }
    }

    val latestProjectedVertsRef = remember { arrayOf<Map<String, ProjectedVertex3D>>(emptyMap()) }

    Column(modifier = if (canvasHeight == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (canvasHeight != null) Modifier.height(canvasHeight) else Modifier.weight(1f))
                .background(canvasBg)
                .clipToBounds()
                .pointerInput(spec) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        onOrbit(pan.x * 0.42f, -pan.y * 0.42f, gestureZoom)
                    }
                }
                .pointerInput(mesh, baseScale) {
                    detectTapGestures { tap ->
                        val hit = latestProjectedVertsRef[0].values
                            .filter { it.showDot || !it.label.isNullOrBlank() }
                            .minByOrNull { hypot(it.screenX - tap.x, it.screenY - tap.y) }
                        if (hit != null && hypot(hit.screenX - tap.x, hit.screenY - tap.y) <= 28f * baseScale) {
                            val title = hit.label?.ifBlank { hit.id } ?: hit.id
                            onSelectNote("$title (${formatMetricNum(hit.worldX)}, ${formatMetricNum(hit.worldY)}, ${formatMetricNum(hit.worldZ)})")
                        } else {
                            onSelectNote(null)
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height * 0.52f
                val minSide = minOf(size.width, size.height)
                val headroomScale = if (scene.showAxes) 0.27f else 0.31f
                val unitScalePx = ((minSide * headroomScale) / mesh.boundingRadius.coerceAtLeast(1.1f)) * zoom

                if (options.showGrid) {
                    val step = 28f * baseScale
                    for (x in 0..(size.width / step).toInt()) {
                        drawLine(gridColor, Offset(x * step, 0f), Offset(x * step, size.height), strokeWidth = 1f)
                    }
                    for (y in 0..(size.height / step).toInt()) {
                        drawLine(gridColor, Offset(0f, y * step), Offset(size.width, y * step), strokeWidth = 1f)
                    }
                }

                val currentYawDeg = yawProvider()
                fun proj(v: Vec3): ProjectedVertex3D =
                    Geometry3DEngine.projectPoint(v, currentYawDeg, pitchDeg, cx, cy, unitScalePx, scene.camera.fov)

                val projectedMap = mesh.vertices.mapValues { (_, v) -> proj(v) }
                latestProjectedVertsRef[0] = projectedMap

                // Soft ground shadow beneath 3D solid
                if (scene.showBaseShadow && mesh.faces.isNotEmpty()) {
                    val shadowY = cy + (mesh.boundingRadius * 0.78f * unitScalePx).coerceAtMost(size.height * 0.42f)
                    drawOval(
                        color = Color.Black.copy(alpha = 0.08f),
                        topLeft = Offset(cx - unitScalePx * 0.9f, shadowY - 12f * baseScale),
                        size = Size(unitScalePx * 1.8f, 24f * baseScale)
                    )
                }

                // 3D Coordinate Axes (when requested by AI)
                if (scene.showAxes) {
                    val axisLen = (mesh.boundingRadius * 1.15f).coerceAtLeast(1.8f)
                    val origin = proj(Vec3())
                    val xTip = proj(Vec3(x = axisLen))
                    val yTip = proj(Vec3(y = axisLen))
                    val zTip = proj(Vec3(z = axisLen))
                    drawArrow(Offset(origin.screenX, origin.screenY), Offset(xTip.screenX, xTip.screenY), Color(0xFFEF4444), 1.8f * baseScale)
                    drawArrow(Offset(origin.screenX, origin.screenY), Offset(yTip.screenX, yTip.screenY), Color(0xFF10B981), 1.8f * baseScale)
                    drawArrow(Offset(origin.screenX, origin.screenY), Offset(zTip.screenX, zTip.screenY), Color(0xFF3B82F6), 1.8f * baseScale)
                    drawHaloText("X", xTip.screenX + 10f * baseScale, xTip.screenY, labelPaint, haloPaint, baseScale)
                    drawHaloText("Y", yTip.screenX, yTip.screenY - 10f * baseScale, labelPaint, haloPaint, baseScale)
                    drawHaloText("Z", zTip.screenX + 10f * baseScale, zTip.screenY, labelPaint, haloPaint, baseScale)
                }

                // Render Z-sorted 3D Faces according to AI's `renderStyle`
                val resolvedFaces = Geometry3DEngine.resolveFaces(mesh.faces, projectedMap)
                if (scene.renderStyle != "wireframe") {
                    resolvedFaces.forEach { rf ->
                        if (scene.renderStyle == "shaded" && !rf.isFrontFacing && rf.opacity >= 0.84f && mesh.faces.size <= 14) {
                            return@forEach
                        }
                        val baseClr = parseHexColor(rf.color) ?: primaryColor
                        val styleAlpha = when (scene.renderStyle) {
                            "xray" -> 0.24f
                            "cutaway" -> 0.42f
                            else -> rf.opacity.coerceIn(0.35f, 0.94f) * (if (rf.isFrontFacing) 0.78f else 0.42f)
                        }
                        val litColor = Color(
                            red = (baseClr.red * rf.lightIntensity).coerceIn(0f, 1f),
                            green = (baseClr.green * rf.lightIntensity).coerceIn(0f, 1f),
                            blue = (baseClr.blue * rf.lightIntensity).coerceIn(0f, 1f),
                            alpha = styleAlpha
                        )
                        val p = Path().apply {
                            moveTo(rf.points.first().screenX, rf.points.first().screenY)
                            for (k in 1 until rf.points.size) {
                                lineTo(rf.points[k].screenX, rf.points[k].screenY)
                            }
                            close()
                        }
                        drawPath(p, color = litColor)
                        if (mesh.faces.size > 16) {
                            drawPath(
                                p,
                                color = baseClr.copy(alpha = if (scene.renderStyle == "xray") 0.22f else 0.12f),
                                style = Stroke(width = 0.8f * baseScale)
                            )
                        }
                    }
                }

                // Cross-Section Slice Plane Ring
                mesh.sliceRings.forEach { ring ->
                    val projRing = ring.map { proj(it) }
                    if (projRing.size >= 3) {
                        val spCol = parseHexColor(scene.slicePlane?.color) ?: Color(0xFFF59E0B)
                        val rp = Path().apply {
                            moveTo(projRing.first().screenX, projRing.first().screenY)
                            for (k in 1 until projRing.size) lineTo(projRing[k].screenX, projRing[k].screenY)
                            close()
                        }
                        drawPath(rp, color = spCol.copy(alpha = 0.28f))
                        drawPath(rp, color = spCol, style = Stroke(width = 2.4f * baseScale))
                        scene.slicePlane?.label?.let { sl ->
                            val anchor = projRing.first()
                            drawHaloText(sl, anchor.screenX, anchor.screenY - 12f * baseScale, labelPaint, haloPaint, baseScale)
                        }
                    }
                }

                // Sharp / Dashed 3D Edges
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(7f * baseScale, 5f * baseScale))
                mesh.edges.forEach { edge ->
                    val pa = projectedMap[edge.from] ?: return@forEach
                    val pb = projectedMap[edge.to] ?: return@forEach
                    val midZ = (pa.rotZ + pb.rotZ) / 2f
                    val isBackHidden = scene.showHiddenEdges && (edge.isDashed || (scene.renderStyle == "xray" && midZ > 0.35f))
                    val eCol = parseHexColor(edge.color) ?: primaryColor
                    drawLine(
                        color = eCol.copy(alpha = if (isBackHidden) 0.55f else 0.95f),
                        start = Offset(pa.screenX, pa.screenY),
                        end = Offset(pb.screenX, pb.screenY),
                        strokeWidth = edge.thickness * baseScale,
                        cap = StrokeCap.Round,
                        pathEffect = if (isBackHidden) dashEffect else null
                    )
                }

                // 3D Vectors (arrows)
                mesh.vectors.forEach { vec ->
                    val pa = proj(vec.from)
                    val pb = proj(vec.to)
                    val vCol = parseHexColor(vec.color) ?: secondaryColor
                    drawArrow(Offset(pa.screenX, pa.screenY), Offset(pb.screenX, pb.screenY), vCol, 2.5f * baseScale)
                    vec.label?.let { lbl ->
                        drawHaloText(lbl, (pa.screenX + pb.screenX) / 2f, (pa.screenY + pb.screenY) / 2f - 12f * baseScale, labelPaint, haloPaint, baseScale)
                    }
                }

                // 3D Dimension callouts (r, h, l, a, etc.)
                mesh.dimensions.forEach { dim ->
                    val pa = proj(dim.from)
                    val pb = proj(dim.to)
                    val dCol = parseHexColor(dim.color) ?: secondaryColor
                    drawLine(
                        color = dCol.copy(alpha = 0.92f),
                        start = Offset(pa.screenX, pa.screenY),
                        end = Offset(pb.screenX, pb.screenY),
                        strokeWidth = 1.9f * baseScale,
                        pathEffect = if (dim.isDashed) dashEffect else null
                    )
                    drawHaloText(
                        text = dim.label,
                        cx = (pa.screenX + pb.screenX) / 2f,
                        cy = (pa.screenY + pb.screenY) / 2f - 10f * baseScale,
                        textPaint = labelPaint,
                        haloPaint = haloPaint,
                        baseScale = baseScale
                    )
                }

                // Key 3D Vertex Dots & Labels (hidden automatically on dense curved surfaces to keep shapes smooth)
                val showKeyVertexDots = mesh.vertices.size <= 16
                projectedMap.values.filter { (it.showDot && showKeyVertexDots) || !it.label.isNullOrBlank() }.forEach { pv ->
                    val pCol = parseHexColor(pv.color) ?: primaryColor
                    if (pv.showDot && showKeyVertexDots) {
                        drawCircle(Color.White, radius = 4.2f * baseScale, center = Offset(pv.screenX, pv.screenY))
                        drawCircle(pCol, radius = 2.8f * baseScale, center = Offset(pv.screenX, pv.screenY))
                    }
                    pv.label?.takeIf { it.isNotBlank() && options.showPointLabels }?.let { lbl ->
                        drawHaloText(lbl, pv.screenX, pv.screenY - 12f * baseScale, labelPaint, haloPaint, baseScale)
                    }
                }
            }

            // Selected 3D Vertex/Point inspect pill
            androidx.compose.animation.AnimatedVisibility(
                visible = selectedNote != null,
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
            ) {
                selectedNote?.let { note ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, primaryColor.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = onSurface,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // Volume / Surface Area / Formula Bar
        if (options.showFooter && metrics.isNotEmpty() && canvasHeight != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                metrics.forEach { m ->
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = primaryColor.copy(alpha = 0.11f)
                    ) {
                        Text(
                            text = m,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = primaryColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}

// =========================================================================================
// Enhanced Interactive 2D Geometry Canvas (Function curves + Draggable vertices + Pan/Zoom)
// =========================================================================================

private data class ViewportFit(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float
)

private fun computeInitialBounds(
    spec: DiagramSpec,
    initialPoints: List<DiagramPoint>
): Rect {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY

    fun include(x: Float, y: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
    }

    val initMap = initialPoints.associateBy { it.id }
    initialPoints.forEach { include(it.x, it.y) }

    val allCircles = if (spec.circles.isNotEmpty()) spec.circles else listOfNotNull(spec.circle)
    allCircles.forEach { c ->
        val cpt = initMap[c.center] ?: initialPoints.firstOrNull()
        val cx = c.cx ?: cpt?.x ?: 170f
        val cy = c.cy ?: cpt?.y ?: 155f
        val rx = c.radius
        val ry = c.radiusY ?: c.radius
        include(cx - rx, cy - ry)
        include(cx + rx, cy + ry)
    }

    spec.arcs.forEach { a ->
        val cpt = a.center?.let { initMap[it] }
        val cx = a.cx ?: cpt?.x ?: 170f
        val cy = a.cy ?: cpt?.y ?: 155f
        val rx = a.radius
        val ry = a.radiusY ?: a.radius
        include(cx - rx, cy - ry)
        include(cx + rx, cy + ry)
    }

    spec.polygons.forEach { poly ->
        poly.vertices.forEach { (vx, vy) -> include(vx, vy) }
        poly.pointIds.forEach { pid -> initMap[pid]?.let { include(it.x, it.y) } }
    }

    spec.paths.forEach { vp ->
        parseSvgNumbersBounds(vp.d).forEach { (px, py) -> include(px, py) }
    }

    if (spec.functions.isNotEmpty() && initialPoints.isEmpty()) {
        return Rect(0f, 0f, 340f, 300f)
    }

    if (!minX.isFinite() || !minY.isFinite() || !maxX.isFinite() || !maxY.isFinite()) {
        return Rect(40f, 40f, 300f, 260f)
    }
    if (maxX - minX < 10f) { minX -= 40f; maxX += 40f }
    if (maxY - minY < 10f) { minY -= 40f; maxY += 40f }
    return Rect(minX, minY, maxX, maxY)
}

@Composable
private fun GeometryCanvas2D(
    spec: DiagramSpec,
    points: androidx.compose.runtime.snapshots.SnapshotStateList<DiagramPoint>,
    options: DiagramDisplayOptions,
    sliderValues: Map<String, Float>,
    activeHighlightIds: List<String>,
    canvasHeight: Dp?,
    canvasBg: Color,
    gridColor: Color,
    primaryColor: Color,
    secondaryColor: Color,
    outlineColor: Color,
    surfaceColor: Color,
    onSurface: Color,
    haloColor: Color,
    zoom: Float,
    panX: Float,
    panY: Float,
    onTransform: (dPanX: Float, dPanY: Float, dZoom: Float) -> Unit
) {
    var draggedPointIndex by remember { mutableStateOf<Int?>(null) }
    val density = LocalDensity.current
    val baseScale = density.density.coerceAtLeast(1f)
    val initialBounds = remember(spec) { computeInitialBounds(spec, spec.points) }

    val onSurfaceArgb = onSurface.toArgb()
    val secondaryArgb = secondaryColor.toArgb()
    val haloArgb = haloColor.toArgb()
    val labelPaint = remember(onSurfaceArgb, baseScale) {
        Paint().apply {
            color = onSurfaceArgb
            textSize = 11.5.sp.value * baseScale
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }
    val anglePaint = remember(secondaryArgb, baseScale) {
        Paint().apply {
            color = secondaryArgb
            textSize = 10.5.sp.value * baseScale
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }
    val pointPaint = remember(onSurfaceArgb, baseScale) {
        Paint().apply {
            color = onSurfaceArgb
            textSize = 12.sp.value * baseScale
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
    }
    val haloPaint = remember(haloArgb) {
        Paint().apply {
            color = haloArgb
            style = Paint.Style.FILL
            isAntiAlias = true
        }
    }

    val pointMap = remember(points.map { "${it.id}_${it.x}_${it.y}" }) {
        points.associateBy { it.id }
    }
    var latestFit by remember { mutableStateOf(ViewportFit(baseScale, 0f, 0f)) }

    Column(modifier = if (canvasHeight == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (canvasHeight != null) Modifier.height(canvasHeight) else Modifier.weight(1f))
                .background(canvasBg)
                .clipToBounds()
                .pointerInput(points, options.showPointDots, options.snapToGrid, baseScale) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (options.showPointDots && points.isNotEmpty()) {
                                val fit = latestFit
                                val touchRadiusPx = 30f * baseScale
                                val foundIndex = points.indexOfFirst { pt ->
                                    val sx = pt.x * fit.scale + fit.offsetX
                                    val sy = pt.y * fit.scale + fit.offsetY
                                    hypot(sx - offset.x, sy - offset.y) <= touchRadiusPx
                                }
                                if (foundIndex != -1) {
                                    draggedPointIndex = foundIndex
                                }
                            }
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val index = draggedPointIndex
                            if (index != null) {
                                val fit = latestFit
                                val pt = points[index]
                                val rawX = pt.x + dragAmount.x / fit.scale
                                val rawY = pt.y + dragAmount.y / fit.scale
                                val minLogX = (18f * baseScale - fit.offsetX) / fit.scale
                                val maxLogX = (size.width - 18f * baseScale - fit.offsetX) / fit.scale
                                val minLogY = (18f * baseScale - fit.offsetY) / fit.scale
                                val maxLogY = (size.height - 18f * baseScale - fit.offsetY) / fit.scale
                                var nx = rawX.coerceIn(minOf(minLogX, maxLogX), maxOf(minLogX, maxLogX))
                                var ny = rawY.coerceIn(minOf(minLogY, maxLogY), maxOf(minLogY, maxLogY))
                                if (options.snapToGrid) {
                                    nx = (nx / 10f).roundToInt() * 10f
                                    ny = (ny / 10f).roundToInt() * 10f
                                }
                                points[index] = pt.copy(x = nx, y = ny)
                            } else {
                                onTransform(dragAmount.x, dragAmount.y, 1f)
                            }
                        },
                        onDragEnd = { draggedPointIndex = null },
                        onDragCancel = { draggedPointIndex = null }
                    )
                }
                .pointerInput(spec) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        if (draggedPointIndex == null && gestureZoom != 1f) {
                            onTransform(pan.x, pan.y, gestureZoom)
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val canvasWidth = size.width
                val canvasHeightPx = size.height
                val pad = 34f * baseScale
                val availW = (canvasWidth - pad * 2f).coerceAtLeast(40f)
                val availH = (canvasHeightPx - pad * 2f).coerceAtLeast(40f)
                val boundsW = initialBounds.width.coerceAtLeast(20f)
                val boundsH = initialBounds.height.coerceAtLeast(20f)
                val fitScale = minOf(availW / boundsW, availH / boundsH) * zoom
                val centerWorldX = (initialBounds.left + initialBounds.right) / 2f
                val centerWorldY = (initialBounds.top + initialBounds.bottom) / 2f
                val fit = ViewportFit(
                    scale = fitScale,
                    offsetX = canvasWidth / 2f - centerWorldX * fitScale + panX,
                    offsetY = canvasHeightPx / 2f - centerWorldY * fitScale + panY
                )
                latestFit = fit

                fun toScreen(x: Float, y: Float): Offset =
                    Offset(x * fit.scale + fit.offsetX, y * fit.scale + fit.offsetY)

                if (options.showGrid) {
                    val gridSpacing = 24f * baseScale
                    for (x in 0..(canvasWidth / gridSpacing).toInt()) {
                        drawLine(gridColor, Offset(x * gridSpacing, 0f), Offset(x * gridSpacing, canvasHeightPx), strokeWidth = 1f)
                    }
                    for (y in 0..(canvasHeightPx / gridSpacing).toInt()) {
                        drawLine(gridColor, Offset(0f, y * gridSpacing), Offset(canvasWidth, y * gridSpacing), strokeWidth = 1f)
                    }
                }

                if (options.showAxes || spec.functions.isNotEmpty()) {
                    val axColor = outlineColor.copy(alpha = 0.55f)
                    val oy = canvasHeightPx / 2f + panY
                    val ox = canvasWidth / 2f + panX
                    drawArrow(Offset(14f, oy), Offset(canvasWidth - 14f, oy), axColor, 1.4f * baseScale)
                    drawArrow(Offset(ox, canvasHeightPx - 14f), Offset(ox, 14f), axColor, 1.4f * baseScale)
                }

                // Mathematical Function Curves (`functions`)
                if (spec.functions.isNotEmpty()) {
                    val ox = canvasWidth / 2f + panX
                    val oy = canvasHeightPx / 2f + panY
                    val unitPx = 28f * baseScale * zoom
                    val stepPx = 3f * baseScale
                    val dashFx = PathEffect.dashPathEffect(floatArrayOf(8f * baseScale, 6f * baseScale))
                    val fnOverrides = sliderValues.toMap()
                    spec.functions.forEachIndexed { idx, fn ->
                        val fnCol = parseHexColor(fn.color) ?: if (idx % 2 == 0) primaryColor else secondaryColor
                        val path = Path()
                        var started = false
                        var sx = 0f
                        var lastLabelAnchor: Offset? = null
                        while (sx <= canvasWidth) {
                            val mathX = (sx - ox) / unitPx
                            if (mathX in fn.minX..fn.maxX) {
                                val mathY = Geometry3DEngine.evalMath(fn.expression, mathX, fnOverrides)
                                if (mathY != null && abs(mathY) < 120f) {
                                    val sy = oy - mathY * unitPx
                                    if (!started) {
                                        path.moveTo(sx, sy)
                                        started = true
                                    } else {
                                        path.lineTo(sx, sy)
                                    }
                                    if (sy in 20f..(canvasHeightPx - 20f) && sx > canvasWidth * 0.62f && lastLabelAnchor == null) {
                                        lastLabelAnchor = Offset(sx, sy)
                                    }
                                } else {
                                    started = false
                                }
                            } else {
                                started = false
                            }
                            sx += stepPx
                        }
                        drawPath(
                            path = path,
                            color = fnCol,
                            style = Stroke(width = 2.4f * baseScale, cap = StrokeCap.Round, pathEffect = if (fn.dashed) dashFx else null)
                        )
                        val lbl = fn.label ?: fn.expression
                        lastLabelAnchor?.let { anchor ->
                            drawHaloText(lbl, anchor.x.coerceAtMost(canvasWidth - 48f), (anchor.y - 14f * baseScale).coerceAtLeast(18f), labelPaint, haloPaint, baseScale)
                        }
                    }
                }

                val screenPts = points.map { toScreen(it.x, it.y) }
                val centroid = if (screenPts.isNotEmpty()) {
                    Offset(
                        screenPts.sumOf { it.x.toDouble() }.toFloat() / screenPts.size,
                        screenPts.sumOf { it.y.toDouble() }.toFloat() / screenPts.size
                    )
                } else {
                    Offset(canvasWidth / 2f, canvasHeightPx / 2f)
                }

                val placedLabels = mutableListOf<RectF>()
                fun drawNonOverlappingLabel(
                    text: String,
                    anchorX: Float,
                    anchorY: Float,
                    paint: Paint,
                    dirX: Float = 0f,
                    dirY: Float = -1f
                ) {
                    if (text.isBlank()) return
                    val textW = paint.measureText(text)
                    val fm = paint.fontMetrics
                    val textH = (fm.descent - fm.ascent).coerceAtLeast(12f)
                    val padH = 5f * baseScale
                    val padV = 2.5f * baseScale
                    var cx = anchorX
                    var cy = anchorY
                    val box = RectF()
                    for (attempt in 0..8) {
                        val halfW = textW / 2f + padH
                        box.set(cx - halfW, cy - textH / 2f - padV, cx + halfW, cy + textH / 2f + padV)
                        if (!placedLabels.any { RectF.intersects(it, box) }) break
                        val step = 14f * baseScale * (if (attempt % 2 == 0) 1 else -1)
                        val nLen = hypot(dirX, dirY).coerceAtLeast(0.01f)
                        cx = (cx + (dirX / nLen) * abs(step) * 0.55f).coerceIn(halfW + 4f, canvasWidth - halfW - 4f)
                        cy = (cy + (dirY / nLen) * abs(step) + (if (attempt % 2 == 1) step else 0f)).coerceIn(textH / 2f + 4f, canvasHeightPx - textH / 2f - 4f)
                    }
                    placedLabels += RectF(box)
                    drawContext.canvas.nativeCanvas.drawRoundRect(box, 6f * baseScale, 6f * baseScale, haloPaint)
                    drawContext.canvas.nativeCanvas.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, paint)
                }

                spec.polygons.forEach { poly ->
                    val polyScreenVerts = if (poly.pointIds.isNotEmpty()) {
                        poly.pointIds.mapNotNull { pid -> pointMap[pid]?.let { toScreen(it.x, it.y) } }
                    } else {
                        poly.vertices.map { (vx, vy) -> toScreen(vx, vy) }
                    }
                    if (polyScreenVerts.size >= 3) {
                        val path = Path().apply {
                            moveTo(polyScreenVerts.first().x, polyScreenVerts.first().y)
                            for (i in 1 until polyScreenVerts.size) lineTo(polyScreenVerts[i].x, polyScreenVerts[i].y)
                            close()
                        }
                        val fillCol = parseHexColor(poly.fillColor) ?: primaryColor
                        val strokeCol = parseHexColor(poly.strokeColor) ?: primaryColor
                        if (poly.filled && options.showFill) drawPath(path = path, color = fillCol.copy(alpha = 0.22f))
                        drawPath(path = path, color = strokeCol, style = Stroke(width = poly.strokeWidth * baseScale, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }

                spec.paths.forEach { vp ->
                    val vectorPath = buildTransformedSvgPath(vp.d, fit, vp.evenOdd)
                    val fillCol = parseHexColor(vp.fillColor) ?: primaryColor
                    val strokeCol = parseHexColor(vp.strokeColor) ?: primaryColor
                    if (vp.filled && options.showFill) drawPath(path = vectorPath, color = fillCol.copy(alpha = 0.28f))
                    drawPath(path = vectorPath, color = strokeCol, style = Stroke(width = vp.strokeWidth * baseScale, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }

                val allCircles = if (spec.circles.isNotEmpty()) spec.circles else listOfNotNull(spec.circle)
                allCircles.forEach { c ->
                    val cpt = pointMap[c.center] ?: points.firstOrNull()
                    val rSlider = sliderValues["r"] ?: sliderValues["radius"]
                    val effR = if (rSlider != null && !c.cutout) rSlider * 18f else c.radius
                    val centerScreen = when {
                        c.cx != null && c.cy != null -> toScreen(c.cx!!, c.cy!!)
                        cpt != null -> toScreen(cpt.x, cpt.y)
                        else -> Offset(canvasWidth / 2f, canvasHeightPx / 2f)
                    }
                    val rxPx = effR * fit.scale
                    val ryPx = (c.radiusY ?: effR) * fit.scale
                    val fillCol = if (c.cutout) surfaceColor else (parseHexColor(c.fillColor) ?: primaryColor)
                    val strokeCol = parseHexColor(c.strokeColor) ?: primaryColor
                    val dashEffect = if (c.isDashed) PathEffect.dashPathEffect(floatArrayOf(8f * baseScale, 5f * baseScale)) else null
                    if (c.filled && options.showFill) {
                        drawOval(
                            color = if (c.cutout) surfaceColor.copy(alpha = 0.96f) else fillCol.copy(alpha = 0.16f),
                            topLeft = Offset(centerScreen.x - rxPx, centerScreen.y - ryPx),
                            size = Size(rxPx * 2f, ryPx * 2f)
                        )
                    }
                    drawOval(
                        color = strokeCol,
                        topLeft = Offset(centerScreen.x - rxPx, centerScreen.y - ryPx),
                        size = Size(rxPx * 2f, ryPx * 2f),
                        style = Stroke(width = 2.1f * baseScale, pathEffect = dashEffect)
                    )
                    if (c.showRadius && !c.cutout && options.showSideLengths && points.size < 2 && !c.radiusLabel.isNullOrBlank()) {
                        val endPt = Offset(centerScreen.x + rxPx, centerScreen.y)
                        drawLine(strokeCol, centerScreen, endPt, strokeWidth = 1.8f * baseScale)
                        drawNonOverlappingLabel(c.radiusLabel!!, (centerScreen.x + endPt.x) / 2f, centerScreen.y - 14f * baseScale, labelPaint, 0f, -1f)
                    }
                }

                spec.arcs.forEach { arc ->
                    val cpt = arc.center?.let { pointMap[it] }
                    val centerScreen = when {
                        arc.cx != null && arc.cy != null -> toScreen(arc.cx!!, arc.cy!!)
                        cpt != null -> toScreen(cpt.x, cpt.y)
                        else -> Offset(canvasWidth / 2f, canvasHeightPx / 2f)
                    }
                    val rxPx = arc.radius * fit.scale
                    val ryPx = (arc.radiusY ?: arc.radius) * fit.scale
                    val arcCol = parseHexColor(arc.color) ?: primaryColor
                    val dashEffect = if (arc.isDashed) PathEffect.dashPathEffect(floatArrayOf(8f * baseScale, 5f * baseScale)) else null
                    if (arc.filled && options.showFill) {
                        drawArc(arcCol.copy(alpha = 0.22f), arc.startAngle, arc.sweepAngle, arc.useCenter, Offset(centerScreen.x - rxPx, centerScreen.y - ryPx), Size(rxPx * 2f, ryPx * 2f))
                    }
                    drawArc(arcCol, arc.startAngle, arc.sweepAngle, arc.useCenter, Offset(centerScreen.x - rxPx, centerScreen.y - ryPx), Size(rxPx * 2f, ryPx * 2f), style = Stroke(width = 2.1f * baseScale, pathEffect = dashEffect, cap = StrokeCap.Round))
                    if (!arc.label.isNullOrBlank()) {
                        val midRad = (arc.startAngle + arc.sweepAngle / 2f) * PI / 180.0
                        drawNonOverlappingLabel(arc.label!!, centerScreen.x + (rxPx * 0.72f) * cos(midRad).toFloat(), centerScreen.y + (ryPx * 0.72f) * sin(midRad).toFloat(), labelPaint, cos(midRad).toFloat(), sin(midRad).toFloat())
                    }
                }

                spec.lines.forEach { line ->
                    val p1 = pointMap[line.from]
                    val p2 = pointMap[line.to]
                    if (p1 != null && p2 != null) {
                        val s1 = toScreen(p1.x, p1.y)
                        val s2 = toScreen(p2.x, p2.y)
                        val isHl = activeHighlightIds.contains(line.from) && activeHighlightIds.contains(line.to)
                        val lineCol = if (isHl) secondaryColor else (parseHexColor(line.color) ?: primaryColor)
                        val pathEffect = if (line.isDashed) PathEffect.dashPathEffect(floatArrayOf(8f * baseScale, 5f * baseScale)) else null
                        drawLine(lineCol, s1, s2, strokeWidth = (if (isHl) 3.4f else 2.2f) * baseScale, cap = StrokeCap.Round, pathEffect = pathEffect)
                        if (options.showSideLengths) {
                            val midX = (s1.x + s2.x) / 2f
                            val midY = (s1.y + s2.y) / 2f
                            val dx = s2.x - s1.x
                            val dy = s2.y - s1.y
                            val segLen = hypot(dx, dy).coerceAtLeast(1f)
                            var nx = -dy / segLen
                            var ny = dx / segLen
                            val toMidX = midX - centroid.x
                            val toMidY = midY - centroid.y
                            if (nx * toMidX + ny * toMidY < 0f) { nx = -nx; ny = -ny }
                            else if (hypot(toMidX, toMidY) < 6f && ny > 0f) { nx = 0f; ny = -1f }
                            val dist = hypot(p2.x - p1.x, p2.y - p1.y) / 10f
                            val labelText = line.length ?: line.label ?: String.format(Locale.US, "%.1f", dist)
                            drawNonOverlappingLabel(labelText, midX + nx * 15f * baseScale, midY + ny * 15f * baseScale, labelPaint, nx, ny)
                        }
                    }
                }

                spec.vectors.forEach { vec ->
                    val p1 = pointMap[vec.from]
                    val p2 = pointMap[vec.to]
                    if (p1 != null && p2 != null) {
                        val s1 = toScreen(p1.x, p1.y)
                        val s2 = toScreen(p2.x, p2.y)
                        drawArrow(s1, s2, parseHexColor(vec.color) ?: secondaryColor, 2.4f * baseScale)
                        if (!vec.label.isNullOrBlank()) {
                            drawNonOverlappingLabel(vec.label!!, (s1.x + s2.x) / 2f, (s1.y + s2.y) / 2f - 14f * baseScale, labelPaint, 0f, -1f)
                        }
                    }
                }

                if (options.showAngles) {
                    spec.angles.forEach { angle ->
                        val v = pointMap[angle.vertex]
                        val p1 = pointMap[angle.p1]
                        val p2 = pointMap[angle.p2]
                        if (v != null && p1 != null && p2 != null) {
                            val sv = toScreen(v.x, v.y)
                            val sp1 = toScreen(p1.x, p1.y)
                            val sp2 = toScreen(p2.x, p2.y)
                            val deg = DiagramParser.calculateAngle(v, p1, p2)
                            val a1 = atan2(sp1.y - sv.y, sp1.x - sv.x)
                            val a2 = atan2(sp2.y - sv.y, sp2.x - sv.x)
                            val startAngle1 = (a1 * 180.0 / PI).toFloat()
                            val startAngle2 = (a2 * 180.0 / PI).toFloat()
                            var sweep = startAngle2 - startAngle1
                            if (sweep < 0f) sweep += 360f
                            if (sweep > 180f) sweep -= 360f

                            if (angle.isRightAngle || abs(deg - 90f) < 0.8f) {
                                val boxSz = 14f * baseScale
                                val u1 = Offset(cos(a1).toFloat() * boxSz, sin(a1).toFloat() * boxSz)
                                val u2 = Offset(cos(a2).toFloat() * boxSz, sin(a2).toFloat() * boxSz)
                                val corner = sv + u1 + u2
                                val sq = Path().apply {
                                    moveTo(sv.x + u1.x, sv.y + u1.y)
                                    lineTo(corner.x, corner.y)
                                    lineTo(sv.x + u2.x, sv.y + u2.y)
                                }
                                drawPath(sq, color = secondaryColor, style = Stroke(width = 1.8f * baseScale))
                            } else {
                                val arcRadius = 21f * baseScale
                                drawArc(secondaryColor.copy(alpha = 0.85f), startAngle1, sweep, false, Offset(sv.x - arcRadius, sv.y - arcRadius), Size(arcRadius * 2, arcRadius * 2), style = Stroke(width = 1.8f * baseScale))
                            }
                            val midRad = (startAngle1 + sweep / 2f) * (PI / 180.0)
                            val dx = cos(midRad).toFloat(); val dy = sin(midRad).toFloat()
                            drawNonOverlappingLabel("${deg.toInt()}°", sv.x + 35f * baseScale * dx, sv.y + 35f * baseScale * dy, anglePaint, dx, dy)
                        }
                    }
                }

                if (options.showPointDots || options.showPointLabels) {
                    points.forEachIndexed { idx, pt ->
                        val isDragged = idx == draggedPointIndex || pt.id in activeHighlightIds
                        val sc = toScreen(pt.x, pt.y)
                        val ptCol = parseHexColor(pt.color) ?: primaryColor
                        if (options.showPointDots) {
                            if (isDragged) drawCircle(ptCol.copy(alpha = 0.25f), 18f * baseScale, sc)
                            drawCircle(Color.White, 7f * baseScale, sc)
                            drawCircle(ptCol, 5f * baseScale, sc)
                        }
                        if (options.showPointLabels && pt.label.isNotBlank()) {
                            var rx = sc.x - centroid.x
                            var ry = sc.y - centroid.y
                            val rLen = hypot(rx, ry)
                            if (rLen < 6f) { rx = -0.6f; ry = 1.0f } else { rx /= rLen; ry /= rLen }
                            drawNonOverlappingLabel(pt.label, sc.x + rx * 16f * baseScale, sc.y + ry * 16f * baseScale, pointPaint, rx, ry)
                        }
                    }
                }
            }
        }

        if (options.showFooter && canvasHeight != null && (spec.lines.isNotEmpty() || spec.angles.isNotEmpty() || options.showAreaPerimeter)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (options.showAreaPerimeter && points.size >= 3) {
                    val area = shoelaceArea(points) / 100f
                    val perim = points.indices.sumOf { i ->
                        val p1 = points[i]; val p2 = points[(i + 1) % points.size]
                        (hypot(p2.x - p1.x, p2.y - p1.y) / 10f).toDouble()
                    }.toFloat()
                    Surface(shape = RoundedCornerShape(6.dp), color = primaryColor.copy(alpha = 0.12f)) {
                        Text(
                            text = "Area = ${formatMetricNum(area)} cm² · P = ${formatMetricNum(perim)} cm",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                            color = primaryColor,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
                if (options.showSideLengths) {
                    spec.lines.forEach { line ->
                        val p1 = pointMap[line.from]
                        val p2 = pointMap[line.to]
                        if (p1 != null && p2 != null) {
                            val dist = hypot(p2.x - p1.x, p2.y - p1.y) / 10f
                            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Text(
                                    text = "${p1.label}–${p2.label} = ${String.format(Locale.US, "%.1f", dist)} cm",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = onSurface,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
                if (options.showAngles) {
                    spec.angles.forEach { angle ->
                        val v = pointMap[angle.vertex]
                        val p1 = pointMap[angle.p1]
                        val p2 = pointMap[angle.p2]
                        if (v != null && p1 != null && p2 != null) {
                            val deg = DiagramParser.calculateAngle(v, p1, p2).toInt()
                            Surface(shape = RoundedCornerShape(6.dp), color = secondaryColor.copy(alpha = 0.12f)) {
                                Text(
                                    text = "∠${v.label} = $deg°",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = secondaryColor,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun shoelaceArea(pts: List<DiagramPoint>): Float {
    var sum = 0f
    for (i in pts.indices) {
        val j = (i + 1) % pts.size
        sum += pts[i].x * pts[j].y - pts[j].x * pts[i].y
    }
    return abs(sum) * 0.5f
}

private fun DrawScope.drawHaloText(
    text: String,
    cx: Float,
    cy: Float,
    textPaint: Paint,
    haloPaint: Paint,
    baseScale: Float
) {
    val w = textPaint.measureText(text)
    val fm = textPaint.fontMetrics
    val h = (fm.descent - fm.ascent).coerceAtLeast(10f)
    val padH = 4.5f * baseScale
    val padV = 2f * baseScale
    val box = RectF(cx - w / 2f - padH, cy - h / 2f - padV, cx + w / 2f + padH, cy + h / 2f + padV)
    drawContext.canvas.nativeCanvas.drawRoundRect(box, 5f * baseScale, 5f * baseScale, haloPaint)
    drawContext.canvas.nativeCanvas.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
}

private fun DrawScope.drawArrow(
    start: Offset,
    end: Offset,
    color: Color,
    strokeWidth: Float
) {
    drawLine(color = color, start = start, end = end, strokeWidth = strokeWidth, cap = StrokeCap.Round)
    val angle = atan2(end.y - start.y, end.x - start.x)
    val headLen = strokeWidth * 4.5f
    val spread = PI / 6.0
    val p1 = Offset(end.x - headLen * cos(angle - spread).toFloat(), end.y - headLen * sin(angle - spread).toFloat())
    val p2 = Offset(end.x - headLen * cos(angle + spread).toFloat(), end.y - headLen * sin(angle + spread).toFloat())
    val head = Path().apply { moveTo(end.x, end.y); lineTo(p1.x, p1.y); lineTo(p2.x, p2.y); close() }
    drawPath(head, color = color)
}

private fun parseHexColor(raw: String?): Color? {
    val clean = raw?.trim()?.takeIf { it.startsWith("#") } ?: return null
    return runCatching { Color(android.graphics.Color.parseColor(clean)) }.getOrNull()
}

private fun formatMetricNum(v: Float): String =
    if (abs(v - v.toInt()) < 0.01f) v.toInt().toString()
    else String.format(Locale.US, "%.2f", v)

private val svgNumberRegex = Regex("""[-+]?(?:\d*\.\d+|\d+)""")
private val svgTokenRegex = Regex("""[MmLlHhVvQqCcZz]|[-+]?(?:\d*\.\d+|\d+)""")

private fun parseSvgNumbersBounds(d: String): List<Pair<Float, Float>> {
    val nums = svgNumberRegex.findAll(d).mapNotNull { it.value.toFloatOrNull() }.toList()
    val pts = mutableListOf<Pair<Float, Float>>()
    var i = 0
    while (i + 1 < nums.size) { pts += nums[i] to nums[i + 1]; i += 2 }
    return pts
}

private fun buildTransformedSvgPath(d: String, fit: ViewportFit, evenOdd: Boolean): Path {
    val path = Path().apply { fillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero }
    val tokens = svgTokenRegex.findAll(d).map { it.value }.toList()
    var i = 0; var curX = 0f; var curY = 0f; var startX = 0f; var startY = 0f; var cmd = 'M'
    fun sx(x: Float) = x * fit.scale + fit.offsetX
    fun sy(y: Float) = y * fit.scale + fit.offsetY
    fun nextFloat(): Float? = tokens.getOrNull(i)?.toFloatOrNull()?.also { i++ }

    while (i < tokens.size) {
        val tok = tokens[i]
        if (tok.length == 1 && tok[0].isLetter()) {
            cmd = tok[0]; i++
            if (cmd == 'Z' || cmd == 'z') { path.close(); curX = startX; curY = startY; continue }
        }
        when (cmd) {
            'M', 'm' -> {
                val nx = nextFloat() ?: break; val ny = nextFloat() ?: break
                curX = if (cmd == 'm') curX + nx else nx; curY = if (cmd == 'm') curY + ny else ny
                startX = curX; startY = curY; path.moveTo(sx(curX), sy(curY)); cmd = if (cmd == 'm') 'l' else 'L'
            }
            'L', 'l' -> {
                val nx = nextFloat() ?: break; val ny = nextFloat() ?: break
                curX = if (cmd == 'l') curX + nx else nx; curY = if (cmd == 'l') curY + ny else ny
                path.lineTo(sx(curX), sy(curY))
            }
            'H', 'h' -> {
                val nx = nextFloat() ?: break; curX = if (cmd == 'h') curX + nx else nx; path.lineTo(sx(curX), sy(curY))
            }
            'V', 'v' -> {
                val ny = nextFloat() ?: break; curY = if (cmd == 'v') curY + ny else ny; path.lineTo(sx(curX), sy(curY))
            }
            'Q', 'q' -> {
                val x1 = nextFloat() ?: break; val y1 = nextFloat() ?: break; val x2 = nextFloat() ?: break; val y2 = nextFloat() ?: break
                val ax1 = if (cmd == 'q') curX + x1 else x1; val ay1 = if (cmd == 'q') curY + y1 else y1
                val ax2 = if (cmd == 'q') curX + x2 else x2; val ay2 = if (cmd == 'q') curY + y2 else y2
                path.quadraticTo(sx(ax1), sy(ay1), sx(ax2), sy(ay2)); curX = ax2; curY = ay2
            }
            'C', 'c' -> {
                val x1 = nextFloat() ?: break; val y1 = nextFloat() ?: break; val x2 = nextFloat() ?: break
                val y2 = nextFloat() ?: break; val x3 = nextFloat() ?: break; val y3 = nextFloat() ?: break
                val ax1 = if (cmd == 'c') curX + x1 else x1; val ay1 = if (cmd == 'c') curY + y1 else y1
                val ax2 = if (cmd == 'c') curX + x2 else x2; val ay2 = if (cmd == 'c') curY + y2 else y2
                val ax3 = if (cmd == 'c') curX + x3 else x3; val ay3 = if (cmd == 'c') curY + y3 else y3
                path.cubicTo(sx(ax1), sy(ay1), sx(ax2), sy(ay2), sx(ax3), sy(ay3)); curX = ax3; curY = ay3
            }
            else -> i++
        }
    }
    return path
}

private fun treeDepth(node: DiagramTreeNode): Int =
    if (node.children.isEmpty()) 1 else 1 + (node.children.maxOfOrNull { treeDepth(it) } ?: 0)

private fun treeLeafCount(node: DiagramTreeNode): Int =
    if (node.children.isEmpty()) 1 else node.children.sumOf { treeLeafCount(it) }

@Composable
private fun TreeCanvas(
    root: DiagramTreeNode,
    primaryColor: Color,
    textColor: Color,
    surfaceColor: Color
) {
    val depth = remember(root) { treeDepth(root) }
    val leaves = remember(root) { treeLeafCount(root) }
    val minCanvasWidthDp = maxOf(340f, leaves * 96f).dp
    val canvasHeightDp = (depth * 84 + 48).coerceIn(240, 520).dp
    val density = LocalDensity.current
    val scale = density.density.coerceAtLeast(1f)
    val textArgb = textColor.toArgb()
    val textSizePx = with(density) { 12.sp.toPx() }
    val textPaint = remember(textArgb, textSizePx) {
        Paint().apply {
            color = textArgb; textSize = textSizePx; isAntiAlias = true; isFakeBoldText = true; textAlign = Paint.Align.CENTER
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .height(canvasHeightDp)
            .background(Color.Black.copy(alpha = 0.05f))
    ) {
        Canvas(modifier = Modifier.size(width = minCanvasWidthDp, height = canvasHeightDp)) {
            val canvasWidth = size.width
            drawTreeNode(root, Offset(canvasWidth / 2, 36f * scale), canvasWidth, 0, scale, primaryColor, surfaceColor, textPaint)
        }
    }
}

private fun DrawScope.drawTreeNode(
    node: DiagramTreeNode,
    center: Offset,
    availableWidth: Float,
    level: Int,
    scale: Float,
    primaryColor: Color,
    surfaceColor: Color,
    textPaint: Paint
) {
    val nodeWidth = maxOf(72f * scale, textPaint.measureText(node.label) + 20f * scale)
    val nodeHeight = 32f * scale
    drawRoundRect(primaryColor, Offset(center.x - nodeWidth / 2, center.y - nodeHeight / 2), Size(nodeWidth, nodeHeight), CornerRadius(8f * scale, 8f * scale), style = Stroke(width = 1.8f * scale))
    drawRoundRect(surfaceColor, Offset(center.x - nodeWidth / 2 + scale, center.y - nodeHeight / 2 + scale), Size(nodeWidth - 2f * scale, nodeHeight - 2f * scale), CornerRadius(7f * scale, 7f * scale))
    val textOffsetY = -(textPaint.ascent() + textPaint.descent()) / 2f
    drawContext.canvas.nativeCanvas.drawText(node.label, center.x, center.y + textOffsetY, textPaint)
    val childrenCount = node.children.size
    if (childrenCount > 0) {
        val childY = center.y + 72f * scale
        val sliceWidth = availableWidth / childrenCount
        node.children.forEachIndexed { i, child ->
            val childX = (center.x - availableWidth / 2) + (sliceWidth * i) + (sliceWidth / 2)
            val childPos = Offset(childX, childY)
            drawLine(primaryColor.copy(alpha = 0.6f), Offset(center.x, center.y + nodeHeight / 2), Offset(childPos.x, childPos.y - nodeHeight / 2), strokeWidth = 1.6f * scale, cap = StrokeCap.Round)
            drawTreeNode(child, childPos, sliceWidth, level + 1, scale, primaryColor, surfaceColor, textPaint)
        }
    }
}
