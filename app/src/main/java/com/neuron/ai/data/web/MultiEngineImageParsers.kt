package com.neuron.ai.data.web

import com.neuron.ai.core.web.ImageQuery
import com.neuron.ai.core.web.ImageSearchHit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Pure multi-engine image extractors, canonical URL deduplicator, and quality filters
 * synthesized from open-source image search architectures (`searxng`, `ddgs`,
 * `better_bing_image_downloader`, and `icrawler`).
 */
internal object MultiEngineImageParsers {

    internal data class EngineCandidate(
        val hit: ImageSearchHit,
        val rank: Int,
        val width: Int = 0,
        val height: Int = 0,
        val pageContext: String = ""
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val YANDEX_DATA_STATE_REGEX =
        Regex("""data-state=(?:"([^"]+)"|'([^']+)')""")

    private val FLICKR_MODEL_EXPORT_REGEX =
        Regex("""^\s*modelExport:\s*(\{.*\}),\s*$""", RegexOption.MULTILINE)

    private val FLICKR_SIZE_ORDER = listOf("h", "b", "c", "z", "k", "o", "n", "m")

    // Combined stock-watermark, paywall, and low-quality vector hosts (from icrawler + better_bing_image_downloader + searxng)
    internal val BLOCKED_IMAGE_HOSTS = listOf(
        "shutterstock.com",
        "gettyimages.",
        "istockphoto.com",
        "alamy.com",
        "dreamstime.com",
        "123rf.com",
        "depositphotos.com",
        "vecteezy.com",
        "pngtree.com",
        "stockcake.com",
        "clipartmax.com",
        "freepik.com/premium",
        "img.freepik.com/premium",
        "lookaside.fbsbx.com",
        "pinterest.com/pin/"
    )

    internal const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private const val PEXELS_SEARCH_KEY = "H2jk9uKnhRmL6WPwh89zBezWvr"

    fun isBlockedImageHost(url: String?): Boolean {
        val lower = url?.lowercase() ?: return false
        return BLOCKED_IMAGE_HOSTS.any { lower.contains(it) }
    }

    fun normalizeHttps(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> "https://${trimmed.substring(7)}"
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> null
        }
    }

    fun isSafeDirectImageUrl(url: String, allowIcons: Boolean): Boolean {
        if (url.length > 2_048) return false
        val lower = url.lowercase()
        if (!lower.startsWith("https://")) return false
        if (lower.contains(" ") || lower.contains("javascript:") || lower.contains("1x1")) return false
        if (lower.contains("favicon") || lower.contains("sprite") || lower.contains("avatar_default")) return false
        if (!allowIcons && (lower.endsWith(".svg") || lower.contains(".svg?"))) return false
        return !isBlockedImageHost(lower)
    }

    /**
     * Canonical image identity key so resized variants, CDN thumbnails, http/https duplicates,
     * and Wikimedia/Bing/Yandex mirrors of the EXACT SAME photo collapse cleanly into one item.
     */
    fun canonicalImageKey(rawUrl: String): String = ImageQuery.canonicalUrlKey(rawUrl)

    /**
     * Yandex Images adapter (ported from `searxng/searx/engines/yandex.py`).
     * Extracts `data-state` JSON -> `initialState.serpList.items.entities` with original URL,
     * `avatars.mds.yandex.net` fast CDN thumbnail, width/height, and rich snippet text.
     */
    fun lookupYandexImages(
        client: OkHttpClient,
        query: String,
        count: Int = 12,
        allowIcons: Boolean = false
    ): List<EngineCandidate> {
        val url = runCatching {
            "https://yandex.com/images/search".toHttpUrl().newBuilder()
                .addQueryParameter("text", query)
                .build()
        }.getOrNull() ?: return emptyList()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.9")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        val html = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful || resp.header("x-yandex-captcha") == "captcha") return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            if (body.length > 650 * 1024) body.take(650 * 1024) else body
        }

        return parseYandexImageHtml(query, html, count, allowIcons)
    }

    internal fun parseYandexImageHtml(
        query: String,
        html: String,
        count: Int = 12,
        allowIcons: Boolean = false
    ): List<EngineCandidate> {
        val out = ArrayList<EngineCandidate>(minOf(count, 24))
        for (match in YANDEX_DATA_STATE_REGEX.findAll(html)) {
            val rawState = match.groupValues[1].ifEmpty { match.groupValues[2] }
            val decoded = HtmlText.decode(rawState)
            if (!decoded.contains("initialState")) continue
            val root = runCatching { json.parseToJsonElement(decoded) as? JsonObject }.getOrNull() ?: continue
            val initialState = root["initialState"] as? JsonObject ?: continue
            val serpList = initialState["serpList"] as? JsonObject ?: continue
            val items = serpList["items"] as? JsonObject ?: continue
            val entities = items["entities"] as? JsonObject ?: continue

            var rank = 0
            for ((_, el) in entities) {
                val obj = el as? JsonObject ?: continue
                val origUrl = normalizeHttps((obj["origUrl"] as? JsonPrimitive)?.contentOrNull)
                val thumbUrl = normalizeHttps((obj["image"] as? JsonPrimitive)?.contentOrNull)
                val w = (obj["origWidth"] as? JsonPrimitive)?.intOrNull ?: 0
                val h = (obj["origHeight"] as? JsonPrimitive)?.intOrNull ?: 0

                if (!allowIcons && ((w in 1..179) || (h in 1..179))) continue
                if (isBlockedImageHost(origUrl) || isBlockedImageHost(thumbUrl)) continue

                val primary = origUrl?.takeIf { isSafeDirectImageUrl(it, allowIcons) }
                    ?: thumbUrl?.takeIf { isSafeDirectImageUrl(it, allowIcons) }
                    ?: continue
                val safeThumb = thumbUrl?.takeIf { isSafeDirectImageUrl(it, allowIcons) }

                val alt = (obj["alt"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val viewer = obj["viewerData"] as? JsonObject
                val snippet = viewer?.get("snippet") as? JsonObject
                val snipTitle = (snippet?.get("title") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val snipText = (snippet?.get("text") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val pageUrl = (snippet?.get("url") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (isBlockedImageHost(pageUrl)) continue

                val title = listOf(snipTitle, alt).firstOrNull { it.isNotBlank() } ?: query
                out += EngineCandidate(
                    hit = ImageSearchHit(
                        url = primary,
                        thumbnailUrl = safeThumb,
                        title = title.take(140),
                        source = "yandex"
                    ),
                    rank = rank++,
                    width = w,
                    height = h,
                    pageContext = "$alt $snipText $pageUrl".take(260)
                )
                if (out.size >= count) return out
            }
        }
        return out
    }

    /**
     * Pexels keyless stock photography engine (ported from `searxng/searx/engines/pexels.py`).
     * Great fallback for rich aesthetic, room, nature, car, food, and lifestyle collage queries.
     */
    fun lookupPexelsImages(
        client: OkHttpClient,
        query: String,
        count: Int = 8,
        allowIcons: Boolean = false
    ): List<EngineCandidate> {
        val url = runCatching {
            "https://www.pexels.com/en-us/api/v3/search/photos".toHttpUrl().newBuilder()
                .addQueryParameter("query", query)
                .addQueryParameter("page", "1")
                .addQueryParameter("per_page", count.coerceIn(1, 20).toString())
                .build()
        }.getOrNull() ?: return emptyList()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "application/json")
            .header("secret-key", PEXELS_SEARCH_KEY)
            .get()
            .build()

        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string() ?: return emptyList()
        }
        return parsePexelsJson(query, body, count, allowIcons)
    }

    internal fun parsePexelsJson(
        query: String,
        body: String,
        count: Int = 8,
        allowIcons: Boolean = false
    ): List<EngineCandidate> = runCatching {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val data = root["data"] as? JsonArray ?: return emptyList()
        val out = ArrayList<EngineCandidate>(minOf(data.size, count))
        data.forEachIndexed { idx, el ->
            if (out.size >= count) return@forEachIndexed
            val obj = el as? JsonObject ?: return@forEachIndexed
            val attrs = obj["attributes"] as? JsonObject ?: return@forEachIndexed
            val imgObj = attrs["image"] as? JsonObject ?: return@forEachIndexed
            val downloadUrl = normalizeHttps((imgObj["download_link"] as? JsonPrimitive)?.contentOrNull)
            val smallUrl = normalizeHttps((imgObj["small"] as? JsonPrimitive)?.contentOrNull)
            val primary = smallUrl?.takeIf { isSafeDirectImageUrl(it, allowIcons) }
                ?: downloadUrl?.takeIf { isSafeDirectImageUrl(it, allowIcons) }
                ?: return@forEachIndexed
            val title = (attrs["title"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (attrs["description"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (attrs["slug"] as? JsonPrimitive)?.contentOrNull?.replace('-', ' ')?.trim()
                ?: query
            val w = (attrs["width"] as? JsonPrimitive)?.intOrNull ?: 0
            val h = (attrs["height"] as? JsonPrimitive)?.intOrNull ?: 0
            out += EngineCandidate(
                hit = ImageSearchHit(
                    url = primary,
                    thumbnailUrl = smallUrl ?: primary,
                    title = title.take(140),
                    source = "pexels"
                ),
                rank = idx,
                width = w,
                height = h,
                pageContext = (attrs["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            )
        }
        out
    }.getOrDefault(emptyList())

    /**
     * Flickr keyless HTML search parser (ported from `searxng/searx/engines/flickr_noapi.py`).
     * Extracts `modelExport` JSON from public search HTML.
     */
    fun lookupFlickrImages(
        client: OkHttpClient,
        query: String,
        count: Int = 8,
        allowIcons: Boolean = false
    ): List<EngineCandidate> {
        val url = runCatching {
            "https://www.flickr.com/search/".toHttpUrl().newBuilder()
                .addQueryParameter("text", query)
                .addQueryParameter("page", "1")
                .build()
        }.getOrNull() ?: return emptyList()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.9")
            .get()
            .build()

        val html = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            if (body.length > 900 * 1024) body.take(900 * 1024) else body
        }
        return parseFlickrHtml(query, html, count, allowIcons)
    }

    internal fun parseFlickrHtml(
        query: String,
        html: String,
        count: Int = 8,
        allowIcons: Boolean = false
    ): List<EngineCandidate> = runCatching {
        val match = FLICKR_MODEL_EXPORT_REGEX.find(html) ?: return emptyList()
        val exportObj = json.parseToJsonElement(match.groupValues[1]) as? JsonObject ?: return emptyList()
        val legend = exportObj["legend"] as? JsonArray ?: return emptyList()
        val main = exportObj["main"] as? JsonObject ?: return emptyList()

        val out = ArrayList<EngineCandidate>(minOf(count, legend.size))
        for ((idx, entryEl) in legend.withIndex()) {
            val path = entryEl as? JsonArray ?: continue
            if (path.size != 8) continue
            var cursor: kotlinx.serialization.json.JsonElement? = main
            for (seg in path) {
                val p = (seg as? JsonPrimitive)?.contentOrNull ?: break
                cursor = when (cursor) {
                    is JsonObject -> cursor[p]
                    is JsonArray -> p.toIntOrNull()?.let { cursor.getOrNull(it) }
                    else -> null
                }
            }
            val photo = cursor as? JsonObject ?: continue
            val sizesData = (photo["sizes"] as? JsonObject)?.get("data") as? JsonObject ?: continue
            val pickedSize = FLICKR_SIZE_ORDER.firstNotNullOfOrNull { k ->
                (sizesData[k] as? JsonObject)?.get("data") as? JsonObject
            } ?: continue
            val imgUrl = normalizeHttps((pickedSize["url"] as? JsonPrimitive)?.contentOrNull)
                ?.takeIf { isSafeDirectImageUrl(it, allowIcons) }
                ?: continue
            val thumbUrl = ((sizesData["n"] as? JsonObject)?.get("data") as? JsonObject)
                ?.let { normalizeHttps((it["url"] as? JsonPrimitive)?.contentOrNull) }
                ?.takeIf { isSafeDirectImageUrl(it, allowIcons) }
                ?: imgUrl
            val w = (pickedSize["width"] as? JsonPrimitive)?.intOrNull ?: 0
            val h = (pickedSize["height"] as? JsonPrimitive)?.intOrNull ?: 0
            val title = (photo["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { query }
            out += EngineCandidate(
                hit = ImageSearchHit(
                    url = imgUrl,
                    thumbnailUrl = thumbUrl,
                    title = title.take(140),
                    source = "flickr"
                ),
                rank = idx,
                width = w,
                height = h
            )
            if (out.size >= count) break
        }
        out
    }.getOrDefault(emptyList())
}
