package com.neuron.ai.core.intelligence

/**
 * Latest 2025-2026 model tier, capability strength, and compatibility prior registry
 * synthesized from NadirClaw's MODEL_REGISTRY and LiteLLM AdaptiveRouter tier priors.
 *
 * IMPORTANT: Provides structural tier priors ONLY — never fabricates measured
 * [CapabilityScore] entries (`score == null` stays UNKNOWN until real benchmark
 * or objective runtime evidence exists).
 */
object ModelTierRegistry {

    enum class QualityTier(val rank: Int, val baseBanditPrior: Double, val fallbackQualityScore: Double) {
        TIER_1_FAST(rank = 1, baseBanditPrior = 0.42, fallbackQualityScore = 54.0),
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
        val estimatedContextTokens: Int?
    )

    private val FLAGSHIP_REASONER_REGEX = Regex(
        """(?i)(claude[-_ ]?opus[-_ ]?(?:4|5)|gpt[-_ ]?(?:5\.2|5\.3|5\.4|6[-_ ]?sol)|o3(?:-pro)?(?:\b|$)|o4-pro|""" +
            """gemini[-_ ]?(?:3(?:\.\d+)?|2\.5)[-_ ]?pro|deepseek[-_ ]?(?:r1|v4[-_ ]?pro|reasoner)|""" +
            """grok[-_ ]?4(?:\.\d+)?(?:[-_ ]?(?:heavy|reasoning))?|qwen[-_ ]?3[-_ ]?(?:235b|max))"""
    )

    private val FRONTIER_REGEX = Regex(
        """(?i)(claude[-_ ]?sonnet[-_ ]?(?:4|5)|gpt[-_ ]?(?:5(?:\.\d+)?|4\.1)(?!.*(?:mini|nano))|""" +
            """o1(?!.*mini)|o4[-_ ]?mini|o3[-_ ]?mini|codex|devstral|codestral|""" +
            """gemini[-_ ]?(?:3(?:\.\d+)?|4)[-_ ]?(?:flash|hydrogen)|deepseek[-_ ]?v3\.2|minimax[-_ ]?m3(?:\b|$)|""" +
            """grok[-_ ]?3(?!.*mini)|glm[-_ ]?(?:4\.5|5)|llama[-_ ]?4[-_ ]?maverick)"""
    )

    private val FAST_ECONOMY_REGEX = Regex(
        """(?i)(nano|lite|micro|tiny|1b|1\.5b|2b|3b|4b|7b|8b|4o[-_ ]?mini|4\.1[-_ ]?mini|""" +
            """gpt[-_ ]?3\.5|gemini[-_ ]?(?:1\.5|2\.0)[-_ ]?flash|haiku[-_ ]?3(?:\.5)?|""" +
            """llama[-_ ]?3(?:\.1)?[-_ ]?8b|gemma[-_ ]?2[-_ ]?[29]b|phi[-_ ]?[34][-_ ]?mini)"""
    )

    private val CODER_REGEX = Regex(
        """(?i)(codex|coder|codestral|devstral|sonnet|opus|deepseek|qwen[-_ ]?(?:2\.5|3)|gpt[-_ ]?[56]|o3|o4|gemini[-_ ]?(?:2\.5|3))"""
    )

    private val REASONER_REGEX = Regex(
        """(?i)(r1|o1|o3|o4|reason|think|opus|pro|gpt[-_ ]?[56]|qwq|k2|grok[-_ ]?4)"""
    )

    private val FAST_ARCH_REGEX = Regex(
        """(?i)(flash|mini|haiku|nano|lite|fast|turbo|hydrogen|spark|instant|luna|8b|7b|4b|3b)"""
    )

    fun resolve(modelId: String, canonicalId: String = modelId, isLocal: Boolean = false): ModelTierProfile {
        val hay = "$modelId $canonicalId".lowercase()

        val isFast = FAST_ARCH_REGEX.containsMatchIn(hay)
        val isCoder = CODER_REGEX.containsMatchIn(hay)
        val isReasoner = REASONER_REGEX.containsMatchIn(hay)

        val tier = when {
            isLocal -> when {
                Regex("""(?i)(32b|34b|70b|72b|120b)""").containsMatchIn(hay) -> QualityTier.TIER_2_WORKHORSE
                else -> QualityTier.TIER_1_FAST
            }
            FLAGSHIP_REASONER_REGEX.containsMatchIn(hay) -> QualityTier.TIER_4_FLAGSHIP_REASONER
            FRONTIER_REGEX.containsMatchIn(hay) -> QualityTier.TIER_3_FRONTIER
            FAST_ECONOMY_REGEX.containsMatchIn(hay) -> QualityTier.TIER_1_FAST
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
            Regex("""(?i)gemini[-_ ]?(1\.5|2|3|4)|claude[-_ ]?sonnet[-_ ]?5|gpt[-_ ]?4\.1|gpt[-_ ]?6|deepseek[-_ ]?v4""").containsMatchIn(hay) -> 1_000_000
            Regex("""(?i)gpt[-_ ]?5|codex|o3|o4|claude""").containsMatchIn(hay) -> 200_000
            Regex("""(?i)deepseek|grok|qwen3""").containsMatchIn(hay) -> 128_000
            else -> null
        }

        return ModelTierProfile(
            tier = tier,
            strengths = strengths,
            isFastArchitecture = isFast,
            isReasoningSpecialist = isReasoner,
            isCoderSpecialist = isCoder,
            estimatedContextTokens = estCtx
        )
    }
}
