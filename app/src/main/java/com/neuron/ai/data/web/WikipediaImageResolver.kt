package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.diagnostics.DiagnosticsLog
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.web.EntityImageResolver
import com.neuron.ai.core.web.ImageQuery
import com.neuron.ai.core.web.ImageSearchHit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** Counters the Debug console shows for the card-image pipeline. */
data class ImageResolutionStats(
    val lookups: Int = 0,
    val resolved: Int = 0,
    val misses: Int = 0,
    val failures: Int = 0
) {
    val summary: String
        get() = "$resolved resolved / $misses empty / $failures failed of $lookups lookups"
}

/**
 * Ultra-fast multi-source image resolver & search engine.
 *
 * Designed for millisecond cache hits and sub-second live lookups:
 * 1. L1 in-memory LRU cache + L2 persistent disk index cache (24h TTL).
 * 2. Parallel racing across keyless Bing Images, relevance-sorted Wikipedia
 *    PageImages, and Wikimedia Commons + DuckDuckGo Instant fallbacks.
 * 3. Token-overlap relevance scoring & low-quality/watermark/SVG filtering so
 *    collages, horizontal carousels, markdown images, and comparison cards get
 *    crisp, accurate photos cleanly.
 */
class WikipediaImageResolver(
    dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    httpClient: OkHttpClient? = null,
    private val diagnostics: DiagnosticsLog? = null,
    private val cacheFile: File? = null
) : EntityImageResolver {

    private val io = dispatchers.io

    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectionPool(ConnectionPool(12, 5, TimeUnit.MINUTES))
        .connectTimeout(3_500, TimeUnit.MILLISECONDS)
        .readTimeout(4_500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    @Serializable
    private data class StoredHit(
        val url: String,
        val thumbnailUrl: String? = null,
        val title: String = "",
        val source: String = ""
    )

    @Serializable
    private data class CacheEntry(
        val hits: List<StoredHit>,
        val atMs: Long
    )

    private val cache = object : LinkedHashMap<String, CacheEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE
    }

    @Volatile
    private var diskLoaded = false

    private val _stats = MutableStateFlow(ImageResolutionStats())
    val stats: StateFlow<ImageResolutionStats> = _stats.asStateFlow()

    override suspend fun resolve(query: String): String? =
        resolveMany(query, count = 1).firstOrNull()?.url

    /** Returns a best fallback CDN thumbnail URL if one was cached alongside [url]. */
    fun fallbackThumbnailFor(query: String): String? {
        val key = CACHE_KEY_PREFIX + ImageQuery.key(query)
        synchronized(cache) {
            return cache[key]?.hits?.firstOrNull()?.thumbnailUrl
        }
    }

    override suspend fun resolveMany(query: String, count: Int): List<ImageSearchHit> = withContext(io) {
        val baseKey = ImageQuery.key(query)
        if (baseKey.length < 2) return@withContext emptyList()
        val key = CACHE_KEY_PREFIX + baseKey
        val limit = count.coerceIn(1, 12)
        ensureDiskCacheLoaded()

        synchronized(cache) {
            cache[key]?.let { entry ->
                val fresh = System.currentTimeMillis() - entry.atMs < TTL_MS
                if (fresh && (entry.hits.size >= limit || entry.hits.isEmpty())) {
                    return@withContext entry.hits.take(limit).map {
                        ImageSearchHit(it.url, it.thumbnailUrl, it.title, it.source)
                    }
                }
            }
        }

        _stats.value = _stats.value.copy(lookups = _stats.value.lookups + 1)

        val variants = ImageQuery.variants(query, limit = 3)
        val primaryQuery = variants.firstOrNull() ?: query.trim()
        val allowIcons = ICON_QUERY_REGEX.containsMatchIn(query)

        var failed = false
        val collected = coroutineScope {
            val bingDeferred = async {
                runCatching { lookupBingImages(primaryQuery, count = maxOf(limit * 2, 10), allowIcons) }
                    .onFailure {
                        failed = true
                        logger?.w("Images", "Bing image lookup failed for \"$primaryQuery\"", it)
                    }
                    .getOrDefault(emptyList())
            }
            val wikiDeferred = async {
                runCatching { lookupWikipedia(primaryQuery, count = 4, allowIcons) }
                    .onFailure {
                        failed = true
                        logger?.w("Images", "Wikipedia image lookup failed for \"$primaryQuery\"", it)
                    }
                    .getOrDefault(emptyList())
            }

            val bingHits = bingDeferred.await()
            val wikiHits = wikiDeferred.await()
            mergeAndRankHits(primaryQuery, limit, wikiHits, bingHits)
        }.toMutableList()

        // Fast fallback if primary phrase produced nothing: try simplified query + Openverse + Commons + DDG
        if (collected.isEmpty()) {
            val fallbackVariant = variants.drop(1).lastOrNull() ?: primaryQuery
            val secondary = coroutineScope {
                val bingSimp = async {
                    if (fallbackVariant != primaryQuery) {
                        runCatching { lookupBingImages(fallbackVariant, maxOf(limit * 2, 8), allowIcons) }
                            .getOrDefault(emptyList())
                    } else emptyList()
                }
                val openverse = async {
                    runCatching { lookupOpenverse(fallbackVariant, count = 4, allowIcons) }
                        .getOrDefault(emptyList())
                }
                val commons = async {
                    runCatching { lookupWikimediaCommons(fallbackVariant, count = 4, allowIcons) }
                        .getOrDefault(emptyList())
                }
                val ddg = async {
                    runCatching { lookupDuckDuckGoInstant(fallbackVariant) }.getOrNull()
                }
                buildList {
                    addAll(bingSimp.await())
                    addAll(openverse.await())
                    addAll(commons.await())
                    ddg.await()?.let { url ->
                        add(ImageSearchHit(url = url, title = fallbackVariant, source = "duckduckgo"))
                    }
                }
            }
            collected.addAll(rankAndFilterHits(fallbackVariant, secondary).take(limit))
        }

        val finalHits = collected.take(limit)
        synchronized(cache) {
            cache[key] = CacheEntry(
                hits = finalHits.map { StoredHit(it.url, it.thumbnailUrl, it.title, it.source) },
                atMs = System.currentTimeMillis()
            )
            persistCacheSnapshot()
        }

        _stats.value = _stats.value.let { current ->
            when {
                finalHits.isNotEmpty() -> current.copy(resolved = current.resolved + 1)
                failed -> current.copy(failures = current.failures + 1)
                else -> current.copy(misses = current.misses + 1)
            }
        }
        if (finalHits.isNotEmpty()) {
            diagnostics?.log("IMAGE", "resolved \"$query\"", "${finalHits.size} hit(s) via ${finalHits.first().source}")
        } else {
            diagnostics?.log("IMAGE", "no image for \"$query\"", variants.joinToString(" | "))
        }
        finalHits
    }

    /**
     * Merges Wikipedia canonical hits + Bing diverse photo hits:
     * - If count == 1 and Wikipedia's top relevance-sorted entity matches strongly, put Wikipedia first.
     * - Prefer Bing's crisp multi-photo results for scenes, collages, interiors, food, nature, galleries.
     */
    private fun mergeAndRankHits(
        query: String,
        requestedCount: Int,
        wikiHits: List<ImageSearchHit>,
        bingHits: List<ImageSearchHit>
    ): List<ImageSearchHit> {
        val combined = ArrayList<ImageSearchHit>(wikiHits.size + bingHits.size)
        val qTokens = queryTokens(query)
        val topWiki = wikiHits.firstOrNull()
        val wikiStrongMatch = topWiki != null &&
            qTokens.isNotEmpty() &&
            qTokens.all { tok -> topWiki.title.lowercase().contains(tok) } &&
            !SCENE_QUERY_REGEX.containsMatchIn(query)

        if (requestedCount == 1 && wikiStrongMatch && topWiki != null) {
            combined.add(topWiki)
            combined.addAll(rankAndFilterHits(query, bingHits))
            combined.addAll(rankAndFilterHits(query, wikiHits.drop(1)))
        } else {
            val ranked = rankAndFilterHits(query, bingHits + wikiHits)
            if (wikiStrongMatch && topWiki != null && ranked.none { it.url == topWiki.url }) {
                combined.add(topWiki)
            }
            combined.addAll(ranked)
        }
        return deduplicateHits(combined)
    }

    private fun rankAndFilterHits(query: String, hits: List<ImageSearchHit>): List<ImageSearchHit> {
        if (hits.isEmpty()) return emptyList()
        val qTokens = queryTokens(query)
        val scored = hits.map { hit ->
            val overlap = countTokenMatches(qTokens, hit.title, hit.url)
            val baseScore = scoreCandidate(qTokens, hit.title, hit.url)
            ScoredWithOverlap(hit = hit, overlap = overlap, score = baseScore)
        }
        val matched = scored.filter { it.overlap > 0 }
        val pool = if (matched.isNotEmpty()) matched else scored.filter { it.score > 0 }
        return deduplicateHits(
            pool.sortedByDescending { it.score }.map { it.hit }
        )
    }

    private fun lookupBingImages(query: String, count: Int, allowIcons: Boolean): List<ImageSearchHit> {
        val httpUrl = runCatching {
            "https://www.bing.com/images/async".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("first", "0")
                .addQueryParameter("count", (count + 4).coerceAtMost(24).toString())
                .addQueryParameter("adlt", "moderate")
                .build()
        }.getOrNull() ?: return emptyList()

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", DESKTOP_BROWSER_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        val html = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string() ?: return emptyList()
            if (body.length > MAX_HTML_CHARS) body.take(MAX_HTML_CHARS) else body
        }

        return parseBingImageAsyncHtml(query, html, count, allowIcons)
    }

    internal fun parseBingImageAsyncHtml(
        query: String,
        html: String,
        count: Int = 8,
        allowIcons: Boolean = false
    ): List<ImageSearchHit> {
        val hits = ArrayList<ScoredWithOverlap>()
        val qTokens = queryTokens(query)

        val rawMatches = (BING_M_ATTR_REGEX.findAll(html) + BING_M_ATTR_SINGLE_REGEX.findAll(html)).toList()
        for (match in rawMatches) {
            val rawJson = HtmlText.decode(match.groupValues[1])
            val obj = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: continue
            val murl = (obj["murl"] as? JsonPrimitive)?.contentOrNull?.trim()
            val turl = (obj["turl"] as? JsonPrimitive)?.contentOrNull?.trim()
            val desc = (obj["t"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (obj["desc"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: query

            val bestPrimary = when {
                murl != null && isSafeImageUrl(murl, allowIcons) && !isBlockedStockDomain(murl) -> murl
                turl != null && isSafeImageUrl(turl, allowIcons) -> turl
                else -> null
            } ?: continue
            val safeThumb = turl?.takeIf { isSafeImageUrl(it, allowIcons) }
            val overlap = countTokenMatches(qTokens, desc, bestPrimary)
            val score = scoreCandidate(qTokens, desc, bestPrimary) + (if (safeThumb != null) 2 else 0)
            hits += ScoredWithOverlap(
                hit = ImageSearchHit(
                    url = bestPrimary,
                    thumbnailUrl = safeThumb,
                    title = desc.take(120),
                    source = "bing-images"
                ),
                overlap = overlap,
                score = score
            )
        }

        // Secondary extraction only for real result thumbnails (ignore tiny 38x38 InlineBlock suggestion pills!)
        if (hits.isEmpty()) {
            for (match in BING_TSE_IMG_REGEX.findAll(html)) {
                val url = HtmlText.decode(match.groupValues[1]).trim()
                val lower = url.lowercase()
                if (lower.contains("pid=inlineblock") || lower.contains("&w=38") || lower.contains("&w=42")) {
                    continue
                }
                if (isSafeImageUrl(url, allowIcons)) {
                    val overlap = countTokenMatches(qTokens, query, url)
                    hits += ScoredWithOverlap(
                        hit = ImageSearchHit(url = url, thumbnailUrl = url, title = query, source = "bing-thumb"),
                        overlap = overlap,
                        score = scoreCandidate(qTokens, query, url)
                    )
                    if (hits.size >= count) break
                }
            }
        }

        val matched = hits.filter { it.overlap > 0 }
        val pool = if (matched.isNotEmpty()) matched else hits.filter { it.score > 0 }
        return deduplicateHits(
            pool.sortedByDescending { it.score }.map { it.hit }
        ).take(count)
    }

    private fun lookupWikipedia(query: String, count: Int, allowIcons: Boolean): List<ImageSearchHit> {
        val httpUrl = runCatching {
            "https://en.wikipedia.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("format", "json")
                .addQueryParameter("formatversion", "2")
                .addQueryParameter("generator", "search")
                .addQueryParameter("gsrsearch", query)
                .addQueryParameter("gsrlimit", "5")
                .addQueryParameter("prop", "pageimages")
                .addQueryParameter("piprop", "thumbnail")
                .addQueryParameter("pithumbsize", "800")
                .addQueryParameter("pilicense", "any")
                .build()
        }.getOrNull() ?: return emptyList()

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string() ?: return emptyList()
            if (body.length > MAX_BODY_CHARS) return emptyList()
            return parseWikipediaThumbnails(body, count, allowIcons)
        }
    }

    internal fun parseWikipediaThumbnails(
        body: String,
        count: Int = 4,
        allowIcons: Boolean = false
    ): List<ImageSearchHit> = runCatching {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val query = root["query"] as? JsonObject ?: return emptyList()
        val pages = query["pages"] as? JsonArray ?: return emptyList()
        // Sort by MediaWiki search relevance `index` so pageid ordering never picks a wrong hit.
        pages.mapNotNull { it as? JsonObject }
            .sortedBy { (it["index"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE }
            .mapNotNull { obj ->
                val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val thumbnail = obj["thumbnail"] as? JsonObject ?: return@mapNotNull null
                val source = (thumbnail["source"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?: return@mapNotNull null
                val w = (thumbnail["width"] as? JsonPrimitive)?.intOrNull ?: 0
                val h = (thumbnail["height"] as? JsonPrimitive)?.intOrNull ?: 0
                if (!allowIcons && (w in 1..63 || h in 1..63)) return@mapNotNull null
                if (!isSafeImageUrl(source, allowIcons)) return@mapNotNull null
                ImageSearchHit(
                    url = source,
                    thumbnailUrl = source,
                    title = title,
                    source = "wikipedia"
                )
            }
            .take(count)
    }.getOrDefault(emptyList())

    private fun lookupWikimediaCommons(query: String, count: Int, allowIcons: Boolean): List<ImageSearchHit> {
        val httpUrl = runCatching {
            "https://commons.wikimedia.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("format", "json")
                .addQueryParameter("formatversion", "2")
                .addQueryParameter("generator", "search")
                .addQueryParameter("gsrnamespace", "6")
                .addQueryParameter("gsrsearch", query)
                .addQueryParameter("gsrlimit", "5")
                .addQueryParameter("prop", "imageinfo")
                .addQueryParameter("iiprop", "url|mime|size")
                .addQueryParameter("iiurlwidth", "800")
                .build()
        }.getOrNull() ?: return emptyList()

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string() ?: return emptyList()
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
            val q = root["query"] as? JsonObject ?: return emptyList()
            val pages = q["pages"] as? JsonArray ?: return emptyList()
            return pages.mapNotNull { it as? JsonObject }
                .sortedBy { (it["index"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE }
                .mapNotNull { page ->
                    val info = (page["imageinfo"] as? JsonArray)?.firstOrNull() as? JsonObject
                        ?: return@mapNotNull null
                    val mime = (info["mime"] as? JsonPrimitive)?.contentOrNull?.lowercase().orEmpty()
                    if (!mime.startsWith("image/") || (!allowIcons && mime.contains("svg"))) return@mapNotNull null
                    val url = (info["thumburl"] as? JsonPrimitive)?.contentOrNull
                        ?: (info["url"] as? JsonPrimitive)?.contentOrNull
                        ?: return@mapNotNull null
                    if (!isSafeImageUrl(url, allowIcons)) return@mapNotNull null
                    val rawTitle = (page["title"] as? JsonPrimitive)?.contentOrNull
                        ?.removePrefix("File:")?.substringBeforeLast('.') ?: query
                    ImageSearchHit(url = url, thumbnailUrl = url, title = rawTitle, source = "wikimedia")
                }
                .take(count)
        }
    }

    /** Openverse open-licensed image search JSON API fallback. */
    private fun lookupOpenverse(query: String, count: Int, allowIcons: Boolean): List<ImageSearchHit> {
        val httpUrl = runCatching {
            "https://api.openverse.org/v1/images/".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("page_size", count.coerceIn(1, 10).toString())
                .build()
        }.getOrNull() ?: return emptyList()

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string() ?: return emptyList()
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
            val results = root["results"] as? JsonArray ?: return emptyList()
            return results.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return@mapNotNull null
                val thumb = (obj["thumbnail"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?.takeIf { isSafeImageUrl(it, allowIcons) }
                if (!isSafeImageUrl(url, allowIcons)) return@mapNotNull null
                val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                ImageSearchHit(url = url, thumbnailUrl = thumb ?: url, title = title, source = "openverse")
            }.take(count)
        }
    }

    /** Secondary fallback via DuckDuckGo Instant Answer API. */
    private fun lookupDuckDuckGoInstant(query: String): String? {
        val httpUrl = runCatching {
            "https://api.duckduckgo.com/".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("format", "json")
                .addQueryParameter("no_redirect", "1")
                .addQueryParameter("no_html", "1")
                .build()
        }.getOrNull() ?: return null

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", DESKTOP_BROWSER_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string() ?: return null
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            val img = (root["Image"] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!img.isNullOrBlank()) {
                val fullUrl = if (img.startsWith("http")) img else "https://duckduckgo.com$img"
                if (isSafeImageUrl(fullUrl, allowIcons = false)) return fullUrl
            }
        }
        return null
    }

    private fun countTokenMatches(queryTokens: List<String>, title: String, url: String): Int {
        if (queryTokens.isEmpty()) return 0
        val hay = "$title $url".lowercase()
        return queryTokens.count { tok -> hay.contains(tok) }
    }

    private fun scoreCandidate(queryTokens: List<String>, title: String, url: String): Int {
        var score = 0
        val lowerTitle = title.lowercase()
        val lowerUrl = url.lowercase()
        var matches = 0
        for (tok in queryTokens) {
            val inTitle = lowerTitle.contains(tok)
            val inUrl = lowerUrl.contains(tok)
            if (inTitle || inUrl) {
                matches++
                score += if (inTitle) 6 else 4
            }
        }
        if (queryTokens.isNotEmpty() && matches == 0) {
            score -= 25
        } else if (queryTokens.size > 1 && matches == queryTokens.size) {
            score += 8
        }
        if (lowerUrl.contains(".jpg") || lowerUrl.contains(".jpeg") || lowerUrl.contains(".webp")) score += 2
        if (lowerUrl.contains("wikimedia.org") || lowerUrl.contains("unsplash.com") ||
            lowerUrl.contains("pexels.com") || lowerUrl.contains("mm.bing.net") ||
            lowerUrl.contains("staticflickr.com")
        ) {
            score += 3
        }
        if (lowerUrl.contains("favicon") || lowerUrl.contains("sprite") ||
            lowerUrl.contains("placeholder") || lowerUrl.contains("avatar_default")
        ) {
            score -= 10
        }
        return score
    }

    private fun queryTokens(query: String): List<String> =
        query.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }

    private fun deduplicateHits(hits: List<ImageSearchHit>): List<ImageSearchHit> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<ImageSearchHit>(hits.size)
        for (hit in hits) {
            val stem = hit.url.substringBefore('#').lowercase()
            if (seen.add(stem)) out += hit
        }
        return out
    }

    private fun isBlockedStockDomain(url: String): Boolean {
        val lower = url.lowercase()
        return WATERMARK_DOMAINS.any { lower.contains(it) }
    }

    private fun isSafeImageUrl(url: String, allowIcons: Boolean): Boolean {
        if (url.length > 2_048) return false
        val lower = url.lowercase()
        if (!lower.startsWith("https://")) return false
        if (lower.contains(" ") || lower.contains("javascript:") || lower.contains("1x1")) return false
        if (!allowIcons && (lower.endsWith(".svg") || lower.contains(".svg?"))) return false
        return true
    }

    private fun ensureDiskCacheLoaded() {
        if (diskLoaded) return
        diskLoaded = true
        val file = cacheFile ?: return
        if (!file.exists()) return
        runCatching {
            val loaded = json.decodeFromString<Map<String, CacheEntry>>(file.readText())
            val now = System.currentTimeMillis()
            synchronized(cache) {
                loaded.forEach { (k, v) ->
                    if (now - v.atMs < TTL_MS && v.hits.isNotEmpty() && !cache.containsKey(k)) {
                        cache[k] = v
                    }
                }
            }
        }
    }

    private fun persistCacheSnapshot() {
        val file = cacheFile ?: return
        runCatching {
            val nonEmpty = cache.entries
                .filter { it.value.hits.isNotEmpty() }
                .take(MAX_CACHE)
                .associate { it.key to it.value }
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(nonEmpty))
        }
    }

    private data class ScoredWithOverlap(val hit: ImageSearchHit, val overlap: Int, val score: Int)

    companion object {
        private const val CACHE_KEY_PREFIX = "v2:"
        private const val MAX_CACHE = 256
        private const val MAX_BODY_CHARS = 512 * 1024
        private const val MAX_HTML_CHARS = 450 * 1024
        private const val TTL_MS = 24 * 60 * 60 * 1_000L
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        private val STOP_WORDS = setOf("of", "the", "and", "in", "on", "at", "for", "to", "by", "with", "from", "photo", "photos", "image", "images", "picture")
        private val BING_M_ATTR_REGEX = Regex("""m="(\{[^"]*?murl[^"]*?\})"""")
        private val BING_M_ATTR_SINGLE_REGEX = Regex("""m='(\{[^']*?murl[^']*?\})'""")
        private val BING_TSE_IMG_REGEX = Regex("""src="(https://tse\d+\.mm\.bing\.net/th\?[^"]+)"""")
        private val ICON_QUERY_REGEX = Regex("""(?i)\b(logo|flag|icon|emblem|symbol|badge)\b""")
        private val SCENE_QUERY_REGEX = Regex("""(?i)\b(garden|interior|room|collage|aesthetic|wallpaper|cozy|kitchen|sunset|landscape|beach|mountain|food|recipe|style|outfit|design)\b""")
        private val WATERMARK_DOMAINS = listOf(
            "shutterstock.com", "gettyimages.", "istockphoto.com",
            "alamy.com", "dreamstime.com", "123rf.com", "depositphotos.com"
        )

        private const val USER_AGENT =
            "NeuronAI/1.4 (https://github.com/MythroniX24/neuron-ai-app; android-client)"
        private const val DESKTOP_BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
