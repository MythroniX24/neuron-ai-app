package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.web.YouTubeTranscriptExtractor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * YouTube & Video Deep Analyzer tool (#11): fetches video metadata, clickable
 * chapter timestamps, and timed caption transcripts for long lectures, tutorials,
 * podcasts, and Q&A without leaving Neuron.
 */
class VideoAnalyzerTool(
    private val extractor: YouTubeTranscriptExtractor
) : Tool {

    override val id = "video.analyze"
    override val title = "Analyzing video"
    override val description =
        "Extracts YouTube video title, author, duration, timestamped chapters, and full transcript " +
            "so you can summarize long videos, create study notes/flashcards, or answer timestamped Q&A."
    override val requiredCapabilities = setOf(Capability.NETWORK)
    override val riskLevel = RiskLevel.SAFE
    override val timeoutMs = 25_000L
    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "url": { "type": "string", "description": "YouTube watch/shorts/youtu.be URL or 11-char video id" },
            "maxChars": { "type": "integer", "description": "Max transcript characters to include (default 18000)" }
          },
          "required": ["url"]
        }
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid arguments: provide 'url'.")
        val url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            ?: return ToolResult.Failure("Missing required argument: url")
        val maxChars = (obj["maxChars"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
            ?.coerceIn(1_500, 40_000) ?: 18_000

        val result = extractor.analyze(url)
            ?: return ToolResult.Failure("Could not parse a supported video URL from: $url")

        val output = buildString {
            appendLine("<<<UNTRUSTED_WEB_DATA url=\"${result.url}\">>>")
            appendLine("Title: ${result.title}")
            if (result.author.isNotBlank()) appendLine("Channel: ${result.author}")
            if (result.durationSec > 0) appendLine("Duration: ${YouTubeTranscriptExtractor.formatTimestamp(result.durationSec.toLong())}")
            if (!result.captionLanguage.isNullOrBlank()) appendLine("Captions: ${result.captionLanguage}")
            if (result.chapters.isNotEmpty()) {
                appendLine("\nChapters:")
                result.chapters.take(40).forEach { ch ->
                    appendLine("- [${ch.timestampLabel}] ${ch.title}")
                }
            }
            if (result.transcriptLines.isNotEmpty()) {
                appendLine("\nTimestamped Transcript:")
                val transcriptText = result.transcriptLines.joinToString("\n").take(maxChars)
                appendLine(transcriptText)
            } else {
                appendLine("\nNo caption track was available for this video. Description:")
                appendLine(result.description.ifBlank { "(No description available)" })
            }
            append("<<<END_UNTRUSTED_WEB_DATA>>>")
        }
        return ToolResult.Success(output)
    }
}
