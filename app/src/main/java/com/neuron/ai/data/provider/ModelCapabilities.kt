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

    data class EffortVariantSplit(
        val baseId: String,
        val effort: String,
        val isThinkingSuffix: Boolean = false
    )

    data class CollapsedModelEntry(
        val primaryModelId: String,
        val displayName: String,
        val supportedEfforts: List<String>,
        val variantIdByEffort: Map<String, String>
    )

    private val EFFORT_ORDER = listOf("off", "none", "minimal", "low", "medium", "high", "xhigh", "max")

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
        "supportedEfforts",
        "thinkingLevels"
    )

    fun normalizeEffortToken(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "off", "disabled", "no" -> "off"
        "none" -> "none"
        "min", "minimal" -> "minimal"
        "low" -> "low"
        "med", "medium", "mid", "default" -> "medium"
        "high" -> "high"
        "xhigh", "extra_high", "extra-high", "very_high" -> "xhigh"
        "max", "maximum" -> "max"
        else -> null
    }

    fun sortEfforts(efforts: Collection<String>): List<String> =
        efforts.mapNotNull { normalizeEffortToken(it) }
            .distinct()
            .sortedBy { e -> EFFORT_ORDER.indexOf(e).let { if (it >= 0) it else Int.MAX_VALUE } }

    private val COLON_EFFORT_REGEX = Regex("""^(.+?):(off|none|minimal|min|low|medium|med|high|xhigh|max)$""", RegexOption.IGNORE_CASE)
    private val DASH_EFFORT_REGEX = Regex("""^(.+?)[-_](off|none|minimal|low|medium|med|high|xhigh|max)$""", RegexOption.IGNORE_CASE)

    fun splitEffortVariant(rawModelId: String): EffortVariantSplit? {
        val trimmed = rawModelId.trim()
        COLON_EFFORT_REGEX.matchEntire(trimmed)?.let { m ->
            val base = m.groupValues[1].trim()
            val effort = normalizeEffortToken(m.groupValues[2])
            if (base.isNotBlank() && effort != null) return EffortVariantSplit(base, effort)
        }
        DASH_EFFORT_REGEX.matchEntire(trimmed)?.let { m ->
            val base = m.groupValues[1].trim()
            val effort = normalizeEffortToken(m.groupValues[2])
            if (base.isNotBlank() && effort != null) return EffortVariantSplit(base, effort)
        }
        return null
    }

    /**
     * Collapses provider-split effort variants (e.g. `gemini-hydrogen-4-low`,
     * `gemini-hydrogen-4-medium`, `gemini-hydrogen-4-high`) into ONE base model entry
     * with a mapped effort selector (`variantIdByEffort`) so the user sees a clean single
     * model in the switcher while selecting effort separately.
     */
    fun collapseEffortVariants(
        rawModelIds: List<String>,
        explicitEffortsById: Map<String, List<String>> = emptyMap(),
        preferredDefaultId: String? = null,
        providerKind: ProviderConfig.Kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
        baseUrl: String = ""
    ): List<CollapsedModelEntry> {
        val cleanIds = rawModelIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanIds.isEmpty()) return emptyList()
        val exactSet = cleanIds.toHashSet()

        // First pass: check paired `-thinking` models where exact unsuffixed sibling also exists
        fun groupKeyAndEffort(id: String): Pair<String, String?> {
            splitEffortVariant(id)?.let { return it.baseId to it.effort }
            val lower = id.lowercase()
            if (lower.endsWith("-thinking") && id.dropLast("-thinking".length) in exactSet) {
                return id.dropLast("-thinking".length) to "high"
            }
            return id to null
        }

        val groups = linkedMapOf<String, MutableList<Pair<String, String?>>>()
        cleanIds.forEach { rawId ->
            val (baseKey, tag) = groupKeyAndEffort(rawId)
            val normKey = baseKey.lowercase()
            groups.getOrPut(normKey) { mutableListOf() }.add(rawId to tag)
        }

        val out = mutableListOf<CollapsedModelEntry>()
        for ((_, members) in groups) {
            val taggedCount = members.count { it.second != null }
            val hasMultipleEfforts = members.size >= 2 && taggedCount >= 1
            if (!hasMultipleEfforts) {
                for ((rawId, _) in members) {
                    val detected = sortEfforts(
                        explicitEffortsById[rawId].orEmpty().ifEmpty {
                            estimateSupportedEffortsForModel(providerKind, baseUrl, rawId)
                        }
                    )
                    out += CollapsedModelEntry(
                        primaryModelId = rawId,
                        displayName = rawId,
                        supportedEfforts = detected,
                        variantIdByEffort = emptyMap()
                    )
                }
                continue
            }

            // Pick clean unsuffixed base ID if present, otherwise shared base prefix cleanly
            val unsuffixed = members.firstOrNull { it.second == null }?.first
            val firstTaggedBase = members.firstNotNullOfOrNull { (id, tag) ->
                if (tag != null) splitEffortVariant(id)?.baseId ?: id.removeSuffix("-thinking") else null
            }
            val canonicalBase = unsuffixed ?: firstTaggedBase ?: members.first().first

            val variantMap = linkedMapOf<String, String>()
            val mergedEfforts = linkedSetOf<String>()
            for ((rawId, tag) in members) {
                val explicitForRaw = explicitEffortsById[rawId].orEmpty()
                if (tag != null) {
                    variantMap.putIfAbsent(tag, rawId)
                    mergedEfforts += tag
                    mergedEfforts.addAll(explicitForRaw)
                } else {
                    if (members.any { it.first.equals("$rawId-thinking", ignoreCase = true) }) {
                        variantMap.putIfAbsent("off", rawId)
                        mergedEfforts += "off"
                    }
                    if (explicitForRaw.isNotEmpty()) {
                        mergedEfforts.addAll(explicitForRaw)
                    }
                }
            }
            if (unsuffixed != null && variantMap.isNotEmpty()) {
                // Default fallback for unsuffixed ID if one level wasn't suffixed
                val missingStd = EFFORT_ORDER.firstOrNull { it in listOf("medium", "low") && it !in variantMap }
                if (missingStd != null && !variantMap.containsValue(unsuffixed)) {
                    variantMap[missingStd] = unsuffixed
                    mergedEfforts += missingStd
                }
            }
            val sorted = sortEfforts(mergedEfforts).ifEmpty {
                sortEfforts(variantMap.keys)
            }
            val primaryDisplay = if (preferredDefaultId != null && members.any { it.first == preferredDefaultId } && unsuffixed == null) {
                canonicalBase
            } else canonicalBase

            out += CollapsedModelEntry(
                primaryModelId = primaryDisplay,
                displayName = primaryDisplay,
                supportedEfforts = sorted,
                variantIdByEffort = variantMap
            )
        }
        return out
    }

    /**
     * Resolves a user/Auto `(selectedModelId, requestedEffort)` to the actual upstream
     * model ID and API `reasoningEffort` header/body field. Handles both variant-split
     * providers (`gemini-hydrogen-4` + `"high"` -> `gemini-hydrogen-4-high`) and native
     * single-model effort parameters.
     */
    fun resolveExecutionModelAndEffort(
        selectedModelId: String,
        requestedEffort: String?,
        variantIdByEffort: Map<String, String> = emptyMap(),
        availableProviderModelIds: Collection<String> = emptyList()
    ): Pair<String, String?> {
        val normReq = normalizeEffortToken(requestedEffort)
        if (normReq != null && variantIdByEffort.isNotEmpty()) {
            variantIdByEffort[normReq]?.let { return it to normReq }
            // Closest effort fallback if exact isn't in map
            val fallback = when (normReq) {
                "off", "none" -> variantIdByEffort["minimal"] ?: variantIdByEffort["low"]
                "minimal" -> variantIdByEffort["off"] ?: variantIdByEffort["low"]
                "xhigh", "max" -> variantIdByEffort["high"] ?: variantIdByEffort["medium"]
                else -> variantIdByEffort[normReq]
            }
            if (fallback != null) return fallback to normReq
        }
        if (normReq != null && availableProviderModelIds.isNotEmpty()) {
            val candidates = listOf(
                "$selectedModelId-$normReq",
                "${selectedModelId}_$normReq",
                "$selectedModelId:$normReq"
            )
            val matched = availableProviderModelIds.firstOrNull { avail ->
                candidates.any { c -> avail.equals(c, ignoreCase = true) }
            }
            if (matched != null) return matched to normReq
        }
        return selectedModelId to normReq
    }

    private fun parseEffortList(el: JsonElement?): List<String> {
        val arr = el as? JsonArray ?: return emptyList()
        return sortEfforts(
            arr.mapNotNull { item ->
                when (item) {
                    is JsonPrimitive -> item.contentOrNull
                    is JsonObject -> (item["id"] as? JsonPrimitive)?.contentOrNull
                        ?: (item["level"] as? JsonPrimitive)?.contentOrNull
                        ?: (item["name"] as? JsonPrimitive)?.contentOrNull
                        ?: (item["value"] as? JsonPrimitive)?.contentOrNull
                    else -> null
                }
            }
        )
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
            (obj["capabilities"] as? JsonObject)?.let { capObj ->
                for (key in EXPLICIT_EFFORT_KEYS) {
                    val parsed = parseEffortList(capObj[key])
                    if (parsed.isNotEmpty()) return parsed
                }
            }
            (obj["reasoning"] as? JsonObject)?.let { rObj ->
                for (key in listOf("supported_efforts", "effort_levels", "levels", "efforts")) {
                    val parsed = parseEffortList(rObj[key])
                    if (parsed.isNotEmpty()) return parsed
                }
            }
            (obj["thinking"] as? JsonObject)?.let { tObj ->
                for (key in listOf("supported_levels", "levels", "efforts", "supported_efforts")) {
                    val parsed = parseEffortList(tObj[key])
                    if (parsed.isNotEmpty()) return parsed
                }
            }
            (obj["thinkingConfig"] as? JsonObject ?: obj["thinking_config"] as? JsonObject)?.let { tcObj ->
                for (key in listOf("supported_levels", "levels", "supportedThinkingLevels", "efforts")) {
                    val parsed = parseEffortList(tcObj[key])
                    if (parsed.isNotEmpty()) return parsed
                }
            }
            when (val variantsEl = obj["variants"]) {
                is JsonObject -> {
                    val keys = sortEfforts(variantsEl.keys)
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
            val hasReasoningParam = "reasoning_effort" in supportedParams ||
                "reasoning" in supportedParams ||
                "effort" in supportedParams ||
                "include_reasoning" in supportedParams ||
                "thinking" in supportedParams ||
                "enable_thinking" in supportedParams
            return if (hasReasoningParam) {
                buildList {
                    if ("enable_thinking" in supportedParams || "include_reasoning" in supportedParams || "thinking" in supportedParams) {
                        add("off")
                    }
                    if ("minimal" in supportedParams) add("minimal")
                    add("low")
                    add("medium")
                    add("high")
                    if ("xhigh" in supportedParams) add("xhigh")
                }.let { sortEfforts(it) }
            } else {
                emptyList()
            }
        }

        if (isAntigravity) {
            val supportsThinkingFlag = (obj?.get("supportsThinking") as? JsonPrimitive)?.booleanOrNull == true ||
                obj?.containsKey("thinkingBudget") == true ||
                obj?.containsKey("thinking") == true ||
                obj?.containsKey("thinkingConfig") == true ||
                obj?.containsKey("thinkingLevel") == true ||
                (obj?.get("capabilities") as? JsonObject)?.let { cap ->
                    (cap["thinking"] as? JsonPrimitive)?.booleanOrNull == true ||
                        (cap["reasoning"] as? JsonPrimitive)?.booleanOrNull == true
                } == true
            val estimated = estimateAntigravityEfforts(rawId)
            return if (estimated.isNotEmpty()) {
                estimated
            } else if (supportsThinkingFlag) {
                listOf("off", "low", "medium", "high")
            } else {
                emptyList()
            }
        }

        val jsonSupportsThinking = obj?.let { o ->
            (o["supportsThinking"] as? JsonPrimitive)?.booleanOrNull == true ||
                (o["supports_thinking"] as? JsonPrimitive)?.booleanOrNull == true ||
                (o["reasoning"] as? JsonPrimitive)?.booleanOrNull == true ||
                (o["thinking"] as? JsonPrimitive)?.booleanOrNull == true ||
                o.containsKey("thinkingBudget") ||
                o.containsKey("maxThinkingTokens") ||
                (o["capabilities"] as? JsonObject)?.let { cap ->
                    (cap["thinking"] as? JsonPrimitive)?.booleanOrNull == true ||
                        (cap["reasoning"] as? JsonPrimitive)?.booleanOrNull == true
                } == true
        } ?: false

        val direct = estimateDirectOpenAiEfforts(rawId, baseUrl)
        return if (direct.isNotEmpty()) direct else if (jsonSupportsThinking) listOf("off", "low", "medium", "high") else emptyList()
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
        if (splitEffortVariant(lower) != null) return emptyList()
        return when {
            Regex("""^gemini-3(?:\.\d+)?-flash|^gemini-hydrogen|^gemini-4-hydrogen""").containsMatchIn(lower) ->
                listOf("off", "minimal", "low", "medium", "high")
            Regex("""^gemini-3(?:\.\d+)?-pro|^gemini-4(?:\.\d+)?-pro""").containsMatchIn(lower) ->
                listOf("low", "medium", "high")
            Regex("""^gemini-2\.5-(pro|flash)""").containsMatchIn(lower) &&
                !lower.contains("lite") && !lower.contains("image") ->
                listOf("off", "low", "medium", "high")
            lower.contains("claude") && (
                lower.contains("thinking") ||
                    lower.contains("4-5") || lower.contains("4.5") ||
                    lower.contains("4-6") || lower.contains("4.6") ||
                    lower.contains("5-") || lower.contains("5.") ||
                    lower.contains("sonnet-4") || lower.contains("opus-4") ||
                    lower.contains("3-7") || lower.contains("3.7")
                ) -> listOf("off", "low", "medium", "high", "max")
            else -> emptyList()
        }
    }

    private fun estimateDirectOpenAiEfforts(modelId: String, baseUrl: String): List<String> {
        val lower = modelId.lowercase()
        val lowerUrl = baseUrl.lowercase()
        if (splitEffortVariant(lower) != null) return emptyList()
        // OpenAI o-series / GPT-5 / GPT-6 / Codex
        if (Regex("""(?i)\b(o1|o3|o4|gpt-5|gpt-6|codex)\b""").containsMatchIn(lower) &&
            !lower.contains("o1-mini") && !lower.contains("o1-preview")
        ) {
            return if (Regex("""(?i)gpt-5|gpt-6|codex""").containsMatchIn(lower)) {
                listOf("off", "minimal", "low", "medium", "high", "xhigh")
            } else {
                listOf("low", "medium", "high")
            }
        }
        // Gemini 2.5 / 3 / 4 / Hydrogen (Google AI Studio, Gemini OpenAI-compat, OmniRoute, OpenRouter)
        if ((lowerUrl.contains("generativelanguage.googleapis.com") ||
                lower.startsWith("gemini-") || lower.contains("/gemini-")) &&
            Regex("""(?i)gemini-(2\.5|3|4|hydrogen)""").containsMatchIn(lower) &&
            !lower.contains("image")
        ) {
            return if (lower.contains("pro")) listOf("low", "medium", "high")
            else listOf("off", "minimal", "low", "medium", "high")
        }
        // DeepSeek V3.2 / V4, Qwen3, Grok-3-mini / Grok-4, GLM-4.5 / 5
        if (Regex("""(?i)(deepseek-v3\.2|deepseek-v4|qwen3|grok-3-mini|grok-4|glm-4\.5|glm-5)""").containsMatchIn(lower)) {
            return listOf("off", "low", "medium", "high")
        }
        // Anthropic / Claude 3.7 / 4 / 5 reasoning / extended thinking
        if (lower.contains("claude") && (
                lower.contains("thinking") || lower.contains("3.7") || lower.contains("3-7") ||
                    Regex("""(?i)claude-(sonnet|opus|haiku)?[-_ ]?(4|5)""").containsMatchIn(lower)
                )
        ) {
            return listOf("off", "low", "medium", "high", "max")
        }
        return emptyList()
    }
}
