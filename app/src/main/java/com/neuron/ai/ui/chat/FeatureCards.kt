package com.neuron.ai.ui.chat

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.neuron.ai.core.agent.SwarmProgressPayload
import com.neuron.ai.core.conversation.PresentedFileEntry
import com.neuron.ai.core.conversation.PresentedPayload
import com.neuron.ai.core.doc.GeneratedDocumentInfo
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.core.study.FlashcardDeckPayload
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import java.io.File
import java.util.Locale

@Composable
fun TeamSwarmProgressCard(
    payload: SwarmProgressPayload,
    modifier: Modifier = Modifier
) {
    var expandedWorkerId by remember(payload.teamId) { mutableStateOf<String?>(null) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Groups,
                    contentDescription = null,
                    tint = Color(0xFF6366F1),
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = payload.objective.ifBlank { "Agent Team" },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                val doneCount = payload.workers.count { it.status == "done" }
                Text(
                    text = "$doneCount/${payload.workers.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            payload.workers.forEach { w ->
                val isExpanded = expandedWorkerId == w.workerId
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radius.md))
                        .clickable {
                            expandedWorkerId = if (isExpanded) null else w.workerId
                        },
                    shape = RoundedCornerShape(Radius.md),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when (w.status) {
                                "done" -> Icon(
                                    imageVector = Icons.Outlined.CheckCircle,
                                    contentDescription = "Done",
                                    tint = Color(0xFF10B981),
                                    modifier = Modifier.size(16.dp)
                                )
                                "failed" -> Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = "Failed",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                                else -> CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                            Text(
                                text = w.role,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.weight(1f)
                            )
                            if (w.elapsedMs > 0L) {
                                Text(
                                    text = String.format(Locale.US, "%.1fs", w.elapsedMs / 1000.0),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        AnimatedVisibility(visible = isExpanded && (w.summary.isNotBlank() || w.instruction.isNotBlank())) {
                            Text(
                                text = w.summary.ifBlank { w.instruction },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GeneratedDocumentCard(
    doc: GeneratedDocumentInfo,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opener = com.neuron.ai.ui.files.LocalFileOpener.current
    val badgeColor = when (doc.format.uppercase()) {
        "PDF" -> Color(0xFFEF4444)
        "DOCX" -> Color(0xFF2563EB)
        "XLSX" -> Color(0xFF10B981)
        else -> Color(0xFF8B5CF6)
    }

    var prewarmedRef by remember(doc.filePath, doc.fileName) { mutableStateOf<com.neuron.ai.ui.files.FileRef?>(null) }

    suspend fun resolveRefAsync(): com.neuron.ai.ui.files.FileRef? =
        prewarmedRef ?: (com.neuron.ai.ui.files.FileRef.resolveAsync(context, doc.filePath, doc.fileName)
            ?: com.neuron.ai.ui.files.FileRef.resolveAsync(context, doc.fileName, doc.fileName))
            ?.also { prewarmedRef = it }

    LaunchedEffect(doc.filePath, doc.fileName) {
        val resolved = resolveRefAsync()
        if (resolved != null) {
            com.neuron.ai.ui.files.toShareableUri(context, resolved)
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.28f))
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
                    color = badgeColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.28f)),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = doc.format.uppercase().take(4),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            ),
                            color = badgeColor,
                            maxLines = 1
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = doc.fileName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(
                            doc.format.uppercase(),
                            formatBytes(doc.sizeBytes),
                            doc.summary.takeIf { it.isNotBlank() }
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = {
                        scope.launch {
                            val ref = resolveRefAsync()
                            if (ref == null) {
                                Toast.makeText(context, "File not found: ${doc.fileName}", Toast.LENGTH_SHORT).show()
                            } else {
                                com.neuron.ai.ui.files.shareFile(context, ref, doc.title)
                            }
                        }
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Outlined.Share,
                        contentDescription = "Share ${doc.fileName}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            val ref = resolveRefAsync()
                            when {
                                ref != null && (ref.isHtml || ref.isTextual || ref.isImage || ref.is3dModel || ref.isVideo) -> {
                                    opener(com.neuron.ai.ui.files.OpenFileRequest(ref.file?.absolutePath ?: ref.uri.toString(), doc.fileName))
                                }
                                ref != null -> com.neuron.ai.ui.files.openExternally(context, ref)
                                doc.filePath.startsWith("http://") || doc.filePath.startsWith("https://") -> {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(doc.filePath))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                                else -> Toast.makeText(context, "File not found: ${doc.fileName}", Toast.LENGTH_SHORT).show()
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
                        if (doc.format.equals("html", ignoreCase = true) || doc.format.equals("htm", ignoreCase = true)) "Preview" else "Open",
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val ref = resolveRefAsync()
                            if (ref == null) {
                                Toast.makeText(context, "File not found: ${doc.fileName}", Toast.LENGTH_SHORT).show()
                            } else {
                                com.neuron.ai.ui.files.downloadToDownloads(context, ref)
                            }
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).height(36.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save", maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun FlashcardDeckCard(
    payload: FlashcardDeckPayload,
    onOpenStudyDecks: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var index by remember(payload) { mutableIntStateOf(0) }
    var flipped by remember(payload, index) { mutableStateOf(false) }
    var showHint by remember(payload, index) { mutableStateOf(false) }

    val cards = payload.cards
    if (cards.isEmpty()) return
    val current = cards[index.coerceIn(0, cards.lastIndex)]
    val rotation by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = tween(280),
        label = "cardFlip"
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.School,
                    contentDescription = null,
                    tint = Color(0xFF8B5CF6),
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = payload.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (payload.topic.isNotBlank()) {
                        Text(
                            text = payload.topic,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                TextButton(onClick = onOpenStudyDecks) {
                    Text("Study All", style = MaterialTheme.typography.labelMedium)
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 128.dp)
                    .graphicsLayer {
                        rotationY = rotation
                        cameraDistance = 12f * density
                    }
                    .clip(RoundedCornerShape(Radius.md))
                    .clickable { flipped = !flipped },
                shape = RoundedCornerShape(Radius.md),
                color = if (rotation > 90f) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.md)
                        .graphicsLayer {
                            if (rotation > 90f) rotationY = 180f
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (rotation > 90f) "ANSWER" else "QUESTION · TAP TO FLIP",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = if (rotation > 90f) current.back else current.front,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            textAlign = TextAlign.Center
                        )
                        if (rotation <= 90f && !current.hint.isNullOrBlank()) {
                            if (showHint) {
                                Text(
                                    text = "Hint: ${current.hint}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            } else {
                                TextButton(onClick = { showHint = true }) {
                                    Text("Show hint", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = { if (index > 0) index-- },
                    enabled = index > 0
                ) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous card")
                }
                Text(
                    text = "${index + 1} / ${cards.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                IconButton(
                    onClick = { if (index < cards.lastIndex) index++ },
                    enabled = index < cards.lastIndex
                ) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next card")
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "Ready"
    bytes < 1024 -> "${bytes} B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

@Composable
fun PresentedPayloadCard(
    payload: PresentedPayload,
    replySpacing: ReplySpacingProfile = ReplySpacingProfile(),
    comparisonImages: Map<String, String> = emptyMap(),
    missingImages: Set<String> = emptySet(),
    onImagesNeeded: (List<String>) -> Unit = {},
    onOpenStudyDecks: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    when (payload) {
        is PresentedPayload.SingleFile -> {
            val f = payload.file
            val format = f.format.ifBlank { f.name.substringAfterLast('.', "FILE").uppercase() }
            val docInfo = GeneratedDocumentInfo(
                fileName = f.name,
                filePath = f.path,
                format = format,
                mimeType = f.mimeType,
                title = payload.title ?: f.name,
                sizeBytes = f.sizeBytes,
                summary = f.summary.ifBlank { f.detail }
            )
            GeneratedDocumentCard(doc = docInfo, modifier = modifier)
        }

        is PresentedPayload.FileBundle -> {
            PresentedFileBundleCard(
                title = payload.title,
                files = payload.files,
                modifier = modifier
            )
        }

        is PresentedPayload.RichCards -> {
            RichRecommendationSection(
                recommendations = listOf(payload.content),
                responseSpacing = replySpacing.paragraph,
                imageUrls = comparisonImages,
                missingQueries = missingImages,
                onImagesNeeded = onImagesNeeded,
                modifier = modifier
            )
        }

        is PresentedPayload.Gallery -> {
            MediaGallerySection(
                galleries = listOf(payload.gallery),
                modifier = modifier
            )
        }

        is PresentedPayload.Comparison -> {
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm * replySpacing.gap.blockGapScale)
            ) {
                payload.blocks.forEach { block ->
                    ComparisonBlockWidget(
                        block = block,
                        imageUrls = comparisonImages,
                        missingQueries = missingImages,
                        onImagesNeeded = onImagesNeeded
                    )
                }
            }
        }

        is PresentedPayload.HtmlApp -> {
            HtmlAppPreviewCard(
                title = payload.title,
                html = payload.html,
                modifier = modifier
            )
        }

        is PresentedPayload.Flashcards -> {
            FlashcardDeckCard(
                payload = payload.deck,
                onOpenStudyDecks = onOpenStudyDecks,
                modifier = modifier
            )
        }

        is PresentedPayload.Studio3DAsset -> {
            Generated3DAssetCard(
                asset = payload.asset,
                modifier = modifier
            )
        }
    }
}

@Composable
private fun PresentedFileBundleCard(
    title: String,
    files: List<PresentedFileEntry>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opener = com.neuron.ai.ui.files.LocalFileOpener.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(Modifier.padding(vertical = Spacing.xs)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
            )
            files.forEachIndexed { idx, file ->
                if (idx > 0) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(horizontal = Spacing.md)
                    )
                }
                val ext = file.format.ifBlank { file.name.substringAfterLast('.', "FILE").uppercase() }
                val prewarmedRef by produceState<com.neuron.ai.ui.files.FileRef?>(initialValue = null, file.path, file.name) {
                    val resolved = com.neuron.ai.ui.files.FileRef.resolveAsync(context, file.path, file.name)
                    if (resolved != null) {
                        com.neuron.ai.ui.files.toShareableUri(context, resolved)
                    }
                    value = resolved
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                val ref = prewarmedRef ?: com.neuron.ai.ui.files.FileRef.resolveAsync(context, file.path, file.name)
                                when {
                                    ref != null && (ref.isHtml || ref.isTextual || ref.isImage || ref.is3dModel || ref.isVideo) -> {
                                        opener(com.neuron.ai.ui.files.OpenFileRequest(ref.file?.absolutePath ?: ref.uri.toString(), file.name))
                                    }
                                    ref != null -> com.neuron.ai.ui.files.openExternally(context, ref)
                                    file.path.startsWith("http://") || file.path.startsWith("https://") -> {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(file.path))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    }
                                    else -> Toast.makeText(context, "File not found: ${file.name}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        .padding(horizontal = Spacing.md, vertical = 8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = ext.take(4),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = file.name,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaLine = listOfNotNull(
                            ext.takeIf { it.isNotBlank() },
                            file.sizeBytes.takeIf { it > 0L }?.let(::formatBytes),
                            file.detail.takeIf { it.isNotBlank() && it != ext }
                        ).joinToString(" · ")
                        if (metaLine.isNotBlank()) {
                            Text(
                                text = metaLine,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                val ref = prewarmedRef ?: com.neuron.ai.ui.files.FileRef.resolveAsync(context, file.path, file.name)
                                if (ref != null) {
                                    com.neuron.ai.ui.files.downloadToDownloads(context, ref)
                                } else {
                                    Toast.makeText(context, "File not found: ${file.name}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Outlined.Download,
                            contentDescription = "Save ${file.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
