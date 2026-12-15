package com.neuron.ai.data.intelligence

import java.util.Locale

/**
 * Normalizes diverse provider model IDs (e.g. `anthropic/claude-sonnet-4-6`,
 * `accounts/fireworks/models/deepseek-r1`, `local-qwen2.5-7b-q4.gguf`) into
 * canonical identifiers, families, and alias tokens for deduplication and
 * cross-provider/benchmark alignment (§3, §4).
 */
object ModelCanonicalizer {

    private val DATE_SUFFIX_REGEX = Regex("""-(\d{8}|\d{4}-\d{2}-\d{2})$""")
    private val GGUF_QUANT_REGEX = Regex("""(?i)[-_](?:q[0-9]_[0-9a-z_]+|fp16|bf16|f16|f32|iq[0-9]_[a-z]+)\.gguf$""")

    data class NormalizedIdentity(
        val canonicalId: String,
        val displayName: String,
        val family: String,
        val version: String?,
        val aliases: List<String>
    )

    fun normalize(rawModelId: String, isLocal: Boolean = false, explicitDisplayName: String? = null): NormalizedIdentity {
        val trimmed = rawModelId.trim()
        val aliases = linkedSetOf(trimmed)

        var stripped = trimmed
            .removePrefix("local-")
            .removePrefix("models/")
            .substringAfter("models/", trimmed.removePrefix("local-"))

        // Preserve OpenRouter / gateway namespace aliases e.g. "openai/gpt-4o" -> "gpt-4o"
        if ('/' in stripped) {
            stripped = stripped.substringAfterLast('/')
        }
        // Strip :free / :thinking / :exacto routing tags while keeping original in aliases
        if (':' in stripped) {
            val baseTag = stripped.substringBefore(':')
            if (baseTag.isNotBlank()) {
                aliases += stripped
                stripped = baseTag
            }
        }
        aliases += stripped

        if (isLocal) {
            stripped = stripped.replace(GGUF_QUANT_REGEX, "").removeSuffix(".gguf")
        }

        val withoutDate = DATE_SUFFIX_REGEX.replace(stripped, "")
        val dateMatch = DATE_SUFFIX_REGEX.find(stripped)?.groupValues?.getOrNull(1)
        val canonical = withoutDate
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9.\-]+"""), "-")
            .trim('-')
            .ifBlank { trimmed.lowercase(Locale.US) }

        val family = detectFamily(canonical)
        val version = dateMatch ?: extractVersion(canonical)
        val display = explicitDisplayName?.takeIf { it.isNotBlank() }
            ?: stripped.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }

        return NormalizedIdentity(
            canonicalId = if (isLocal) "local:$canonical" else canonical,
            displayName = display,
            family = family,
            version = version,
            aliases = aliases.filter { it.isNotBlank() }.distinct()
        )
    }

    fun detectFamily(canonical: String): String = when {
        canonical.contains("claude") -> "claude"
        canonical.contains("gemini") -> "gemini"
        canonical.contains("gpt-6") -> "gpt-6"
        canonical.contains("gpt-5") -> "gpt-5"
        canonical.contains("gpt-4") -> "gpt-4"
        canonical.contains("o1") || canonical.contains("o3") || canonical.contains("o4") -> "openai-o"
        canonical.contains("deepseek") -> "deepseek"
        canonical.contains("qwen") -> "qwen"
        canonical.contains("llama") -> "llama"
        canonical.contains("mistral") || canonical.contains("mixtral") || canonical.contains("pixtral") || canonical.contains("devstral") || canonical.contains("codestral") -> "mistral"
        canonical.contains("grok") -> "grok"
        canonical.contains("minimax") -> "minimax"
        canonical.contains("glm") -> "glm"
        canonical.contains("gemma") -> "gemma"
        canonical.contains("phi") -> "phi"
        canonical.contains("command") -> "cohere"
        else -> canonical.substringBefore('-').ifBlank { "other" }
    }

    private fun extractVersion(canonical: String): String? =
        Regex("""(\d+(?:\.\d+)?)""").find(canonical)?.groupValues?.getOrNull(1)

    private val BENCHMARK_TAG_SUFFIX_REGEX = Regex(
        """(?i)(?:-(?:thinking|reasoning)(?:-[a-z0-9]+)*|-(?:auto|low|medium|high|xhigh|minimal)-effort|-(?:preview|exp|latest|instruct|chat|fp8|bf16))$"""
    )

    private fun normalizeForMatch(raw: String): String {
        var cur = normalize(raw).canonicalId.removePrefix("local:")
        repeat(4) {
            val next = BENCHMARK_TAG_SUFFIX_REGEX.replace(cur, "").trim('-')
            if (next == cur || next.isBlank()) return@repeat
            cur = next
        }
        return DATE_SUFFIX_REGEX.replace(cur, "").trim('-')
    }

    fun matchesExternalName(canonicalId: String, aliases: List<String>, externalName: String): Boolean {
        val normExternal = normalizeForMatch(externalName)
        if (normExternal.isBlank()) return false
        val candidates = (listOf(canonicalId) + aliases).map { normalizeForMatch(it) }.distinct()
        if (normExternal in candidates) return true
        // Compact alphanumeric comparison (e.g. qwen2.5-7b vs qwen2-5-7b or claude-3.5-sonnet vs claude-3-5-sonnet)
        val compactExt = normExternal.replace("-", "").replace(".", "")
        return candidates.any { c ->
            val compactC = c.replace("-", "").replace(".", "")
            compactC == compactExt ||
                (compactC.length >= 8 && compactExt.length >= 8 && (compactExt.startsWith(compactC) || compactC.startsWith(compactExt)))
        }
    }
}
