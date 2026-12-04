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
        val allowCanonicalEntity = !SCENE_QUERY_REGEX.containsMatchIn(query) &&
            !SPECIFIC_VISUAL_MODIFIER_REGEX.containsMatchIn(query)

        var failed = false
        val collected = coroutineScope {
            val searxDeferred = async {
                if (searxngEngine != null) {
                    runCatching {
                        withTimeoutOrNull(2_400L) {
                            searxngEngine.searchImages(primaryQuery, count = maxOf(limit * 2, 10), allowIcons)
                        } ?: emptyList()
                    }
                        .onFailure { logger?.w("Images", "SearXNG lookup failed for \"$primaryQuery\"", it) }
                        .getOrDefault(emptyList())
                } else emptyList()
            }
            val bingDeferred = async {
                runCatching { lookupBingImages(primaryQuery, count = maxOf(limit * 3, 18), allowIcons) }
                    .onFailure {
                        failed = true
                        logger?.w("Images", "Bing image lookup failed for \"$primaryQuery\"", it)
                    }
                    .getOrDefault(emptyList())
            }
            val yandexDeferred = async {
                runCatching {
                    MultiEngineImageParsers.lookupYandexImages(
                        client = client,
                        query = primaryQuery,
                        count = maxOf(limit * 3, 18),
                        allowIcons = allowIcons
                    )
                }
                    .onFailure { logger?.w("Images", "Yandex image lookup failed for \"$primaryQuery\"", it) }
                    .getOrDefault(emptyList())
            }
            val wikiDeferred = async {
                if (allowCanonicalEntity) {
                    runCatching { lookupWikipedia(primaryQuery, count = 4, allowIcons) }
                        .onFailure {
                            failed = true
                            logger?.w("Images", "Wikipedia image lookup failed for \"$primaryQuery\"", it)
                        }
                        .getOrDefault(emptyList())
                } else emptyList()
            }
            val wikidataDeferred = async {
                if (allowCanonicalEntity) {
                    runCatching { lookupWikidataEntityImage(primaryQuery, allowIcons) }
                        .getOrDefault(emptyList())
                } else emptyList()
            }

            val searxHits = searxDeferred.await()
            val bingCandidates = bingDeferred.await()
            val yandexCandidates = yandexDeferred.await()
            val wikiHits = wikiDeferred.await()
            val wikidataHits = wikidataDeferred.await()
            mergeAndRankHybridCandidates(
                query = primaryQuery,
                requestedCount = limit,
                searxHits = searxHits,
                wikidataHits = wikidataHits,
                wikiHits = wikiHits,
                bingCandidates = bingCandidates,
                yandexCandidates = yandexCandidates
            )
        }.toMutableList()

        // Secondary multi-engine fan-out (Flickr, Pexels, Openverse, Commons, DDG) when empty or under-filled
        if (collected.isEmpty() || (limit > 1 && collected.size < limit)) {
            val fallbackVariant = variants.drop(1).lastOrNull() ?: primaryQuery
            val secondary = coroutineScope {
                val bingSimp = async {
                    if (fallbackVariant != primaryQuery) {
                        runCatching { lookupBingImages(fallbackVariant, maxOf(limit * 2, 10), allowIcons) }
                            .getOrDefault(emptyList())
                    } else emptyList()
                }
                val yandexSimp = async {
                    if (fallbackVariant != primaryQuery) {
                        runCatching {
                            MultiEngineImageParsers.lookupYandexImages(client, fallbackVariant, maxOf(limit * 2, 10), allowIcons)
                        }.getOrDefault(emptyList())
                    } else emptyList()
                }
                val flickr = async {
                    runCatching {
                        MultiEngineImageParsers.lookupFlickrImages(client, primaryQuery, count = maxOf(limit * 2, 8), allowIcons)
                    }.getOrDefault(emptyList())
                }
                val pexels = async {
                    if (SCENE_QUERY_REGEX.containsMatchIn(query) || collected.isEmpty()) {
                        runCatching {
                            MultiEngineImageParsers.lookupPexelsImages(client, fallbackVariant, count = maxOf(limit * 2, 8), allowIcons)
                        }.getOrDefault(emptyList())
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
                    if (collected.isEmpty()) {
                        runCatching { lookupDuckDuckGoInstant(fallbackVariant) }.getOrNull()
                    } else null
                }
                buildList {
                    addAll(bingSimp.await())
                    addAll(yandexSimp.await())
                    addAll(flickr.await())
                    addAll(pexels.await())
                    openverse.await().forEachIndexed { idx, h ->
                        add(MultiEngineImageParsers.EngineCandidate(hit = h, rank = idx))
                    }
                    commons.await().forEachIndexed { idx, h ->
                        add(MultiEngineImageParsers.EngineCandidate(hit = h, rank = idx))
                    }
                    ddg.await()?.let { url ->
                        add(
                            MultiEngineImageParsers.EngineCandidate(
                                hit = ImageSearchHit(url = url, title = fallbackVariant, source = "duckduckgo"),
                                rank = 4
                            )
                        )
                    }
                }
            }
            val mergedFallback = rankAndFilterCandidatesWithConsensus(fallbackVariant, secondary)
            val seen = collected.mapTo(HashSet()) { MultiEngineImageParsers.canonicalImageKey(it.url) }
            for (hit in mergedFallback) {
                val ck = MultiEngineImageParsers.canonicalImageKey(hit.url)
                if (seen.add(ck)) collected.add(hit)
                if (collected.size >= limit + 4) break
            }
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
     * Cross-engine hybrid merge & consensus reranking (test-compatible signature).
     */
    internal fun mergeAndRankHybridHits(
        query: String,
        requestedCount: Int,
        searxHits: List<ImageSearchHit>,
        wikidataHits: List<ImageSearchHit>,
        wikiHits: List<ImageSearchHit>,
        bingHits: List<ImageSearchHit>
    ): List<ImageSearchHit> = mergeAndRankHybridCandidates(
        query = query,
        requestedCount = requestedCount,
        searxHits = searxHits,
        wikidataHits = wikidataHits,
        wikiHits = wikiHits,
        bingCandidates = bingHits.mapIndexed { idx, h ->
            MultiEngineImageParsers.EngineCandidate(hit = h, rank = idx)
        },
        yandexCandidates = emptyList()
    )

    internal fun mergeAndRankHybridCandidates(
        query: String,
        requestedCount: Int,
        searxHits: List<ImageSearchHit>,
        wikidataHits: List<ImageSearchHit>,
        wikiHits: List<ImageSearchHit>,
        bingCandidates: List<MultiEngineImageParsers.EngineCandidate>,
        yandexCandidates: List<MultiEngineImageParsers.EngineCandidate>
    ): List<ImageSearchHit> {
        val qTokens = queryTokens(query)
        val allowCanonicalOverride = requestedCount == 1 &&
            !SCENE_QUERY_REGEX.containsMatchIn(query) &&
            !SPECIFIC_VISUAL_MODIFIER_REGEX.containsMatchIn(query)

        val canonicalEntities = (wikidataHits + wikiHits).filter { hit ->
            qTokens.isNotEmpty() && qTokens.all { tok -> hit.title.lowercase().contains(tok) }
        }
        val topCanonical = canonicalEntities.firstOrNull()

        val rawCandidates = buildList {
            searxHits.forEachIndexed { idx, h ->
                add(MultiEngineImageParsers.EngineCandidate(hit = h, rank = idx))
            }
            addAll(yandexCandidates)
            addAll(bingCandidates)
            wikidataHits.forEachIndexed { idx, h ->
                add(MultiEngineImageParsers.EngineCandidate(hit = h, rank = idx))
            }
            wikiHits.forEachIndexed { idx, h ->
                add(MultiEngineImageParsers.EngineCandidate(hit = h, rank = idx))
            }
        }
        val rankedPool = rankAndFilterCandidatesWithConsensus(query, rawCandidates)

        val combined = ArrayList<ImageSearchHit>(rankedPool.size + canonicalEntities.size)
        if (allowCanonicalOverride && topCanonical != null) {
            combined.add(topCanonical)
            combined.addAll(rankedPool)
        } else {
            combined.addAll(rankedPool)
        }
        return deduplicateHits(combined)
    }

    private fun rankAndFilterCandidatesWithConsensus(
        query: String,
        candidates: List<MultiEngineImageParsers.EngineCandidate>
    ): List<ImageSearchHit> {
        if (candidates.isEmpty()) return emptyList()
        val qTokens = queryTokens(query)
        val allowIcons = ICON_QUERY_REGEX.containsMatchIn(query)

        // Group canonical image keys to compute cross-engine consensus (e.g. Yandex + Bing + SearXNG)
        val engineCountByCanonicalKey = HashMap<String, MutableSet<String>>()
        for (c in candidates) {
            val key = MultiEngineImageParsers.canonicalImageKey(c.hit.url)
            if (key.isNotBlank()) {
                engineCountByCanonicalKey.getOrPut(key) { HashSet() }.add(c.hit.source.substringBefore(':'))
            }
        }

        val scored = candidates.map { c ->
            val hit = c.hit
            val hayContext = "${hit.title} ${c.pageContext}"
            val overlap = countTokenMatches(qTokens, hayContext, hit.url)
            val coverage = if (qTokens.isEmpty()) 1f else overlap.toFloat() / qTokens.size
            val canonicalKey = MultiEngineImageParsers.canonicalImageKey(hit.url)
            val consensusEngines = engineCountByCanonicalKey[canonicalKey]?.size ?: 1

            val consensusBonus = if (consensusEngines >= 2) (consensusEngines - 1) * 12 else 0
            // Preserve search engine visual rank order so Rank #1 exact photos stay ahead of noisy later hits
            val rankScore = when (c.rank) {
                0 -> 20
                1 -> 17
                2 -> 14
                3 -> 11
                4 -> 9
                else -> (10 - c.rank / 2).coerceAtLeast(1)
            }
            val engineTrustBonus = when {
                hit.source.startsWith("wikidata") -> 6
                hit.source.startsWith("searxng") -> 5
                hit.source == "yandex" -> 5
                hit.source == "bing-images" -> 5
                else -> 0
            }
            val coverageBonus = when {
                qTokens.isNotEmpty() && overlap == qTokens.size -> 18
                overlap > 0 -> (12f * coverage).toInt()
                qTokens.size >= 2 -> -22
                else -> -8
            }
            val resolutionBonus = when {
                c.width >= 600 && c.height >= 400 -> 4
                !allowIcons && ((c.width in 1..219) || (c.height in 1..219)) -> -14
                else -> 0
            }
            val totalScore = rankScore +
                scoreCandidate(qTokens, hayContext, hit.url) +
                consensusBonus +
                engineTrustBonus +
                coverageBonus +
                resolutionBonus

            ScoredWithOverlap(hit = hit, overlap = overlap, score = totalScore)
        }

        val matched = scored.filter { it.overlap > 0 }
        val pool = when {
            matched.isNotEmpty() -> matched
            else -> scored.filter { it.score > 0 }
        }
        return deduplicateHits(
            pool.sortedByDescending { it.score }.map { it.hit }
        )
    }

    private suspend fun verifyReachableHits(candidates: List<ImageSearchHit>): List<ImageSearchHit> {
        if (candidates.isEmpty()) return emptyList()
        val checked = withTimeoutOrNull(1_400L) {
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
        return deduplicateHits(checked?.filterNotNull() ?: candidates)
    }

    private fun isTrustedFastImageCdn(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("mm.bing.net") ||
            lower.contains("avatars.mds.yandex.net") ||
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

    private fun lookupBingImages(
        query: String,
        count: Int,
        allowIcons: Boolean
    ): List<MultiEngineImageParsers.EngineCandidate> {
        val httpUrl = runCatching {
            "https://www.bing.com/images/async".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("async", "1")
                .addQueryParameter("mmasync", "1")
                .addQueryParameter("first", "1")
                .addQueryParameter("count", (count + 8).coerceAtMost(35).toString())
                .addQueryParameter("adlt", "moderate")
                .build()
        }.getOrNull() ?: return emptyList()

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", DESKTOP_BROWSER_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.9")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Referer", "https://www.bing.com/")
            .get()
            .build()

        val html = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string() ?: return emptyList()
            if (body.length > MAX_HTML_CHARS) body.take(MAX_HTML_CHARS) else body
        }

        return parseBingImageAsyncCandidates(query, html, count, allowIcons)
    }

    internal fun parseBingImageAsyncHtml(
        query: String,
        html: String,
        count: Int = 8,
        allowIcons: Boolean = false
    ): List<ImageSearchHit> =
        rankAndFilterCandidatesWithConsensus(
            query,
            parseBingImageAsyncCandidates(query, html, count * 2, allowIcons)
        ).take(count)

    private fun parseBingImageAsyncCandidates(
        query: String,
        html: String,
        count: Int = 16,
        allowIcons: Boolean = false
    ): List<MultiEngineImageParsers.EngineCandidate> {
        val candidates = ArrayList<MultiEngineImageParsers.EngineCandidate>()
        val rawMatches = (BING_M_ATTR_REGEX.findAll(html) + BING_M_ATTR_SINGLE_REGEX.findAll(html)).toList()
        var rank = 0
        for (match in rawMatches) {
            val rawJson = HtmlText.decode(match.groupValues[1])
            val obj = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: continue
            val murl = MultiEngineImageParsers.normalizeHttps((obj["murl"] as? JsonPrimitive)?.contentOrNull)
            val turl = MultiEngineImageParsers.normalizeHttps((obj["turl"] as? JsonPrimitive)?.contentOrNull)
            val purl = (obj["purl"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            // Reject the entire item (including its proxy thumbnail) if landing page or image is watermarked stock!
            if (MultiEngineImageParsers.isBlockedImageHost(murl) ||
                MultiEngineImageParsers.isBlockedImageHost(turl) ||
                MultiEngineImageParsers.isBlockedImageHost(purl)
            ) {
                continue
            }

            val bestPrimary = when {
                murl != null && isSafeImageUrl(murl, allowIcons) -> murl
                turl != null && isSafeImageUrl(turl, allowIcons) -> turl
                else -> null
            } ?: continue
            val safeThumb = turl?.takeIf { isSafeImageUrl(it, allowIcons) }
            val desc = (obj["t"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (obj["desc"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: query

            candidates += MultiEngineImageParsers.EngineCandidate(
                hit = ImageSearchHit(
                    url = bestPrimary,
                    thumbnailUrl = safeThumb,
                    title = desc.take(140),
                    source = "bing-images"
                ),
                rank = rank++,
                pageContext = purl.take(180)
            )
            if (candidates.size >= count) break
        }

        // Secondary extraction only for real result thumbnails (ignore tiny 38x38 InlineBlock suggestion pills!)
        if (candidates.isEmpty()) {
            for (match in BING_TSE_IMG_REGEX.findAll(html)) {
                val url = MultiEngineImageParsers.normalizeHttps(HtmlText.decode(match.groupValues[1])) ?: continue
                val lower = url.lowercase()
                if (lower.contains("pid=inlineblock") || lower.contains("&w=38") || lower.contains("&w=42")) {
                    continue
                }
                if (isSafeImageUrl(url, allowIcons)) {
                    candidates += MultiEngineImageParsers.EngineCandidate(
                        hit = ImageSearchHit(url = url, thumbnailUrl = url, title = query, source = "bing-thumb"),
                        rank = rank++
                    )
                    if (candidates.size >= count) break
                }
            }
        }
        return candidates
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
        val seenKeys = LinkedHashSet<String>()
        val out = ArrayList<ImageSearchHit>(hits.size)
        for (hit in hits) {
            val canonical = MultiEngineImageParsers.canonicalImageKey(hit.url)
            if (canonical.isNotBlank() && seenKeys.add(canonical)) {
                out += hit
            }
        }
        return out
    }

    private fun isSafeImageUrl(url: String, allowIcons: Boolean): Boolean =
        MultiEngineImageParsers.isSafeDirectImageUrl(url, allowIcons)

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
        private const val CACHE_KEY_PREFIX = "v4:"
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
        private val SPECIFIC_VISUAL_MODIFIER_REGEX = Regex(
            """(?i)\b(young|old|childhood|car|bike|jet|rocket|starship|cybertruck|stage|keynote|launch|concert|suit|outfit|dress|haircut|red|black|white|blue|green|gold|titanium|mode|form|gear|fight|battle|poster|scene|diagram|chart|map|drawing|sketch|3d|render|front|back|side|dashboard|camera|vs)\b"""
        )

        private const val USER_AGENT =
            "NeuronAI/1.4 (https://github.com/MythroniX24/neuron-ai-app; android-client)"
        private const val DESKTOP_BROWSER_USER_AGENT =
            MultiEngineImageParsers.DESKTOP_UA
    }
}
