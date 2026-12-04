package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.MediaGalleryParser
import com.neuron.ai.core.permissions.Capability

/**
 * Native visual gallery / collage / horizontal carousel tool.
 * Validates the AI's structured image gallery JSON and renders it natively in chat
 * as a Bento photo collage, horizontal swipeable slider carousel, grid, or hero.
 */
class ShowImagesTool : Tool {

    override val id = MediaGalleryParser.TOOL_ID
    override val title = "Showing images"
    override val description =
        "Display real images inside chat in rich layouts: 'collage' (multi-photo bento collage grid), " +
            "'carousel' (horizontal swipeable slider cards with titles & captions), 'grid', or 'hero'. " +
            "Each item accepts imageUrl (verified public https URL from image.search), thumbnailUrl, " +
            "imageQuery (auto-resolved to a real photo if URL absent), title, and caption."
    override val requiredCapabilities: Set<Capability> = emptySet()
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 10_000L

    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "title": { "type": "string", "description": "Optional header above the gallery" },
            "layout": {
              "type": "string",
              "enum": ["collage", "carousel", "grid", "masonry", "hero"],
              "description": "'collage' for bento collage, 'carousel' for horizontal slider, 'masonry' for staggered photo cards"
            },
            "images": {
              "type": "array",
              "minItems": 1,
              "maxItems": 16,
              "items": {
                "type": "object",
                "properties": {
                  "imageUrl": { "type": "string", "description": "Direct public https image URL" },
                  "thumbnailUrl": { "type": "string", "description": "Optional fast thumbnail fallback URL" },
                  "imageQuery": { "type": "string", "description": "Search phrase to resolve image automatically" },
                  "title": { "type": "string", "description": "Short image title (great for carousel cards)" },
                  "caption": { "type": "string", "description": "Optional short subtitle or caption" },
                  "badge": { "type": "string", "description": "Optional corner pill badge" }
                }
              }
            }
          },
          "required": ["images"]
        }
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val gallery = MediaGalleryParser.parse(argumentsJson)
            ?: return ToolResult.Failure(
                "Invalid image gallery payload: pass 'images' with at least one imageUrl or imageQuery."
            )
        return ToolResult.Success(
            "Rendered ${gallery.items.size} image(s) in ${gallery.layout.name.lowercase()} layout" +
                (if (gallery.title.isNotBlank()) ": ${gallery.title}" else ".") +
                " The visual gallery is already displayed cleanly to the user."
        )
    }
}
