package com.neuron.ai.ui.chat

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Compact, sleek Artifact launcher card rendered inline in chat instead of a heavy
 * live WebView. Auto-persists the generated HTML artifact to `filesDir/artifacts/` so
 * Download & Open work reliably, and expands into full-screen [ArtifactWorkspaceDialog] on tap.
 */
@Composable
fun HtmlAppPreviewCard(
    html: String,
    title: String = "Interactive Preview",
    height: Dp = 320.dp,
    modifier: Modifier = Modifier
) {
    @Suppress("UNUSED_VARIABLE")
    val unusedHeight = height
    var expanded by remember { mutableStateOf(false) }
    val consoleLogs = remember(html) { mutableStateListOf<String>() }
    val context = LocalContext.current

    val (extractedTitle, unwrappedHtml) = remember(html) { unwrapHtmlAppPayload(html) }
    val effectiveTitle = extractedTitle ?: title.ifBlank { "Interactive Artifact" }
    val normalizedHtml = remember(unwrappedHtml) { wrapHtmlDocumentIfFragment(unwrappedHtml) }
    val a2uiAction = com.neuron.ai.ui.a2ui.LocalA2uiAction.current
    val studioOpener = com.neuron.ai.ui.files.LocalStudioOpener.current
    val messageStudioFiles = com.neuron.ai.ui.files.LocalMessageStudioFiles.current

    val safeSlug = remember(effectiveTitle, normalizedHtml) {
        val base = effectiveTitle.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "artifact" }
            .take(36)
        val suffix = (normalizedHtml.hashCode() ushr 1).toString(36).take(5)
        "$base-$suffix.html"
    }
    var savedFile by remember(safeSlug) { mutableStateOf<java.io.File?>(null) }
    LaunchedEffect(safeSlug, normalizedHtml) {
        savedFile = withContext(Dispatchers.IO) {
            runCatching {
                val dir = java.io.File(context.filesDir, "artifacts").apply { mkdirs() }
                val target = java.io.File(dir, safeSlug)
                if (!target.exists() || target.length().toInt() != normalizedHtml.length) {
                    target.writeText(normalizedHtml)
                }
                target
            }.getOrNull()
        }
    }

    val lineCount = remember(unwrappedHtml) { unwrappedHtml.count { it == '\n' } + 1 }
    val kbSize = remember(normalizedHtml) {
        val bytes = normalizedHtml.toByteArray(Charsets.UTF_8).size
        if (bytes >= 1024) "${String.format(java.util.Locale.US, "%.1f", bytes / 1024f)} KB" else "$bytes B"
    }

    Surface(
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.lg))
            .clickable { expanded = true }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.05f),
                            MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    )
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WebAsset,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.AutoAwesome,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Text(
                                        text = "ARTIFACT · HTML",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            Text(
                                text = "$lineCount lines · $kbSize",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = effectiveTitle,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Tap to open interactive preview fullscreen",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilledTonalButton(
                        onClick = { expanded = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Open Artifact")
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                val files = messageStudioFiles.ifEmpty {
                                    listOf(
                                        com.neuron.ai.ui.files.StudioFile(
                                            name = "index.html",
                                            language = "html",
                                            content = unwrappedHtml
                                        )
                                    )
                                }
                                studioOpener(
                                    com.neuron.ai.ui.files.StudioRequest(
                                        files = files,
                                        initialFileName = files.firstOrNull {
                                            com.neuron.ai.ui.files.StudioBundleBuilder.isHtmlLike(it)
                                        }?.name,
                                        title = effectiveTitle
                                    )
                                )
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Code,
                                contentDescription = "View Code in Studio",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                val target = savedFile ?: runCatching {
                                    val dir = java.io.File(context.filesDir, "artifacts").apply { mkdirs() }
                                    java.io.File(dir, safeSlug).apply { writeText(normalizedHtml) }
                                }.getOrNull()
                                val ref = target?.let {
                                    com.neuron.ai.ui.files.FileRef.resolve(context, it.absolutePath, it.name)
                                }
                                if (ref != null) {
                                    com.neuron.ai.ui.files.downloadToDownloads(context, ref)
                                }
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = "Save Artifact HTML",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (expanded) {
        ArtifactWorkspaceDialog(
            title = effectiveTitle,
            html = unwrappedHtml,
            rawSource = html,
            consoleLogs = consoleLogs.toList(),
            onClearConsole = { consoleLogs.clear() },
            onAskAiTweak = { prompt ->
                a2uiAction(
                    com.neuron.ai.ui.a2ui.A2uiActionRequest(
                        name = "artifact_tweak",
                        context = effectiveTitle,
                        userMessage = prompt
                    )
                )
            },
            onDismiss = { expanded = false }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SandboxedWebView(
    html: String,
    reloadNonce: Int,
    onConsoleLog: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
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
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    loadWithOverviewMode = true
                    useWideViewPort = true
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                        if (msg != null) {
                            val level = when (msg.messageLevel()) {
                                ConsoleMessage.MessageLevel.ERROR -> "ERROR"
                                ConsoleMessage.MessageLevel.WARNING -> "WARN"
                                else -> "LOG"
                            }
                            onConsoleLog("[$level] ${msg.message()} (line ${msg.lineNumber()})")
                        }
                        return true
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val scheme = request?.url?.scheme?.lowercase()
                        return scheme == "file" || scheme == "content" || scheme == "javascript"
                    }
                }
                tag = reloadNonce
                loadDataWithBaseURL("https://neuron-sandbox.local/", html, "text/html", "UTF-8", null)
            }
        },
        update = { webView ->
            if (webView.tag != reloadNonce) {
                webView.tag = reloadNonce
                webView.loadDataWithBaseURL("https://neuron-sandbox.local/", html, "text/html", "UTF-8", null)
            }
        },
        modifier = modifier
    )
}

private val tolerantHtmlJson = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * Unwraps JSON-wrapped HTML payloads that models occasionally emit inside ```html_app
 * (e.g. `{"title":"Balance Game","html":"\\n<!DOCTYPE html>..."}\n`) and unescapes
 * literal `\\n`, `\\"`, `\\/`, `\\u003c` sequences so rendered games/widgets never display raw JSON.
 */
internal fun unwrapHtmlAppPayload(raw: String): Pair<String?, String> {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("{")) {
        return null to unescapeIfQuotedHtml(trimmed)
    }
    val parsedObj = runCatching {
        tolerantHtmlJson.parseToJsonElement(trimmed) as? JsonObject
    }.getOrNull()
    if (parsedObj != null) {
        val extractedTitle = (parsedObj["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        val extractedCode = ((parsedObj["html"] ?: parsedObj["code"] ?: parsedObj["body"] ?: parsedObj["content"]) as? JsonPrimitive)
            ?.contentOrNull
        if (!extractedCode.isNullOrBlank()) {
            return extractedTitle to unescapeIfQuotedHtml(extractedCode)
        }
    }
    // Streaming / truncated JSON fallback: extract `"html": "..."` before closing brace arrives
    val htmlFieldMatch = Regex("""(?s)"(?:html|code|body)"\s*:\s*"(.*)$""").find(trimmed)
    if (htmlFieldMatch != null) {
        var partial = htmlFieldMatch.groupValues[1]
        if (partial.endsWith("\"}")) partial = partial.dropLast(2)
        else if (partial.endsWith("\"")) partial = partial.dropLast(1)
        val titleMatch = Regex(""""title"\s*:\s*"([^"]+)"""").find(trimmed)?.groupValues?.getOrNull(1)
        return titleMatch to unescapeJsonStringEscapes(partial)
    }
    return null to trimmed
}

private fun unescapeIfQuotedHtml(value: String): String {
    val t = value.trim()
    return if (t.contains("\\n") && (t.contains("<div") || t.contains("<html") || t.contains("<script") || t.contains("<style"))) {
        unescapeJsonStringEscapes(t)
    } else {
        t
    }
}

private fun unescapeJsonStringEscapes(s: String): String =
    s.replace("\\r\\n", "\n")
        .replace("\\n", "\n")
        .replace("\\t", "\t")
        .replace("\\\"", "\"")
        .replace("\\/", "/")
        .replace("\\u003c", "<")
        .replace("\\u003e", ">")
        .replace("\\u0026", "&")
        .replace("\\\\", "\\")
        .trim()

internal fun wrapHtmlDocumentIfFragment(raw: String): String {
    val (_, clean) = unwrapHtmlAppPayload(raw)
    val trimmed = clean.trim()
    return if (trimmed.contains("<html", ignoreCase = true) || trimmed.contains("<!doctype", ignoreCase = true)) {
        trimmed
    } else {
        """
        <!DOCTYPE html>
        <html>
        <head>
        <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
        <style>
          body { margin: 0; padding: 12px; font-family: system-ui, -apple-system, sans-serif; box-sizing: border-box; }
          * { box-sizing: border-box; }
        </style>
        </head>
        <body>
        $trimmed
        </body>
        </html>
        """.trimIndent()
    }
}
