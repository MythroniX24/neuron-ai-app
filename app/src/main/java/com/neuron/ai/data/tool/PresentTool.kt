package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.CardPlacementPosition
import com.neuron.ai.core.conversation.ComparisonBlocksParser
import com.neuron.ai.core.conversation.MediaGalleryParser
import com.neuron.ai.core.conversation.PresentationLayout
import com.neuron.ai.core.conversation.PresentedFileEntry
import com.neuron.ai.core.conversation.PresentedPayload
import com.neuron.ai.core.conversation.RichItemsParser
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.study.FlashcardParser
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class EncodedPresentationMarker(
    val slotId: String,
    val position: CardPlacementPosition,
    val payload: PresentedPayload
)

/**
 * Universal AI-controlled presentation tool (`ui.present`).
 *
 * Files and documents created by tools (`fs.writefile`, `code.edit`, `doc.create`, etc.) stay
 * silent in the background until the AI decides WHEN and WHERE in chat to surface them via
 * `ui.present` (supports `placement`: `"top"`, `"inline"`, `"bottom"`, and optional `slotId`
 * for explicit `[[present:<slotId>]]` placement inside prose).
 */
class PresentTool(
    private val resolveLocalFile: suspend (path: String, explicitName: String?) -> PresentedFileEntry? = { _, _ -> null },
    private val readFileText: suspend (path: String, maxChars: Int) -> String? = { _, _ -> null }
) : Tool {

    override val id = PresentationLayout.PRESENT_TOOL_ID
    override val title = "Presenting item"
    override val description =
        "Present a real file, bundle of files, recommendation cards, media gallery, comparison, interactive HTML app, " +
            "or flashcard deck cleanly in chat when and where YOU decide. Created files are silent until you call `ui.present`. " +
            "Choose `placement`: 'inline' (anchored right here OR at an explicit [[present:<slotId>]] marker in your prose), " +
            "'top' (above your text), or 'bottom' (at the bottom). Local file paths are verified before presenting."
    override val requiredCapabilities: Set<Capability> = emptySet()
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 15_000L

    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "kind": {
              "type": "string",
              "enum": ["file", "files", "cards", "gallery", "comparison", "html_app", "flashcards"],
              "description": "What to present. Usually 'file' for a single file card, 'files' for multiple files, 'html_app' for interactive HTML, 'cards' for rich item cards, 'gallery' for photo collage/carousel, 'comparison' for side-by-side/table comparison, or 'flashcards'."
            },
            "placement": {
              "type": "string",
              "enum": ["inline", "top", "bottom"],
              "description": "Where in your reply to place the card: 'inline' (default — right at this spot or at [[present:<slotId>]] if placed in prose), 'top' (pinned before your text), or 'bottom' (below your text)."
            },
            "slotId": {
              "type": "string",
              "description": "Optional short alphanumeric slot id (e.g. 'report', 'p1'). When placement='inline', you can place [[present:<slotId>]] anywhere in your prose to move the card to that exact paragraph."
            },
            "path": { "type": "string", "description": "For kind='file' (or 'html_app' from file): verified path or https URL of the file to present." },
            "name": { "type": "string", "description": "Optional display filename override." },
            "title": { "type": "string", "description": "Card / section heading (also used by 'cards', 'gallery', 'html_app', 'files')." },
            "detail": { "type": "string", "description": "Optional short metadata line (e.g. 'PDF · 420 KB · Summary report')." },
            "summary": { "type": "string", "description": "Optional 1-line summary shown on file cards." },
            "mimeType": { "type": "string", "description": "Optional MIME type override." },
            "files": {
              "type": "array",
              "description": "For kind='files': list of files ({path, name?, detail?}) to show as one clean bundle.",
              "items": {
                "type": "object",
                "properties": {
                  "path": { "type": "string" },
                  "name": { "type": "string" },
                  "detail": { "type": "string" }
                },
                "required": ["path"]
              }
            },
            "html": { "type": "string", "description": "For kind='html_app': full standalone HTML document to present as an interactive app card." },
            "intro": { "type": "string", "description": "For kind='cards': short intro line." },
            "items": {
              "type": "array",
              "description": "For kind='cards': rich card items.",
              "items": {
                "type": "object",
                "properties": {
                  "title": { "type": "string" },
                  "subtitle": { "type": "string" },
                  "detail": { "type": "string" },
                  "imageQuery": { "type": "string" },
                  "url": { "type": "string" },
                  "badge": { "type": "string" }
                },
                "required": ["title"]
              }
            },
            "layout": { "type": "string", "enum": ["collage", "carousel", "grid", "masonry", "hero"], "description": "For kind='gallery': gallery layout." },
            "images": {
              "type": "array",
              "description": "For kind='gallery': images list.",
              "items": {
                "type": "object",
                "properties": {
                  "url": { "type": "string" },
                  "path": { "type": "string" },
                  "imageQuery": { "type": "string" },
                  "caption": { "type": "string" },
                  "title": { "type": "string" }
                }
              }
            },
            "blocks": {
              "type": "array",
              "description": "For kind='comparison': comparison blocks.",
              "items": {
                "type": "object",
                "properties": {
                  "kind": { "type": "string", "enum": ["table", "winner", "pros_cons", "scorecard"] },
                  "title": { "type": "string" },
                  "headers": { "type": "array", "items": { "type": "string" } },
                  "rows": { "type": "array", "items": { "type": "array", "items": { "type": "string" } } }
                }
              }
            },
            "topic": { "type": "string", "description": "For kind='flashcards': deck topic." },
            "cards": {
              "type": "array",
              "description": "For kind='flashcards': array of {front, back, hint?}.",
              "items": {
                "type": "object",
                "properties": {
                  "front": { "type": "string" },
                  "back": { "type": "string" },
                  "hint": { "type": "string" }
                },
                "required": ["front", "back"]
              }
            }
          }
        }
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON passed to ui.present.")

        val kind = inferKind(obj)
            ?: return ToolResult.Failure(
                "Could not determine what to present. Pass 'kind' ('file'|'files'|'cards'|'gallery'|'comparison'|'html_app'|'flashcards') and its fields."
            )
        val placement = PresentationLayout.parsePlacementPosition(argumentsJson, CardPlacementPosition.INLINE)
        val slotId = PresentationLayout.parseCustomSlotId(argumentsJson)
            ?: "p${slotCounter.incrementAndGet()}"

        val builtPayload: PresentedPayload = when (kind) {
            "file" -> {
                val path = obj.str("path").orEmpty().trim()
                if (path.isBlank()) {
                    return ToolResult.Failure("ui.present (kind='file') requires 'path' pointing to an existing file or https URL.")
                }
                val entry = resolveFileOrUrl(path, obj.str("name"), obj.str("detail"), obj.str("summary"), obj.str("mimeType"))
                    ?: return ToolResult.Failure("Cannot present '$path': file does not exist on device/workspace. Write or generate the file first, verify its exact path, then call ui.present.")
                PresentedPayload.SingleFile(
                    file = entry,
                    title = obj.str("title")?.takeIf { it.isNotBlank() }
                )
            }

            "files" -> {
                val arr = (obj["files"] as? JsonArray)
                    ?: return ToolResult.Failure("ui.present (kind='files') requires a 'files' array.")
                val entries = mutableListOf<PresentedFileEntry>()
                for (el in arr) {
                    val fObj = (el as? JsonObject) ?: continue
                    val p = fObj.str("path").orEmpty().trim()
                    if (p.isBlank()) continue
                    val resolved = resolveFileOrUrl(
                        path = p,
                        explicitName = fObj.str("name"),
                        detailOverride = fObj.str("detail"),
                        summaryOverride = fObj.str("summary"),
                        mimeOverride = fObj.str("mimeType")
                    ) ?: return ToolResult.Failure("Cannot present file '$p' in bundle: file not found.")
                    entries += resolved
                }
                if (entries.isEmpty()) {
                    return ToolResult.Failure("ui.present (kind='files') had no valid files.")
                }
                PresentedPayload.FileBundle(
                    title = obj.str("title")?.takeIf { it.isNotBlank() } ?: "Files",
                    files = entries
                )
            }

            "cards" -> {
                val parsed = RichItemsParser.parse(argumentsJson)
                    ?: return ToolResult.Failure("Invalid kind='cards' payload: require 'title' and non-empty 'items'.")
                PresentedPayload.RichCards(parsed)
            }

            "gallery" -> {
                val parsed = MediaGalleryParser.parse(argumentsJson)
                    ?: return ToolResult.Failure("Invalid kind='gallery' payload: require non-empty 'images'.")
                PresentedPayload.Gallery(parsed)
            }

            "comparison" -> {
                val parsed = ComparisonBlocksParser.parse(argumentsJson)
                if (parsed.isEmpty()) {
                    return ToolResult.Failure("Invalid kind='comparison' payload: require non-empty 'blocks'.")
                }
                PresentedPayload.Comparison(parsed)
            }

            "html_app" -> {
                val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: "Interactive App"
                val htmlBody = obj.str("html")?.takeIf { it.isNotBlank() }
                    ?: obj.str("path")?.takeIf { it.isNotBlank() }?.let { readFileText(it, 350_000) }
                    ?: return ToolResult.Failure("ui.present (kind='html_app') requires 'html' markup or a valid 'path' to an HTML file.")
                PresentedPayload.HtmlApp(title = title, html = htmlBody)
            }

            "flashcards" -> {
                val deck = FlashcardParser.parse(argumentsJson)
                    ?: return ToolResult.Failure("Invalid kind='flashcards' payload: require 'topic' and 'cards'.")
                PresentedPayload.Flashcards(deck)
            }

            else -> return ToolResult.Failure("Unsupported ui.present kind '$kind'.")
        }

        val markerObj = EncodedPresentationMarker(
            slotId = slotId,
            position = placement,
            payload = builtPayload
        )
        val encoded = json.encodeToString(EncodedPresentationMarker.serializer(), markerObj)
        val summaryLabel = describePayload(builtPayload)
        val placeNote = when (placement) {
            CardPlacementPosition.TOP -> "pinned at the TOP of your reply"
            CardPlacementPosition.BOTTOM -> "placed at the BOTTOM of your reply"
            CardPlacementPosition.INLINE -> "anchored INLINE at your current reply position (or place [[present:$slotId]] anywhere in your prose to anchor it to an exact paragraph)"
        }
        return ToolResult.Success(
            "Presented $summaryLabel (slotId=$slotId, placement=${placement.name.lowercase()} — $placeNote).\n" +
                "$MARKER_PREFIX$encoded"
        )
    }

    private suspend fun resolveFileOrUrl(
        path: String,
        explicitName: String?,
        detailOverride: String?,
        summaryOverride: String?,
        mimeOverride: String?
    ): PresentedFileEntry? {
        if (path.startsWith("http://") || path.startsWith("https://")) {
            val fileName = explicitName?.takeIf { it.isNotBlank() }
                ?: path.substringAfterLast('/').substringBefore('?').ifBlank { "download" }
            val ext = fileName.substringAfterLast('.', "").uppercase()
            return PresentedFileEntry(
                path = path,
                name = fileName,
                format = ext,
                mimeType = mimeOverride ?: "application/octet-stream",
                sizeBytes = 0L,
                summary = summaryOverride.orEmpty(),
                detail = detailOverride ?: ext.ifBlank { "Web File" }
            )
        }
        val local = resolveLocalFile(path, explicitName) ?: return null
        return local.copy(
            detail = detailOverride?.takeIf { it.isNotBlank() } ?: local.detail,
            summary = summaryOverride?.takeIf { it.isNotBlank() } ?: local.summary,
            mimeType = mimeOverride?.takeIf { it.isNotBlank() } ?: local.mimeType
        )
    }

    private fun inferKind(obj: JsonObject): String? {
        val explicit = obj.str("kind")?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (explicit != null) return explicit
        return when {
            obj["files"] is JsonArray -> "files"
            !obj.str("html").isNullOrBlank() -> "html_app"
            obj["blocks"] is JsonArray -> "comparison"
            obj["images"] is JsonArray -> "gallery"
            obj["cards"] is JsonArray -> "flashcards"
            obj["items"] is JsonArray -> "cards"
            !obj.str("path").isNullOrBlank() -> "file"
            else -> null
        }
    }

    companion object {
        const val MARKER_PREFIX = "PRESENT_JSON:"
        private val slotCounter = AtomicInteger(0)
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun extractMarker(rawOutput: String): Pair<EncodedPresentationMarker?, String> {
            val idx = rawOutput.indexOf(MARKER_PREFIX)
            if (idx < 0) return null to rawOutput
            val jsonLine = rawOutput.substring(idx + MARKER_PREFIX.length).lineSequence().firstOrNull().orEmpty().trim()
            val marker = runCatching {
                json.decodeFromString(EncodedPresentationMarker.serializer(), jsonLine)
            }.getOrNull()
            val visible = rawOutput.substring(0, idx).trimEnd()
            return marker to visible
        }

        fun resolveActionTitle(argumentsJson: String): String {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return "Presenting item"
            val rawKind = obj["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            return when {
                rawKind == "file" -> "Presenting file"
                rawKind == "files" -> "Presenting files"
                rawKind == "cards" -> "Presenting cards"
                rawKind == "gallery" -> "Presenting gallery"
                rawKind == "comparison" -> "Presenting comparison"
                rawKind == "html_app" -> "Presenting app"
                rawKind == "flashcards" -> "Presenting flashcards"
                obj["files"] is JsonArray -> "Presenting files"
                obj["html"] != null -> "Presenting app"
                obj["blocks"] is JsonArray -> "Presenting comparison"
                obj["images"] is JsonArray -> "Presenting gallery"
                obj["cards"] is JsonArray -> "Presenting flashcards"
                obj["items"] is JsonArray -> "Presenting cards"
                obj["path"] != null -> "Presenting file"
                else -> "Presenting item"
            }
        }

        private fun describePayload(payload: PresentedPayload): String = when (payload) {
            is PresentedPayload.SingleFile -> "file '${payload.file.name}'"
            is PresentedPayload.FileBundle -> "${payload.files.size} file(s) '${payload.title}'"
            is PresentedPayload.RichCards -> "cards '${payload.content.title}'"
            is PresentedPayload.Gallery -> "gallery '${payload.gallery.title.ifBlank { "${payload.gallery.items.size} images" }}'"
            is PresentedPayload.Comparison -> "comparison (${payload.blocks.size} block(s))"
            is PresentedPayload.HtmlApp -> "interactive app '${payload.title}'"
            is PresentedPayload.Flashcards -> "flashcards '${payload.deck.topic}'"
            is PresentedPayload.Studio3DAsset -> "3D asset '${payload.asset.title}'"
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    }
}
