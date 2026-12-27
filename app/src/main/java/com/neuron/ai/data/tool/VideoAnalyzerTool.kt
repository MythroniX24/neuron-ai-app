package com.neuron.ai.data.tool

import android.media.MediaMetadataRetriever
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
import com.neuron.ai.data.web.SafeHttp
import com.neuron.ai.data.web.WebContentSanitizer
import com.neuron.ai.data.web.YouTubeTranscriptExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * YouTube, local & remote Video Deep Analyzer:
 * - YouTube URLs: real metadata, chapters, and timestamped caption transcripts.
 * - Local/attached/direct video files: real container metadata via
 *   [MediaMetadataRetriever] plus sampled-frame on-device ML Kit detection
 *   (labels, objects, visible OCR text, colors).
 *
 * All downloads are bounded and every failure is returned as a value.
 */
class VideoAnalyzerTool(
    private val extractor: YouTubeTranscriptExtractor,
    private val mediaVision: MediaVision? = null,
    private val dispatchers: DispatcherProvider? = null,
    private val attachmentFileProvider: ((String) -> File?)? = null,
    private val deviceRootProvider: () -> File? = { null },
    private val appFilesDirProvider: () -> File? = { null },
    private val tempDirProvider: () -> File? = { null },
    private val logger: Logger? = null,
    httpClient: OkHttpClient? = null,
    private val enforcePublicNetwork: Boolean = (httpClient == null)
) : Tool {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val io = dispatchers?.io ?: kotlinx.coroutines.Dispatchers.IO
    private val client: OkHttpClient = SafeHttp.newClient(
        base = httpClient,
        connectTimeoutSec = 12L,
        readTimeoutSec = 30L,
        enforcePublicNetwork = enforcePublicNetwork
    )

    override val id = "video.analyze"
    override val title = "Analyzing video"
    override val description =
        "Analyzes YouTube URLs (title, author, duration, timestamped chapters, full transcript) AND " +
            "local/attached/direct video files (MP4/WebM/MKV/MOV): real duration, resolution, rotation, " +
            "bitrate, MIME, plus ML Kit object/label detection and on-frame OCR on sampled frames. " +
            "Accepts 'url' (YouTube or direct video URL), 'path' (local file), or 'attachmentId'."
    override val requiredCapabilities = setOf(Capability.NETWORK, Capability.FILESYSTEM_READ)
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 55_000L
    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "url": { "type": "string", "description": "YouTube watch/shorts/youtu.be URL, 11-char video id, or direct http(s) video URL" },
            "path": { "type": "string", "description": "Local video file path (absolute or relative to storage root)" },
            "attachmentId": { "type": "string", "description": "Attachment id of a user-attached video" },
            "frames": { "type": "integer", "description": "Sampled frames to analyze for local/direct video (1-5, default 3)" },
            "includeOcr": { "type": "boolean", "description": "Read on-frame text with offline OCR (default true)" },
            "maxChars": { "type": "integer", "description": "Max transcript/OCR characters to include (default 18000)" }
          }
        }
    """.trimIndent()

    private sealed class DownloadOutcome {
        data class Ok(val file: File, val finalUrl: String) : DownloadOutcome()
        data class Err(val message: String) : DownloadOutcome()
    }

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid arguments: provide 'url', 'path', or 'attachmentId'.")
        fun str(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            }
        fun intArg(key: String): Int? = (obj[key] as? JsonPrimitive)?.let {
            it.intOrNull ?: it.contentOrNull?.toIntOrNull()
        }
        fun boolArg(key: String, default: Boolean): Boolean =
            (obj[key] as? JsonPrimitive)?.booleanOrNull ?: default

        var url = str("url", "videoUrl")
        var rawPath = str("path", "file", "filePath")
        var attachmentId = str("attachmentId", "attachment", "attachment_id")
        val maxChars = (intArg("maxChars") ?: 18_000).coerceIn(1_500, 40_000)
        val frames = (intArg("frames") ?: 3).coerceIn(1, 5)
        val includeOcr = boolArg("includeOcr", true)

        if (rawPath != null && rawPath.startsWith("attachment://", ignoreCase = true)) {
            attachmentId = normalizeAttachmentId(rawPath)
            rawPath = null
        }
        if (attachmentId.isNullOrBlank() && rawPath != null && rawPath.startsWith("att-")) {
            if (resolveAttachment(rawPath) != null) {
                attachmentId = rawPath
                rawPath = null
            }
        }
        if (attachmentId == null && rawPath == null && url == null) {
            return ToolResult.Failure(
                "Provide 'url' (YouTube/direct video URL), 'path' (local video), or 'attachmentId'."
            )
        }

        // 1) YouTube URLs keep the rich chapter + caption transcript pipeline.
        if (url != null && YouTubeTranscriptExtractor.extractVideoId(url) != null) {
            return analyzeYouTube(url, maxChars)
        }

        // 2) Local / attached video files.
        val localFile: File? = when {
            attachmentId != null -> resolveAttachment(attachmentId)
            rawPath != null -> resolveLocalMediaFile(
                rawPath,
                deviceRootProvider(),
                appFilesDirProvider()
            )
            else -> null
        }
        if (attachmentId != null && localFile == null) {
            return ToolResult.Failure(
                "Attached video not found for attachmentId '$attachmentId'. " +
                    "Use the attachment id shown in the attachment manifest."
            )
        }
        if (localFile != null) {
            return analyzeVideoFile(
                file = localFile,
                sourceLabel = localFile.absolutePath,
                maxChars = maxChars,
                frames = frames,
                includeOcr = includeOcr,
                remote = false
            )
        }
        if (rawPath != null && !Regex("(?i)^https?://").containsMatchIn(rawPath)) {
            return ToolResult.Failure("Local video not found or not readable: $rawPath")
        }

        // 3) Direct remote video URL (bounded temporary download).
        val remoteUrl = url ?: rawPath
            ?: return ToolResult.Failure("Provide 'url', 'path', or 'attachmentId'.")
        if (!Regex("(?i)^https?://").containsMatchIn(remoteUrl)) {
            return ToolResult.Failure(
                "Unsupported video input: '$remoteUrl'. Provide a YouTube URL, direct http(s) video URL, or local path."
            )
        }
        return when (val download = downloadToTemp(remoteUrl)) {
            is DownloadOutcome.Err -> ToolResult.Failure(download.message)
            is DownloadOutcome.Ok -> {
                try {
                    analyzeVideoFile(
                        file = download.file,
                        sourceLabel = download.finalUrl,
                        maxChars = maxChars,
                        frames = frames,
                        includeOcr = includeOcr,
                        remote = true
                    )
                } finally {
                    runCatching { download.file.delete() }
                }
            }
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

    private suspend fun analyzeYouTube(url: String, maxChars: Int): ToolResult {
        val result = extractor.analyze(url)
            ?: return ToolResult.Failure("Could not parse a supported video URL from: $url")
        val output = buildString {
            appendLine("<<<UNTRUSTED_WEB_DATA url=\"${result.url}\">>>")
            appendLine("Title: ${result.title}")
            if (result.author.isNotBlank()) appendLine("Channel: ${result.author}")
            if (result.durationSec > 0) appendLine("Duration: ${YouTubeTranscriptExtractor.formatTimestamp(result.durationSec.toLong())}")
            if (!result.captionLanguage.isNullOrBlank()) appendLine("Captions: ${result.captionLanguage}")
            if (result.chapters.isNotEmpty()) {
                appendLine("\nChapters:")
                result.chapters.take(40).forEach { ch ->
                    appendLine("- [${ch.timestampLabel}] ${ch.title}")
                }
            }
            if (result.transcriptLines.isNotEmpty()) {
                appendLine("\nTimestamped Transcript:")
                val transcriptText = result.transcriptLines.joinToString("\n").take(maxChars)
                appendLine(transcriptText)
            } else {
                appendLine("\nNo caption track was available for this video. Description:")
                appendLine(result.description.ifBlank { "(No description available)" })
            }
            append("<<<END_UNTRUSTED_WEB_DATA>>>")
        }
        return ToolResult.Success(output)
    }

    private suspend fun analyzeVideoFile(
        file: File,
        sourceLabel: String,
        maxChars: Int,
        frames: Int,
        includeOcr: Boolean,
        remote: Boolean
    ): ToolResult {
        if (!file.exists() || !file.isFile) {
            return ToolResult.Failure("Video file not found: $sourceLabel")
        }
        if (file.length() <= 0L) {
            return ToolResult.Failure("Video file is empty: $sourceLabel")
        }
        val vision = mediaVision
            ?: return ToolResult.Failure("On-device frame analysis is unavailable in this configuration.")
        return withContext(io) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toLongOrNull()
                val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                    ?.trim()?.takeIf { it.isNotBlank() }
                val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.trim()?.takeIf { it.isNotBlank() }
                val hasVideoTrack = (width != null && width > 0 && height != null && height > 0) ||
                    mime?.startsWith("video/", ignoreCase = true) == true
                if (!hasVideoTrack && durationMs <= 0L) {
                    return@withContext ToolResult.Failure(
                        "Could not read video metadata from ${file.name}: unsupported or corrupt video file."
                    )
                }
                if (!hasVideoTrack) {
                    return@withContext ToolResult.Failure(
                        "File '${file.name}' has no decodable video track (detected ${mime ?: "audio/unknown"})."
                    )
                }

                val timesUs = sampleFrameTimesUs(durationMs, frames)
                val frameSections = mutableListOf<String>()
                for ((idx, timeUs) in timesUs.withIndex()) {
                    val stamp = formatTimeMs(timeUs / 1_000L)
                    val frame = runCatching {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }.getOrNull()
                    if (frame == null) {
                        frameSections += "--- Frame ${idx + 1}/${timesUs.size} @ $stamp ---\nFrame unavailable at this timestamp."
                        continue
                    }
                    val scaled = MediaDecode.scaleForVision(frame, maxDimension = 1_280)
                    if (scaled !== frame) frame.recycle()
                    try {
                        val analysis = vision.analyzeBitmap(scaled, includeOcr = includeOcr)
                        val lines = formatVisionLines(
                            analysis,
                            includeOcr = includeOcr,
                            maxOcrChars = minOf(maxChars, 3_000)
                        )
                        frameSections += buildString {
                            appendLine("--- Frame ${idx + 1}/${timesUs.size} @ $stamp ---")
                            lines.forEach { appendLine(it) }
                        }.trim()
                    } finally {
                        scaled.recycle()
                    }
                }

                val report = buildString {
                    appendLine("VIDEO ANALYSIS")
                    appendLine("Source: $sourceLabel")
                    if (!remote) appendLine("File: ${file.name}")
                    if (title != null) appendLine("Title: $title")
                    if (durationMs > 0L) {
                        appendLine(
                            "Duration: ${formatTimeMs(durationMs)} (${String.format(Locale.US, "%.1f", durationMs / 1000.0)}s)"
                        )
                    }
                    if (width != null && width > 0 && height != null && height > 0) {
                        val rotationNote = if (rotation != 0) ", rotation ${rotation}°" else ""
                        appendLine("Resolution: ${width}x${height}$rotationNote")
                    }
                    if (bitrate != null && bitrate > 0) {
                        appendLine("Bitrate: ${String.format(Locale.US, "%.2f", bitrate / 1_000_000.0)} Mbps")
                    }
                    if (mime != null) appendLine("MIME: $mime")
                    appendLine("File size: ${formatFileSize(file.length())}")
                    appendLine("Sampled frames analyzed: ${timesUs.size} (ML Kit labels/objects${if (includeOcr) " + OCR" else ""})")
                    frameSections.forEach { section ->
                        appendLine()
                        appendLine(section)
                    }
                }.trim()
                val output = if (remote) WebContentSanitizer.wrap(report) else report
                ToolResult.Success(output)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                logger?.w("VideoAnalyze", "Video analysis failed for $sourceLabel", t)
                ToolResult.Failure(
                    "Could not analyze video '$sourceLabel': ${t.message ?: t::class.simpleName}. " +
                        "Supported containers include MP4, WebM, MKV, and MOV."
                )
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    private suspend fun downloadToTemp(url: String): DownloadOutcome = withContext(io) {
        val dir = tempDirProvider()
            ?: return@withContext DownloadOutcome.Err(
                "No cache directory available for remote video download. Pass a local 'path' instead."
            )
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            return@withContext DownloadOutcome.Err("Could not create temporary directory: ${dir.absolutePath}")
        }
        val tempFile = File(dir, "neuron_video_${System.currentTimeMillis()}.tmp")
        var keepTemp = false
        try {
            val outcome = SafeHttp.executeGet(
                client = client,
                rawUrl = url,
                enforcePublicNetwork = enforcePublicNetwork,
                maxRedirects = SafeHttp.MAX_REDIRECTS,
                configureRequest = {
                    header("User-Agent", USER_AGENT)
                    header("Accept", "video/*,*/*;q=0.5")
                }
            ) { response ->
                val finalUrl = response.request.url.toString()
                val contentType = response.header("Content-Type")
                    .orEmpty()
                    .substringBefore(';')
                    .trim()
                    .lowercase(Locale.US)
                if (contentType.startsWith("text/html") || contentType.contains("xhtml") ||
                    contentType.startsWith("image/") || contentType.startsWith("audio/") ||
                    contentType.contains("json")
                ) {
                    return@executeGet SafeHttp.HopOutcome.Blocked(
                        "URL returned ${contentType.ifBlank { "non-video content" }} instead of a video file: $finalUrl. " +
                            "Use a direct MP4/WebM/MKV/MOV URL or download the file and pass 'path'."
                    )
                }
                val body = response.body
                    ?: return@executeGet SafeHttp.HopOutcome.NetworkError("Empty response body from $finalUrl")
                val declared = body.contentLength()
                if (declared > MAX_VIDEO_BYTES) {
                    return@executeGet SafeHttp.HopOutcome.Blocked(
                        "Remote video is too large (${formatFileSize(declared)} > ${formatFileSize(MAX_VIDEO_BYTES)}). " +
                            "Download it locally and pass 'path' instead."
                    )
                }
                var total = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_VIDEO_BYTES) {
                                return@executeGet SafeHttp.HopOutcome.Blocked(
                                    "Remote video exceeds ${formatFileSize(MAX_VIDEO_BYTES)} limit. " +
                                        "Download it locally and pass 'path' instead."
                                )
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (total <= 0L) {
                    return@executeGet SafeHttp.HopOutcome.NetworkError("Downloaded video was empty: $finalUrl")
                }
                keepTemp = true
                SafeHttp.HopOutcome.Responded(DownloadOutcome.Ok(tempFile, finalUrl))
            }
            when (outcome) {
                is SafeHttp.HopOutcome.Responded -> outcome.value
                is SafeHttp.HopOutcome.HttpError ->
                    DownloadOutcome.Err("HTTP ${outcome.code} while downloading video ${outcome.finalUrl}")
                is SafeHttp.HopOutcome.Blocked -> DownloadOutcome.Err(outcome.reason)
                is SafeHttp.HopOutcome.NetworkError ->
                    DownloadOutcome.Err("Network error downloading $url: ${outcome.message}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            logger?.w("VideoAnalyze", "Failed downloading $url", t)
            DownloadOutcome.Err("Network error downloading $url: ${t.message ?: t::class.simpleName}")
        } finally {
            if (!keepTemp) runCatching { tempFile.delete() }
        }
    }

    private fun formatTimeMs(ms: Long): String =
        YouTubeTranscriptExtractor.formatTimestamp((ms.coerceAtLeast(0L) / 1_000L))

    private fun formatFileSize(bytes: Long): String = when {
        bytes < 1_024L -> "$bytes B"
        bytes < 1_048_576L -> String.format(Locale.US, "%.1f KB", bytes / 1_024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / 1_048_576.0)
    }

    companion object {
        private const val MAX_VIDEO_BYTES = 64L * 1024L * 1024L
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0 Mobile Safari/537.36"

        /**
         * Evenly samples interior timestamps (10%..90% style) without the first
         * or last frame; falls back to timestamp 0 when duration is unknown.
         */
        fun sampleFrameTimesUs(durationMs: Long, frames: Int): List<Long> {
            val count = frames.coerceIn(1, 5)
            if (durationMs <= 0L) return listOf(0L)
            return (1..count)
                .map { i -> ((durationMs * i) / (count + 1)).coerceAtLeast(0L) * 1_000L }
                .distinct()
        }
    }
}
