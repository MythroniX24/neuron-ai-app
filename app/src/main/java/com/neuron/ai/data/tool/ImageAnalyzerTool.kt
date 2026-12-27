package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.media.MediaDecode
import com.neuron.ai.data.media.MediaVision
import com.neuron.ai.data.media.formatVisionLines
import com.neuron.ai.data.media.resolveLocalMediaFile
import com.neuron.ai.data.web.HtmlText
import com.neuron.ai.data.web.SafeHttp
import com.neuron.ai.data.web.WebContentSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Real on-device image detector/analyzer usable by the agent like any other
 * tool. Accepts:
 *  - `attachmentId` / `path` for local images,
 *  - `url` for a direct image URL, or a webpage URL whose images are analyzed,
 *  - `url`/`pageUrl` webpage listings extracted from HTML.
 *
 * Runs ML Kit image labeling + object detection, offline ML Kit OCR, dominant
 * color/brightness sampling, and real dimension/MIME checks. Network downloads
 * are bounded, and every failure is returned as a [ToolResult.Failure] value.
 */
class ImageAnalyzerTool(
    private val vision: MediaVision,
    private val dispatchers: DispatcherProvider,
    private val attachmentFileProvider: ((String) -> File?)? = null,
    private val deviceRootProvider: () -> File? = { null },
    private val appFilesDirProvider: () -> File? = { null },
    private val logger: Logger? = null,
    httpClient: OkHttpClient? = null,
    private val enforcePublicNetwork: Boolean = (httpClient == null)
) : Tool {

    private val io = dispatchers.io
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client: OkHttpClient = SafeHttp.newClient(
        base = httpClient,
        connectTimeoutSec = 12L,
        readTimeoutSec = 25L,
        enforcePublicNetwork = enforcePublicNetwork
    )

    override val id = "image.analyze"
    override val title = "Analyzing image"
    override val description =
        "Detects and analyzes real images fully on-device with ML Kit: object detection, " +
            "image labels, offline OCR text, dominant colors, dimensions, and format. " +
            "Accepts 'attachmentId' (attached image), 'path' (local image file), or 'url' " +
            "(direct image URL or a webpage URL whose top images should be analyzed). " +
            "Use image.search to find images on the web, then image.analyze to inspect them."
    override val requiredCapabilities = setOf(Capability.NETWORK, Capability.FILESYSTEM_READ)
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 45_000L
    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "url": { "type": "string", "description": "Direct http(s) image URL or webpage URL containing images" },
            "pageUrl": { "type": "string", "description": "Alias for a webpage URL whose images should be analyzed" },
            "path": { "type": "string", "description": "Local image file path (absolute or relative to storage root)" },
            "attachmentId": { "type": "string", "description": "Attachment id of a user-attached image" },
            "count": { "type": "integer", "description": "For webpage URLs: how many page images to analyze (1-4, default 1)" },
            "includeOcr": { "type": "boolean", "description": "Read visible text via offline ML Kit OCR (default true)" }
          }
        }
    """.trimIndent()

    private sealed class FetchOutcome {
        data class Ok(val bytes: ByteArray, val contentType: String, val finalUrl: String) : FetchOutcome()
        data class Err(val message: String) : FetchOutcome()
    }

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid arguments JSON. Provide url, path, or attachmentId.")
        fun str(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            }
        fun bool(key: String, default: Boolean): Boolean =
            (obj[key] as? JsonPrimitive)?.booleanOrNull ?: default

        var rawUrl = str("url", "imageUrl", "pageUrl")
        var rawPath = str("path", "file", "imagePath", "filePath")
        var attachmentId = str("attachmentId", "attachment", "attachment_id")?.let(::normalizeAttachmentId)

        if (rawPath != null && rawPath.startsWith("attachment://", ignoreCase = true)) {
            attachmentId = normalizeAttachmentId(rawPath)
            rawPath = null
        }
        if (rawUrl != null && rawUrl.startsWith("file://", ignoreCase = true)) {
            rawPath = rawUrl
            rawUrl = null
        }
        if (rawPath != null && Regex("(?i)^https?://").containsMatchIn(rawPath)) {
            // Models occasionally pass a remote URL through the path field.
            rawUrl = rawPath
            rawPath = null
        }
        if (attachmentId == null && rawPath != null && rawPath.startsWith("att-")) {
            // Models sometimes pass the attachment id as the path.
            val candidate = resolveAttachment(rawPath)
            if (candidate != null) {
                attachmentId = rawPath
                rawPath = null
            }
        }
        val count = ((obj["count"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1).coerceIn(1, 4)
        val includeOcr = bool("includeOcr", true)

        if (attachmentId == null && rawPath == null && rawUrl == null) {
            return ToolResult.Failure(
                "Provide 'attachmentId', 'path', or 'url' (direct image URL or webpage URL)."
            )
        }

        return try {
            when {
                attachmentId != null -> {
                    val file = resolveAttachment(attachmentId)
                        ?: return ToolResult.Failure(
                            "Attached image not found for attachmentId '$attachmentId'. " +
                                "Use the attachment id shown in the attachment manifest."
                        )
                    analyzeLocalFile(file, "attachment:$attachmentId", includeOcr)
                }
                rawPath != null -> {
                    val file = resolveLocalMediaFile(
                        rawPath,
                        deviceRootProvider(),
                        appFilesDirProvider()
                    ) ?: return ToolResult.Failure(
                        "Local image not found or not readable: $rawPath"
                    )
                    analyzeLocalFile(file, file.absolutePath, includeOcr)
                }
                else -> analyzeUrl(rawUrl!!, count, includeOcr)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            logger?.w("ImageAnalyze", "Image analysis failed", t)
            ToolResult.Failure("Image analysis failed: ${t.message ?: t::class.simpleName}")
        }
    }

    private fun normalizeAttachmentId(raw: String): String =
        raw.trim()
            .removePrefix("attachment://")
            .removePrefix("attachment:")
            .trim('/')
            .takeIf { it.isNotBlank() } ?: raw.trim()

    private fun resolveAttachment(attachmentId: String): File? =
        runCatching { attachmentFileProvider?.invoke(attachmentId) }.getOrNull()
            ?.takeIf { it.isFile }

    private suspend fun analyzeLocalFile(
        file: File,
        label: String,
        includeOcr: Boolean
    ): ToolResult {
        val bounds = MediaDecode.bounds(file)
            ?: return ToolResult.Failure(
                "Not a decodable image file: ${file.name}. Supported formats include JPEG, PNG, WebP, GIF, BMP."
            )
        val bitmap = MediaDecode.decodeBounded(file, maxDimension = 1_600)
            ?: return ToolResult.Failure(
                "Could not decode image ${file.name} (${bounds.width}x${bounds.height}, " +
                    "${bounds.mimeType ?: "unknown format"})."
            )
        val report = try {
            val analysis = vision.analyzeBitmap(bitmap, includeOcr = includeOcr)
                .copy(width = bounds.width, height = bounds.height)
            buildString {
                appendLine("IMAGE ANALYSIS")
                appendLine("Source: $label")
                appendLine("File: ${file.name}")
                appendLine("Format: ${bounds.mimeType ?: "unknown"}")
                appendLine("File size: ${formatBytes(file.length())}")
                formatVisionLines(analysis, includeOcr).forEach { appendLine(it) }
            }.trim()
        } finally {
            bitmap.recycle()
        }
        return ToolResult.Success(report)
    }

    private suspend fun analyzeUrl(
        rawUrl: String,
        count: Int,
        includeOcr: Boolean
    ): ToolResult {
        if (!Regex("(?i)^https?://").containsMatchIn(rawUrl)) {
            return ToolResult.Failure("url must be an http(s) URL: $rawUrl")
        }
        return when (val fetched = fetch(rawUrl, htmlAllowed = true)) {
            is FetchOutcome.Err -> ToolResult.Failure(fetched.message)
            is FetchOutcome.Ok -> {
                val ct = fetched.contentType
                if (ct.contains("video/")) {
                    return ToolResult.Failure(
                        "URL points to a video (${fetched.contentType}). Use video.analyze instead."
                    )
                }
                val isHtml = ct.contains("html") || ct.contains("xhtml") ||
                    looksLikeHtmlDocument(fetched.bytes)
                if (isHtml) {
                    analyzePage(fetched, count, includeOcr)
                } else if (ct.contains("svg") || fetched.finalUrl.substringBefore('?').endsWith(".svg", true)) {
                    ToolResult.Failure(
                        "URL points to an SVG vector image, which cannot be decoded as a bitmap. " +
                            "Pass a PNG/JPEG/WebP image URL or a local rasterized file."
                    )
                } else {
                    analyzeRemoteBytes(
                        bytes = fetched.bytes,
                        contentType = ct,
                        finalUrl = fetched.finalUrl,
                        includeOcr = includeOcr
                    )
                }
            }
        }
    }

    private suspend fun analyzePage(
        fetched: FetchOutcome.Ok,
        count: Int,
        includeOcr: Boolean
    ): ToolResult {
        val html = String(fetched.bytes, Charsets.UTF_8)
        val title = HtmlText.extractTitle(html)
        val images = HtmlText.extractImages(html, fetched.finalUrl, limit = 24)
        if (images.isEmpty()) {
            return ToolResult.Failure(
                "No image URLs found on page: ${fetched.finalUrl}. " +
                    "If the page renders images with JavaScript only, open it with browser.open and use browser.read."
            )
        }
        val targets = images.take(count)
        val sb = StringBuilder()
        sb.appendLine("PAGE IMAGE ANALYSIS")
        sb.appendLine("Page: ${fetched.finalUrl}")
        sb.appendLine("Title: ${title ?: "(untitled)"}")
        sb.appendLine("Images found on page: ${images.size}")
        sb.appendLine("Analyzing: ${targets.size}")
        var analyzed = 0
        val errors = mutableListOf<String>()
        targets.forEachIndexed { idx, img ->
            sb.appendLine()
            sb.appendLine("--- IMAGE ${idx + 1}/${targets.size} ---")
            sb.appendLine("Image URL: ${img.url}")
            if (!img.alt.isNullOrBlank()) sb.appendLine("Alt text: ${img.alt}")
            if (!img.source.isNullOrBlank()) sb.appendLine("Found via: ${img.source}")
            if (img.width != null && img.height != null) {
                sb.appendLine("Markup size: ${img.width}x${img.height}")
            }
            when (val media = fetch(img.url, htmlAllowed = false)) {
                is FetchOutcome.Err -> {
                    sb.appendLine("Analysis error: ${media.message}")
                    errors += "${img.url}: ${media.message}"
                }
                is FetchOutcome.Ok -> {
                    if (media.contentType.contains("html")) {
                        val msg = "Image URL returned HTML (${media.contentType}) instead of image bytes"
                        sb.appendLine("Analysis error: $msg")
                        errors += "${img.url}: $msg"
                    } else {
                        val bounds = MediaDecode.bounds(media.bytes)
                        if (bounds == null) {
                            val msg = "Could not decode image bytes (content-type ${media.contentType.ifBlank { "unknown" }})"
                            sb.appendLine("Analysis error: $msg")
                            errors += "${img.url}: $msg"
                        } else {
                            val bitmap = MediaDecode.decodeBounded(media.bytes, maxDimension = 1_600)
                            if (bitmap == null) {
                                val msg = "Bitmap decode failed (${bounds.width}x${bounds.height})"
                                sb.appendLine("Analysis error: $msg")
                                errors += "${img.url}: $msg"
                            } else {
                                try {
                                    val analysis = vision.analyzeBitmap(bitmap, includeOcr = includeOcr)
                                        .copy(width = bounds.width, height = bounds.height)
                                    sb.appendLine("Format: ${bounds.mimeType ?: media.contentType.ifBlank { "unknown" }}")
                                    sb.appendLine("File size: ${formatBytes(media.bytes.size.toLong())}")
                                    formatVisionLines(analysis, includeOcr).forEach { sb.appendLine(it) }
                                    analyzed++
                                } finally {
                                    bitmap.recycle()
                                }
                            }
                        }
                    }
                }
            }
        }
        if (analyzed == 0) {
            return ToolResult.Failure(
                "Could not analyze any image from ${fetched.finalUrl}: " +
                    errors.take(3).joinToString("; ").ifBlank { "all downloads/decodes failed" }
            )
        }
        return ToolResult.Success(WebContentSanitizer.wrap(sb.toString().trim()))
    }

    private suspend fun analyzeRemoteBytes(
        bytes: ByteArray,
        contentType: String,
        finalUrl: String,
        includeOcr: Boolean
    ): ToolResult {
        val bounds = MediaDecode.bounds(bytes)
            ?: return ToolResult.Failure(
                "Downloaded content from $finalUrl is not a decodable image " +
                    "(content-type: ${contentType.ifBlank { "unknown" }}, ${formatBytes(bytes.size.toLong())}). " +
                    "If this is a webpage, pass its URL as 'pageUrl'."
            )
        val bitmap = MediaDecode.decodeBounded(bytes, maxDimension = 1_600)
            ?: return ToolResult.Failure(
                "Could not decode image from $finalUrl (${bounds.width}x${bounds.height}, " +
                    "${bounds.mimeType ?: "unknown format"})"
            )
        val report = try {
            val analysis = vision.analyzeBitmap(bitmap, includeOcr = includeOcr)
                .copy(width = bounds.width, height = bounds.height)
            buildString {
                appendLine("IMAGE ANALYSIS")
                appendLine("Source URL: $finalUrl")
                appendLine("Content-Type: ${contentType.ifBlank { "unknown" }}")
                appendLine("Format: ${bounds.mimeType ?: "unknown"}")
                appendLine("File size: ${formatBytes(bytes.size.toLong())}")
                formatVisionLines(analysis, includeOcr).forEach { appendLine(it) }
            }.trim()
        } finally {
            bitmap.recycle()
        }
        return ToolResult.Success(WebContentSanitizer.wrap(report))
    }

    private suspend fun fetch(url: String, htmlAllowed: Boolean): FetchOutcome = withContext(io) {
        try {
            val outcome = SafeHttp.executeGet(
                client = client,
                rawUrl = url,
                enforcePublicNetwork = enforcePublicNetwork,
                maxRedirects = SafeHttp.MAX_REDIRECTS,
                configureRequest = {
                    header("User-Agent", USER_AGENT)
                    header(
                        "Accept",
                        if (htmlAllowed) {
                            "image/avif,image/webp,image/apng,image/*,text/html;q=0.8,*/*;q=0.5"
                        } else {
                            "image/avif,image/webp,image/apng,image/*,*/*;q=0.5"
                        }
                    )
                }
            ) { response ->
                val finalUrl = response.request.url.toString()
                val contentType = response.header("Content-Type")
                    .orEmpty()
                    .substringBefore(';')
                    .trim()
                    .lowercase(Locale.US)
                val body = response.body
                    ?: return@executeGet SafeHttp.HopOutcome.NetworkError("Empty response body from $finalUrl")
                val isHtml = htmlAllowed &&
                    (contentType.contains("html") || contentType.contains("xhtml"))
                val limit = if (isHtml) MAX_HTML_BYTES else MAX_IMAGE_BYTES
                val declared = body.contentLength()
                if (declared > limit) {
                    return@executeGet SafeHttp.HopOutcome.Blocked(
                        "Response too large (${formatBytes(declared)} exceeds ${formatBytes(limit)}): $finalUrl"
                    )
                }
                val bytes = readBounded(body.byteStream(), limit)
                    ?: return@executeGet SafeHttp.HopOutcome.Blocked(
                        "Response exceeds ${formatBytes(limit)} limit: $finalUrl"
                    )
                if (bytes.isEmpty()) {
                    return@executeGet SafeHttp.HopOutcome.NetworkError("Empty response body from $finalUrl")
                }
                SafeHttp.HopOutcome.Responded(FetchOutcome.Ok(bytes, contentType, finalUrl))
            }
            when (outcome) {
                is SafeHttp.HopOutcome.Responded -> outcome.value
                is SafeHttp.HopOutcome.HttpError ->
                    FetchOutcome.Err("HTTP ${outcome.code} while fetching ${outcome.finalUrl}")
                is SafeHttp.HopOutcome.Blocked -> FetchOutcome.Err(outcome.reason)
                is SafeHttp.HopOutcome.NetworkError -> FetchOutcome.Err("Network error fetching $url: ${outcome.message}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            logger?.w("ImageAnalyze", "Failed fetching $url", t)
            FetchOutcome.Err("Network error fetching $url: ${t.message ?: t::class.simpleName}")
        }
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Long): ByteArray? {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun looksLikeHtmlDocument(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val prefix = String(
            bytes,
            0,
            minOf(bytes.size, 1_024),
            Charsets.UTF_8
        ).lowercase(Locale.US)
        return prefix.contains("<html") ||
            prefix.contains("<!doctype html") ||
            (prefix.contains("<body") && prefix.contains("<img"))
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1_024L -> "$bytes B"
        bytes < 1_048_576L -> String.format(Locale.US, "%.1f KB", bytes / 1_024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / 1_048_576.0)
    }

    companion object {
        private const val MAX_IMAGE_BYTES = 12L * 1024L * 1024L
        private const val MAX_HTML_BYTES = 600L * 1024L
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0 Mobile Safari/537.36"
    }
}
