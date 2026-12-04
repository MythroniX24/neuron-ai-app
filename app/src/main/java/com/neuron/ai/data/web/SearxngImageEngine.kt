package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.web.ImageSearchHit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Meta-search image engine backed by SearXNG (`categories=images`).
 *
 * Mirrors SearXNG/Perplexica's open-source aggregation pipeline natively in Kotlin:
 * 1. Prioritizes any optional user-configured self-hosted SearXNG base URL.
 * 2. Discovers healthy public SearXNG nodes from `searx.space/data/instances.json`
 *    (6h cache) and tracks per-host cooldown circuit breakers on 429/errors so
 *    rate-limited nodes are skipped in 0ms.
 * 3. Parses both `format=json` (`img_src`, `thumbnail_src`, `engines`) and
 *    Simple-theme `<article class="result result-images">` HTML fallback.
 */
class SearxngImageEngine(
    dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    httpClient: OkHttpClient? = null,
    private val customBaseUrlProvider: () -> String = { "" }
) {
    private val io = dispatchers.io

    private val client: OkHttpClient = (httpClient ?: SearchHttp.client()).newBuilder()
        .connectTimeout(3_000, TimeUnit.MILLISECONDS)
        .readTimeout(4_000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private val hostCooldownUntilMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var discoveredInstances: List<String> = emptyList()

    @Volatile
    private var discoveredAtMs: Long = 0L

    suspend fun searchImages(
        query: String,
        count: Int = 8,
        allowIcons: Boolean = false
    ): List<ImageSearchHit> = withContext(io) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val limit = count.coerceIn(1, 16)

        val candidates = candidateInstances()
        var attempts = 0
        for (base in candidates) {
            if (attempts >= MAX_INSTANCE_ATTEMPTS) break
            val now = System.currentTimeMillis()
            val blockedUntil = hostCooldownUntilMs[base] ?: 0L
            if (blockedUntil > now) continue

            attempts++
            val hits = queryInstance(base, trimmed, limit, allowIcons)
            if (hits.isNotEmpty()) {
                return@withContext hits
            }
        }
        emptyList()
    }

    private fun candidateInstances(): List<String> {
        val custom = customBaseUrlProvider().trim().trimEnd('/')
            .takeIf { it.startsWith("https://") || it.startsWith("http://") }
        refreshPublicInstancesIfStale()
        val pool = LinkedHashSet<String>()
        if (custom != null) pool += custom
        pool.addAll(discoveredInstances)
        pool.addAll(FALLBACK_INSTANCES)
        return pool.toList()
    }

    private fun refreshPublicInstancesIfStale() {
        val now = System.currentTimeMillis()
        if (discoveredInstances.isNotEmpty() && now - discoveredAtMs < INSTANCE_REFRESH_TTL_MS) {
            return
        }
        runCatching {
            val req = Request.Builder()
                .url(SEARX_SPACE_URL)
                .header("User-Agent", BROWSER_UA)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                val body = resp.body?.string() ?: return
                val parsed = parseSearxSpaceInstances(body)
                if (parsed.isNotEmpty()) {
                    discoveredInstances = parsed
                    discoveredAtMs = now
                }
            }
        }
    }

    internal fun parseSearxSpaceInstances(body: String): List<String> = runCatching {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val instancesObj = root["instances"] as? JsonObject ?: return emptyList()
        val ranked = ArrayList<Pair<String, Double>>()
        for ((rawUrl, metaEl) in instancesObj.entries) {
            val meta = metaEl as? JsonObject ?: continue
            val networkType = (meta["network_type"] as? JsonPrimitive)?.contentOrNull
            if (networkType != null && networkType != "normal") continue
            val httpObj = meta["http"] as? JsonObject
            val statusCode = (httpObj?.get("status_code") as? JsonPrimitive)?.intOrNull ?: continue
            if (statusCode != 200) continue
            val meanTiming = (((meta["timing"] as? JsonObject)
                ?.get("search") as? JsonObject)
                ?.get("all") as? JsonObject)
                ?.get("mean")
                ?.let { (it as? JsonPrimitive)?.doubleOrNull } ?: 2.5
            if (meanTiming > 3.5) continue
            val clean = rawUrl.trim().trimEnd('/')
            if (clean.startsWith("https://")) {
                ranked += clean to meanTiming
            }
        }
        ranked.sortedBy { it.second }.take(12).map { it.first }
    }.getOrDefault(emptyList())

    private fun queryInstance(
        baseUrl: String,
        query: String,
        limit: Int,
        allowIcons: Boolean
    ): List<ImageSearchHit> {
        val jsonHttpUrl = runCatching {
            "$baseUrl/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("categories", "images")
                .addQueryParameter("format", "json")
                .addQueryParameter("safesearch", "1")
                .build()
        }.getOrNull() ?: return emptyList()

        val req = Request.Builder()
            .url(jsonHttpUrl)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "application/json,text/html;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        val responsePair = runCatching {
            client.newCall(req).execute().use { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val body = resp.body?.string().orEmpty().take(MAX_BODY_CHARS)
                Triple(code, contentType, body)
            }
        }.onFailure {
            hostCooldownUntilMs[baseUrl] = System.currentTimeMillis() + COOLDOWN_MS
            logger?.d("SearXNG-Img", "Connect fail on $baseUrl: ${it.message}")
        }.getOrNull() ?: return emptyList()

        val (code, contentType, body) = responsePair
        if (code == 429 || code == 503 || code >= 500) {
            hostCooldownUntilMs[baseUrl] = System.currentTimeMillis() + COOLDOWN_MS
            return emptyList()
        }
        if (code in 200..299 && (contentType.contains("json") || body.trimStart().startsWith("{"))) {
            val jsonHits = parseSearxngImageJson(body, limit, allowIcons)
            if (jsonHits.isNotEmpty()) return jsonHits
        }

        // Some public instances disable ?format=json (403) while serving HTML freely.
        if (code == 403 || !contentType.contains("json")) {
            val htmlHttpUrl = runCatching {
                "$baseUrl/search".toHttpUrl().newBuilder()
                    .addQueryParameter("q", query)
                    .addQueryParameter("categories", "images")
                    .addQueryParameter("safesearch", "1")
                    .build()
            }.getOrNull() ?: return emptyList()
            val htmlReq = Request.Builder()
                .url(htmlHttpUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Accept", "text/html,application/xhtml+xml")
                .get()
                .build()
            val htmlBody = runCatching {
                client.newCall(htmlReq).execute().use { r ->
                    if (r.code == 429 || !r.isSuccessful) {
                        hostCooldownUntilMs[baseUrl] = System.currentTimeMillis() + COOLDOWN_MS
                        ""
                    } else {
                        r.body?.string().orEmpty().take(MAX_BODY_CHARS)
                    }
                }
            }.getOrDefault("")
            if (htmlBody.isNotBlank()) {
                val htmlHits = parseSearxngImageHtml(query, htmlBody, limit, allowIcons)
                if (htmlHits.isNotEmpty()) return htmlHits
            }
        }

        hostCooldownUntilMs[baseUrl] = System.currentTimeMillis() + SHORT_COOLDOWN_MS
        return emptyList()
    }

    internal fun parseSearxngImageJson(
        body: String,
        limit: Int = 8,
        allowIcons: Boolean = false
    ): List<ImageSearchHit> = runCatching {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val results = root["results"] as? JsonArray ?: return emptyList()
        val out = ArrayList<ImageSearchHit>(minOf(results.size, limit))
        for (el in results) {
            val obj = el as? JsonObject ?: continue
            val pageUrl = (obj["url"] as? JsonPrimitive)?.contentOrNull
            val imgSrc = normalizeHttps((obj["img_src"] as? JsonPrimitive)?.contentOrNull)
            val thumbSrc = normalizeHttps((obj["thumbnail_src"] as? JsonPrimitive)?.contentOrNull)
            // If the canonical source or landing page is a stock-watermark domain, drop the entire
            // hit rather than falling back to a proxy thumbnail.
            if (isBlockedStockUrl(imgSrc) || isBlockedStockUrl(pageUrl) || isBlockedStockUrl(thumbSrc)) continue
            val primary = imgSrc?.takeIf { isValidImageCandidate(it, allowIcons) }
                ?: thumbSrc?.takeIf { isValidImageCandidate(it, allowIcons) }
                ?: continue
            val safeThumb = thumbSrc?.takeIf { isValidImageCandidate(it, allowIcons) }
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val engines = (obj["engines"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.joinToString(",")
                ?: (obj["engine"] as? JsonPrimitive)?.contentOrNull
                ?: "searxng"
            out += ImageSearchHit(
                url = primary,
                thumbnailUrl = safeThumb,
                title = title.take(140),
                source = "searxng:$engines"
            )
            if (out.size >= limit) break
        }
        out
    }.getOrDefault(emptyList())

    internal fun parseSearxngImageHtml(
        query: String,
        html: String,
        limit: Int = 8,
        allowIcons: Boolean = false
    ): List<ImageSearchHit> {
        val out = ArrayList<ImageSearchHit>()
        for (match in ARTICLE_IMAGE_REGEX.findAll(html)) {
            val block = match.value
            val href = normalizeHttps(HtmlText.decode(HREF_REGEX.find(block)?.groupValues?.getOrNull(1).orEmpty()))
            val thumb = normalizeHttps(HtmlText.decode(IMG_SRC_REGEX.find(block)?.groupValues?.getOrNull(1).orEmpty()))
            if (isBlockedStockUrl(href) || isBlockedStockUrl(thumb)) continue
            val primary = href?.takeIf { isDirectImageFileUrl(it, allowIcons) }
                ?: thumb?.takeIf { isValidImageCandidate(it, allowIcons) }
                ?: continue
            val title = HtmlText.decode(ALT_REGEX.find(block)?.groupValues?.getOrNull(1).orEmpty())
                .ifBlank { query }
            out += ImageSearchHit(
                url = primary,
                thumbnailUrl = thumb?.takeIf { isValidImageCandidate(it, allowIcons) },
                title = title.take(140),
                source = "searxng:html"
            )
            if (out.size >= limit) break
        }
        return out
    }

    private fun normalizeHttps(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> "https://${trimmed.substring(7)}"
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> null
        }
    }

    private fun isDirectImageFileUrl(url: String, allowIcons: Boolean): Boolean {
        if (!isValidImageCandidate(url, allowIcons)) return false
        val lower = url.substringBefore('?').lowercase()
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".png") || lower.endsWith(".webp") ||
            lower.endsWith(".gif") || lower.contains("wikimedia.org") ||
            lower.contains("mm.bing.net") || lower.contains("googleusercontent.com")
    }

    private fun isBlockedStockUrl(url: String?): Boolean {
        val lower = url?.lowercase() ?: return false
        return BLOCKED_STOCK_HOSTS.any { lower.contains(it) }
    }

    private fun isValidImageCandidate(url: String, allowIcons: Boolean): Boolean {
        if (url.length > 2_048) return false
        val lower = url.lowercase()
        if (!lower.startsWith("https://")) return false
        if (lower.contains(" ") || lower.contains("javascript:") || lower.contains("1x1")) return false
        if (!allowIcons && (lower.endsWith(".svg") || lower.contains(".svg?"))) return false
        return !isBlockedStockUrl(lower)
    }

    companion object {
        private const val SEARX_SPACE_URL = "https://searx.space/data/instances.json"
        private const val INSTANCE_REFRESH_TTL_MS = 6 * 60 * 60 * 1_000L
        private const val COOLDOWN_MS = 5 * 60 * 1_000L
        private const val SHORT_COOLDOWN_MS = 90 * 1_000L
        private const val MAX_INSTANCE_ATTEMPTS = 3
        private const val MAX_BODY_CHARS = 512 * 1024

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val ARTICLE_IMAGE_REGEX =
            Regex("""<article[^>]*class="[^"]*result-images[^"]*"[^>]*>[\s\S]*?</article>""", RegexOption.IGNORE_CASE)
        private val HREF_REGEX = Regex("""href="([^"]+)"""")
        private val IMG_SRC_REGEX = Regex("""(?:data-src|src)="(https?://[^"]+|//[^"]+)"""")
        private val ALT_REGEX = Regex("""alt="([^"]*)"""")

        private val BLOCKED_STOCK_HOSTS = listOf(
            "shutterstock.com", "gettyimages.", "istockphoto.com",
            "alamy.com", "dreamstime.com", "123rf.com", "depositphotos.com"
        )

        private val FALLBACK_INSTANCES = listOf(
            "https://baresearch.org",
            "https://searx.tiekoetter.com",
            "https://priv.au",
            "https://opnxng.com"
        )

        private const val BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
