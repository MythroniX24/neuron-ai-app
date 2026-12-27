package com.neuron.ai.ui.browser

import android.content.Intent
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.integration.BrowserDownloadItem
import com.neuron.ai.core.integration.BrowserManager
import com.neuron.ai.core.integration.BrowserSession
import com.neuron.ai.core.integration.DownloadStatus
import com.neuron.ai.ui.components.screenContentEntrance
import kotlinx.coroutines.launch
import java.io.File
import java.net.URLEncoder
import java.util.Locale

/**
 * Fullscreen Live Autonomous Browser Screen backed by the shared [BrowserManager]
 * session for [contextKey]. Pages, cookies, tabs, and downloads persist across
 * screen transitions and stay synchronized with AI browser tool calls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveBrowserScreen(
    browserManager: BrowserManager,
    contextKey: String,
    initialUrl: String? = null,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf<BrowserSession?>(null) }

    LaunchedEffect(contextKey, initialUrl) {
        val resolved = browserManager.sessionFor(contextKey)
        session = resolved
        val existingUrl = resolved.activeUrl()
        if (!initialUrl.isNullOrBlank()) {
            if (existingUrl != initialUrl) {
                resolved.navigateUser(initialUrl)
            }
        } else if (existingUrl.isNullOrBlank() || existingUrl == "about:blank") {
            resolved.navigateUser("https://duckduckgo.com")
        }
    }

    val activeSession = session
    if (activeSession == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(8.dp)
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
                Text("Live Browser", style = MaterialTheme.typography.titleMedium)
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Starting live Chromium session…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    val page by activeSession.page.collectAsStateWithLifecycle(initialValue = null)
    val downloads by activeSession.downloads.collectAsStateWithLifecycle(initialValue = emptyList())
    val humanControl by activeSession.humanControlActive.collectAsStateWithLifecycle(initialValue = false)

    val currentUrl = page?.url ?: activeSession.activeUrl().orEmpty()
    var urlDraft by remember(currentUrl) { mutableStateOf(currentUrl) }
    var desktopMode by remember { mutableStateOf(false) }
    var showDownloadManager by remember { mutableStateOf(false) }
    val androidContext = LocalContext.current

    fun openUrlOrSearch(rawInput: String) {
        val cleaned = rawInput.trim()
        if (cleaned.isBlank()) return
        val target = when {
            cleaned.startsWith("http://", true) || cleaned.startsWith("https://", true) -> cleaned
            Regex("(?i)^(localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0)(:\\d+)?(/.*)?$").matches(cleaned) -> "http://$cleaned"
            cleaned.contains('.') && !cleaned.contains(' ') -> "https://$cleaned"
            else -> "https://duckduckgo.com/?q=" + URLEncoder.encode(cleaned, "UTF-8")
        }
        scope.launch { activeSession.navigateUser(target) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .navigationBarsPadding()
            .screenContentEntrance()
    ) {
        // Top header bar: back + address bar + download manager badge + close
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to chat")
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = if (currentUrl.startsWith("https://", true)) Color(0xFF10B981)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    BasicTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { openUrlOrSearch(urlDraft) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            val activeDownloadCount = downloads.count { it.status == DownloadStatus.DOWNLOADING }
            IconButton(onClick = { showDownloadManager = true }, modifier = Modifier.size(38.dp)) {
                BadgedBox(
                    badge = {
                        if (activeDownloadCount > 0 || downloads.isNotEmpty()) {
                            Badge(
                                containerColor = if (activeDownloadCount > 0) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = if (activeDownloadCount > 0) "$activeDownloadCount" else "${downloads.size}",
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = "Download Manager",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Take Control / Resume AI pill
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (humanControl) Color(0xFFF59E0B).copy(alpha = 0.18f)
                else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { activeSession.setHumanControl(!humanControl) }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = if (humanControl) Icons.Outlined.PlayArrow else Icons.Outlined.PanTool,
                        contentDescription = null,
                        tint = if (humanControl) Color(0xFFD97706) else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (humanControl) "Resume AI" else "Manual",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (humanControl) Color(0xFFD97706) else MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Navigation + Tabs strip
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            IconButton(onClick = { scope.launch { activeSession.goBack() } }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Page Back", modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = { scope.launch { activeSession.goForward() } }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = "Page Forward", modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = { scope.launch { activeSession.reload() } }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload", modifier = Modifier.size(17.dp))
            }
            IconButton(
                onClick = {
                    val next = !desktopMode
                    desktopMode = next
                    scope.launch { activeSession.setDesktopMode(next) }
                },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Outlined.DesktopWindows,
                    contentDescription = "Desktop Mode",
                    tint = if (desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp)
                )
            }

            Spacer(Modifier.width(4.dp))

            val tabTitles = page?.tabTitles.orEmpty().ifEmpty { listOf(page?.title ?: "Tab 1") }
            val activeTab = page?.activeTabIndex ?: 0
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
            ) {
                tabTitles.forEachIndexed { idx, tabTitle ->
                    val isSelected = idx == activeTab
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                scope.launch { activeSession.manageTabs("switch", index = idx) }
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Text(
                                text = tabTitle.take(15),
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(4.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        scope.launch { activeSession.manageTabs("close", index = idx) }
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Close tab",
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable {
                            scope.launch {
                                activeSession.manageTabs("new", url = null)
                                activeSession.navigateUser("https://duckduckgo.com")
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Add, contentDescription = "New tab", modifier = Modifier.size(15.dp))
                    }
                }
            }
        }

        HorizontalDivider()

        val loadError = page?.consoleErrors?.lastOrNull {
            it.startsWith("[LOAD ") || it.startsWith("[HTTP ")
        }
        if (!loadError.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = loadError,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { scope.launch { activeSession.reload() } }) {
                        Text("Retry", fontSize = 11.sp)
                    }
                }
            }
        }

        // Fullscreen persistent WebView viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.White)
        ) {
            val activeWv = activeSession.activeNativeView() as? WebView
            if (activeWv != null) {
                key(page?.activeTabIndex ?: 0, activeWv) {
                    androidx.compose.runtime.DisposableEffect(activeWv) {
                        onDispose {
                            (activeWv.parent as? ViewGroup)?.removeView(activeWv)
                        }
                    }
                    AndroidView(
                        factory = { containerCtx ->
                            android.widget.FrameLayout(containerCtx).apply {
                                (activeWv.parent as? ViewGroup)?.removeView(activeWv)
                                addView(
                                    activeWv,
                                    ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                )
                                activeWv.onResume()
                            }
                        },
                        update = { frame ->
                            if (frame.getChildAt(0) !== activeWv) {
                                frame.removeAllViews()
                                (activeWv.parent as? ViewGroup)?.removeView(activeWv)
                                frame.addView(
                                    activeWv,
                                    ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                )
                            }
                        },
                        onRelease = { frame ->
                            frame.removeAllViews()
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Loading Chromium viewport…",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.DarkGray
                    )
                }
            }
        }
    }

    if (showDownloadManager) {
        ModalBottomSheet(onDismissRequest = { showDownloadManager = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Download Manager (${downloads.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f)
                    )
                    if (downloads.any { it.status != DownloadStatus.DOWNLOADING }) {
                        TextButton(onClick = { activeSession.clearCompletedDownloads() }) {
                            Text("Clear Done")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (downloads.isEmpty()) {
                    Text(
                        text = "No downloads yet. Tap any download link in the browser or ask AI to download a file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(downloads, key = { it.id }) { item ->
                            DownloadRow(
                                item = item,
                                onCancel = { activeSession.cancelDownload(item.id) },
                                onDelete = { activeSession.deleteDownload(item.id) },
                                onOpen = {
                                    val file = item.localPath?.let(::File)?.takeIf { it.exists() }
                                    if (file != null) {
                                        runCatching {
                                            val uri = FileProvider.getUriForFile(
                                                androidContext,
                                                "${androidContext.packageName}.fileprovider",
                                                file
                                            )
                                            val ext = file.extension.lowercase()
                                            val guessedMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                                                ?: item.mimeType
                                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(uri, guessedMime)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            androidContext.startActivity(Intent.createChooser(intent, "Open ${file.name}"))
                                        }.onFailure {
                                            Toast.makeText(androidContext, "Saved at ${file.absolutePath}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(
    item: BrowserDownloadItem,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.filename,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val sizeText = formatBytes(item.bytesDownloaded) +
                        if (item.totalBytes > 0) " / ${formatBytes(item.totalBytes)}" else ""
                    val statusText = when (item.status) {
                        DownloadStatus.DOWNLOADING -> "Downloading · $sizeText"
                        DownloadStatus.COMPLETED -> "Completed · $sizeText"
                        DownloadStatus.CANCELLED -> "Cancelled"
                        DownloadStatus.FAILED -> "Failed: ${item.error ?: "error"}"
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                when (item.status) {
                    DownloadStatus.DOWNLOADING -> {
                        IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Cancel", modifier = Modifier.size(18.dp))
                        }
                    }
                    DownloadStatus.COMPLETED -> {
                        IconButton(onClick = onOpen, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Outlined.FileOpen,
                                contentDescription = "Open file",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                contentDescription = "Delete",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    else -> {
                        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (item.status == DownloadStatus.DOWNLOADING) {
                Spacer(Modifier.height(6.dp))
                if (item.totalBytes > 0) {
                    LinearProgressIndicator(
                        progress = { (item.bytesDownloaded.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp))
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.1f MB", mb)
}
