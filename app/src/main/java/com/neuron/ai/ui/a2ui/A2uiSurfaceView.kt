package com.neuron.ai.ui.a2ui

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.neuron.ai.ui.components.NeuronAsyncImage
import com.neuron.ai.core.a2ui.A2uiChild
import com.neuron.ai.core.a2ui.A2uiComponent
import com.neuron.ai.core.a2ui.A2uiProtocol
import com.neuron.ai.core.a2ui.A2uiResolver
import com.neuron.ai.core.a2ui.A2uiSurface
import com.neuron.ai.core.a2ui.A2uiValue
import com.neuron.ai.ui.components.FullScreenImage
import com.neuron.ai.ui.components.LocalImageOpener
import com.neuron.ai.ui.files.FileRef
import com.neuron.ai.ui.markdown.InlineMarkdown
import com.neuron.ai.ui.files.LocalFileOpener
import com.neuron.ai.ui.files.OpenFileRequest
import com.neuron.ai.ui.files.downloadToDownloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.neuron.ai.ui.markdown.MarkdownText
import com.neuron.ai.ui.markdown.SyntaxHighlighter
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Compose adapter for the A2UI protocol.
 *
 * Upstream A2UI ships the core library plus an adapter per framework (React,
 * Flutter, SwiftUI). This is the Jetpack Compose adapter for the basic
 * catalog, written against our design system, plus the Neuron file components
 * so the agent can present files, code, HTML previews and documents as real
 * chat cards. Component → composable mapping mirrors
 * `catalogs/basic/v1/basic_catalog_implementation_guide.md`.
 */

/** An interaction the surface reports back to the chat. */
data class A2uiActionRequest(
    val name: String,
    val context: String,
    val userMessage: String?
) {
    /** The message a click becomes for the agent. */
    fun toUserMessage(): String = userMessage?.takeIf { it.isNotBlank() }
        ?: if (context.isBlank() || context == "{}") {
            "Selected: $name"
        } else {
            "Selected: $name ($context)"
        }
}

/** Buttons dispatch here; the chat screen forwards them to the agent. */
val LocalA2uiAction = compositionLocalOf<(A2uiActionRequest) -> Unit> { {} }

/** Writes a component's bound value back into its surface's data model. */
private val LocalA2uiWrite =
    compositionLocalOf<(surfaceId: String, path: String, value: JsonElement) -> Unit> { { _, _, _ -> } }

/** A Modal installs this so its trigger button opens the dialog. */
private val LocalModalTrigger = compositionLocalOf<(() -> Unit)?> { null }

/**
 * Renders one fenced `a2ui` block. Surfaces keep their own data model, so a
 * form's typed values are visible to the buttons of the same block.
 */
@Composable
fun A2uiBlockView(source: String, modifier: Modifier = Modifier) {
    val parsed = remember(source) { A2uiProtocol.render(source) }
    // Retain the last valid parsed surfaces so partial streaming updates or trailing noise
    // never wipes already-rendered cards back into raw code!
    var lastSurfaces by remember { mutableStateOf<List<A2uiSurface>>(emptyList()) }
    LaunchedEffect(parsed) {
        if (parsed.isNotEmpty()) {
            lastSurfaces = parsed
        }
    }

    val surfacesToRender = if (parsed.isNotEmpty()) parsed else lastSurfaces

    if (surfacesToRender.isEmpty()) {
        val trimmed = source.trim()
        val isStreaming = !trimmed.endsWith("}") && !trimmed.endsWith("]")
        if (isStreaming) {
            A2uiBuildingSkeleton(modifier)
        } else {
            A2uiCardFallback(trimmed, modifier)
        }
        return
    }

    var surfaces by remember(surfacesToRender) { mutableStateOf(surfacesToRender) }
    val write: (String, String, JsonElement) -> Unit = { surfaceId, path, value ->
        surfaces = surfaces.map { surface ->
            if (surface.id == surfaceId) {
                surface.copy(dataModel = A2uiValue.setPointer(surface.dataModel, path, value))
            } else {
                surface
            }
        }
    }

    CompositionLocalProvider(LocalA2uiWrite provides write) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            surfaces.forEach { surface -> A2uiSurfaceView(surface) }
        }
    }
}

private val A2UI_TITLE_REGEX = Regex(""""title"\s*:\s*"([^"]+)"""")
private val A2UI_NAME_REGEX = Regex(""""name"\s*:\s*"([^"]+)"""")
private val A2UI_PATH_REGEX = Regex(""""path"\s*:\s*"([^"]+)"""")
private val A2UI_CONTENT_REGEX = Regex(""""(?:text|description|content|summary)"\s*:\s*"([^"]+)"""")
private val A2UI_STRIP_MD_REGEX = Regex("""[*_`]+""")

@Composable
private fun A2uiCardFallback(text: String, modifier: Modifier = Modifier) {
    val cleanTitle = A2UI_TITLE_REGEX.find(text)?.groupValues?.get(1)
        ?: A2UI_NAME_REGEX.find(text)?.groupValues?.get(1)
        ?: "Card"
    val extractedPath = A2UI_PATH_REGEX.find(text)?.groupValues?.get(1)
    if (!extractedPath.isNullOrBlank()) {
        val synthetic = A2uiComponent(
            id = "recovered-file",
            type = "FileCard",
            props = JsonObject(
                mapOf(
                    "path" to JsonPrimitive(extractedPath),
                    "name" to JsonPrimitive(extractedPath.substringAfterLast('/')),
                    "status" to JsonPrimitive("Ready")
                )
            )
        )
        val resolver = remember(extractedPath) { A2uiResolver(A2uiSurface(id = "recovered")) }
        A2uiFileCard(synthetic, resolver, JsonNull)
        return
    }

    val cleanContent = A2UI_CONTENT_REGEX.find(text)?.groupValues?.get(1)
        ?.replace(A2UI_STRIP_MD_REGEX, "")
        ?.trim()
        ?: ""
    // If the corrupted payload has neither readable prose nor a file path, don't show empty noise.
    if (cleanTitle == "Card" && cleanContent.isBlank()) return

    Surface(
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(Spacing.md)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = cleanTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (cleanContent.isNotBlank()) {
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    text = cleanContent,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun A2uiBuildingSkeleton(modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(Radius.md))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = "Building card…",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Mounts a surface's `root` component. */
@Composable
fun A2uiSurfaceView(surface: A2uiSurface, modifier: Modifier = Modifier) {
    val resolver = remember(surface) { A2uiResolver(surface) }
    val root = surface.root ?: return
    Column(modifier.fillMaxWidth()) {
        A2uiNode(surface, resolver, root.id, surface.dataModel, depth = 0, childModifier = Modifier)
    }
}

@Composable
private fun A2uiNode(
    surface: A2uiSurface,
    resolver: A2uiResolver,
    id: String,
    scope: JsonElement,
    depth: Int,
    childModifier: Modifier = Modifier
) {
    if (depth > 32) return
    val component = surface.components[id] ?: return
    A2uiComponentView(component, surface, resolver, scope, depth, childModifier)
}

@Composable
private fun A2uiComponentView(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement,
    depth: Int,
    modifier: Modifier = Modifier
) {
    when (component.type) {
        "Text" -> {
            val text = resolver.string(component, "text", scope).orEmpty()
            if (text.isBlank()) return
            val variant = resolver.string(component, "variant", scope)?.lowercase()
            val isHighlight = resolver.boolean(component, "highlight", scope) == true || variant == "highlight"
            if (isHighlight) {
                Box(
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                            RoundedCornerShape(6.dp)
                        )
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                            RoundedCornerShape(6.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = InlineMarkdown.toAnnotatedString(text),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else if (variant == "caption") {
                Text(
                    text = InlineMarkdown.toAnnotatedString(text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (variant in listOf("title", "headline")) {
                Text(
                    text = InlineMarkdown.toAnnotatedString(text),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            } else {
                MarkdownText(markdown = text)
            }
        }

        "Image" -> A2uiImage(component, surface, resolver, scope)

        "Icon" -> {
            val name = resolver.string(component, "name", scope).orEmpty()
            Icon(
                imageVector = a2uiIcon(name),
                contentDescription = name,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }

        "Row" -> {
            val rowChildren = resolver.children(component, scope)
            Row(
                modifier = modifier.fillMaxWidth(),
                horizontalArrangement = rowArrangement(resolver.string(component, "justify", scope)),
                verticalAlignment = rowAlignment(resolver.string(component, "align", scope))
            ) {
                val expandChildren = rowChildren.count { c ->
                    val t = surface.components[c.id]?.type
                    t in setOf("Metric", "Stat", "Card", "Column", "List", "ProgressBar", "TextField", "Tabs")
                }
                rowChildren.forEach { child ->
                    val t = surface.components[child.id]?.type
                    val shouldWeight = expandChildren > 0 &&
                        t in setOf("Metric", "Stat", "Card", "Column", "List", "ProgressBar", "TextField", "Tabs")
                    A2uiNode(
                        surface = surface,
                        resolver = resolver,
                        id = child.id,
                        scope = child.scope,
                        depth = depth + 1,
                        childModifier = if (shouldWeight) Modifier.weight(1f) else Modifier
                    )
                }
            }
        }

        "Column" -> Column(
            modifier = if (modifier == Modifier) Modifier.fillMaxWidth() else modifier,
            verticalArrangement = columnArrangement(
                resolver.string(component, "justify", scope)
            ),
            horizontalAlignment = columnAlignment(resolver.string(component, "align", scope))
        ) {
            Children(component, surface, resolver, scope, depth)
        }

        "List" -> {
            val horizontal = resolver.string(component, "direction", scope) == "horizontal"
            if (horizontal) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Children(component, surface, resolver, scope, depth)
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                    horizontalAlignment = columnAlignment(resolver.string(component, "align", scope))
                ) {
                    Children(component, surface, resolver, scope, depth)
                }
            }
        }

        "Card" -> {
            val variant = resolver.string(component, "variant", scope)?.lowercase() ?: ""
            val isHighlight = resolver.boolean(component, "highlight", scope) == true ||
                variant in listOf("highlight", "highlighted", "primary", "accent", "success", "warning", "info")

            val borderColor = when {
                variant in listOf("primary", "accent", "highlight", "highlighted") || isHighlight ->
                    MaterialTheme.colorScheme.primary
                variant == "success" -> Color(0xFF10B981)
                variant == "warning" -> Color(0xFFF59E0B)
                variant == "error" -> MaterialTheme.colorScheme.error
                variant == "info" -> Color(0xFF3B82F6)
                else -> MaterialTheme.colorScheme.outline
            }

            val backgroundColor = when {
                variant in listOf("primary", "accent", "highlight", "highlighted") || isHighlight ->
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.20f)
                variant == "success" -> Color(0xFF10B981).copy(alpha = 0.12f)
                variant == "warning" -> Color(0xFFF59E0B).copy(alpha = 0.12f)
                variant == "error" -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.20f)
                variant == "info" -> Color(0xFF3B82F6).copy(alpha = 0.12f)
                variant in listOf("filled", "tonal") -> MaterialTheme.colorScheme.surfaceVariant
                else -> MaterialTheme.colorScheme.surface
            }

            Surface(
                modifier = if (modifier == Modifier) Modifier.fillMaxWidth() else modifier,
                shape = RoundedCornerShape(Radius.md),
                color = backgroundColor,
                border = BorderStroke(if (isHighlight) 1.5.dp else 1.dp, borderColor),
                tonalElevation = if (variant == "elevated") 2.dp else 0.dp
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Children(component, surface, resolver, scope, depth)
                }
            }
        }

        "Badge", "Chip", "Tag" -> {
            val text = resolver.string(component, "text", scope)
                ?: resolver.string(component, "label", scope)
                ?: ""
            if (text.isNotBlank()) {
                val variant = resolver.string(component, "variant", scope)?.lowercase() ?: "default"
                val icon = resolver.string(component, "icon", scope)
                A2uiBadge(text, variant, icon)
            }
        }

        "Divider" -> if (resolver.string(component, "axis", scope) == "vertical") {
            Box(
                Modifier
                    .width(1.dp)
                    .height(24.dp)
                    .background(MaterialTheme.colorScheme.outline)
            )
        } else {
            HorizontalDivider()
        }

        "Button" -> A2uiButton(component, surface, resolver, scope)

        "TextField" -> A2uiTextField(component, surface, resolver, scope)

        "CheckBox" -> A2uiCheckBox(component, surface, resolver, scope)

        "ChoicePicker" -> A2uiChoicePicker(component, surface, resolver, scope)

        "Slider" -> A2uiSlider(component, surface, resolver, scope)

        "Tabs" -> A2uiTabs(component, surface, resolver, scope, depth)

        "Modal" -> A2uiModal(component, surface, resolver, scope, depth)

        "Video", "AudioPlayer" -> A2uiMediaLink(component, surface, resolver, scope)

        // ---- Neuron extensions: files, documents, code -------------------
        "FileCard" -> A2uiFileCard(component, resolver, scope)

        "FileList" -> A2uiFileList(component, resolver, scope)

        "CodeCard" -> A2uiCodeCard(component, resolver, scope)

        "DocumentPreview" -> A2uiDocumentPreview(component, resolver, scope)

        "Collage", "PhotoCollage", "ImageGrid", "Carousel", "Gallery", "ImageSlider", "Masonry" -> {
            val defaultLayout = when (component.type) {
                "Carousel", "Gallery", "ImageSlider" -> com.neuron.ai.core.conversation.MediaLayout.CAROUSEL
                "Masonry" -> com.neuron.ai.core.conversation.MediaLayout.MASONRY
                "ImageGrid" -> com.neuron.ai.core.conversation.MediaLayout.GRID
                else -> com.neuron.ai.core.conversation.MediaLayout.COLLAGE
            }
            val parsed = remember(component) {
                com.neuron.ai.core.conversation.MediaGalleryParser.parse(
                    component.props.toString(),
                    defaultLayout = defaultLayout
                )
            }
            if (parsed != null) {
                com.neuron.ai.ui.chat.MediaGalleryCard(gallery = parsed)
            }
        }

        "HtmlApp", "WebWidget", "LivePreview" -> {
            val html = resolver.string(component, "html", scope)
                ?: resolver.string(component, "code", scope)
                ?: ""
            if (html.isNotBlank()) {
                val title = resolver.string(component, "title", scope) ?: "Interactive Preview"
                val heightVal = resolver.number(component, "height", scope)?.toFloat()?.coerceIn(140f, 520f) ?: 300f
                com.neuron.ai.ui.chat.HtmlAppPreviewCard(
                    html = html,
                    title = title,
                    height = heightVal.dp
                )
            }
        }

        "Metric", "Stat" -> {
            val label = resolver.string(component, "label", scope).orEmpty()
            val value = resolver.string(component, "value", scope).orEmpty()
            val delta = resolver.string(component, "delta", scope)
            val tone = resolver.string(component, "tone", scope)?.lowercase()
            val deltaColor = when (tone) {
                "positive", "success" -> Color(0xFF10B981)
                "warning" -> Color(0xFFF59E0B)
                "error" -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            }
            Surface(
                shape = RoundedCornerShape(Radius.md),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = if (modifier == Modifier) Modifier.fillMaxWidth() else modifier
            ) {
                Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (label.isNotBlank()) {
                        Text(
                            text = InlineMarkdown.toAnnotatedString(label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (value.isNotBlank()) {
                            Text(
                                text = InlineMarkdown.toAnnotatedString(value),
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        if (!delta.isNullOrBlank()) {
                            Text(
                                text = InlineMarkdown.toAnnotatedString(delta),
                                style = MaterialTheme.typography.labelMedium,
                                color = deltaColor
                            )
                        }
                    }
                }
            }
        }

        "ProgressBar" -> {
            val label = resolver.string(component, "label", scope)
            val detail = resolver.string(component, "detail", scope)
            val progress = (resolver.number(component, "value", scope)?.toFloat() ?: 0f).coerceIn(0f, 1f)
            Column(
                modifier = if (modifier == Modifier) Modifier.fillMaxWidth() else modifier,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!label.isNullOrBlank() || !detail.isNullOrBlank()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label.orEmpty(), style = MaterialTheme.typography.labelMedium)
                        Text(detail ?: "${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                )
            }
        }

        else -> Text(
            text = "Unsupported component: ${component.type}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun A2uiBadge(text: String, variant: String, icon: String?) {
    val (bgColor, textColor, borderColor) = when (variant) {
        "primary", "accent", "highlight" -> Triple(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        )
        "success" -> Triple(
            Color(0xFF10B981).copy(alpha = 0.15f),
            Color(0xFF059669),
            Color(0xFF10B981).copy(alpha = 0.4f)
        )
        "warning" -> Triple(
            Color(0xFFF59E0B).copy(alpha = 0.15f),
            Color(0xFFD97706),
            Color(0xFFF59E0B).copy(alpha = 0.4f)
        )
        "error" -> Triple(
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
        )
        "info" -> Triple(
            Color(0xFF3B82F6).copy(alpha = 0.15f),
            Color(0xFF2563EB),
            Color(0xFF3B82F6).copy(alpha = 0.4f)
        )
        else -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.outlineVariant
        )
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = a2uiIcon(icon),
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = InlineMarkdown.toAnnotatedString(text),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = textColor
            )
        }
    }
}

@Composable
private fun Children(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement,
    depth: Int
) {
    val children: List<A2uiChild> = resolver.children(component, scope)
    children.forEach { child ->
        A2uiNode(surface, resolver, child.id, child.scope, depth + 1)
    }
}

// ---------------------------------------------------------------------------
// Basic catalog widgets
// ---------------------------------------------------------------------------

@Composable
private fun A2uiImage(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val context = LocalContext.current
    val raw = resolver.string(component, "url", scope)
        ?: resolver.string(component, "src", scope)
        ?: resolver.string(component, "source", scope)
        ?: resolver.string(component, "uri", scope)
        ?: resolver.string(component, "imageUrl", scope)
        ?: resolver.string(component, "image_url", scope)
        ?: ""
    if (raw.isBlank()) return
    val model = remember(raw) {
        val trimmed = raw.trim()
        if (trimmed.startsWith("http") || trimmed.startsWith("content:") || trimmed.startsWith("file:")) {
            trimmed
        } else {
            FileRef.resolve(context, trimmed)?.uri?.toString() ?: trimmed
        }
    }
    val description = resolver.string(component, "description", scope)
    val variant = resolver.string(component, "variant", scope) ?: "mediumFeature"
    val opener = LocalImageOpener.current

    val height = when (variant) {
        "icon" -> 40.dp
        "avatar" -> 48.dp
        "smallFeature" -> 120.dp
        "largeFeature" -> 240.dp
        "header" -> 160.dp
        else -> 180.dp
    }
    val shape = when (variant) {
        "avatar" -> CircleShape
        "icon" -> RoundedCornerShape(Radius.sm)
        else -> RoundedCornerShape(Radius.md)
    }
    val scale = when (resolver.string(component, "fit", scope)) {
        "contain" -> ContentScale.Fit
        "cover" -> ContentScale.Crop
        else -> ContentScale.Crop
    }
    NeuronAsyncImage(
        model = model,
        contentDescription = description ?: "Image",
        contentScale = scale,
        modifier = Modifier
            .then(if (variant == "icon" || variant == "avatar") Modifier.size(height) else Modifier.fillMaxWidth())
            .then(if (variant == "icon" || variant == "avatar") Modifier else Modifier.height(height))
            .clip(shape),
        onClick = { opener(FullScreenImage(model, description)) }
    )
}

@Composable
private fun A2uiButton(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val childId = resolver.string(component, "child", scope) ?: return
    val child = surface.components[childId]
    val label = child?.let { resolver.string(it, "text", scope) }.orEmpty()
    val action = LocalA2uiAction.current
    val modal = LocalModalTrigger.current
    val variant = resolver.string(component, "variant", scope) ?: "default"
    val event = (component.props["action"] as? JsonObject)?.get("event") as? JsonObject

    val onClick: () -> Unit = {
        actionMessage(event, resolver, scope)?.let(action)
        modal?.invoke()
    }

    val content: @Composable () -> Unit = {
        if (label.isNotBlank()) {
            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
        } else {
            A2uiNode(surface, resolver, childId, scope, depth = 1)
        }
    }

    when (variant) {
        "borderless" -> TextButton(onClick = onClick) { content() }
        "primary" -> Button(onClick = onClick) { content() }
        else -> OutlinedButton(onClick = onClick) { content() }
    }
}

@Composable
private fun A2uiTextField(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val label = resolver.string(component, "label", scope).orEmpty()
    val placeholder = resolver.string(component, "placeholder", scope)
    val variant = resolver.string(component, "variant", scope) ?: "shortText"
    val bindingPath = (component.props["value"] as? JsonObject)?.string("@path")
    val bound = resolver.string(component, "value", scope).orEmpty()
    var local by remember(bound) { mutableStateOf(bound) }
    val write = LocalA2uiWrite.current

    OutlinedTextField(
        value = local,
        onValueChange = { updated ->
            local = updated
            bindingPath?.let { path ->
                write(surface.id, path, JsonPrimitive(updated))
            }
        },
        modifier = Modifier.fillMaxWidth(),
        label = if (label.isBlank()) null else ({ Text(label) }),
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = variant != "longText",
        minLines = if (variant == "longText") 3 else 1,
        visualTransformation = if (variant == "obscured") {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = if (variant == "number") KeyboardType.Number else KeyboardType.Text
        )
    )
}

@Composable
private fun A2uiCheckBox(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val label = resolver.string(component, "label", scope).orEmpty()
    val checked = resolver.boolean(component, "value", scope) ?: false
    val bindingPath = (component.props["value"] as? JsonObject)?.string("@path")
    val write = LocalA2uiWrite.current

    Row(
        Modifier
            .fillMaxWidth()
            .clickable {
                bindingPath?.let { write(surface.id, it, JsonPrimitive(!checked)) }
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { next ->
                bindingPath?.let { write(surface.id, it, JsonPrimitive(next)) }
            }
        )
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun A2uiChoicePicker(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val label = resolver.string(component, "label", scope).orEmpty()
    val multiple = resolver.string(component, "variant", scope) == "multipleSelection"
    val selected = resolver.strings(component, "value", scope).toMutableSet()
    val bindingPath = (component.props["value"] as? JsonObject)?.string("@path")
    val write = LocalA2uiWrite.current
    val options = (component.props["options"] as? JsonArray)
        ?.mapNotNull { it as? JsonObject }
        .orEmpty()

    Column(Modifier.fillMaxWidth()) {
        if (label.isNotBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(Spacing.xs))
        }
        options.forEach { option ->
            val value = option.string("value") ?: return@forEach
            val optionLabel = A2uiValue.asString(
                A2uiValue.resolve(option["label"], scope, surface.dataModel)
            ) ?: value
            val isSelected = value in selected
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (multiple) {
                            if (isSelected) selected.remove(value) else selected.add(value)
                        } else {
                            selected.clear()
                            selected.add(value)
                        }
                        bindingPath?.let { path ->
                            write(
                                surface.id,
                                path,
                                JsonArray(selected.map { JsonPrimitive(it) })
                            )
                        }
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = isSelected, onCheckedChange = null)
                Text(optionLabel, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun A2uiSlider(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val min = resolver.number(component, "min", scope) ?: 0.0
    val max = resolver.number(component, "max", scope) ?: 100.0
    val bound = resolver.number(component, "value", scope) ?: min
    val label = resolver.string(component, "label", scope)
    val bindingPath = (component.props["value"] as? JsonObject)?.string("@path")
    val write = LocalA2uiWrite.current
    var local by remember(bound) { mutableStateOf(bound.toFloat()) }

    Column(Modifier.fillMaxWidth()) {
        label?.let {
            Text(it, style = MaterialTheme.typography.labelMedium)
        }
        if (max <= min) return@Column
        Slider(
            value = local.coerceIn(min.toFloat(), max.toFloat()),
            onValueChange = { local = it },
            valueRange = min.toFloat()..max.toFloat(),
            onValueChangeFinished = {
                bindingPath?.let { path ->
                    write(surface.id, path, JsonPrimitive(local.toDouble()))
                }
            }
        )
    }
}

@Composable
private fun A2uiTabs(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement,
    depth: Int
) {
    val tabs = (component.props["tabs"] as? JsonArray)
        ?.mapNotNull { it as? JsonObject }
        .orEmpty()
    if (tabs.isEmpty()) return
    var selected by remember { mutableIntStateOf(0) }
    val index = selected.coerceIn(0, tabs.lastIndex)

    Column(Modifier.fillMaxWidth()) {
        TabRow(selectedTabIndex = index) {
            tabs.forEachIndexed { tabIndex, tab ->
                val title = A2uiValue.asString(
                    A2uiValue.resolve(tab["title"], scope, surface.dataModel)
                ).orEmpty()
                Tab(
                    selected = tabIndex == index,
                    onClick = { selected = tabIndex },
                    text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        tabs.getOrNull(index)?.let { tab -> tab.string("child") }?.let { childId ->
            A2uiNode(surface, resolver, childId, scope, depth + 1)
        }
    }
}

@Composable
private fun A2uiModal(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement,
    depth: Int
) {
    var open by remember { mutableStateOf(false) }
    val trigger = component.props.string("trigger")
    val content = component.props.string("content")

    if (trigger != null) {
        CompositionLocalProvider(LocalModalTrigger provides { open = true }) {
            A2uiNode(surface, resolver, trigger, scope, depth + 1)
        }
    }
    if (!open || content == null) return

    Dialog(
        onDismissRequest = { open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg)
                .heightIn(max = 560.dp)
        ) {
            Column(Modifier.padding(Spacing.md)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = { open = false }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close")
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    A2uiNode(surface, resolver, content, scope, depth + 1)
                }
            }
        }
    }
}

@Composable
private fun A2uiMediaLink(
    component: A2uiComponent,
    surface: A2uiSurface,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val context = LocalContext.current
    val url = resolver.string(component, "url", scope).orEmpty()
    val description = resolver.string(component, "description", scope)
        ?: if (component.type == "Video") "Video" else "Audio"

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.md))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            }
            .padding(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.PlayArrow, contentDescription = null)
        Spacer(Modifier.width(Spacing.sm))
        Text(description, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

// ---------------------------------------------------------------------------
// Neuron extensions: files and documents
// ---------------------------------------------------------------------------

@Composable
private fun A2uiFileCard(
    component: A2uiComponent,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val context = LocalContext.current
    val scopeCoroutine = rememberCoroutineScope()
    val opener = LocalFileOpener.current
    val path = resolver.string(component, "path", scope).orEmpty()
    if (path.isBlank()) return
    val name = resolver.string(component, "name", scope)?.takeIf { it.isNotBlank() }
        ?: path.substringAfterLast('/')
    val resolveState by produceState(initialValue = false to (null as FileRef?), path, name) {
        val r = FileRef.resolveAsync(context, path, name)
        if (r != null) {
            com.neuron.ai.ui.files.toShareableUri(context, r)
        }
        value = true to r
    }
    val resolvedDone = resolveState.first
    val ref = resolveState.second
    val ext = (ref?.extension?.takeIf { it.isNotBlank() } ?: name.substringAfterLast('.', "")).uppercase()
    val detail = resolver.string(component, "detail", scope)
    val status = resolver.string(component, "status", scope)
    val subtitle = detail?.takeIf { it.isNotBlank() }
        ?: listOfNotNull(
            ext.ifBlank { null },
            ref?.sizeLabel,
            if (resolvedDone && ref == null && !path.startsWith("http")) "Not found on device" else null
        ).joinToString(" · ")
    val tint = fileTint(ext.lowercase())

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                scopeCoroutine.launch {
                    val activeRef = ref ?: FileRef.resolveAsync(context, path, name)
                    if (activeRef != null) {
                        opener(OpenFileRequest(activeRef.file?.absolutePath ?: path, name))
                    } else if (path.startsWith("http://") || path.startsWith("https://")) {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(path))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    } else {
                        Toast.makeText(context, "This file was not found", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, tint.copy(alpha = 0.28f)),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = ext.ifBlank { "FILE" }.take(4),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            ),
                            color = tint,
                            maxLines = 1
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!status.isNullOrBlank()) {
                            StatusChip(status, tint)
                        }
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        scopeCoroutine.launch {
                            val activeRef = ref ?: FileRef.resolveAsync(context, path, name)
                            if (activeRef != null) {
                                opener(OpenFileRequest(activeRef.file?.absolutePath ?: path, name))
                            } else if (path.startsWith("http://") || path.startsWith("https://")) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(path))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            } else {
                                Toast.makeText(context, "This file was not found", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).height(36.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (ref?.isHtml == true) "Preview" else "Open",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1
                    )
                }
                androidx.compose.material3.OutlinedButton(
                    onClick = {
                        scopeCoroutine.launch {
                            val resolved = ref ?: FileRef.resolveAsync(context, path, name)
                            if (resolved != null) {
                                downloadToDownloads(context, resolved)
                            } else if (path.startsWith("http://") || path.startsWith("https://")) {
                                downloadUrl(context, path, name)
                            } else {
                                Toast.makeText(context, "File unavailable to download", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(36.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = "Save $name", modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Save", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun A2uiFileList(
    component: A2uiComponent,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val context = LocalContext.current
    val opener = LocalFileOpener.current
    val title = resolver.string(component, "title", scope)
    val files = (component.props["files"] as? JsonArray)
        ?.mapNotNull { it as? JsonObject }
        .orEmpty()
    if (files.isEmpty()) return

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            title?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = 6.dp)
                )
            }
            val listScope = rememberCoroutineScope()
            files.forEachIndexed { idx, file ->
                val path = file.string("path") ?: return@forEachIndexed
                val name = file.string("name")?.takeIf { it.isNotBlank() }
                    ?: path.substringAfterLast('/')
                val ref by produceState<FileRef?>(initialValue = null, path, name) {
                    val r = FileRef.resolveAsync(context, path, name)
                    if (r != null) {
                        com.neuron.ai.ui.files.toShareableUri(context, r)
                    }
                    value = r
                }
                val ext = (ref?.extension?.takeIf { it.isNotBlank() } ?: name.substringAfterLast('.', "")).uppercase()
                val tint = fileTint(ext.lowercase())
                val detail = file.string("detail")
                    ?: listOfNotNull(
                        ext.ifBlank { null },
                        ref?.sizeLabel
                    ).joinToString(" · ")
                if (idx > 0) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                        modifier = Modifier.padding(horizontal = Spacing.md)
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            listScope.launch {
                                val resolved = ref ?: FileRef.resolveAsync(context, path, name)
                                if (resolved != null) {
                                    opener(OpenFileRequest(resolved.file?.absolutePath ?: path, name))
                                } else if (path.startsWith("http://") || path.startsWith("https://")) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(path))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                } else {
                                    Toast.makeText(context, "File not found: $name", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        .padding(horizontal = Spacing.md, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = tint.copy(alpha = 0.14f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = ext.ifBlank { "FILE" }.take(4),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                color = tint
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            listScope.launch {
                                val resolved = ref ?: FileRef.resolveAsync(context, path, name)
                                if (resolved != null) {
                                    downloadToDownloads(context, resolved)
                                } else if (path.startsWith("http://") || path.startsWith("https://")) {
                                    downloadUrl(context, path, name)
                                } else {
                                    Toast.makeText(context, "File unavailable to download", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Outlined.Download,
                            contentDescription = "Download $name",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun A2uiCodeCard(
    component: A2uiComponent,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val context = LocalContext.current
    val opener = LocalFileOpener.current
    val clipboard = LocalClipboardManager.current
    val dark = LocalAppDarkMode.current
    val path = resolver.string(component, "path", scope)?.takeIf { it.isNotBlank() }
    val inline = resolver.string(component, "code", scope)
    val ref by produceState<FileRef?>(initialValue = null, path) {
        value = path?.let { FileRef.resolveAsync(context, it) }
    }
    val language = resolver.string(component, "language", scope)
        ?.takeIf { it.isNotBlank() }
        ?: ref?.language
    val title = resolver.string(component, "title", scope)
        ?: ref?.name
        ?: language?.let { "Code ($it)" }
        ?: "Code"

    val code = produceState<String?>(initialValue = inline, inline, path) {
        if (inline != null) {
            value = inline
        } else if (path != null) {
            value = withContext(Dispatchers.IO) {
                FileRef.resolve(context, path)?.readText(context, limitChars = 40_000)
            }
        }
    }.value

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.md),
        color = if (dark) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.md, end = Spacing.xs, top = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = language?.let { "$title · $it" } ?: title,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (code != null) {
                    IconButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                        Icon(
                            Icons.Outlined.ContentCopy,
                            contentDescription = "Copy code",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (path != null) {
                    IconButton(onClick = { opener(OpenFileRequest(path, ref?.name)) }) {
                        Icon(
                            Icons.Outlined.OpenInNew,
                            contentDescription = "Open file",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (code == null) {
                Text(
                    text = "Loading…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(Spacing.md)
                )
            } else {
                val highlighted = remember(code, language, dark) {
                    SyntaxHighlighter.highlight(code, language, dark)
                }
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodySmall
                        .copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(Spacing.md)
                )
            }
        }
    }
}

@Composable
private fun A2uiDocumentPreview(
    component: A2uiComponent,
    resolver: A2uiResolver,
    scope: JsonElement
) {
    val context = LocalContext.current
    val opener = LocalFileOpener.current
    val path = resolver.string(component, "path", scope).orEmpty()
    val ref by produceState<FileRef?>(initialValue = null, path) {
        value = if (path.isBlank()) null else FileRef.resolveAsync(context, path)
    }
    val title = resolver.string(component, "title", scope)
        ?: ref?.name
        ?: "Document"
    val body = resolver.string(component, "text", scope)
    val footer = resolver.string(component, "footer", scope)
    val badge = ref?.extension?.uppercase()?.ifBlank { null }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = ref != null) {
                ref?.let { opener(OpenFileRequest(path, it.name)) }
            },
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(Modifier.padding(Spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(Spacing.xs))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (badge != null) {
                    Surface(
                        shape = RoundedCornerShape(Radius.sm),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.sm))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            Spacer(Modifier.height(Spacing.sm))
            if (!body.isNullOrBlank()) {
                MarkdownText(markdown = body)
            }
            footer?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(Spacing.sm))
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FileTile(extension: String, small: Boolean = false) {
    val tint = fileTint(extension)
    Box(
        Modifier
            .size(if (small) 32.dp else 44.dp)
            .clip(RoundedCornerShape(Radius.sm))
            .background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = fileIcon(extension),
            contentDescription = extension,
            tint = tint,
            modifier = Modifier.size(if (small) 18.dp else 24.dp)
        )
    }
}

@Composable
private fun StatusChip(label: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(Radius.sm),
        color = tint.copy(alpha = 0.14f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = tint,
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

private fun actionMessage(
    event: JsonObject?,
    resolver: A2uiResolver,
    scope: JsonElement
): A2uiActionRequest? {
    event ?: return null
    val name = event.string("name") ?: return null
    val userMessage = A2uiValue.asString(resolver.resolve(scope, event["userMessage"]))
    val contextObject = event["context"] as? JsonObject
    val resolved = contextObject?.let { context ->
        JsonObject(
            context.mapValues { (_, value) -> resolver.resolve(scope, value) ?: JsonNull }
        )
    }
    return A2uiActionRequest(
        name = name,
        context = resolved?.toString() ?: "{}",
        userMessage = userMessage
    )
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun a2uiIcon(name: String): ImageVector = when (name) {
    "add" -> Icons.Outlined.Add
    "arrowBack" -> Icons.AutoMirrored.Outlined.ArrowBack
    "arrowForward" -> Icons.AutoMirrored.Outlined.ArrowForward
    "attachFile" -> Icons.Outlined.AttachFile
    "calendarToday" -> Icons.Outlined.CalendarToday
    "check" -> Icons.Outlined.Check
    "close" -> Icons.Outlined.Close
    "delete" -> Icons.Outlined.Delete
    "download" -> Icons.Outlined.Download
    "edit" -> Icons.Outlined.Edit
    "folder" -> Icons.Outlined.Folder
    "lock" -> Icons.Outlined.Lock
    "mail" -> Icons.Outlined.MailOutline
    "menu" -> Icons.Outlined.Menu
    "moreHoriz" -> Icons.Outlined.MoreHoriz
    "moreVert" -> Icons.Outlined.MoreVert
    "person" -> Icons.Outlined.Person
    "play" -> Icons.Outlined.PlayArrow
    "refresh" -> Icons.Outlined.Refresh
    "search" -> Icons.Outlined.Search
    "send" -> Icons.AutoMirrored.Outlined.Send
    "settings" -> Icons.Outlined.Settings
    "share" -> Icons.Outlined.Share
    "shoppingCart" -> Icons.Outlined.ShoppingCart
    "star" -> Icons.Outlined.Star
    "upload" -> Icons.Outlined.Upload
    "warning" -> Icons.Outlined.WarningAmber
    "error" -> Icons.Outlined.ErrorOutline
    "info" -> Icons.Outlined.Info
    else -> Icons.Outlined.Info
}

private fun fileIcon(extension: String): ImageVector = when (extension.lowercase()) {
    "png", "jpg", "jpeg", "webp", "gif", "svg", "bmp", "heic" -> Icons.Outlined.Image
    "pdf", "doc", "docx", "txt", "md", "rtf" -> Icons.Outlined.Description
    "zip", "tar", "gz", "rar", "7z" -> Icons.Outlined.Folder
    "kt", "kts", "java", "py", "js", "ts", "json", "xml", "html", "css", "sh" ->
        Icons.Outlined.Code
    else -> Icons.Outlined.Description
}

private fun fileTint(extension: String): Color = when (extension.lowercase()) {
    "pdf" -> Color(0xFFDC2626)
    "doc", "docx", "txt", "md", "rtf" -> Color(0xFF2563EB)
    "xls", "xlsx", "csv" -> Color(0xFF15803D)
    "ppt", "pptx" -> Color(0xFFEA580C)
    "png", "jpg", "jpeg", "webp", "gif", "svg", "bmp", "heic" -> Color(0xFF7C3AED)
    "kt", "kts", "java", "py", "js", "ts", "json", "xml", "html", "css", "sh" ->
        Color(0xFF0F766E)
    "zip", "tar", "gz", "rar", "7z" -> Color(0xFFB45309)
    else -> Color(0xFF64748B)
}

private fun rowArrangement(justify: String?): Arrangement.Horizontal = when (justify) {
    "center" -> Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally)
    "end" -> Arrangement.spacedBy(Spacing.sm, Alignment.End)
    "spaceBetween" -> Arrangement.SpaceBetween
    "spaceAround" -> Arrangement.SpaceAround
    "spaceEvenly" -> Arrangement.SpaceEvenly
    else -> Arrangement.spacedBy(Spacing.sm, Alignment.Start)
}

private fun rowAlignment(align: String?): Alignment.Vertical = when (align) {
    "start" -> Alignment.Top
    "center" -> Alignment.CenterVertically
    "end" -> Alignment.Bottom
    else -> Alignment.CenterVertically
}

private fun columnArrangement(justify: String?): Arrangement.Vertical = when (justify) {
    "center" -> Arrangement.spacedBy(Spacing.xs, Alignment.CenterVertically)
    "end" -> Arrangement.spacedBy(Spacing.xs, Alignment.Bottom)
    "spaceBetween" -> Arrangement.SpaceBetween
    "spaceAround" -> Arrangement.SpaceAround
    "spaceEvenly" -> Arrangement.SpaceEvenly
    else -> Arrangement.spacedBy(Spacing.xs)
}

private fun columnAlignment(align: String?): Alignment.Horizontal = when (align) {
    "center" -> Alignment.CenterHorizontally
    "end" -> Alignment.End
    else -> Alignment.Start
}

private val SAFE_DOWNLOAD_NAME_REGEX = Regex("[^A-Za-z0-9._-]")

/** Downloads an https card target with DownloadManager (survives the app). */
private fun downloadUrl(context: Context, url: String, name: String) {
    val safeName = name.substringAfterLast('/').replace(SAFE_DOWNLOAD_NAME_REGEX, "_")
        .ifBlank { "download" }
    val parsed = runCatching { Uri.parse(url) }.getOrNull()
    val scheme = parsed?.scheme?.lowercase()
    if (parsed == null || (scheme != "http" && scheme != "https")) {
        Toast.makeText(context, "Invalid download URL", Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        val request = DownloadManager.Request(parsed)
            .setTitle(safeName)
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: error("DownloadManager unavailable")
        manager.enqueue(request)
        Toast.makeText(context, "Downloading $safeName", Toast.LENGTH_SHORT).show()
    }.onFailure {
        Toast.makeText(context, "Could not download $safeName", Toast.LENGTH_SHORT).show()
    }
}
