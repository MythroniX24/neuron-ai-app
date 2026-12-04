package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.diagnostics.DiagnosticsLog
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.web.EntityImageResolver
import com.neuron.ai.core.web.ImageQuery
import com.neuron.ai.core.web.ImageSearchHit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private val cacheFile: File? = null,
    private val searxngEngine: SearxngImageEngine? = null
) : EntityImageResolver {

    private val io = dispatchers.io

    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectionPool(ConnectionPool(12, 5, TimeUnit.MINUTES))
        .connectTimeout(3_500, TimeUnit.MILLISECONDS)
        .readTimeout(4_500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private val probeClient: OkHttpClient = client.newBuilder()
        .connectTimeout(1_000, TimeUnit.MILLISECONDS)
        .readTimeout(1_200, TimeUnit.MILLISECONDS)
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
            val searxDeferred = async {
                if (searxngEngine != null) {
                    runCatching { searxngEngine.searchImages(primaryQuery, count = maxOf(limit * 2, 10), allowIcons) }
                        .onFailure { logger?.w("Images", "SearXNG lookup failed for \"$primaryQuery\"", it) }
                        .getOrDefault(emptyList())
                } else emptyList()
            }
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
            val wikidataDeferred = async {
                if (!SCENE_QUERY_REGEX.containsMatchIn(query)) {
                    runCatching { lookupWikidataEntityImage(primaryQuery, allowIcons) }
                        .getOrDefault(emptyList())
                } else emptyList()
            }

            val searxHits = searxDeferred.await()
            val bingHits = bingDeferred.await()
            val wikiHits = wikiDeferred.await()
            val wikidataHits = wikidataDeferred.await()
            mergeAndRankHybridHits(
                query = primaryQuery,
                requestedCount = limit,
                searxHits = searxHits,
                wikidataHits = wikidataHits,
                wikiHits = wikiHits,
                bingHits = bingHits
            )
        }.toMutableList()

        // Fast fallback if primary phrase produced nothing: try simplified query + Openverse + Commons + DDG
        if (collected.isEmpty()) {
            val fallbackVariant = variants.drop(1).lastOrNull() ?: primaryQuery
            val secondary = coroutineScope {
                val searxSimp = async {
                    if (searxngEngine != null && fallbackVariant != primaryQuery) {
                        runCatching { searxngEngine.searchImages(fallbackVariant, maxOf(limit * 2, 8), allowIcons) }
                            .getOrDefault(emptyList())
                    } else emptyList()
                }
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
                    addAll(searxSimp.await())
                    addAll(bingSimp.await())
                    addAll(openverse.await())
                    addAll(commons.await())
                    ddg.await()?.let { url ->
                        add(ImageSearchHit(url = url, title = fallbackVariant, source = "duckduckgo"))
                    }
                }
            }
            collected.addAll(rankAndFilterHits(fallbackVariant, secondary).take(limit + 3))
        }

        // Fast parallel URL liveness verification on top unverified hits (promotes working thumb or drops 404/HTML)
        val verifiedHits = verifyReachableHits(collected.take(limit + 3)).take(limit)
        val finalHits = if (verifiedHits.isNotEmpty()) verifiedHits else collected.take(limit)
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
     * Cross-engine hybrid merge & consensus reranking:
     * - If count == 1 and Wikidata P18 / Wikipedia canonical entity strongly matches all query tokens,
     *   prefer canonical portrait first (zero identity mismatch!).
     * - Rewards hits appearing across multiple engines (SearXNG + Bing / Wiki consensus).
     */
    internal fun mergeAndRankHybridHits(
        query: String,
        requestedCount: Int,
        searxHits: List<ImageSearchHit>,
        wikidataHits: List<ImageSearchHit>,
        wikiHits: List<ImageSearchHit>,
        bingHits: List<ImageSearchHit>
    ): List<ImageSearchHit> {
        val qTokens = queryTokens(query)
        val canonicalEntities = (wikidataHits + wikiHits).filter { hit ->
            qTokens.isNotEmpty() && qTokens.all { tok -> hit.title.lowercase().contains(tok) }
        }
        val topCanonical = canonicalEntities.firstOrNull()
        val isEntityPortrait = !SCENE_QUERY_REGEX.containsMatchIn(query)

        val rawPool = buildList {
            addAll(searxHits)
            addAll(bingHits)
            addAll(wikidataHits)
            addAll(wikiHits)
        }
        val rankedPool = rankAndFilterHitsWithConsensus(query, rawPool)

        val combined = ArrayList<ImageSearchHit>(rankedPool.size + canonicalEntities.size)
        if (requestedCount == 1 && isEntityPortrait && topCanonical != null) {
            combined.add(topCanonical)
            combined.addAll(rankedPool)
        } else {
            if (isEntityPortrait && topCanonical != null && rankedPool.none { it.url == topCanonical.url }) {
                combined.add(topCanonical)
            }
            combined.addAll(rankedPool)
        }
        return deduplicateHits(combined)
    }

    private fun rankAndFilterHits(query: String, hits: List<ImageSearchHit>): List<ImageSearchHit> =
        rankAndFilterHitsWithConsensus(query, hits)

    private fun rankAndFilterHitsWithConsensus(query: String, hits: List<ImageSearchHit>): List<ImageSearchHit> {
        if (hits.isEmpty()) return emptyList()
        val qTokens = queryTokens(query)

        // Count how many distinct engines surfaced the same image stem -> consensus boost!
        val engineCountByStem = HashMap<String, MutableSet<String>>()
        for (hit in hits) {
            val stem = hit.url.substringBefore('?').substringBefore('#').lowercase()
            engineCountByStem.getOrPut(stem) { HashSet() }.add(hit.source.substringBefore(':'))
        }

        val scored = hits.map { hit ->
            val overlap = countTokenMatches(qTokens, hit.title, hit.url)
            val stem = hit.url.substringBefore('?').substringBefore('#').lowercase()
            val consensusEngines = engineCountByStem[stem]?.size ?: 1
            val consensusBonus = if (consensusEngines >= 2) (consensusEngines - 1) * 10 else 0
            val engineTrustBonus = when {
                hit.source.startsWith("wikidata") -> 8
                hit.source.startsWith("searxng") -> 4
                else -> 0
            }
            val baseScore = scoreCandidate(qTokens, hit.title, hit.url) + consensusBonus + engineTrustBonus
            ScoredWithOverlap(hit = hit, overlap = overlap, score = baseScore)
        }
        val matched = scored.filter { it.overlap > 0 }
        val pool = if (matched.isNotEmpty()) matched else scored.filter { it.score > 0 }
        return deduplicateHits(
            pool.sortedByDescending { it.score }.map { it.hit }
        )
    }

    private suspend fun verifyReachableHits(candidates: List<ImageSearchHit>): List<ImageSearchHit> {
        if (candidates.isEmpty()) return emptyList()
        val checked = withTimeoutOrNull(1_500L) {
            coroutineScope {
                candidates.map { hit ->
                    async {
                        if (isTrustedFastImageCdn(hit.url)) {
                            hit
                        } else if (checkImageUrlAlive(hit.url)) {
                            hit
                        } else {
                            val thumb = hit.thumbnailUrl
                            if (!thumb.isNullOrBlank() && (isTrustedFastImageCdn(thumb) || checkImageUrlAlive(thumb))) {
                                hit.copy(url = thumb)
                            } else {
                                null
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        return checked?.filterNotNull() ?: candidates
    }

    private fun isTrustedFastImageCdn(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("mm.bing.net") ||
            lower.contains("wikimedia.org") ||
            lower.contains("images.unsplash.com") ||
            lower.contains("images.pexels.com") ||
            lower.contains("live.staticflickr.com")
    }

    private fun checkImageUrlAlive(url: String): Boolean = runCatching {
        val req = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", DESKTOP_BROWSER_USER_AGENT)
            .build()
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use false
            val ct = resp.header("Content-Type").orEmpty().lowercase()
            ct.isBlank() || ct.startsWith("image/")
        }
    }.getOrDefault(false)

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
                .addQueryParameter("pithumbsize", "960")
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
                .addQueryParameter("iiurlwidth", "960")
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

    /**
     * Queries Wikidata's structured entity knowledge graph (`wbsearchentities` + `P18` image claim)
     * and resolves the official 960px Wikimedia Commons URL — giving near-100% accuracy for
     * public figures, landmarks, brands, films, and historical subjects.
     */
    private fun lookupWikidataEntityImage(query: String, allowIcons: Boolean): List<ImageSearchHit> {
        val searchUrl = runCatching {
            "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "wbsearchentities")
                .addQueryParameter("search", query)
                .addQueryParameter("language", "en")
                .addQueryParameter("format", "json")
                .addQueryParameter("limit", "2")
                .build()
        }.getOrNull() ?: return emptyList()

        val searchReq = Request.Builder()
            .url(searchUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val entity = client.newCall(searchReq).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            parseTopWikidataEntity(query, body)
        } ?: return emptyList()

        val claimsUrl = runCatching {
            "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "wbgetclaims")
                .addQueryParameter("entity", entity.first)
                .addQueryParameter("property", "P18")
                .addQueryParameter("format", "json")
                .build()
        }.getOrNull() ?: return emptyList()

        val claimsReq = Request.Builder()
            .url(claimsUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val filename = client.newCall(claimsReq).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            extractWikidataP18Filename(body)
        } ?: return emptyList()

        val fileUrl = runCatching {
            "https://commons.wikimedia.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("format", "json")
                .addQueryParameter("formatversion", "2")
                .addQueryParameter("titles", "File:$filename")
                .addQueryParameter("prop", "imageinfo")
                .addQueryParameter("iiprop", "url|mime|size")
                .addQueryParameter("iiurlwidth", "960")
                .build()
        }.getOrNull() ?: return emptyList()

        val fileReq = Request.Builder()
            .url(fileUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        return client.newCall(fileReq).execute().use { resp ->
            if (!resp.isSuccessful) emptyList()
            else {
                val body = resp.body?.string() ?: return@use emptyList()
                val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return@use emptyList()
                val q = root["query"] as? JsonObject ?: return@use emptyList()
                val pages = q["pages"] as? JsonArray ?: return@use emptyList()
                pages.mapNotNull { it as? JsonObject }.mapNotNull { page ->
                    val info = (page["imageinfo"] as? JsonArray)?.firstOrNull() as? JsonObject
                        ?: return@mapNotNull null
                    val mime = (info["mime"] as? JsonPrimitive)?.contentOrNull?.lowercase().orEmpty()
                    if (!mime.startsWith("image/") || (!allowIcons && mime.contains("svg"))) return@mapNotNull null
                    val url = (info["thumburl"] as? JsonPrimitive)?.contentOrNull
                        ?: (info["url"] as? JsonPrimitive)?.contentOrNull
                        ?: return@mapNotNull null
                    if (!isSafeImageUrl(url, allowIcons)) return@mapNotNull null
                    ImageSearchHit(
                        url = url,
                        thumbnailUrl = url,
                        title = entity.second,
                        source = "wikidata"
                    )
                }
            }
        }
    }

    internal fun parseTopWikidataEntity(query: String, body: String): Pair<String, String>? = runCatching {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return null
        val arr = root["search"] as? JsonArray ?: return null
        val qTokens = queryTokens(query)
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("Q") } ?: continue
            val label = (obj["label"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val desc = (obj["description"] as? JsonPrimitive)?.contentOrNull?.lowercase().orEmpty()
            // Skip book/podcast/disambiguation pages when looking for primary subject.
            if (desc.contains("wikimedia disambiguation") || desc.contains("book edition") || desc.contains("episode")) {
                continue
            }
            if (qTokens.isEmpty() || countTokenMatches(qTokens, "$label $desc", "") > 0) {
                return id to label.ifBlank { query }
            }
        }
        null
    }.getOrNull()

    internal fun extractWikidataP18Filename(body: String): String? = runCatching {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return null
        val claims = root["claims"] as? JsonObject ?: return null
        val p18 = claims["P18"] as? JsonArray ?: return null
        val first = p18.firstOrNull() as? JsonObject ?: return null
        val snak = first["mainsnak"] as? JsonObject ?: return null
        val datavalue = snak["datavalue"] as? JsonObject ?: return null
        (datavalue["value"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
    }.getOrNull()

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
        private const val CACHE_KEY_PREFIX = "v3:"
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
