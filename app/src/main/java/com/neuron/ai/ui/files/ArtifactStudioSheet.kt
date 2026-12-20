package com.neuron.ai.ui.files

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.runtime.SideEffect
import androidx.core.content.FileProvider
import com.neuron.ai.ui.markdown.SyntaxHighlighter
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class StudioFile(
    val name: String,
    val language: String,
    val content: String
)

data class StudioRequest(
    val files: List<StudioFile>,
    val initialFileName: String? = null,
    val title: String = "Artifact Studio"
)

data class ConsoleLogEntry(
    val level: String,
    val message: String,
    val line: Int
)

val LocalStudioOpener = compositionLocalOf<(StudioRequest) -> Unit> { {} }
val LocalMessageStudioFiles = compositionLocalOf<List<StudioFile>> { emptyList() }

@Composable
fun ArtifactStudioHost(content: @Composable () -> Unit) {
    var activeRequest by remember { mutableStateOf<StudioRequest?>(null) }

    CompositionLocalProvider(LocalStudioOpener provides { req -> activeRequest = req }) {
        content()
    }

    activeRequest?.let { req ->
        ArtifactStudioDialog(
            request = req,
            onClose = { activeRequest = null }
        )
    }
}

/**
 * Pure helper combining multi-file web artifacts (`index.html`, sibling `.css` and `.js`)
 * into a self-contained HTML bundle for offline sandboxed WebView preview.
 */
object StudioBundleBuilder {

    fun buildPreviewHtml(files: List<StudioFile>, selectedFileName: String?): String {
        val htmlFile = files.firstOrNull {
            it.name == selectedFileName && isHtmlLike(it)
        } ?: files.firstOrNull { isHtmlLike(it) }
            ?: return buildFallbackCodePreview(files.firstOrNull())

        var html = wrapDocument(htmlFile.content)
        val cssFiles = files.filter { it.name.endsWith(".css", true) || it.language.equals("css", true) }
        val jsFiles = files.filter {
            it.name.endsWith(".js", true) || it.language.lowercase() in setOf("js", "javascript")
        }

        if (cssFiles.isNotEmpty()) {
            val inlineCss = cssFiles.joinToString("\n") { "/* ${it.name} */\n${it.content}" }
            // Strip local stylesheet link tags matching sibling names and inject styles cleanly.
            cssFiles.forEach { css ->
                html = html.replace(
                    Regex("""<link[^>]+href=["'](?:\./)?${Regex.escape(css.name)}["'][^>]*>""", RegexOption.IGNORE_CASE),
                    ""
                )
            }
            val styleTag = "<style>\n$inlineCss\n</style>"
            html = if (html.contains("</head>", ignoreCase = true)) {
                html.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "$styleTag\n</head>")
            } else {
                "$styleTag\n$html"
            }
        }

        if (jsFiles.isNotEmpty()) {
            val inlineJs = jsFiles.joinToString("\n") { "// ${it.name}\n${it.content}" }
            jsFiles.forEach { js ->
                html = html.replace(
                    Regex("""<script[^>]+src=["'](?:\./)?${Regex.escape(js.name)}["'][^>]*>\s*</script>""", RegexOption.IGNORE_CASE),
                    ""
                )
            }
            val scriptTag = "<script>\n$inlineJs\n</script>"
            html = if (html.contains("</body>", ignoreCase = true)) {
                html.replaceFirst(Regex("</body>", RegexOption.IGNORE_CASE), "$scriptTag\n</body>")
            } else {
                "$html\n$scriptTag"
            }
        }

        return html
    }

    fun isHtmlLike(file: StudioFile?): Boolean {
        if (file == null) return false
        val l = file.language.lowercase()
        return file.name.endsWith(".html", true) ||
            file.name.endsWith(".htm", true) ||
            l in setOf("html", "html_app", "html-app", "widget", "webwidget", "interactive_html")
    }

    fun buildZipBytes(files: List<StudioFile>): ByteArray {
        val baos = ByteArrayOutputStream()
        val seen = mutableSetOf<String>()
        ZipOutputStream(baos).use { zos ->
            files.forEachIndexed { idx, file ->
                var name = file.name.trim().trimStart('/').ifBlank { "file_${idx + 1}.txt" }
                if (!seen.add(name)) {
                    name = "${idx + 1}_$name"
                    seen.add(name)
                }
                zos.putNextEntry(ZipEntry(name))
                zos.write(file.content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun wrapDocument(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.contains("<html", ignoreCase = true) || trimmed.contains("<!doctype", ignoreCase = true)) {
            trimmed
        } else {
            """
            <!DOCTYPE html>
            <html>
            <head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <style>body{margin:0;padding:12px;font-family:system-ui,-apple-system,sans-serif;box-sizing:border-box;}</style>
            </head>
            <body>
            $trimmed
            </body>
            </html>
            """.trimIndent()
        }
    }

    private fun buildFallbackCodePreview(file: StudioFile?): String {
        val escaped = (file?.content.orEmpty())
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        return "<html><body style='margin:0;padding:14px;background:#0f172a;color:#e2e8f0;font-family:monospace;white-space:pre-wrap;'>$escaped</body></html>"
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ArtifactStudioDialog(
    request: StudioRequest,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val isDark = LocalAppDarkMode.current

    val editableFiles = remember(request) {
        mutableStateListOf<StudioFile>().apply { addAll(request.files) }
    }
    var selectedName by remember(request) {
        mutableStateOf(
            request.initialFileName?.takeIf { n -> request.files.any { it.name == n } }
                ?: request.files.firstOrNull()?.name
                ?: "artifact.txt"
        )
    }
    val hasPreviewableHtml = remember(editableFiles.toList()) {
        editableFiles.any { StudioBundleBuilder.isHtmlLike(it) }
    }
    var selectedTab by remember(request) {
        mutableIntStateOf(if (hasPreviewableHtml) 0 else 1)
    }
    var editMode by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var immersivePreview by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val consoleLogs = remember { mutableStateListOf<ConsoleLogEntry>() }

    val selectedIndex = editableFiles.indexOfFirst { it.name == selectedName }.coerceAtLeast(0)
    val activeFile = editableFiles.getOrNull(selectedIndex) ?: StudioFile("empty.txt", "text", "")
    val errorCount = consoleLogs.count { it.level == "ERROR" }

    Dialog(
        onDismissRequest = {
            if (immersivePreview) immersivePreview = false else onClose()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val view = LocalView.current
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window
        if (dialogWindow != null) {
            SideEffect {
                WindowCompat.setDecorFitsSystemWindows(dialogWindow, false)
                dialogWindow.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxSize()
                .then(if (immersivePreview) Modifier else Modifier.navigationBarsPadding()),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    if (!immersivePreview) {
                        // Ultra-compact top bar + 3-dot menu for Preview / Code / Console / Export
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = Spacing.sm, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onClose, modifier = Modifier.size(38.dp)) {
                                Icon(Icons.Outlined.Close, contentDescription = "Close Studio", modifier = Modifier.size(20.dp))
                            }
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                                Text(
                                    text = request.title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val tabLabel = when (selectedTab) {
                                    0 -> "Preview"
                                    1 -> "Code"
                                    else -> if (errorCount > 0) "Console ($errorCount err)" else "Console"
                                }
                                Text(
                                    text = "$tabLabel · ${editableFiles.size} file${if (editableFiles.size == 1) "" else "s"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                            Box {
                                IconButton(
                                    onClick = { menuExpanded = true },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(Icons.Outlined.MoreVert, contentDescription = "Artifact options", modifier = Modifier.size(20.dp))
                                }
                                DropdownMenu(
                                    expanded = menuExpanded,
                                    onDismissRequest = { menuExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Preview") },
                                        leadingIcon = { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)) },
                                        trailingIcon = {
                                            if (selectedTab == 0) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp))
                                        },
                                        onClick = {
                                            selectedTab = 0
                                            menuExpanded = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Code") },
                                        leadingIcon = { Icon(Icons.Outlined.Code, null, Modifier.size(18.dp)) },
                                        trailingIcon = {
                                            if (selectedTab == 1) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp))
                                        },
                                        onClick = {
                                            selectedTab = 1
                                            menuExpanded = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (errorCount > 0) "Console ($errorCount)" else "Console") },
                                        leadingIcon = { Icon(Icons.Outlined.Terminal, null, Modifier.size(18.dp)) },
                                        trailingIcon = {
                                            if (selectedTab == 2) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp))
                                        },
                                        onClick = {
                                            selectedTab = 2
                                            menuExpanded = false
                                        }
                                    )
                                    HorizontalDivider()
                                    if (selectedTab == 0) {
                                        DropdownMenuItem(
                                            text = { Text("Fullscreen Preview") },
                                            leadingIcon = { Icon(Icons.Outlined.Fullscreen, null, Modifier.size(18.dp)) },
                                            onClick = {
                                                immersivePreview = true
                                                menuExpanded = false
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Reload") },
                                            leadingIcon = { Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp)) },
                                            onClick = {
                                                reloadNonce++
                                                menuExpanded = false
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Export ZIP") },
                                        leadingIcon = { Icon(Icons.Outlined.Download, null, Modifier.size(18.dp)) },
                                        onClick = {
                                            menuExpanded = false
                                            scope.launch {
                                                val saved = saveProjectZipToDownloads(context, request.title, editableFiles.toList())
                                                Toast.makeText(
                                                    context,
                                                    if (saved != null) "Saved ZIP: $saved" else "Failed exporting ZIP",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Share ZIP") },
                                        leadingIcon = { Icon(Icons.Outlined.Share, null, Modifier.size(18.dp)) },
                                        onClick = {
                                            menuExpanded = false
                                            scope.launch {
                                                shareProjectZip(context, request.title, editableFiles.toList())
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    }

                when (selectedTab) {
                    0 -> {
                        val bundleHtml = remember(editableFiles.toList(), selectedName, reloadNonce) {
                            StudioBundleBuilder.buildPreviewHtml(editableFiles.toList(), selectedName)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            AndroidView(
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                        settings.apply {
                                            javaScriptEnabled = true
                                            domStorageEnabled = true
                                            allowFileAccess = false
                                            allowContentAccess = false
                                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                            useWideViewPort = true
                                            loadWithOverviewMode = true
                                        }
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                view: WebView?,
                                                request: WebResourceRequest?
                                            ): Boolean {
                                                val s = request?.url?.scheme?.lowercase()
                                                return s == "file" || s == "content" || s == "javascript"
                                            }
                                        }
                                        webChromeClient = object : WebChromeClient() {
                                            override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                                                if (cm != null) {
                                                    consoleLogs += ConsoleLogEntry(
                                                        level = cm.messageLevel().name,
                                                        message = cm.message().orEmpty(),
                                                        line = cm.lineNumber()
                                                    )
                                                }
                                                return true
                                            }
                                        }
                                        tag = reloadNonce to bundleHtml
                                        loadDataWithBaseURL("https://neuron-sandbox.local/", bundleHtml, "text/html", "UTF-8", null)
                                    }
                                },
                                update = { wv ->
                                    val key = reloadNonce to bundleHtml
                                    if (wv.tag != key) {
                                        wv.tag = key
                                        wv.loadDataWithBaseURL("https://neuron-sandbox.local/", bundleHtml, "text/html", "UTF-8", null)
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                            if (!immersivePreview) {
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(14.dp)
                                ) {
                                    IconButton(onClick = {
                                        consoleLogs.clear()
                                        reloadNonce++
                                    }) {
                                        Icon(Icons.Outlined.Refresh, contentDescription = "Reload")
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            // File selector + toolbar
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = Spacing.md, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                editableFiles.forEach { f ->
                                    FilterChip(
                                        selected = f.name == activeFile.name,
                                        onClick = { selectedName = f.name },
                                        label = { Text(f.name, fontFamily = FontFamily.Monospace) }
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.md, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = editMode,
                                    onClick = { editMode = !editMode },
                                    leadingIcon = { Icon(Icons.Outlined.Edit, null, Modifier.size(14.dp)) },
                                    label = { Text(if (editMode) "Editing" else "Edit") }
                                )
                                Row {
                                    if (editMode && hasPreviewableHtml) {
                                        TextButton(onClick = {
                                            consoleLogs.clear()
                                            reloadNonce++
                                            selectedTab = 0
                                        }) { Text("Run") }
                                    }
                                    IconButton(onClick = {
                                        clipboard.setText(AnnotatedString(activeFile.content))
                                        Toast.makeText(context, "Copied ${activeFile.name}", Toast.LENGTH_SHORT).show()
                                    }) {
                                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                            HorizontalDivider()
                            if (editMode) {
                                BasicTextField(
                                    value = activeFile.content,
                                    onValueChange = { updatedText ->
                                        if (selectedIndex in editableFiles.indices) {
                                            editableFiles[selectedIndex] = activeFile.copy(content = updatedText)
                                        }
                                    },
                                    textStyle = LocalTextStyle.current.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .padding(Spacing.md)
                                )
                            } else {
                                val highlighted = remember(activeFile.content, activeFile.language, isDark) {
                                    SyntaxHighlighter.highlight(activeFile.content, activeFile.language, isDark)
                                }
                                SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                                    Text(
                                        text = highlighted,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            lineHeight = 19.sp
                                        ),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(rememberScrollState())
                                            .horizontalScroll(rememberScrollState())
                                            .padding(Spacing.md)
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.md, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${consoleLogs.size} message(s)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(onClick = { consoleLogs.clear() }) {
                                    Text("Clear")
                                }
                            }
                            HorizontalDivider()
                            if (consoleLogs.isEmpty()) {
                                Box(
                                    Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "No console output yet.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    items(consoleLogs) { log ->
                                        val tint = when (log.level) {
                                            "ERROR" -> MaterialTheme.colorScheme.error
                                            "WARNING" -> Color(0xFFF59E0B)
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                        Text(
                                            text = "[${log.level} :${log.line}] ${log.message}",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            color = tint,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
                                                .padding(horizontal = Spacing.md, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (immersivePreview) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF0F172A).copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(12.dp)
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

private suspend fun saveProjectZipToDownloads(
    context: Context,
    projectTitle: String,
    files: List<StudioFile>
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val safeBase = projectTitle.lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').ifBlank { "neuron_artifact" }
        val fileName = "${safeBase}_${System.currentTimeMillis() % 100_000}.zip"
        val zipBytes = StudioBundleBuilder.buildZipBytes(files)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NeuronAI")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { it.write(zipBytes) } ?: return@runCatching null
            "Downloads/NeuronAI/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NeuronAI")
            dir.mkdirs()
            val outFile = File(dir, fileName)
            outFile.writeBytes(zipBytes)
            outFile.absolutePath
        }
    }.getOrNull()
}

private suspend fun shareProjectZip(
    context: Context,
    projectTitle: String,
    files: List<StudioFile>
) = withContext(Dispatchers.IO) {
    runCatching {
        val safeBase = projectTitle.lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').ifBlank { "neuron_artifact" }
        val shareDir = File(context.cacheDir, "studio_exports").apply { mkdirs() }
        val outFile = File(shareDir, "$safeBase.zip")
        outFile.writeBytes(StudioBundleBuilder.buildZipBytes(files))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share Artifact ZIP").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
