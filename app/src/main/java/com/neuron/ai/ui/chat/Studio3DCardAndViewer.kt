package com.neuron.ai.ui.chat

import android.annotation.SuppressLint
import android.content.Intent
import android.util.Base64
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.neuron.ai.core.studio3d.Studio3DAssetPayload
import com.neuron.ai.data.studio3d.Studio3DEngineManager
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import java.io.File
import java.util.Locale

@Composable
fun Generated3DAssetCard(
    asset: Studio3DAssetPayload,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showViewer by remember(asset.assetId) { mutableStateOf(false) }

    val badgeColor = when (asset.format.lowercase()) {
        "mp4", "webm" -> Color(0xFFEF4444)
        "glb", "gltf" -> Color(0xFF8B5CF6)
        "obj", "stl", "fbx", "usdz", "dae", "3mf", "ply" -> Color(0xFF0EA5E9)
        else -> Color(0xFF10B981)
    }

    val targetFile = remember(asset.filePath) {
        asset.filePath.takeIf { it.isNotBlank() }?.let { File(it) }
            ?: asset.modelGlbPath?.takeIf { it.isNotBlank() }?.let { File(it) }
    }
    val previewFile = remember(asset.previewImagePath) {
        asset.previewImagePath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
    }
    val canOpenInteractive = remember(asset.modelGlbPath, asset.filePath, asset.kind) {
        val modelCandidate = asset.modelGlbPath ?: asset.filePath
        (modelCandidate.isNotBlank() && File(modelCandidate).exists()) ||
            (asset.kind == "video" && asset.filePath.isNotBlank() && File(asset.filePath).exists())
    }

    fun resolveRef() = com.neuron.ai.ui.files.FileRef.resolve(
        context,
        asset.filePath.ifBlank { asset.modelGlbPath.orEmpty() },
        "${asset.title}.${asset.format}"
    )

    fun shareAsset() {
        val file = targetFile?.takeIf { it.exists() }
        val ref = resolveRef()
        val f = file ?: ref?.file
        val uri = f?.let {
            runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }.getOrNull()
        } ?: ref?.uri
        if (uri == null) {
            Toast.makeText(context, "3D file not found", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = ref?.mime ?: asset.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, asset.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Share ${asset.title}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
            if (previewFile != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0D1117))
                ) {
                    AsyncImage(
                        model = previewFile,
                        contentDescription = asset.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xCC0F172A),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                if (asset.kind == "video") Icons.Outlined.PlayCircleOutline else Icons.Outlined.ViewInAr,
                                contentDescription = null,
                                tint = badgeColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = asset.format.uppercase(Locale.US),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
                                color = Color.White
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (previewFile == null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = badgeColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.28f)),
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = asset.format.uppercase(Locale.US).take(4),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
                                color = badgeColor,
                                maxLines = 1
                            )
                        }
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = asset.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = listOfNotNull(
                        asset.format.uppercase(Locale.US),
                        formatAssetBytes(asset.sizeBytes),
                        asset.summary.takeIf { it.isNotBlank() }
                    ).joinToString(" · ")
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { shareAsset() }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Outlined.Share,
                        contentDescription = "Share ${asset.title}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        if (canOpenInteractive) {
                            showViewer = true
                        } else {
                            val ref = resolveRef()
                            if (ref != null) com.neuron.ai.ui.files.openExternally(context, ref)
                            else Toast.makeText(context, "3D file not found", Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).height(36.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) {
                    Icon(
                        if (asset.kind == "video") Icons.Outlined.PlayCircleOutline else Icons.Outlined.ViewInAr,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (asset.kind == "video") "Play / View" else "Inspect 3D", maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        val ref = resolveRef()
                        if (ref == null) {
                            Toast.makeText(context, "File not found", Toast.LENGTH_SHORT).show()
                        } else {
                            com.neuron.ai.ui.files.downloadToDownloads(context, ref)
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).height(36.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save", maxLines = 1)
                }
            }
        }
    }

    if (showViewer) {
        Studio3DInteractiveViewerDialog(
            asset = asset,
            onDismiss = { showViewer = false }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Studio3DInteractiveViewerDialog(
    asset: Studio3DAssetPayload,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hasVideo = asset.kind == "video" && asset.filePath.isNotBlank() && File(asset.filePath).exists()
    val modelFilePath = asset.modelGlbPath?.takeIf { File(it).exists() }
        ?: asset.filePath.takeIf { !hasVideo && File(it).exists() }
    val hasModel = modelFilePath != null

    var activeTab by remember { mutableIntStateOf(if (hasVideo) 0 else if (hasModel) 1 else 0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var encodedModelB64 by remember(modelFilePath) { mutableStateOf<String?>(null) }
    LaunchedEffect(modelFilePath, activeTab, hasModel) {
        if (hasModel && modelFilePath != null && (activeTab == 1 || !hasVideo) && encodedModelB64 == null) {
            encodedModelB64 = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    Base64.encodeToString(File(modelFilePath).readBytes(), Base64.NO_WRAP)
                }.getOrNull()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { webViewRef?.destroy() }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0B0F17)
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = asset.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = asset.summary.ifBlank { asset.format.uppercase(Locale.US) },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF94A3B8),
                            maxLines = 1
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = {
                            val ref = com.neuron.ai.ui.files.FileRef.resolve(
                                context,
                                asset.filePath.ifBlank { modelFilePath.orEmpty() },
                                "${asset.title}.${asset.format}"
                            )
                            if (ref != null) com.neuron.ai.ui.files.openExternally(context, ref)
                        }) {
                            Icon(Icons.Outlined.OpenInNew, contentDescription = "Open externally", tint = Color.White)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close", tint = Color.White)
                        }
                    }
                }

                if (hasVideo && hasModel) {
                    TabRow(
                        selectedTabIndex = activeTab,
                        containerColor = Color(0xFF0F172A),
                        contentColor = Color.White
                    ) {
                        Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("Rendered Video") })
                        Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("Interactive 3D") })
                    }
                }

                Box(modifier = Modifier.fillMaxSize().weight(1f)) {
                    if (activeTab == 0 && hasVideo) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    val ctrl = MediaController(ctx)
                                    ctrl.setAnchorView(this)
                                    setMediaController(ctrl)
                                    setVideoPath(asset.filePath)
                                    setOnPreparedListener { mp ->
                                        mp.isLooping = true
                                        start()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (hasModel && modelFilePath != null) {
                        val b64Ready = encodedModelB64
                        if (b64Ready == null) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                androidx.compose.material3.CircularProgressIndicator()
                            }
                        } else {
                            AndroidView(
                                factory = { ctx ->
                                    val modelFile = File(modelFilePath)
                                    WebView(ctx).apply {
                                        settings.javaScriptEnabled = true
                                        settings.domStorageEnabled = true
                                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                        val baseClient = Studio3DEngineManager.createViewerAssetClient(ctx)
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?) =
                                                baseClient.shouldOverrideUrlLoading(view, request)

                                            override fun shouldInterceptRequest(
                                                view: WebView?,
                                                request: android.webkit.WebResourceRequest?
                                            ) = baseClient.shouldInterceptRequest(view, request)

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                val fnLit = org.json.JSONObject.quote(modelFile.name)
                                                val b64Lit = org.json.JSONObject.quote(b64Ready)
                                                view?.evaluateJavascript(
                                                    "window.NeuronViewerLoadBase64 && window.NeuronViewerLoadBase64($fnLit, $b64Lit);",
                                                    null
                                                )
                                            }
                                        }
                                        webViewRef = this
                                        loadUrl(Studio3DEngineManager.VIEWER_ENTRY_URL)
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatAssetBytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}
