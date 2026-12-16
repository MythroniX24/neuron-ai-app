package com.neuron.ai.core.intelligence

/**
 * Latest 2025-2026 model tier, effort-variant, speed-prior, and capability registry
 * synthesized from NadirClaw's MODEL_REGISTRY and LiteLLM AdaptiveRouter tier priors.
 *
 * IMPORTANT: Provides structural priors ONLY — never fabricates measured
 * [CapabilityScore] entries (`score == null` stays UNKNOWN until real benchmark
 * or objective runtime evidence exists).
 */
object ModelTierRegistry {

    enum class QualityTier(val rank: Int, val baseBanditPrior: Double, val fallbackQualityScore: Double) {
        TIER_1_FAST(rank = 1, baseBanditPrior = 0.44, fallbackQualityScore = 56.0),
        TIER_2_WORKHORSE(rank = 2, baseBanditPrior = 0.64, fallbackQualityScore = 70.0),
        TIER_3_FRONTIER(rank = 3, baseBanditPrior = 0.80, fallbackQualityScore = 84.0),
        TIER_4_FLAGSHIP_REASONER(rank = 4, baseBanditPrior = 0.88, fallbackQualityScore = 91.0)
    }

    data class ModelTierProfile(
        val tier: QualityTier,
        val strengths: Set<CapabilityCategory>,
        val isFastArchitecture: Boolean,
        val isReasoningSpecialist: Boolean,
        val isCoderSpecialist: Boolean,
        val estimatedContextTokens: Int?,
        val explicitEffortTag: String? = null,
        val isHighEffortVariant: Boolean = false,
        val isLowEffortVariant: Boolean = false,
        val isUltraLightEconomy: Boolean = false,
        val estimatedTpsPrior: Double = 60.0,
        val estimatedLatencyPriorMs: Double = 1_800.0,
        val estimatedCostPer1MPrior: Double = 2.0
    )

    private val HIGH_EFFORT_TAG_REGEX = Regex("""(?i)(?:^|[-_:/])(high|xhigh|max)(?:$|[-_:/])""")
    private val LOW_EFFORT_TAG_REGEX = Regex("""(?i)(?:^|[-_:/])(off|none|minimal|low)(?:$|[-_:/])""")
    private val MED_EFFORT_TAG_REGEX = Regex("""(?i)(?:^|[-_:/])(medium|med)(?:$|[-_:/])""")

    private val FLAGSHIP_REASONER_REGEX = Regex(
        """(?i)(claude[-_ ]?opus[-_ ]?(?:4|5)|gpt[-_ ]?(?:5\.2|5\.3|5\.4|6[-_ ]?sol)|o3(?:-pro)?(?:\b|$)|o4-pro|""" +
            """gemini[-_ ]?(?:3(?:\.\d+)?|2\.5)[-_ ]?pro|gemini[-_ ]?(?:hydrogen[-_ ]?4|4[-_ ]?hydrogen).*?(?:high|xhigh|max)|""" +
            """deepseek[-_ ]?(?:r1|v4[-_ ]?pro|reasoner)|""" +
            """grok[-_ ]?4(?:\.\d+)?(?:[-_ ]?(?:heavy|reasoning))?|qwen[-_ ]?3[-_ ]?(?:235b|max))"""
    )

    private val FRONTIER_REGEX = Regex(
        """(?i)(claude[-_ ]?sonnet[-_ ]?(?:4|5)|gpt[-_ ]?(?:5(?:\.\d+)?|4\.1)(?!.*(?:mini|nano|lite))|""" +
            """o1(?!.*mini)|o4[-_ ]?mini|o3[-_ ]?mini|codex|devstral|codestral|""" +
            """gemini[-_ ]?(?:3(?:\.\d+)?|4)[-_ ]?(?:flash|hydrogen)(?!.*(?:lite|nano|mini))|gemini[-_ ]?hydrogen(?!.*(?:lite|nano|mini))|""" +
            """deepseek[-_ ]?v3\.2|deepseek[-_ ]?v4(?!.*pro)|minimax[-_ ]?m3(?:\b|$)|""" +
            """grok[-_ ]?3(?!.*mini)|glm[-_ ]?(?:4\.5|5)|llama[-_ ]?4[-_ ]?maverick)"""
    )

    private val FAST_ECONOMY_REGEX = Regex(
        """(?i)(?:(?:^|[^a-z0-9])(?:nano|lite|flashlite|micro|tiny|1b|1\.5b|2b|3b|4b|7b|8b|4o[-_ ]?mini|4\.1[-_ ]?mini|5[-_ ]?(?:mini|nano)|""" +
            """gpt[-_ ]?3\.5|gemini[-_ ]?(?:1\.5|2\.0|2\.5|3(?:\.\d+)?)[-_ ]?(?:flash[-_ ]?lite|lite)|""" +
            """gemini[-_ ]?(?:1\.5|2\.0|2\.5)[-_ ]?flash|haiku[-_ ]?3(?:\.5)?|""" +
            """llama[-_ ]?3(?:\.1)?[-_ ]?8b|gemma[-_ ]?2[-_ ]?[29]b|phi[-_ ]?[34][-_ ]?mini|deepseek[-_ ]?chat)(?:$|[^a-z0-9]))"""
    )

    private val ULTRA_LIGHT_ECONOMY_REGEX = Regex(
        """(?i)(?:^|[^a-z0-9])(lite|flashlite|nano|mini|micro|tiny|haiku|1b|1\.5b|2b|3b|4b)(?:$|[^a-z0-9])"""
    )

    private val CODER_REGEX = Regex(
        """(?i)(codex|coder|codestral|devstral|sonnet|opus|deepseek|qwen[-_ ]?(?:2\.5|3)|gpt[-_ ]?[56]|o3|o4|gemini[-_ ]?(?:2\.5|3|4|hydrogen))"""
    )

    private val REASONER_REGEX = Regex(
        """(?i)(r1|o1|o3|o4|reason|think|opus|pro|gpt[-_ ]?[56]|qwq|k2|grok[-_ ]?4|hydrogen[-_ ]?4[-_ ]?(?:medium|high|max))"""
    )

    private val FAST_ARCH_REGEX = Regex(
        """(?i)(?:^|[^a-z0-9])(flash|flashlite|mini|haiku|nano|lite|fast|turbo|hydrogen|spark|instant|luna|8b|7b|4b|3b)(?:$|[^a-z0-9])"""
    )

    fun detectExplicitEffortTag(modelId: String): String? {
        val clean = modelId.trim().lowercase()
        val tail = clean.substringAfterLast(':')
        val fromColon = when (tail) {
            "off", "none", "minimal", "low", "medium", "med", "high", "xhigh", "max" ->
                if (tail == "med") "medium" else tail
            else -> null
        }
        if (fromColon != null) return fromColon
        return when {
            Regex("""[-_](xhigh)$""").containsMatchIn(clean) -> "xhigh"
            Regex("""[-_](minimal)$""").containsMatchIn(clean) -> "minimal"
            Regex("""[-_](medium|med)$""").containsMatchIn(clean) -> "medium"
            Regex("""[-_](high)$""").containsMatchIn(clean) -> "high"
            Regex("""[-_](low)$""").containsMatchIn(clean) -> "low"
            Regex("""[-_](max)$""").containsMatchIn(clean) -> "max"
            Regex("""[-_](none|off)$""").containsMatchIn(clean) -> "off"
            else -> null
        }
    }

    fun resolve(modelId: String, canonicalId: String = modelId, isLocal: Boolean = false): ModelTierProfile {
        val hay = "$modelId $canonicalId".lowercase()
        val explicitEffort = detectExplicitEffortTag(modelId) ?: detectExplicitEffortTag(canonicalId)
        val isHighEffort = explicitEffort in setOf("high", "xhigh", "max") ||
            HIGH_EFFORT_TAG_REGEX.containsMatchIn(modelId) ||
            (hay.contains("thinking") && !LOW_EFFORT_TAG_REGEX.containsMatchIn(modelId))
        val isLowEffort = explicitEffort in setOf("off", "none", "minimal", "low")
        val isUltraLight = !isHighEffort && ULTRA_LIGHT_ECONOMY_REGEX.containsMatchIn(hay)

        val isCoder = CODER_REGEX.containsMatchIn(hay)
        val isReasoner = REASONER_REGEX.containsMatchIn(hay) || isHighEffort

        // A `-high` / `-xhigh` / `-thinking` variant is NEVER a low-latency fast architecture even if named `hydrogen`/`flash`.
        val isFast = !isHighEffort && (isLowEffort || isUltraLight || FAST_ARCH_REGEX.containsMatchIn(hay))

        val tier = when {
            isLocal -> when {
                Regex("""(?i)(32b|34b|70b|72b|120b)""").containsMatchIn(hay) -> QualityTier.TIER_2_WORKHORSE
                else -> QualityTier.TIER_1_FAST
            }
            FLAGSHIP_REASONER_REGEX.containsMatchIn(hay) -> QualityTier.TIER_4_FLAGSHIP_REASONER
            isUltraLight -> QualityTier.TIER_1_FAST
            FRONTIER_REGEX.containsMatchIn(hay) -> {
                if (isHighEffort) QualityTier.TIER_4_FLAGSHIP_REASONER else QualityTier.TIER_3_FRONTIER
            }
            FAST_ECONOMY_REGEX.containsMatchIn(hay) -> QualityTier.TIER_1_FAST
            isHighEffort -> QualityTier.TIER_3_FRONTIER
            else -> QualityTier.TIER_2_WORKHORSE
        }

        val strengths = linkedSetOf<CapabilityCategory>().apply {
            add(CapabilityCategory.GENERAL_INTELLIGENCE)
            add(CapabilityCategory.INSTRUCTION_FOLLOWING)
            if (isCoder) {
                add(CapabilityCategory.CODING)
                add(CapabilityCategory.DEBUGGING)
                add(CapabilityCategory.STRUCTURED_OUTPUT)
            }
            if (isReasoner || tier >= QualityTier.TIER_3_FRONTIER) {
                add(CapabilityCategory.LOGICAL_REASONING)
                add(CapabilityCategory.MATHEMATICS)
                add(CapabilityCategory.SCIENTIFIC_REASONING)
                add(CapabilityCategory.DATA_ANALYSIS)
            }
            if (hay.contains("claude") || hay.contains("gpt-4") || hay.contains("gpt-5") || hay.contains("gemini")) {
                add(CapabilityCategory.CREATIVE_WRITING)
                add(CapabilityCategory.MULTILINGUAL)
                add(CapabilityCategory.TOOL_CALLING)
                add(CapabilityCategory.AGENTIC)
            }
            if (hay.contains("gemini") || hay.contains("claude") || hay.contains("gpt-4.1") || hay.contains("gpt-6") || hay.contains("deepseek-v4")) {
                add(CapabilityCategory.LONG_CONTEXT)
            }
        }

        val estCtx = when {
            Regex("""(?i)gemini[-_ ]?(1\.5|2|3|4|hydrogen)|claude[-_ ]?sonnet[-_ ]?5|gpt[-_ ]?4\.1|gpt[-_ ]?6|deepseek[-_ ]?v4""").containsMatchIn(hay) -> 1_000_000
            Regex("""(?i)gpt[-_ ]?5|codex|o3|o4|claude""").containsMatchIn(hay) -> 200_000
            Regex("""(?i)deepseek|grok|qwen3""").containsMatchIn(hay) -> 128_000
            else -> null
        }

        val (tpsPrior, latencyPrior) = when {
            isLocal -> if (tier == QualityTier.TIER_2_WORKHORSE) 11.0 to 5_500.0 else 22.0 to 3_400.0
            isHighEffort || tier == QualityTier.TIER_4_FLAGSHIP_REASONER -> 34.0 to 4_600.0
            isUltraLight -> 145.0 to 520.0
            isFast && tier == QualityTier.TIER_1_FAST -> 130.0 to 620.0
            isLowEffort && tier == QualityTier.TIER_3_FRONTIER -> 82.0 to 1_250.0
            isFast && tier == QualityTier.TIER_3_FRONTIER -> 108.0 to 900.0
            isLowEffort -> 105.0 to 850.0
            tier == QualityTier.TIER_3_FRONTIER -> 72.0 to 1_650.0
            else -> 64.0 to 1_900.0
        }

        val costPrior = when {
            isLocal -> 0.0
            isUltraLight -> 0.12
            isFast && tier == QualityTier.TIER_1_FAST -> 0.25
            isLowEffort && tier == QualityTier.TIER_3_FRONTIER -> 1.20
            isFast && tier == QualityTier.TIER_3_FRONTIER -> 0.65
            tier == QualityTier.TIER_4_FLAGSHIP_REASONER -> 12.0
            tier == QualityTier.TIER_3_FRONTIER -> 3.0
            else -> 1.8
        }

        return ModelTierProfile(
            tier = tier,
            strengths = strengths,
            isFastArchitecture = isFast,
            isReasoningSpecialist = isReasoner,
            isCoderSpecialist = isCoder,
            estimatedContextTokens = estCtx,
            explicitEffortTag = explicitEffort,
            isHighEffortVariant = isHighEffort,
            isLowEffortVariant = isLowEffort,
            isUltraLightEconomy = isUltraLight,
            estimatedTpsPrior = tpsPrior,
            estimatedLatencyPriorMs = latencyPrior,
            estimatedCostPer1MPrior = costPrior
        )
    }
}
