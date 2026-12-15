package com.neuron.ai.data.provider

import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProviderConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Milestone 3 multimodal support. A model's true capability set is provider-
 * declared metadata when available; for OpenAI-compatible endpoints that
 * don't expose it, we estimate from well-known model-id patterns and the
 * user's provider config flags. Estimates NEVER overpromise: an unsupported
 * input is rejected BEFORE it reaches the model.
 */
object ModelCapabilities {

    private val visionPatterns = listOf(
        Regex("(?i)gpt-4o|gpt-4\\.1|gpt-4-turbo|o4-mini|omni"),
        Regex("(?i)gemini|flash|pro"),
        Regex("(?i)claude-3|claude-4|claude-sonnet|claude-opus|claude-haiku"),
        Regex("(?i)llava|vision|vl|pixtral|qwen.*vl|internvl"),
        Regex("(?i)grok-(2|3|4)-vision|grok-vision")
    )

    private val toolPatterns = listOf(
        Regex("(?i)gpt-4|gpt-3\\.5|o1|o3|o4"),
        Regex("(?i)gemini|flash|pro"),
        Regex("(?i)claude"),
        Regex("(?i)llama-3|llama4|mixtral|qwen|deepseek|mistral|grok")
    )

    fun estimateVision(modelId: String, visionEnabled: Boolean): Boolean =
        visionEnabled || visionPatterns.any { it.containsMatchIn(modelId) }

    /**
     * Stricter catalog heuristic for multi-model providers where provider-wide
     * [visionEnabled] defaults to true even for text-only models (e.g. deepseek-r1).
     */
    fun estimateCatalogVision(modelId: String, visionEnabled: Boolean): Boolean =
        visionEnabled && visionPatterns.any { it.containsMatchIn(modelId) }

    fun estimateTools(modelId: String, toolsEnabled: Boolean): Boolean =
        toolsEnabled || toolPatterns.any { it.containsMatchIn(modelId) } || modelId.contains("auto", ignoreCase = true)

    /** Builds a capability-aware [Model] for the agent loop. */
    fun estimate(id: String, visionEnabled: Boolean, toolsEnabled: Boolean): Model = Model(
        id = id,
        displayName = id,
        supportsVision = estimateVision(id, visionEnabled),
        supportsTools = estimateTools(id, toolsEnabled),
        contextWindowTokens = estimateContextWindow(id)
    )

    /**
     * Conservative context-window estimate from well-known model-id patterns
     * (tokens). Used by the context budgeter; providers that can report a
     * real window override via Model.contextWindowTokens. Unknown models get
     * the smallest common window — under-promise, never overflow.
     */
    fun estimateContextWindow(modelId: String): Int = when {
        Regex("""(?i)gpt-4-turbo|gpt-4o|gpt-4\.1|o3|o4-mini""").containsMatchIn(modelId) -> 128_000
        Regex("""(?i)gpt-4\b""").containsMatchIn(modelId) -> 8_000
        Regex("""(?i)gpt-3\.5""").containsMatchIn(modelId) -> 16_000
        Regex("""(?i)gemini-1\.5-pro|gemini-2|gemini-3|gemini-pro""").containsMatchIn(modelId) -> 128_000
        Regex("""(?i)gemini-1\.5-flash|gemini-flash""").containsMatchIn(modelId) -> 128_000
        Regex("""(?i)claude-3-5|claude-3\.5|claude-4|claude-(sonnet|opus|haiku)-4""").containsMatchIn(modelId) -> 200_000
        Regex("""(?i)claude-3(opus|sonnet|haiku)""").containsMatchIn(modelId) -> 200_000
        Regex("""(?i)llama-3\.1|llama-3\.3|llama4""").containsMatchIn(modelId) -> 128_000
        Regex("""(?i)llama-3\b""").containsMatchIn(modelId) -> 8_000
        Regex("""(?i)deepseek""").containsMatchIn(modelId) -> 64_000
        Regex("""(?i)qwen2?\.5|qwen3""").containsMatchIn(modelId) -> 32_000
        Regex("""(?i)mistral|mixtral""").containsMatchIn(modelId) -> 32_000
        Regex("""(?i)grok""").containsMatchIn(modelId) -> 128_000
        else -> 8_000
    }

    /**
     * Validates a planned send against the model's capabilities.
     * Returns null when OK, or a user-presentable rejection reason.
     */
    fun validateInput(model: Model, attachments: List<Attachment>): String? {
        val images = attachments.filter { it.isImage }
        if (images.isNotEmpty() && !model.supportsVision) {
            return "The selected model (${model.id}) does not support images. " +
                "Pick a vision-capable model in the top-bar selector (e.g. GPT-4o, " +
                "Gemini, Claude) or remove the image attachment."
        }
        return null
    }

    private val EXPLICIT_EFFORT_KEYS = listOf(
        "supported_reasoning_levels",
        "reasoning_efforts",
        "supported_effort_levels",
        "effort_levels",
        "thinking_levels",
        "supported_thinking_levels",
        "supportedThinkingLevels",
        "supportedReasoningEfforts",
        "reasoningEfforts",
        "effortLevels",
        "supportedEfforts"
    )

    private fun parseEffortList(el: JsonElement?): List<String> {
        val arr = el as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                is JsonObject -> (item["id"] as? JsonPrimitive)?.contentOrNull
                    ?: (item["level"] as? JsonPrimitive)?.contentOrNull
                    ?: (item["name"] as? JsonPrimitive)?.contentOrNull
                else -> null
            }?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        }.distinct()
    }

    /**
     * Resolves provider-declared reasoning/thinking effort levels for a discovered model.
     * Returns an empty list whenever the provider does not expose or support effort control.
     */
    fun extractSupportedEffortsFromJson(
        obj: JsonObject?,
        rawId: String,
        hasExplicitParamSchema: Boolean = false,
        supportedParams: Set<String> = emptySet(),
        isAntigravity: Boolean = false,
        baseUrl: String = ""
    ): List<String> {
        if (obj != null) {
            for (key in EXPLICIT_EFFORT_KEYS) {
                val parsed = parseEffortList(obj[key])
                if (parsed.isNotEmpty()) return parsed
            }
            (obj["reasoning"] as? JsonObject)?.let { rObj ->
                for (key in listOf("supported_efforts", "effort_levels", "levels")) {
                    val parsed = parseEffortList(rObj[key])
                    if (parsed.isNotEmpty()) return parsed
                }
            }
            (obj["thinking"] as? JsonObject)?.let { tObj ->
                for (key in listOf("supported_levels", "levels", "efforts")) {
                    val parsed = parseEffortList(tObj[key])
                    if (parsed.isNotEmpty()) return parsed
                }
            }
            when (val variantsEl = obj["variants"]) {
                is JsonObject -> {
                    val keys = variantsEl.keys.map { it.trim().lowercase() }
                        .filter { it in setOf("none", "minimal", "low", "medium", "high", "xhigh", "max") }
                    if (keys.isNotEmpty()) return keys
                }
                is JsonArray -> {
                    val parsed = parseEffortList(variantsEl)
                    if (parsed.isNotEmpty()) return parsed
                }
                else -> Unit
            }
        }

        if (hasExplicitParamSchema) {
            return if ("reasoning_effort" in supportedParams ||
                "reasoning" in supportedParams ||
                "effort" in supportedParams
            ) {
                buildList {
                    if ("minimal" in supportedParams) add("minimal")
                    add("low")
                    add("medium")
                    add("high")
                    if ("xhigh" in supportedParams) add("xhigh")
                }
            } else {
                emptyList()
            }
        }

        if (isAntigravity) {
            val supportsThinkingFlag = (obj?.get("supportsThinking") as? JsonPrimitive)?.booleanOrNull == true ||
                obj?.containsKey("thinkingBudget") == true ||
                obj?.containsKey("thinking") == true
            val estimated = estimateAntigravityEfforts(rawId)
            return if (estimated.isNotEmpty()) {
                estimated
            } else if (supportsThinkingFlag) {
                listOf("low", "medium", "high")
            } else {
                emptyList()
            }
        }

        return estimateDirectOpenAiEfforts(rawId, baseUrl)
    }

    fun estimateSupportedEffortsForModel(
        providerKind: ProviderConfig.Kind,
        baseUrl: String,
        modelId: String
    ): List<String> = when (providerKind) {
        ProviderConfig.Kind.ANTIGRAVITY -> estimateAntigravityEfforts(modelId)
        ProviderConfig.Kind.OPENAI_COMPATIBLE -> estimateDirectOpenAiEfforts(modelId, baseUrl)
    }

    private fun estimateAntigravityEfforts(modelId: String): List<String> {
        val lower = modelId.lowercase()
        val hasFixedTierSuffix = Regex("""-(minimal|low|medium|high|max)$""").containsMatchIn(lower)
        if (hasFixedTierSuffix) return emptyList()
        return when {
            Regex("""^gemini-3(?:\.\d+)?-flash""").containsMatchIn(lower) ->
                listOf("minimal", "low", "medium", "high")
            Regex("""^gemini-3(?:\.\d+)?-pro""").containsMatchIn(lower) ->
                listOf("low", "medium", "high")
            Regex("""^gemini-2\.5-(pro|flash)""").containsMatchIn(lower) &&
                !lower.contains("lite") && !lower.contains("image") ->
                listOf("low", "medium", "high")
            lower.contains("claude") && (
                lower.contains("thinking") ||
                    lower.contains("4-5") || lower.contains("4.5") ||
                    lower.contains("4-6") || lower.contains("4.6") ||
                    lower.contains("3-7") || lower.contains("3.7")
                ) -> listOf("low", "medium", "high", "max")
            else -> emptyList()
        }
    }

    private fun estimateDirectOpenAiEfforts(modelId: String, baseUrl: String): List<String> {
        val lower = modelId.lowercase()
        val lowerUrl = baseUrl.lowercase()
        // Only models whose upstream API actually exposes reasoning_effort without /models metadata
        if (Regex("""(?i)\b(o1|o3|o4|gpt-5|codex)\b""").containsMatchIn(lower) &&
            !lower.contains("o1-mini") && !lower.contains("o1-preview")
        ) {
            return listOf("low", "medium", "high")
        }
        if (lowerUrl.contains("generativelanguage.googleapis.com") &&
            Regex("""(?i)gemini-(2\.5|3)""").containsMatchIn(lower) &&
            !lower.contains("lite")
        ) {
            return listOf("low", "medium", "high")
        }
        return emptyList()
    }
}
