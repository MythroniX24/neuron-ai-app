package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class VideoChapter(
    val timestampLabel: String,
    val title: String
)

data class VideoTranscriptResult(
    val videoId: String,
    val url: String,
    val title: String,
    val author: String,
    val durationSec: Int,
    val chapters: List<VideoChapter>,
    val description: String,
    val transcriptLines: List<String>,
    val captionLanguage: String?
)

/**
 * Extracts real YouTube video metadata, chapter timestamps, and timed caption
 * transcripts using YouTube watch HTML + InnerTube player endpoints. Pure HTTP,
 * zero external keys required.
 */
class YouTubeTranscriptExtractor(
    private val dispatchers: DispatcherProvider,
    httpClient: OkHttpClient? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun analyze(rawUrl: String): VideoTranscriptResult? = withContext(dispatchers.io) {
        val videoId = extractVideoId(rawUrl) ?: return@withContext null
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val html = fetchText(watchUrl).orEmpty()

        val initialPlayer = extractPlayerJsonFromHtml(html)
            ?: fetchInnerTubePlayerJson(videoId)

        val videoDetails = (initialPlayer?.get("videoDetails") as? JsonObject)
        val title = (videoDetails?.get("title") as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: extractMetaTag(html, "title")
            ?: "YouTube Video ($videoId)"
        val author = (videoDetails?.get("author") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val durationSec = (videoDetails?.get("lengthSeconds") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val description = (videoDetails?.get("shortDescription") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val chapters = parseChaptersFromDescription(description)

        val tracks = (((initialPlayer?.get("captions") as? JsonObject)
            ?.get("playerCaptionsTracklistRenderer") as? JsonObject)
            ?.get("captionTracks") as? JsonArray)
            .orEmpty()
            .filterIsInstance<JsonObject>()

        val chosenTrack = pickBestCaptionTrack(tracks)
        val lang = (chosenTrack?.get("languageCode") as? JsonPrimitive)?.contentOrNull
        val baseUrl = (chosenTrack?.get("baseUrl") as? JsonPrimitive)?.contentOrNull
            ?.replace("\\u0026", "&")

        val transcriptLines = if (!baseUrl.isNullOrBlank() && isTrustedCaptionUrl(baseUrl)) {
            val json3Url = if ("fmt=" in baseUrl) baseUrl else "$baseUrl&fmt=json3"
            val json3Body = fetchText(json3Url)
            val fromJson3 = if (!json3Body.isNullOrBlank()) parseJson3Captions(json3Body) else emptyList()
            fromJson3.ifEmpty {
                val xmlBody = fetchText(baseUrl).orEmpty()
                parseTimedTextXml(xmlBody)
            }
        } else {
            emptyList()
        }

        VideoTranscriptResult(
            videoId = videoId,
            url = watchUrl,
            title = title,
            author = author,
            durationSec = durationSec,
            chapters = chapters,
            description = description.take(2_500),
            transcriptLines = transcriptLines,
            captionLanguage = lang
        )
    }

    private fun pickBestCaptionTrack(tracks: List<JsonObject>): JsonObject? {
        if (tracks.isEmpty()) return null
        fun score(track: JsonObject): Int {
            val lang = (track["languageCode"] as? JsonPrimitive)?.contentOrNull?.lowercase().orEmpty()
            val kind = (track["kind"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            var s = 0
            if (lang.startsWith("en")) s += 100
            else if (lang.startsWith("hi")) s += 80
            if (kind != "asr") s += 20
            return s
        }
        return tracks.maxByOrNull { score(it) }
    }

    private fun fetchInnerTubePlayerJson(videoId: String): JsonObject? = runCatching {
        val payload = """
            {
              "videoId": "$videoId",
              "context": {
                "client": {
                  "clientName": "ANDROID",
                  "clientVersion": "19.09.37",
                  "androidSdkVersion": 30
                }
              }
            }
        """.trimIndent().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player")
            .header("Content-Type", "application/json")
            .header("User-Agent", "com.google.android.youtube/19.09.37 (Linux; U; Android 11) gzip")
            .post(payload)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = readBoundedBody(resp.body, MAX_JSON_BYTES).orEmpty()
            json.parseToJsonElement(body) as? JsonObject
        }
    }.getOrNull()

    private fun fetchText(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
            .header("Accept-Language", "en-US,en;q=0.9,hi;q=0.8")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else readBoundedBody(resp.body, MAX_HTML_BYTES)
        }
    }.getOrNull()

    companion object {
        private const val MAX_HTML_BYTES = 2_500_000L
        private const val MAX_JSON_BYTES = 1_500_000L
        private val YT_ID_REGEX = Regex(
            """(?:youtube\.com/(?:watch\?[^#\s]*v=|embed/|shorts/|live/)|youtu\.be/)([a-zA-Z0-9_-]{11})"""
        )
        private val CHAPTER_LINE_REGEX = Regex("""^\s*(?:\[(\d{1,2}:)?(\d{1,2}:\d{2})\]|(\d{1,2}:)?(\d{1,2}:\d{2}))\s+[-–—:]?\s*(.+)$""")
        private val TIMED_XML_REGEX = Regex("""<text[^>]*start="([0-9.]+)"[^>]*>(.*?)</text>""", setOf(RegexOption.DOT_MATCHES_ALL))
        private val NUMERIC_ENTITY_REGEX = Regex("""&#(x?[0-9a-fA-F]+);""")

        internal fun isTrustedCaptionUrl(rawUrl: String): Boolean = runCatching {
            val uri = java.net.URI(rawUrl.trim())
            if (!uri.scheme.equals("https", ignoreCase = true)) return@runCatching false
            val host = uri.host?.lowercase()?.trimEnd('.') ?: return@runCatching false
            host == "youtube.com" || host.endsWith(".youtube.com") ||
                host == "googlevideo.com" || host.endsWith(".googlevideo.com") ||
                host == "ytimg.com" || host.endsWith(".ytimg.com")
        }.getOrDefault(false)

        private fun readBoundedBody(body: okhttp3.ResponseBody?, maxBytes: Long): String? {
            if (body == null) return null
            val source = body.source()
            val out = okio.Buffer()
            val buf = okio.Buffer()
            var remaining = maxBytes
            while (remaining > 0L) {
                val read = source.read(buf, minOf(remaining, 16_384L))
                if (read < 0L) break
                out.write(buf, read)
                remaining -= read
            }
            return out.readUtf8()
        }

        fun extractVideoId(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.matches(Regex("^[a-zA-Z0-9_-]{11}$"))) return trimmed
            return YT_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
        }

        fun extractPlayerJsonFromHtml(html: String): JsonObject? {
            val marker = "ytInitialPlayerResponse = "
            val start = html.indexOf(marker)
            if (start < 0) return null
            val jsonStart = html.indexOf('{', start + marker.length)
            if (jsonStart < 0) return null
            var depth = 0
            var inStr = false
            var escape = false
            for (i in jsonStart until minOf(html.length, jsonStart + 450_000)) {
                val c = html[i]
                if (escape) {
                    escape = false
                    continue
                }
                if (c == '\\' && inStr) {
                    escape = true
                    continue
                }
                if (c == '"') {
                    inStr = !inStr
                    continue
                }
                if (!inStr) {
                    if (c == '{') depth++
                    else if (c == '}') {
                        depth--
                        if (depth == 0) {
                            return runCatching {
                                Json { ignoreUnknownKeys = true; isLenient = true }
                                    .parseToJsonElement(html.substring(jsonStart, i + 1)) as? JsonObject
                            }.getOrNull()
                        }
                    }
                }
            }
            return null
        }

        fun parseChaptersFromDescription(description: String): List<VideoChapter> =
            description.lineSequence().mapNotNull { line ->
                val m = CHAPTER_LINE_REGEX.find(line) ?: return@mapNotNull null
                val ts = (m.groupValues[1] + m.groupValues[2] + m.groupValues[3] + m.groupValues[4]).trim()
                val title = m.groupValues[5].trim()
                if (ts.isNotBlank() && title.isNotBlank()) VideoChapter(ts, title) else null
            }.toList()

        fun parseJson3Captions(rawJson: String): List<String> {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(rawJson) as? JsonObject
            }.getOrNull() ?: return emptyList()
            val events = root["events"] as? JsonArray ?: return emptyList()
            val lines = mutableListOf<String>()
            for (el in events) {
                val ev = el as? JsonObject ?: continue
                val startMs = (ev["tStartMs"] as? JsonPrimitive)?.longOrNull ?: continue
                val segs = ev["segs"] as? JsonArray ?: continue
                val text = segs.mapNotNull { s ->
                    ((s as? JsonObject)?.get("utf8") as? JsonPrimitive)?.contentOrNull
                }.joinToString("").replace("\n", " ").replace(Regex("\\s+"), " ").trim()
                if (text.isNotBlank()) {
                    lines += "[${formatTimestamp(startMs / 1000L)}] $text"
                }
            }
            return mergeShortSegments(lines)
        }

        fun parseTimedTextXml(xml: String): List<String> {
            val lines = TIMED_XML_REGEX.findAll(xml).mapNotNull { m ->
                val startSec = m.groupValues[1].toDoubleOrNull()?.toLong() ?: 0L
                val text = decodeXmlEntities(m.groupValues[2]).replace(Regex("<[^>]+>"), "")
                    .replace("\n", " ").replace(Regex("\\s+"), " ").trim()
                if (text.isNotBlank()) "[${formatTimestamp(startSec)}] $text" else null
            }.toList()
            return mergeShortSegments(lines)
        }

        private fun mergeShortSegments(lines: List<String>): List<String> {
            if (lines.size <= 40) return lines
            // Group into ~3-line timestamped paragraphs so long videos fit compactly in context
            val grouped = mutableListOf<String>()
            var idx = 0
            while (idx < lines.size) {
                val first = lines[idx]
                val ts = first.substringBefore(']', "").trimStart('[')
                val chunk = (idx until minOf(idx + 3, lines.size))
                    .map { lines[it].substringAfter(']', lines[it]).trim() }
                    .joinToString(" ")
                grouped += if (ts.isNotBlank()) "[$ts] $chunk" else chunk
                idx += 3
            }
            return grouped
        }

        fun formatTimestamp(totalSec: Long): String {
            val sec = totalSec.coerceAtLeast(0L)
            val hrs = sec / 3600L
            val mins = (sec % 3600L) / 60L
            val remSec = sec % 60L
            return if (hrs > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", hrs, mins, remSec)
            else String.format(java.util.Locale.US, "%02d:%02d", mins, remSec)
        }

        private fun decodeXmlEntities(raw: String): String {
            val basic = raw.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
            return NUMERIC_ENTITY_REGEX.replace(basic) { m ->
                val spec = m.groupValues[1]
                val codePoint = if (spec.startsWith("x", ignoreCase = true)) {
                    spec.substring(1).toIntOrNull(16)
                } else {
                    spec.toIntOrNull(10)
                }
                if (codePoint != null && codePoint in 32..0x10FFFF && Character.isValidCodePoint(codePoint)) {
                    String(Character.toChars(codePoint))
                } else {
                    m.value
                }
            }
        }

        private fun extractMetaTag(html: String, name: String): String? {
            val m = Regex("""<meta\s+(?:name|property)=["'](?:og:)?$name["']\s+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)
            return m?.groupValues?.getOrNull(1)?.let(::decodeXmlEntities)?.trim()
        }
    }
}
