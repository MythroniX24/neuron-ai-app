package com.neuron.ai.core.web

/**
 * Turns the model's free-text image phrase into progressively simpler search
 * queries.
 *
 * The model writes things like "Motorola mid-range smartphone (2024) — budget
 * pick"; an encyclopedia lookup for that whole phrase finds nothing, which is
 * why cards used to sit on a shimmer forever. Trying the full phrase first and
 * then the entity alone ("Motorola") is what actually gets a picture.
 *
 * Pure and side-effect free so the fallback order is unit tested.
 */
object ImageQuery {

    /** Words that describe the category rather than the entity. */
    private val GENERIC = setOf(
        "smartphone", "smartphones", "phone", "phones", "mobile", "tablet",
        "laptop", "laptops", "desktop", "camera", "headphones", "earbuds",
        "watch", "tv", "television", "console", "movie", "movies", "film",
        "films", "animated", "animation", "cartoon", "series", "show",
        "product", "products", "brand", "model", "device", "gadget",
        "best", "top", "popular", "cheap", "budget", "flagship", "mid-range",
        "midrange", "premium", "affordable", "review", "comparison", "guide",
        "photo", "poster", "cover", "image", "picture",
        "and", "or", "with", "for", "by", "the", "a", "an", "of"
    )

    private val whitespace = Regex("\\s+")
    private val parenthetical = Regex("\\([^)]*\\)")
    private val year = Regex("\\b(19|20)\\d{2}\\b")
    private val cutCharacters = charArrayOf('-', '–', '—', ',', '.', ':', ';', '|', '/')

    /**
     * Ordered, de-duplicated candidates, most specific first. Never empty for
     * a usable phrase; empty for blank/one-character input.
     */
    fun variants(raw: String, limit: Int = 4): List<String> {
        val cleaned = clean(raw)
        if (cleaned.length < 2) return emptyList()

        val out = ArrayList<String>(6)
        fun add(value: String) {
            val normalized = clean(value.trim().trim(*cutCharacters))
            if (normalized.length >= 2 && out.none { it.equals(normalized, ignoreCase = true) }) {
                out.add(normalized)
            }
        }

        add(cleaned)
        add(cleaned.replace(parenthetical, " "))
        add(cleaned.replace(year, " "))
        add(cleaned.substringBefore('—').substringBefore(" - ").substringBefore(':')
            .substringBefore(','))

        val filtered = cleaned.split(' ')
            .filterNot { it.trim(*cutCharacters).lowercase() in GENERIC }
            .joinToString(" ")
        add(filtered)
        add(filtered.split(' ').take(FIRST_WORDS).joinToString(" "))
        add(cleaned.split(' ').take(FIRST_WORDS).joinToString(" "))

        return out.take(limit.coerceAtLeast(1))
    }

    /** Cache key: case/whitespace-insensitive, safe for a map key. */
    fun key(raw: String): String = clean(raw).lowercase()

    /**
     * Canonical image identity key so resized variants, CDN thumbnails, http/https
     * mirrors, and Wikimedia/Bing/Yandex copies of the exact same photo collapse into one.
     */
    fun canonicalUrlKey(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return ""
        val noFrag = trimmed.substringBefore('#')
        val lower = noFrag.lowercase()

        WIKIMEDIA_THUMB_FILE_REGEX.find(lower)?.groupValues?.getOrNull(1)?.let { file ->
            return "wikimedia:${file.substringBefore('?')}"
        }
        if (lower.contains("upload.wikimedia.org/")) {
            val tail = noFrag.substringBefore('?').substringAfterLast('/').lowercase()
            if (tail.contains('.')) return "wikimedia:$tail"
        }
        BING_OIP_REGEX.find(lower)?.groupValues?.getOrNull(1)?.let { oip ->
            return "bing:${oip.lowercase()}"
        }
        YANDEX_ID_REGEX.find(lower)?.groupValues?.getOrNull(1)?.let { yid ->
            return "yandex:${yid.lowercase()}"
        }
        PEXELS_ID_REGEX.find(lower)?.groupValues?.getOrNull(1)?.let { pid ->
            return "pexels:$pid"
        }
        UNSPLASH_ID_REGEX.find(lower)?.groupValues?.getOrNull(1)?.let { uid ->
            return "unsplash:${uid.lowercase()}"
        }

        val schemeStripped = lower
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
        val basePart = schemeStripped.substringBefore('?').trimEnd('/')
        val queryPart = schemeStripped.substringAfter('?', "")
        if (queryPart.isEmpty()) return basePart

        val kept = queryPart.split('&')
            .filter { it.isNotBlank() }
            .filterNot { param -> param.substringBefore('=') in STRIP_QUERY_PARAMS }
            .sorted()
            .joinToString("&")
        return if (kept.isEmpty()) basePart else "$basePart?$kept"
    }

    private fun clean(raw: String): String =
        raw.replace(whitespace, " ")
            .trim()
            .trim('"', '\'', '*', '`')
            .trim()

    private const val FIRST_WORDS = 4
    private val STRIP_QUERY_PARAMS = setOf(
        "w", "h", "width", "height", "fit", "auto", "quality", "q", "dpr",
        "resize", "crop", "ssl", "format", "fm", "s", "v", "t", "cb", "ver", "rs"
    )
    private val WIKIMEDIA_THUMB_FILE_REGEX =
        Regex("""/thumb/[^/]+/[^/]+/([^/]+)/\d+px-[^/?]+""")
    private val BING_OIP_REGEX = Regex("""[?&]id=(oip\.[^&]+|oh\.[a-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val YANDEX_ID_REGEX = Regex("""avatars\.mds\.yandex\.net/i\?[^#]*?\bid=([a-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val PEXELS_ID_REGEX = Regex("""images\.pexels\.com/photos/(\d+)/""")
    private val UNSPLASH_ID_REGEX = Regex("""images\.unsplash\.com/(photo-[a-z0-9-]+)""")
}
