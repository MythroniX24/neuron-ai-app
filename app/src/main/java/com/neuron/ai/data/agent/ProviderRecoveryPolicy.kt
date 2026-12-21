package com.neuron.ai.data.agent

import com.neuron.ai.core.error.NeuronError
import kotlin.math.min
import kotlin.random.Random

/**
 * Unified 5-layer provider recovery policy (synthesizing Cline's `AgentRuntime`
 * and OpenCode's `ModelRetry` / `SessionStep`):
 * 1. Transient retry (HTTP 429 / 5xx / timeout / connection drop) ONLY when no visible
 *    output or tool call has been emitted yet in the attempt.
 * 2. Max-tokens (`length`) detection for compaction/continuation recovery.
 * 3. Context overflow detection for deterministic shrink fallback.
 */
object ProviderRecoveryPolicy {

    const val MAX_TRANSIENT_RETRIES = 3
    const val MAX_TOKEN_RECOVERY_NUDGES = 2
    private const val BASE_BACKOFF_MS = 1_200L
    private const val MAX_BACKOFF_MS = 15_000L

    fun isTransientRetryable(error: NeuronError, outputStarted: Boolean): Boolean {
        if (outputStarted) return false
        val msg = error.message.lowercase()
        // Never retry auth / credential / billing / explicit invalid-key failures.
        if (msg.contains("unauthorized") ||
            msg.contains("invalid api key") ||
            msg.contains("authentication") ||
            msg.contains("401") ||
            msg.contains("403") ||
            msg.contains("insufficient") ||
            msg.contains("quota exceeded") ||
            msg.contains("certificate")
        ) {
            return false
        }
        if (isContextOverflow(error)) return false
        return msg.contains("429") ||
            msg.contains("rate limit") ||
            msg.contains("too many requests") ||
            msg.contains("500") ||
            msg.contains("502") ||
            msg.contains("503") ||
            msg.contains("504") ||
            msg.contains("529") ||
            msg.contains("overloaded") ||
            msg.contains("temporarily unavailable") ||
            msg.contains("timeout") ||
            msg.contains("timed out") ||
            msg.contains("connection reset") ||
            msg.contains("broken pipe") ||
            msg.contains("unexpected eof")
    }

    fun computeBackoffMs(attempt: Int, error: NeuronError): Long {
        val retryAfterMs = parseRetryAfterMs(error.message)
        if (retryAfterMs != null && retryAfterMs in 200L..MAX_BACKOFF_MS) {
            return retryAfterMs
        }
        val exp = BASE_BACKOFF_MS shl (attempt - 1).coerceIn(0, 4)
        val jitter = Random.nextLong(100L, 450L)
        return min(exp + jitter, MAX_BACKOFF_MS)
    }

    internal fun parseRetryAfterMs(message: String): Long? {
        val secMatch = Regex("""retry[- ]after[:\s]+(\d+)""", RegexOption.IGNORE_CASE).find(message)
        val secs = secMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        return secs * 1_000L
    }

    fun isContextOverflow(error: NeuronError): Boolean {
        val msg = error.message.lowercase()
        return msg.contains("context length") ||
            msg.contains("maximum context") ||
            msg.contains("too many tokens") ||
            msg.contains("token limit") ||
            msg.contains("prompt is too long") ||
            msg.contains("payload too large") ||
            msg.contains("413") ||
            (msg.contains("400") && (msg.contains("token") || msg.contains("context")))
    }

    fun isTruncatedMaxTokensError(error: NeuronError?): Boolean {
        if (error == null) return false
        val msg = error.message.lowercase()
        return msg.contains("max_tokens") ||
            msg.contains("max tokens") ||
            msg.contains("finish_reason=length") ||
            msg.contains("output limit")
    }
}
