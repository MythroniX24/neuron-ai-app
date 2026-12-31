package com.neuron.ai.core.conversation

import com.neuron.ai.core.studio3d.Studio3DAssetPayload
import com.neuron.ai.core.study.FlashcardDeckPayload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Where the AI wants a presented card or file surface placed relative to its reply prose. */
@Serializable
enum class CardPlacementPosition {
    TOP,
    INLINE,
    BOTTOM
}

@Serializable
data class PresentedFileEntry(
    val path: String,
    val name: String,
    val format: String = "",
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val summary: String = "",
    val detail: String = ""
)

@Serializable
sealed class PresentedPayload {
    @Serializable
    @SerialName("file")
    data class SingleFile(
        val file: PresentedFileEntry,
        val title: String? = null
    ) : PresentedPayload()

    @Serializable
    @SerialName("files")
    data class FileBundle(
        val title: String = "Files",
        val files: List<PresentedFileEntry>
    ) : PresentedPayload()

    @Serializable
    @SerialName("rich_cards")
    data class RichCards(
        val content: RichRecommendationSet
    ) : PresentedPayload()

    @Serializable
    @SerialName("gallery")
    data class Gallery(
        val gallery: MediaGallerySet
    ) : PresentedPayload()

    @Serializable
    @SerialName("comparison")
    data class Comparison(
        val blocks: List<ComparisonUiBlock>
    ) : PresentedPayload()

    @Serializable
    @SerialName("html_app")
    data class HtmlApp(
        val title: String,
        val html: String
    ) : PresentedPayload()

    @Serializable
    @SerialName("flashcards")
    data class Flashcards(
        val deck: FlashcardDeckPayload
    ) : PresentedPayload()

    @Serializable
    @SerialName("studio3d")
    data class Studio3DAsset(
        val asset: Studio3DAssetPayload
    ) : PresentedPayload()
}

@Serializable
data class PresentedItemPlacement(
    val slotId: String,
    val anchor: Int = -1,
    val position: CardPlacementPosition = CardPlacementPosition.INLINE,
    val payload: PresentedPayload
)

sealed interface PresentationSegment {
    data class Text(val text: String) : PresentationSegment
    data class Presented(val placement: PresentedItemPlacement) : PresentationSegment
    data class Comparison(val block: ComparisonUiBlock) : PresentationSegment
}

/**
 * Splits assistant Markdown around AI-controlled `[[present:<slotId>]]` markers,
 * call-time `anchor` positions, and `TOP` / `BOTTOM` placements. Pure JVM helper.
 */
object PresentationLayout {
    const val PRESENT_TOOL_ID = "ui.present"

    private val PLACEHOLDER_REGEX = Regex("""\[\[present:([A-Za-z0-9_-]{1,40})\]\]""")
    private val PARTIAL_PLACEHOLDER_TAIL_REGEX = Regex("""\[\[(?:p(?:r(?:e(?:s(?:e(?:n(?:t(?::[A-Za-z0-9_-]{0,40})?)?)?)?)?)?)?)?$""")

    fun parsePlacementPosition(
        argumentsJson: String,
        defaultPosition: CardPlacementPosition = CardPlacementPosition.INLINE
    ): CardPlacementPosition {
        val raw = runCatching {
            val obj = Json.parseToJsonElement(argumentsJson).jsonObject
            obj["placement"]?.jsonPrimitive?.contentOrNull
                ?: obj["position"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.trim()?.lowercase()
        return when (raw) {
            "top", "before", "above" -> CardPlacementPosition.TOP
            "bottom", "end", "after", "below", "footer" -> CardPlacementPosition.BOTTOM
            "inline", "here" -> CardPlacementPosition.INLINE
            else -> defaultPosition
        }
    }

    fun parseCustomSlotId(argumentsJson: String): String? = runCatching {
        val obj: JsonObject = Json.parseToJsonElement(argumentsJson).jsonObject
        obj["slotId"]?.jsonPrimitive?.contentOrNull
            ?: obj["slot_id"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.trim()?.replace(Regex("[^A-Za-z0-9_-]"), "")?.take(32)?.takeIf { it.isNotBlank() }

    /** Hides any partial trailing `[[present:...` marker while streaming so raw syntax never flickers. */
    fun stripPendingMarkerTail(text: String): String =
        PARTIAL_PLACEHOLDER_TAIL_REGEX.replace(text, "")

    /** Removes all `[[present:id]]` markers cleanly from text (for TTS / plain copy / fallback). */
    fun stripMarkers(text: String): String =
        PLACEHOLDER_REGEX.replace(text, "")
            .replace(Regex(" {2,}"), " ")
            .replace(Regex(" *\n *"), "\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

    fun buildSegments(
        markdown: String,
        presentedItems: List<PresentedItemPlacement>,
        legacyComparisons: List<ComparisonPlacement> = emptyList(),
        stripTrailingPartialMarker: Boolean = false
    ): List<PresentationSegment> {
        val rawText = if (stripTrailingPartialMarker) stripPendingMarkerTail(markdown) else markdown
        if (presentedItems.isEmpty() && legacyComparisons.isEmpty()) {
            val cleaned = PLACEHOLDER_REGEX.replace(rawText, "").trim()
            return if (cleaned.isEmpty()) emptyList() else listOf(PresentationSegment.Text(cleaned))
        }

        // 1. Locate explicit [[present:slotId]] markers in the prose and map each to its cleaned char offset.
        val markerPositions = HashMap<String, Int>()
        val sb = StringBuilder(rawText.length)
        var cursor = 0
        for (match in PLACEHOLDER_REGEX.findAll(rawText)) {
            sb.append(rawText, cursor, match.range.first)
            val slotId = match.groupValues[1]
            if (!markerPositions.containsKey(slotId)) {
                markerPositions[slotId] = sb.length
            }
            cursor = match.range.last + 1
        }
        sb.append(rawText, cursor, rawText.length)
        val cleanText = sb.toString()

        val topItems = ArrayList<PresentationSegment>()
        val inlineEntries = ArrayList<Pair<Int, PresentationSegment>>()
        val bottomItems = ArrayList<PresentationSegment>()

        // Bucket presentedItems according to explicit markers, position, and cursor anchor
        presentedItems.forEach { item ->
            val explicitOffset = markerPositions[item.slotId]
            when {
                explicitOffset != null -> {
                    inlineEntries += explicitOffset.coerceIn(0, cleanText.length) to PresentationSegment.Presented(item)
                }
                item.position == CardPlacementPosition.TOP -> {
                    topItems += PresentationSegment.Presented(item)
                }
                item.position == CardPlacementPosition.BOTTOM -> {
                    bottomItems += PresentationSegment.Presented(item)
                }
                else -> {
                    // INLINE without marker: anchor == -1 or end goes after text; 0 before text; mid-prose splits cleanly
                    val clamped = if (item.anchor < 0) cleanText.length else item.anchor.coerceIn(0, cleanText.length)
                    if (clamped == 0 && cleanText.isEmpty()) {
                        bottomItems += PresentationSegment.Presented(item)
                    } else {
                        inlineEntries += clamped to PresentationSegment.Presented(item)
                    }
                }
            }
        }

        legacyComparisons.forEach { cmp ->
            val offset = if (cmp.anchor < 0) cleanText.length else cmp.anchor.coerceIn(0, cleanText.length)
            inlineEntries += offset to PresentationSegment.Comparison(cmp.block)
        }

        val sortedInline = inlineEntries.sortedBy { it.first }
        val result = ArrayList<PresentationSegment>(topItems.size + sortedInline.size + bottomItems.size + 4)
        result.addAll(topItems)

        var textCursor = 0
        for ((offset, seg) in sortedInline) {
            if (offset > textCursor) {
                val slice = cleanText.substring(textCursor, offset).trim()
                if (slice.isNotEmpty()) result += PresentationSegment.Text(slice)
                textCursor = offset
            }
            result += seg
        }
        if (textCursor < cleanText.length) {
            val tail = cleanText.substring(textCursor).trim()
            if (tail.isNotEmpty()) result += PresentationSegment.Text(tail)
        }
        result.addAll(bottomItems)
        return result
    }
}
