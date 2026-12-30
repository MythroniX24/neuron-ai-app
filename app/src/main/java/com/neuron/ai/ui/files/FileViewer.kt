package com.neuron.ai.ui.files

import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.neuron.ai.ui.components.NeuronAsyncImage
import com.neuron.ai.ui.components.NeuronFullscreenDialog
import com.neuron.ai.ui.markdown.SyntaxHighlighter
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A file the user asked to open from the chat. */
data class OpenFileRequest(
    val path: String,
    val name: String? = null
)

/**
 * Opens files from anywhere below [FileViewerHost] — A2UI file cards, code
 * cards, chat links — without threading a callback through every composable.
 */
val LocalFileOpener = compositionLocalOf<(OpenFileRequest) -> Unit> { {} }

/**
 * One in-app file viewer above the whole app: close cross at the top left,
 * open-in-another-app and download at the top right. HTML files get a
 * Preview / Code switch and open on the preview, so the page renders
 * immediately; code and text files get syntax highlighting.
 */
@Composable
fun FileViewerHost(content: @Composable () -> Unit) {
    var request by remember { mutableStateOf<OpenFileRequest?>(null) }

    CompositionLocalProvider(LocalFileOpener provides { requested -> request = requested }) {
        content()
    }

    request?.let { current ->
        FileViewerDialog(request = current, onClose = { request = null })
    }
}

@Composable
private fun FileViewerDialog(request: OpenFileRequest, onClose: () -> Unit) {
    val context = LocalContext.current
    val resolvedState by produceState<Pair<Boolean, FileRef?>>(initialValue = false to null, request) {
        value = true to FileRef.resolveAsync(context, request.path, request.name)
    }
    val resolvedDone = resolvedState.first
    val ref = resolvedState.second

    NeuronFullscreenDialog(
        onDismissRequest = onClose
    ) { dismissViewer ->
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
        ) {
            ViewerHeader(
                title = ref?.name ?: request.name ?: request.path.substringAfterLast('/'),
                subtitle = ref?.let { "${it.extension.uppercase().ifBlank { "FILE" }} · ${it.sizeLabel}" },
                hasFile = ref != null,
                onClose = dismissViewer,
                onDownload = { ref?.let { downloadToDownloads(context, it) } },
                onOpenExternally = { ref?.let { openExternally(context, it) } }
            )

            when {
                !resolvedDone -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                ref == null -> MissingFile(request.path, dismissViewer)
                else -> ViewerBody(ref)
            }
        }
    }
}

@Composable
private fun ViewerHeader(
    title: String,
    subtitle: String?,
    hasFile: Boolean,
    onClose: () -> Unit,
    onDownload: () -> Unit,
    onOpenExternally: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.Outlined.Close, contentDescription = "Close file")
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            subtitle?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = onOpenExternally, enabled = hasFile) {
            Icon(Icons.Outlined.OpenInNew, contentDescription = "Open with another app")
        }
        IconButton(onClick = onDownload, enabled = hasFile) {
            Icon(Icons.Outlined.Download, contentDescription = "Download file")
        }
    }
}

@Composable
private fun ViewerBody(ref: FileRef) {
    when {
        ref.is3dModel -> Model3DBody(ref)
        ref.isVideo -> VideoFileBody(ref)
        ref.isHtml -> HtmlFileBody(ref)
        ref.isImage -> ImageFileBody(ref)
        ref.isTextual -> CodeFileBody(ref)
        else -> NotPreviewable(ref)
    }
}

@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Model3DBody(ref: FileRef) {
    val context = LocalContext.current
    var viewerFailed by remember(ref) { mutableStateOf(false) }
    val modelUrl by produceState<String?>(initialValue = null, ref) {
        value = withContext(Dispatchers.IO) {
            val localFile = ref.file?.takeIf { it.exists() && it.isFile } ?: runCatching {
                val safeName = ref.name.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "model.glb" }
                val cacheDir = java.io.File(context.cacheDir, "studio3d_preview").apply { mkdirs() }
                val dst = java.io.File(cacheDir, "${ref.uri.hashCode().toString(16)}_$safeName")
                ref.openStream(context)?.use { ins ->
                    dst.outputStream().use { outs -> ins.copyTo(outs) }
                }
                dst.takeIf { it.exists() && it.length() > 0L }
            }.getOrNull()
            localFile?.let { f ->
                com.neuron.ai.data.studio3d.Studio3DEngineManager.localAssetUrl(f.absolutePath)
            }
        }
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    if (viewerFailed) {
        NotPreviewable(ref)
        return
    }
    val assetUrl = modelUrl
    if (assetUrl == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                val baseClient = com.neuron.ai.data.studio3d.Studio3DEngineManager.createViewerAssetClient(ctx)
                var loadedUrl: String? = null
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) =
                        baseClient.shouldOverrideUrlLoading(view, request)

                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?) =
                        baseClient.shouldInterceptRequest(view, request)

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (loadedUrl == assetUrl) return
                        loadedUrl = assetUrl
                        val fnLit = org.json.JSONObject.quote(ref.name)
                        val urlLit = org.json.JSONObject.quote(assetUrl)
                        view?.evaluateJavascript(
                            "if (window.NeuronViewerLoadUrl) { window.NeuronViewerLoadUrl($fnLit, $urlLit); }",
                            null
                        )
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: android.webkit.RenderProcessGoneDetail?
                    ): Boolean {
                        viewerFailed = true
                        return true
                    }
                }
                webViewRef = this
                loadUrl(com.neuron.ai.data.studio3d.Studio3DEngineManager.VIEWER_ENTRY_URL)
            }
        },
        onRelease = { wv ->
            runCatching {
                wv.stopLoading()
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
            if (webViewRef === wv) webViewRef = null
        }
    )
}

@Composable
private fun VideoFileBody(ref: FileRef) {
    val file = ref.file
    var videoFailed by remember(ref) { mutableStateOf(false) }
    if (videoFailed || file == null || !file.exists()) {
        NotPreviewable(ref)
        return
    }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                android.widget.VideoView(ctx).apply {
                    val ctrl = android.widget.MediaController(ctx)
                    ctrl.setAnchorView(this)
                    setMediaController(ctrl)
                    setVideoPath(file.absolutePath)
                    setOnPreparedListener { mp ->
                        mp.isLooping = true
                        start()
                    }
                    setOnErrorListener { _, _, _ ->
                        videoFailed = true
                        true
                    }
                }
            },
            onRelease = { vv -> runCatching { vv.stopPlayback() } },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun HtmlFileBody(ref: FileRef) {
    var showPreview by remember(ref) { mutableStateOf(true) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = if (showPreview) 0 else 1) {
            Tab(
                selected = showPreview,
                onClick = { showPreview = true },
                text = { Text("Preview") }
            )
            Tab(
                selected = !showPreview,
                onClick = { showPreview = false },
                text = { Text("Code") }
            )
        }
        if (showPreview) WebPreview(ref) else CodeFileBody(ref)
    }
}

@Composable
private fun WebPreview(ref: FileRef) {
    val context = LocalContext.current
    val html by produceState<String?>(initialValue = null, ref) {
        value = if (ref.file == null) {
            withContext(Dispatchers.IO) { ref.readText(context) }
        } else null
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .padding(Spacing.sm)
            .clip(RoundedCornerShape(Radius.md))
            .background(androidx.compose.ui.graphics.Color.White)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                WebView(viewContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = ref.file != null
                    settings.allowFileAccessFromFileURLs = false
                    settings.allowContentAccess = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val scheme = request?.url?.scheme?.lowercase()
                            return scheme !in setOf("about", "data")
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: android.webkit.RenderProcessGoneDetail?
                        ): Boolean = true
                    }
                }.also { created ->
                    created.post { webViewRef = created }
                }
            },
            onRelease = { wv ->
                runCatching {
                    wv.stopLoading()
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
                if (webViewRef === wv) webViewRef = null
            },
            update = { view ->
                if (ref.file != null) {
                    val targetUrl = ref.file.toURI().toString()
                    if (view.url != targetUrl) view.loadUrl(targetUrl)
                } else if (html != null) {
                    val key = ref.uri.hashCode().toString() + ":" + html.hashCode()
                    if (view.tag != key) {
                        view.tag = key
                        view.loadDataWithBaseURL("https://neuron-sandbox.local/", html.orEmpty(), "text/html", "utf-8", null)
                    }
                }
            }
        )
    }
}

@Composable
private fun ImageFileBody(ref: FileRef) {
    Box(Modifier.fillMaxSize().padding(Spacing.md), contentAlignment = Alignment.Center) {
        NeuronAsyncImage(
            model = ref.uri,
            contentDescription = ref.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun CodeFileBody(ref: FileRef) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val dark = LocalAppDarkMode.current
    val text by produceState<String?>(initialValue = null, ref) {
        value = withContext(Dispatchers.IO) { ref.readText(context) }
    }
    val highlighted by produceState(
        initialValue = AnnotatedString(""),
        text,
        dark,
        ref.language
    ) {
        value = withContext(Dispatchers.Default) {
            SyntaxHighlighter.highlight(
                code = text.orEmpty(),
                language = ref.language,
                dark = dark
            )
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = ref.language ?: "text",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { clipboard.setText(AnnotatedString(text.orEmpty())) }) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = "Copy file contents",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = Spacing.md, vertical = Spacing.sm)
        ) {
            SelectionContainer {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }
    }
}

@Composable
private fun NotPreviewable(ref: FileRef) {
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxSize()
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "This file can't be shown inside the app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(Spacing.md))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            OutlinedButton(onClick = { openExternally(context, ref) }) {
                Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Spacing.xs))
                Text("Open")
            }
            OutlinedButton(onClick = { downloadToDownloads(context, ref) }) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Spacing.xs))
                Text("Download")
            }
        }
    }
}

@Composable
private fun MissingFile(path: String, onClose: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "This file could not be found.",
            style = MaterialTheme.typography.titleSmall
        )
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = path,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(Spacing.md))
        OutlinedButton(onClick = onClose) { Text("Close") }
    }
}
