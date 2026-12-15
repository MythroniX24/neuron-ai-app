package com.neuron.ai.core.intelligence

/**
 * NadirClaw HeuristicVerifier inspired <1ms post-generation response sanity gate.
 *
 * Catches empty completions, obvious model refusals, extreme truncations, and
 * malformed JSON when strict JSON output was expected so FaultManager can cascade
 * cleanly before delivering broken output.
 */
object HeuristicResponseVerifier {

    data class VerificationResult(
        val score: Double,
        val accepted: Boolean,
        val reasons: List<String>
    )

    private val REFUSAL_PATTERNS = listOf(
        "i cannot help",
        "i can't help",
        "i am not able to",
        "i'm not able to",
        "i cannot assist",
        "i can't assist",
        "i am unable to",
        "i'm unable to",
        "as an ai language model",
        "as an ai assistant"
    )

    private const val DEFAULT_THRESHOLD = 0.75

    fun verify(
        prompt: String,
        responseText: String,
        expectJson: Boolean = false,
        hasToolCalls: Boolean = false,
        threshold: Double = DEFAULT_THRESHOLD
    ): VerificationResult {
        if (hasToolCalls) {
            return VerificationResult(score = 1.0, accepted = true, reasons = emptyList())
        }
        val clean = responseText.trim()
        if (clean.isEmpty()) {
            return VerificationResult(score = 0.0, accepted = false, reasons = listOf("empty_response"))
        }

        var score = 1.0
        val reasons = mutableListOf<String>()
        val lower = clean.lowercase()

        if (REFUSAL_PATTERNS.any { it in lower } && clean.length < 320) {
            score -= 0.7
            reasons += "refusal_pattern"
        }

        if (prompt.length > 240 && clean.length < 24) {
            score -= 0.55
            reasons += "extreme_truncation"
        }

        if (expectJson) {
            val stripped = clean.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val looksJson = (stripped.startsWith("{") && stripped.endsWith("}")) ||
                (stripped.startsWith("[") && stripped.endsWith("]"))
            if (!looksJson) {
                score -= 0.55
                reasons += "invalid_json_shape"
            }
        }

        val finalScore = score.coerceIn(0.0, 1.0)
        return VerificationResult(
            score = finalScore,
            accepted = finalScore >= threshold,
            reasons = reasons
        )
    }
}
