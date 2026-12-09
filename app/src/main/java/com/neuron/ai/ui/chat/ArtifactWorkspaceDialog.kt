package com.neuron.ai.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing

/**
 * Global lightweight version tracker for HTML/widget artifacts (#3) during the active session.
 */
object ArtifactVersionRegistry {
    data class VersionEntry(
        val version: Int,
        val title: String,
        val code: String,
        val timestampMs: Long = System.currentTimeMillis()
    )

    private val versionsByKey = linkedMapOf<String, MutableList<VersionEntry>>()

    fun record(title: String, code: String): List<VersionEntry> {
        val key = title.lowercase().trim().ifBlank { "artifact" }
        val list = versionsByKey.getOrPut(key) { mutableListOf() }
        if (list.lastOrNull()?.code != code) {
            list += VersionEntry(version = list.size + 1, title = title, code = code)
            if (list.size > 12) list.removeAt(0)
        }
        return list.toList()
    }
}

/**
 * Interactive Artifacts Split Workspace (#3): full-screen Replit/Claude Artifacts
 * surface with Preview | Console | Code | Versions tabs and one-tap "Ask AI to Tweak".
 */
@Composable
fun ArtifactWorkspaceDialog(
    title: String,
    html: String,
    rawSource: String,
    consoleLogs: List<String>,
    onClearConsole: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onAskAiTweak: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val versions = remember(title, rawSource) { ArtifactVersionRegistry.record(title, html) }
    var selectedVersion by remember(versions) { mutableStateOf(versions.lastOrNull()) }
    var activeTab by remember { mutableStateOf("preview") }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var immersivePreview by remember { mutableStateOf(false) }

    val displayedHtml = selectedVersion?.code ?: html

    Dialog(
        onDismissRequest = {
            if (immersivePreview) immersivePreview = false else onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier
                .fillMaxSize()
                .then(if (immersivePreview) Modifier else Modifier.systemBarsPadding())
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    if (!immersivePreview) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.md, vertical = 8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = title.ifBlank { "Artifact Workspace" },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val verLabel = selectedVersion?.let { "v${it.version}" } ?: "v1"
                                val errCount = consoleLogs.count { it.startsWith("[ERROR]") }
                                Text(
                                    text = if (errCount > 0) "$verLabel · $errCount console error(s)" else "$verLabel · Ready",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (errCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (activeTab == "preview") {
                                    IconButton(onClick = { immersivePreview = true }) {
                                        Icon(Icons.Outlined.Fullscreen, contentDescription = "Full screen preview")
                                    }
                                }
                                IconButton(onClick = { reloadNonce++ }) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = "Reload preview")
                                }
                                IconButton(onClick = onDismiss) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Close workspace")
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = Spacing.md, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = activeTab == "preview",
                                onClick = { activeTab = "preview" },
                                leadingIcon = { Icon(Icons.Outlined.Visibility, null, Modifier.size(16.dp)) },
                                label = { Text("Preview") }
                            )
                            FilterChip(
                                selected = activeTab == "console",
                                onClick = { activeTab = "console" },
                                leadingIcon = { Icon(Icons.Outlined.Terminal, null, Modifier.size(16.dp)) },
                                label = { Text("Console (${consoleLogs.size})") }
                            )
                            FilterChip(
                                selected = activeTab == "code",
                                onClick = { activeTab = "code" },
                                leadingIcon = { Icon(Icons.Outlined.Code, null, Modifier.size(16.dp)) },
                                label = { Text("Code") }
                            )
                            FilterChip(
                                selected = activeTab == "versions",
                                onClick = { activeTab = "versions" },
                                leadingIcon = { Icon(Icons.Outlined.History, null, Modifier.size(16.dp)) },
                                label = { Text("Versions (${versions.size})") }
                            )
                        }

                        HorizontalDivider()
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (activeTab) {
                            "preview" -> SandboxedWebView(
                                html = wrapHtmlDocumentIfFragment(displayedHtml),
                                reloadNonce = reloadNonce,
                                onConsoleLog = { _ -> },
                                modifier = Modifier.fillMaxSize()
                            )

                        "console" -> Column(Modifier.fillMaxSize().padding(Spacing.md)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Live JS Console", style = MaterialTheme.typography.titleSmall)
                                androidx.compose.material3.TextButton(onClick = onClearConsole) {
                                    Text("Clear")
                                }
                            }
                            if (consoleLogs.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "No console messages yet.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                LazyColumn(
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    itemsIndexed(consoleLogs) { _, line ->
                                        val isErr = line.startsWith("[ERROR]")
                                        Surface(
                                            shape = RoundedCornerShape(Radius.sm),
                                            color = if (isErr) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                                            else MaterialTheme.colorScheme.surfaceContainerLow,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = line,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp,
                                                color = if (isErr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(8.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        "code" -> Column(Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.md, vertical = 6.dp),
                                horizontalArrangement = Arrangement.End
                            ) {
                                androidx.compose.material3.TextButton(
                                    onClick = { clipboard.setText(AnnotatedString(displayedHtml)) }
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy HTML")
                                }
                            }
                            SelectionContainer {
                                Text(
                                    text = displayedHtml,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                                )
                            }
                        }

                        "versions" -> LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(Spacing.md),
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            itemsIndexed(versions.reversed()) { _, ver ->
                                val isSelected = ver.version == selectedVersion?.version
                                Surface(
                                    shape = RoundedCornerShape(Radius.md),
                                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                    else MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            selectedVersion = ver
                                            activeTab = "preview"
                                            reloadNonce++
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(Spacing.md),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = "Version ${ver.version} · ${ver.title}",
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = "${ver.code.length} chars",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (isSelected) {
                                            Text(
                                                text = "Active",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }

                AnimatedVisibility(
                    visible = immersivePreview,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(12.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF0F172A).copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
                    ) {
                        IconButton(
                            onClick = { immersivePreview = false },
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FullscreenExit,
                                contentDescription = "Exit full screen preview",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
