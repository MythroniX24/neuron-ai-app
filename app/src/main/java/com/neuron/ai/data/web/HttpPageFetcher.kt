package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.web.PageContent
import com.neuron.ai.core.web.PageFetchOutcome
import com.neuron.ai.core.web.PageFetcher
import com.neuron.ai.core.web.PageImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Real HTTP page fetcher with readable-text extraction. Bounded: size caps,
 * connect/read timeouts, 3-redirect limit, SSRF guard on every hop & DNS resolution,
 * UTF-8 only best-effort. Binary or non-HTML content yields null — callers treat it as "unavailable".
 */
class HttpPageFetcher(
    dispatchers: DispatcherProvider,
    httpClient: OkHttpClient? = null,
    private val enforcePublicNetwork: Boolean = (httpClient == null)
) : PageFetcher {

    private val io = dispatchers.io
    private val client: OkHttpClient = SafeHttp.newClient(
        base = httpClient,
        connectTimeoutSec = 6L,
        readTimeoutSec = 12L,
        enforcePublicNetwork = enforcePublicNetwork
    )

    private data class CachedPageEntry(
        val outcome: PageFetchOutcome,
        val expiresAtMs: Long
    )

    private val pageCache = object : LinkedHashMap<String, CachedPageEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedPageEntry>?): Boolean =
            size > 32
    }

    override suspend fun fetch(url: String, maxChars: Int): PageContent? =
        (fetchDetailed(url, maxChars) as? PageFetchOutcome.Success)?.content

    override suspend fun fetchDetailed(url: String, maxChars: Int): PageFetchOutcome = withContext(io) {
        val cacheKey = "${url.trim()}|$maxChars"
        val nowMs = System.currentTimeMillis()
        synchronized(pageCache) {
            pageCache[cacheKey]?.let { hit ->
                if (nowMs < hit.expiresAtMs) return@withContext hit.outcome
            }
        }
        try {
            val result = SafeHttp.executeGet(
                client = client,
                rawUrl = url,
                enforcePublicNetwork = enforcePublicNetwork,
                maxRedirects = SafeHttp.MAX_REDIRECTS,
                configureRequest = {
                    header("User-Agent", USER_AGENT)
                    header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
                }
            ) { response ->
                val contentType = response.header("Content-Type") ?: ""
                if (contentType.contains("image/") ||
                    contentType.contains("application/pdf") ||
                    contentType.contains("application/octet-stream") ||
                    contentType.contains("video/") ||
                    contentType.contains("audio/")
                ) {
                    return@executeGet SafeHttp.HopOutcome.Blocked("Unsupported content type")
                }
                // Read at most ~512 KB then stop — never buffer huge pages.
                val source = response.body?.source()
                    ?: return@executeGet SafeHttp.HopOutcome.NetworkError("Empty response body")
                val buffer = okio.Buffer()
                val read = runCatching {
                    source.request(MAX_PAGE_BYTES)
                    buffer.write(source.buffer, minOf(source.buffer.size, MAX_PAGE_BYTES))
                }
                if (read.isFailure) return@executeGet SafeHttp.HopOutcome.NetworkError("Read failed")
                val html = runCatching { buffer.readUtf8() }.getOrNull()
                    ?: return@executeGet SafeHttp.HopOutcome.NetworkError("UTF-8 decode failed")

                val title = HtmlText.extractTitle(html)
                val extracted = HtmlText.extractText(html, maxChars)
                val needsJs = HtmlText.looksLikeJsShell(html, extracted)
                val finalText = when {
                    needsJs && extracted.isBlank() ->
                        "[NEEDS_JS_RENDER] This page requires client-side JavaScript rendering. " +
                            "Use browser.open on $url if interactive/JS rendering is needed."
                    needsJs ->
                        "$extracted\n\n[NEEDS_JS_RENDER: Page appears JavaScript-heavy; use browser.open if key content is missing.]"
                    else -> extracted
                }
                val finalUrl = response.request.url.toString()
                val images = HtmlText.extractImages(html, finalUrl)
                if (finalText.isBlank() && images.isEmpty()) {
                    return@executeGet SafeHttp.HopOutcome.Blocked("No readable content or images")
                }
                val pageText = finalText.ifBlank {
                    "[No readable text; ${images.size} image(s) found on page. Use image.analyze with this URL.]"
                }
                SafeHttp.HopOutcome.Responded(
                    PageContent(
                        url = finalUrl,
                        title = title,
                        text = pageText,
                        truncated = finalText.length >= maxChars,
                        images = images
                    )
                )
            }
            val finalOutcome = when (result) {
                is SafeHttp.HopOutcome.Responded -> PageFetchOutcome.Success(result.value)
                is SafeHttp.HopOutcome.HttpError -> PageFetchOutcome.HttpError(result.code)
                is SafeHttp.HopOutcome.Blocked -> PageFetchOutcome.BlockedOrInvalid
                is SafeHttp.HopOutcome.NetworkError -> PageFetchOutcome.TransientFailure
            }
            if (finalOutcome is PageFetchOutcome.Success) {
                synchronized(pageCache) {
                    pageCache[cacheKey] = CachedPageEntry(finalOutcome, System.currentTimeMillis() + PAGE_CACHE_TTL_MS)
                }
            }
            finalOutcome
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            PageFetchOutcome.TransientFailure
        }
    }

    companion object {
        private const val MAX_PAGE_BYTES = 256L * 1024L
        private const val PAGE_CACHE_TTL_MS = 15L * 60L * 1000L
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0 Mobile Safari/537.36"
    }
}

/**
 * Shared OkHttp client for keyless HTML search endpoints (DDG/Bing/Mojeek):
 * browser-like UA, bounded timeouts. No keys, no accounts — the request goes
 * out from the user's own device/network.
 */
internal object SearchHttp {
    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", USER_AGENT)
                        .build()
                )
            }
            .build()
    }

    fun client(): OkHttpClient = sharedClient

    private const val USER_AGENT = HttpPageFetcher.USER_AGENT
}

/**
 * Dependency-free HTML → readable text reduction: drops script/style/noscript,
 * converts block tags to newlines, strips remaining tags, decodes entities,
 * collapses whitespace. Not a full DOM — deliberately, for mobile memory.
 */
object HtmlText {

    fun extractTitle(html: String): String? {
        val match = Regex("(?is)<title[^>]*>(.*?)</title>").find(html) ?: return null
        return decode(match.groupValues[1]).trim().take(200).ifBlank { null }
    }

    /** Inline fragment → plain text: tags stripped, entities decoded, whitespace collapsed. */
    fun fragmentText(html: String, maxChars: Int): String {
        var s = Regex("(?is)<[^>]+>").replace(html, " ")
        s = decode(s)
        s = s.replace(Regex("\\s+"), " ").trim()
        return if (s.length > maxChars) s.take(maxChars) + "…" else s
    }

    fun extractText(html: String, maxChars: Int): String {
        val metaSummary = extractMetaSummary(html)
        var s = html
        s = Regex("(?is)<(script|style|noscript|svg|head|nav|footer)[^>]*>.*?</\\1>").replace(s, " ")
        // Preserve simple HTML tables as pipe-separated Markdown rows
        s = Regex("(?is)<tr[^>]*>(.*?)</tr>").replace(s) { rowMatch ->
            val cells = Regex("(?is)<(?:td|th)[^>]*>(.*?)</(?:td|th)>")
                .findAll(rowMatch.groupValues[1])
                .map { fragmentText(it.groupValues[1], 120).replace("|", "/") }
                .filter { it.isNotBlank() }
                .toList()
            if (cells.isNotEmpty()) "\n| ${cells.joinToString(" | ")} |\n" else "\n"
        }
        s = Regex("(?is)<(br|/p|/div|/h[1-6]|/li|/blockquote|/pre|/section|/article)[^>]*>")
            .replace(s, "\n")
        s = Regex("(?is)<[^>]+>").replace(s, " ")
        s = decode(s)
        s = s.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
        val bodyText = s.replace(Regex("\\n\\s*\\n+"), "\n")
            .lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .trim()
        val combined = if (!metaSummary.isNullOrBlank() && bodyText.length < 300) {
            "$metaSummary\n\n$bodyText".trim()
        } else {
            bodyText
        }
        return if (combined.length > maxChars) combined.take(maxChars) + " …[truncated]" else combined
    }

    fun looksLikeJsShell(html: String, extractedText: String): Boolean {
        if (extractedText.length > 500) return false
        val lower = html.lowercase()
        val textLower = extractedText.lowercase()
        return textLower.contains("enable javascript") ||
            textLower.contains("javascript is required") ||
            textLower.contains("checking your browser") ||
            textLower.contains("just a moment") ||
            (extractedText.length < 180 && (lower.contains("id=\"root\"") || lower.contains("id=\"__next\"") || lower.contains("id=\"app\"")))
    }

    private fun extractMetaSummary(html: String): String? {
        val m = Regex(
            """<meta\s+(?:name|property)=["'](?:og:description|description)["']\s+content=["']([^"']{15,400})["']""",
            RegexOption.IGNORE_CASE
        ).find(html) ?: return null
        return decode(m.groupValues[1]).trim().takeIf { it.isNotBlank() }
    }

    /**
     * Extracts real image URLs from HTML markup: `<img>` tags (src, lazy
     * data-src/data-original/data-lazy-src, srcset largest candidate) plus
     * OpenGraph/Twitter image meta tags. Relative URLs resolve against
     * [baseUrl]; data:/javascript:/blob: URLs are dropped; results are
     * de-duplicated and capped at [limit]. Pure so it is unit tested.
     */
    fun extractImages(html: String, baseUrl: String, limit: Int = 24): List<PageImage> {
        val max = limit.coerceIn(1, 60)
        val out = ArrayList<PageImage>(minOf(max, 24))
        val seen = HashSet<String>()

        fun add(rawUrl: String?, alt: String? = null, source: String? = null, width: Int? = null, height: Int? = null) {
            if (out.size >= max) return
            val resolved = resolveImageUrl(baseUrl, rawUrl) ?: return
            val key = resolved.substringBefore('#').lowercase()
            if (!seen.add(key)) return
            out.add(
                PageImage(
                    url = resolved,
                    alt = alt?.takeIf { it.isNotBlank() }?.take(300),
                    source = source,
                    width = width,
                    height = height
                )
            )
        }

        // OpenGraph / Twitter card images first: usually the hero/primary image.
        for (meta in IMG_META_TAG_REGEX.findAll(html)) {
            val attrs = parseAttributes(meta.groupValues[1])
            val property = (attrs["property"] ?: attrs["name"]).orEmpty().lowercase()
            if (property in IMAGE_META_PROPERTIES) {
                add(attrs["content"], source = property)
            }
        }

        for (match in IMG_TAG_REGEX.findAll(html)) {
            if (out.size >= max) break
            val attrs = parseAttributes(match.groupValues[1])
            val raw = attrs["data-src"]
                ?: attrs["data-original"]
                ?: attrs["data-lazy-src"]
                ?: attrs["data-url"]
                ?: largestSrcsetCandidate(attrs["data-srcset"])
                ?: largestSrcsetCandidate(attrs["srcset"])
                ?: attrs["src"]
            val alt = attrs["alt"]?.let { decode(it).trim() }
            val width = attrs["width"]?.toIntOrNull()?.takeIf { it in 1..100_000 }
            val height = attrs["height"]?.toIntOrNull()?.takeIf { it in 1..100_000 }
            add(raw, alt = alt, source = "img", width = width, height = height)
        }
        return out
    }

    private val IMG_TAG_REGEX = Regex("(?is)<img\\b([^>]*)>")
    private val IMG_META_TAG_REGEX = Regex("(?is)<meta\\b([^>]*)>")
    private val ATTR_REGEX = Regex(
        """([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))"""
    )
    private val IMAGE_META_PROPERTIES = setOf(
        "og:image", "og:image:url", "og:image:secure_url",
        "twitter:image", "twitter:image:src"
    )

    private fun parseAttributes(raw: String): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        while (i < raw.length) {
            val m = ATTR_REGEX.find(raw, i) ?: break
            val name = m.groupValues[1].lowercase()
            val value = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
            if (name.isNotBlank() && name !in out) out[name] = decode(value).trim()
            i = m.range.last + 1
        }
        return out
    }

    private fun largestSrcsetCandidate(srcset: String?): String? {
        if (srcset.isNullOrBlank()) return null
        var bestUrl: String? = null
        var bestScore = -1.0
        // Split tolerant of commas inside URLs by scanning descriptor tokens.
        srcset.split(Regex(""",(?=\s*(?:(?:https?:)?//|[^,\s]+\s+\d))"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .forEach { candidate ->
                val parts = candidate.split(Regex("\\s+")).filter { it.isNotBlank() }
                val url = parts.firstOrNull() ?: return@forEach
                val descriptor = parts.drop(1).firstOrNull().orEmpty().lowercase()
                val score = when {
                    descriptor.endsWith("w") -> descriptor.dropLast(1).toDoubleOrNull() ?: 0.0
                    descriptor.endsWith("x") -> (descriptor.dropLast(1).toDoubleOrNull() ?: 0.0) * 1_000.0
                    else -> 1.0
                }
                if (score >= bestScore) {
                    bestScore = score
                    bestUrl = url
                }
            }
        return bestUrl
    }

    private fun resolveImageUrl(baseUrl: String, rawUrl: String?): String? {
        val raw = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (raw.startsWith("data:", true) || raw.startsWith("blob:", true) ||
            raw.startsWith("javascript:", true) || raw.startsWith("#")
        ) return null
        val resolved = runCatching {
            val cleaned = raw.replace(" ", "%20")
            java.net.URI(baseUrl).resolve(cleaned).toString()
        }.getOrNull() ?: return null
        return resolved.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    private val entities = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"",
        "apos" to "'", "nbsp" to " ", "mdash" to "—", "ndash" to "–",
        "hellip" to "…", "rsquo" to "’", "lsquo" to "‘",
        "ldquo" to "“", "rdquo" to "”", "copy" to "©",
        "trade" to "™", "reg" to "®", "euro" to "€", "pound" to "£",
        "yen" to "¥", "cent" to "¢", "deg" to "°", "plusmn" to "±",
        "bull" to "•", "times" to "×", "divide" to "÷"
    )

    /** Numeric + common named entities; unknown entities are preserved. */
    fun decode(text: String): String {
        var s = Regex("&#x([0-9A-Fa-f]+);").replace(text) {
            it.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: it.value
        }
        s = Regex("&#(\\d+);").replace(s) {
            it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: it.value
        }
        s = Regex("&([a-zA-Z]+);").replace(s) { m ->
            entities[m.groupValues[1].lowercase()] ?: m.value
        }
        return s
    }
}
