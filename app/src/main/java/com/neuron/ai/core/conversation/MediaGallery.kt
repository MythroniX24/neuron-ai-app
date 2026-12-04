package com.neuron.ai.core.conversation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
enum class MediaLayout {
    COLLAGE,
    CAROUSEL,
    GRID,
    MASONRY,
    HERO
}

@Serializable
data class MediaGalleryItem(
    val title: String = "",
    val caption: String = "",
    val imageUrl: String? = null,
    val imageQuery: String? = null,
    val thumbnailUrl: String? = null,
    val badge: String? = null
) {
    /** Best phrase for resolving or labeling this image when URL is absent/fails. */
    val effectiveQuery: String
        get() = listOf(imageQuery, title, caption)
            .firstOrNull { !it.isNullOrBlank() }
            ?.trim()
            .orEmpty()
}

@Serializable
data class MediaGallerySet(
    val title: String = "",
    val layout: MediaLayout = MediaLayout.COLLAGE,
    val items: List<MediaGalleryItem> = emptyList()
)

/**
 * Tolerant parser for rich image galleries: collages, horizontal carousels, grids,
 * and hero images. Pure Kotlin so unit tests cover every schema shape.
 */
object MediaGalleryParser {

    const val TOOL_ID = "ui.show_images"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        allowTrailingComma = true
    }

    private val FENCE = Regex(
        """```(?:collage|photo_collage|photo-collage|carousel|slider|image_slider|gallery|media|masonry|ui\.show_images)\s*([\s\S]*?)```""",
        RegexOption.IGNORE_CASE
    )

    fun parse(raw: String, defaultLayout: MediaLayout = MediaLayout.COLLAGE): MediaGallerySet? =
        runCatching {
            parseElement(json.parseToJsonElement(raw.trim()), defaultLayout)
        }.getOrNull()

    fun extractFenced(text: String): Pair<List<MediaGallerySet>, String>? {
        if (text.isBlank()) return null
        val matches = FENCE.findAll(text).toList()
        if (matches.isEmpty()) return null
        val sets = mutableListOf<MediaGallerySet>()
        var cleaned = text
        for (match in matches.reversed()) {
            val langTag = match.value.substringAfter("```").substringBefore('\n').trim().lowercase()
            val hintLayout = layoutForHint(langTag)
            val body = match.groupValues.getOrNull(1).orEmpty()
            val parsed = parse(body, hintLayout)
            if (parsed != null && parsed.items.isNotEmpty()) {
                sets.add(0, parsed)
                cleaned = cleaned.removeRange(match.range)
            }
        }
        return if (sets.isNotEmpty()) sets to cleaned.trim() else null
    }

    fun layoutForHint(hint: String?): MediaLayout = when (hint?.trim()?.lowercase()) {
        "carousel", "slider", "slide", "horizontal", "image_slider", "image-slider" -> MediaLayout.CAROUSEL
        "masonry", "staggered", "pinterest" -> MediaLayout.MASONRY
        "grid" -> MediaLayout.GRID
        "hero", "single", "featured" -> MediaLayout.HERO
        else -> MediaLayout.COLLAGE
    }

    private fun parseElement(element: JsonElement, defaultLayout: MediaLayout): MediaGallerySet? {
        if (element is JsonArray) {
            val items = parseItems(element)
            return if (items.isEmpty()) null else MediaGallerySet(layout = defaultLayout, items = items)
        }
        val obj = element as? JsonObject ?: return null
        val array = listOf("images", "items", "photos", "slides", "media", "cards")
            .firstNotNullOfOrNull { key -> obj[key] as? JsonArray }
            ?: return null
        val items = parseItems(array)
        if (items.isEmpty()) return null
        val layoutRaw = text(obj, "layout", "mode", "style", "variant", "direction")
        val layout = if (layoutRaw != null) layoutForHint(layoutRaw) else defaultLayout
        val title = text(obj, "title", "heading", "headline")?.take(140).orEmpty()
        return MediaGallerySet(
            title = title,
            layout = layout,
            items = items
        )
    }

    private fun parseItems(array: JsonArray): List<MediaGalleryItem> =
        array.mapNotNull { entry ->
            when (entry) {
                is JsonPrimitive -> {
                    val v = entry.contentOrNull?.trim().orEmpty()
                    if (v.isBlank()) null
                    else if (isDirectImageRef(v)) safeUrl(v)?.let { MediaGalleryItem(imageUrl = it) }
                    else if (isDisallowedScheme(v)) null
                    else MediaGalleryItem(title = v.take(100), imageQuery = v.take(160))
                }
                is JsonObject -> {
                    val rawUrl = text(entry, "imageUrl", "image_url", "url", "src", "image", "uri")
                    val cleanUrl = rawUrl?.let(::safeUrl)
                    val disallowed = rawUrl != null && cleanUrl == null && isDisallowedScheme(rawUrl)
                    val query = text(entry, "imageQuery", "image_query", "query", "search")
                        ?: if (rawUrl != null && cleanUrl == null && !disallowed) rawUrl else null
                    val title = text(entry, "title", "name", "label", "alt")?.take(120).orEmpty()
                    val caption = text(entry, "caption", "subtitle", "description", "detail")?.take(240).orEmpty()
                    val thumb = text(entry, "thumbnailUrl", "thumbnail_url", "thumb")?.let(::safeUrl)
                    val badge = text(entry, "badge", "tag")?.take(40)
                    if (cleanUrl == null && query.isNullOrBlank() && title.isBlank()) null
                    else MediaGalleryItem(
                        title = title,
                        caption = caption,
                        imageUrl = cleanUrl,
                        imageQuery = query?.take(180),
                        thumbnailUrl = thumb,
                        badge = badge
                    )
                }
                else -> null
            }
        }.take(MAX_ITEMS)

    private fun isDisallowedScheme(raw: String): Boolean {
        val trimmed = raw.trim().trim('"', '\'', '`')
        return Regex("""^(?:javascript|vbscript|data|about|blob):""", RegexOption.IGNORE_CASE)
            .containsMatchIn(trimmed) && !trimmed.startsWith("data:image/", ignoreCase = true)
    }

    private fun isDirectImageRef(raw: String): Boolean {
        val lower = raw.lowercase()
        return lower.startsWith("https://") ||
            lower.startsWith("http://") ||
            lower.startsWith("data:image/") ||
            lower.startsWith("content://") ||
            lower.startsWith("file://")
    }

    private fun safeUrl(raw: String): String? {
        val trimmed = raw.trim().trim('"', '\'', '`')
        val lower = trimmed.lowercase()
        return when {
            lower.startsWith("https://") ||
                lower.startsWith("data:image/") ||
                lower.startsWith("content://") ||
                lower.startsWith("file://") -> trimmed.take(2_048)
            lower.startsWith("http://localhost") ||
                lower.startsWith("http://127.0.0.1") -> trimmed.take(2_048)
            lower.startsWith("http://") -> ("https://" + trimmed.substring(7)).take(2_048)
            else -> null
        }
    }

    private fun text(obj: JsonObject, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k ->
            (obj[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }

    private const val MAX_ITEMS = 16
}
