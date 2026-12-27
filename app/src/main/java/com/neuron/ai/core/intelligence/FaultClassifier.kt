package com.neuron.ai.core.intelligence

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlin.math.min
import kotlin.random.Random

/**
 * Classifies HTTP, network, provider, model, and authentication errors (§11)
 * so retries NEVER hammer permanent/malformed requests and fallback happens cleanly.
 */
object FaultClassifier {

    private val HTTP_CODE_REGEX = Regex("""(?i)(?:HTTP\s*|\bstatus\s*[:=]?\s*|\bcode\s*[:=]?\s*)(4\d{2}|5\d{2})\b""")
    private val RETRY_AFTER_REGEX = Regex("""(?i)retry[-_ ]?after\s*[:=]?\s*(\d+(?:\.\d+)?)\s*(ms|s|sec|seconds?)?""")

    fun classify(
        message: String?,
        throwable: Throwable? = null,
        httpStatusCode: Int? = null,
        retryAfterHeader: String? = null
    ): FaultClassification {
        val raw = (message ?: throwable?.message ?: "Unknown provider error").trim()
        val lower = raw.lowercase()
        val detectedCode = httpStatusCode ?: extractHttpCode(raw)
        val retryAfterMs = parseRetryAfterMs(retryAfterHeader ?: raw)

        // Network exceptions first when no HTTP code was received
        if (detectedCode == null && throwable != null) {
            when (throwable) {
                is UnknownHostException -> return FaultClassification(
                    category = ErrorCategory.NETWORK,
                    isRetryableSameModel = false,
                    shouldFallbackToOtherCandidate = true,
                    shouldOpenProviderCircuit = true,
                    shouldOpenModelCircuit = false,
                    userSummary = "DNS lookup failed for provider host.",
                    rawMessage = raw
                )
                is SocketTimeoutException -> return FaultClassification(
                    category = ErrorCategory.TEMPORARY,
                    isRetryableSameModel = true,
                    shouldFallbackToOtherCandidate = true,
                    shouldOpenProviderCircuit = true,
                    shouldOpenModelCircuit = false,
                    userSummary = "Connection timed out while waiting for provider.",
                    rawMessage = raw
                )
                is ConnectException, is SSLException -> return FaultClassification(
                    category = ErrorCategory.NETWORK,
                    isRetryableSameModel = true,
                    shouldFallbackToOtherCandidate = true,
                    shouldOpenProviderCircuit = true,
                    shouldOpenModelCircuit = false,
                    userSummary = "Could not connect securely to provider.",
                    rawMessage = raw
                )
            }
        }

        // Semantic checks before generic HTTP code mapping
        if (lower.contains("maximum context") ||
            lower.contains("context_length_exceeded") ||
            lower.contains("context length") ||
            lower.contains("max_context") ||
            lower.contains("context window") ||
            lower.contains("too many tokens") ||
            lower.contains("token limit") ||
            lower.contains("prompt is too long") ||
            lower.contains("input is too long") ||
            lower.contains("too long for this model") ||
            lower.contains("exceeds the maximum") ||
            lower.contains("reduce the length")
        ) {
            return FaultClassification(
                httpCode = detectedCode ?: 400,
                category = ErrorCategory.REQUEST_SPECIFIC,
                isRetryableSameModel = false,
                shouldFallbackToOtherCandidate = true, // a larger-context fallback model CAN succeed!
                shouldOpenProviderCircuit = false,
                shouldOpenModelCircuit = false,
                userSummary = "Request exceeds this model's context limit.",
                rawMessage = raw
            )
        }

        if (lower.contains("does not support") && (lower.contains("tool") || lower.contains("vision") || lower.contains("image") || lower.contains("function"))) {
            return FaultClassification(
                httpCode = detectedCode ?: 400,
                category = ErrorCategory.REQUEST_SPECIFIC,
                isRetryableSameModel = false,
                shouldFallbackToOtherCandidate = true,
                shouldOpenProviderCircuit = false,
                shouldOpenModelCircuit = true,
                userSummary = "Model does not support the requested capability.",
                rawMessage = raw
            )
        }

        return when (detectedCode) {
            400, 422 -> FaultClassification(
                httpCode = detectedCode,
                category = ErrorCategory.REQUEST_SPECIFIC,
                isRetryableSameModel = false,
                shouldFallbackToOtherCandidate = true,
                shouldOpenProviderCircuit = false,
                shouldOpenModelCircuit = true,
                userSummary = "Model/gateway rejected request parameters ($detectedCode).",
                rawMessage = raw
            )
            401, 403 -> FaultClassification(
                httpCode = detectedCode,
                category = ErrorCategory.AUTHENTICATION,
                isRetryableSameModel = false,
                shouldFallbackToOtherCandidate = true,
                shouldOpenProviderCircuit = true,
                shouldOpenModelCircuit = true,
                userSummary = "Authentication/authorization failed ($detectedCode). Check API key or sign-in.",
                rawMessage = raw
            )
            404 -> FaultClassification(
                httpCode = 404,
                category = ErrorCategory.MODEL_UNAVAILABLE,
                isRetryableSameModel = false,
                shouldFallbackToOtherCandidate = true,
                shouldOpenProviderCircuit = false,
                shouldOpenModelCircuit = true,
                userSummary = "Model or endpoint not found (404).",
                rawMessage = raw
            )
            408 -> FaultClassification(
                httpCode = 408,
                category = ErrorCategory.TEMPORARY,
                isRetryableSameModel = true,
                shouldFallbackToOtherCandidate = true,
                shouldOpenProviderCircuit = true,
                shouldOpenModelCircuit = false,
                userSummary = "Provider request timeout (408).",
                rawMessage = raw
            )
            429 -> FaultClassification(
                httpCode = 429,
                category = ErrorCategory.TEMPORARY,
                isRetryableSameModel = retryAfterMs != null && retryAfterMs <= 3_000L,
                shouldFallbackToOtherCandidate = true,
                shouldOpenProviderCircuit = false,
                shouldOpenModelCircuit = true,
                suggestedRetryAfterMs = retryAfterMs ?: 15_000L,
                userSummary = "Rate limited by provider (429).",
                rawMessage = raw
            )
            500, 502, 503, 504 -> FaultClassification(
                httpCode = detectedCode,
                category = ErrorCategory.PROVIDER_OUTAGE,
                isRetryableSameModel = true,
                shouldFallbackToOtherCandidate = true,
                shouldOpenProviderCircuit = true,
                shouldOpenModelCircuit = false,
                suggestedRetryAfterMs = retryAfterMs,
                userSummary = "Provider server error ($detectedCode).",
                rawMessage = raw
            )
            else -> when {
                lower.contains("unable to resolve") || lower.contains("dns") || lower.contains("unknown host") ->
                    FaultClassification(
                        category = ErrorCategory.NETWORK,
                        isRetryableSameModel = false,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = true,
                        shouldOpenModelCircuit = false,
                        userSummary = "DNS / host unreachable.",
                        rawMessage = raw
                    )
                lower.contains("timeout") || lower.contains("timed out") || lower.contains("took too long") ->
                    FaultClassification(
                        httpCode = 408,
                        category = ErrorCategory.TEMPORARY,
                        isRetryableSameModel = true,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = true,
                        shouldOpenModelCircuit = false,
                        userSummary = "Request timed out.",
                        rawMessage = raw
                    )
                lower.contains("rate limit") || lower.contains("too many requests") || lower.contains("quota exceeded") ->
                    FaultClassification(
                        httpCode = 429,
                        category = ErrorCategory.TEMPORARY,
                        isRetryableSameModel = retryAfterMs != null && retryAfterMs <= 2_500L,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = false,
                        shouldOpenModelCircuit = true,
                        suggestedRetryAfterMs = retryAfterMs ?: 15_000L,
                        userSummary = "Rate limited by provider (429).",
                        rawMessage = raw
                    )
                lower.contains("server error") || lower.contains("service unavailable") || lower.contains("bad gateway") || lower.contains("overloaded") ->
                    FaultClassification(
                        httpCode = 503,
                        category = ErrorCategory.PROVIDER_OUTAGE,
                        isRetryableSameModel = true,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = true,
                        shouldOpenModelCircuit = false,
                        userSummary = "Provider server error (503).",
                        rawMessage = raw
                    )
                lower.contains("use this model") || lower.contains("sign in to use") ->
                    FaultClassification(
                        httpCode = 401,
                        category = ErrorCategory.AUTHENTICATION,
                        isRetryableSameModel = false,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = false,
                        shouldOpenModelCircuit = true,
                        userSummary = "This gateway model requires sign-in or paid access.",
                        rawMessage = raw
                    )
                lower.contains("api key") || lower.contains("unauthorized") || lower.contains("access denied") || lower.contains("not signed in") || lower.contains("token expired") ->
                    FaultClassification(
                        httpCode = 401,
                        category = ErrorCategory.AUTHENTICATION,
                        isRetryableSameModel = false,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = true,
                        shouldOpenModelCircuit = false,
                        userSummary = "Authentication credential error.",
                        rawMessage = raw
                    )
                lower.contains("model") && (lower.contains("not found") || lower.contains("not registered") || lower.contains("unavailable")) ->
                    FaultClassification(
                        httpCode = 404,
                        category = ErrorCategory.MODEL_UNAVAILABLE,
                        isRetryableSameModel = false,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = false,
                        shouldOpenModelCircuit = true,
                        userSummary = "Requested model unavailable.",
                        rawMessage = raw
                    )
                lower.contains("empty response") || lower.contains("empty stream") || lower.contains("invalid json") || lower.contains("malformed") ->
                    FaultClassification(
                        category = ErrorCategory.TEMPORARY,
                        isRetryableSameModel = true,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = false,
                        shouldOpenModelCircuit = true,
                        userSummary = "Model returned an empty or malformed response.",
                        rawMessage = raw
                    )
                lower.contains("connection failed") || lower.contains("network") ->
                    FaultClassification(
                        category = ErrorCategory.NETWORK,
                        isRetryableSameModel = true,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = true,
                        shouldOpenModelCircuit = false,
                        userSummary = "Network connection error.",
                        rawMessage = raw
                    )
                lower.contains("unsupported") || lower.contains("deprecated") ||
                    lower.contains("invalid model") || lower.contains("billing") ||
                    lower.contains("insufficient") || lower.contains("credit") ||
                    lower.contains("capacity") || lower.contains("overloaded") ||
                    lower.contains("exhausted") ->
                    FaultClassification(
                        category = ErrorCategory.MODEL_UNAVAILABLE,
                        isRetryableSameModel = false,
                        shouldFallbackToOtherCandidate = true,
                        shouldOpenProviderCircuit = false,
                        shouldOpenModelCircuit = true,
                        userSummary = raw.take(180),
                        rawMessage = raw
                    )
                else -> FaultClassification(
                    category = ErrorCategory.PERMANENT,
                    isRetryableSameModel = false,
                    shouldFallbackToOtherCandidate = true,
                    shouldOpenProviderCircuit = false,
                    shouldOpenModelCircuit = true,
                    userSummary = raw.take(180),
                    rawMessage = raw
                )
            }
        }
    }

    internal fun extractHttpCode(text: String): Int? =
        HTTP_CODE_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    internal fun parseRetryAfterMs(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val trimmed = text.trim()
        trimmed.toLongOrNull()?.let { seconds ->
            return (seconds * 1_000L).coerceIn(500L, 120_000L)
        }
        val m = RETRY_AFTER_REGEX.find(trimmed) ?: return null
        val num = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = m.groupValues[2].lowercase()
        val ms = if (unit == "ms") num.toLong() else (num * 1_000.0).toLong()
        return ms.coerceIn(500L, 120_000L)
    }
}

/**
 * Bounded retry backoff calculator with full jitter & Retry-After honoring.
 */
data class RetryPolicyConfig(
    val maxRetriesSameModel: Int = 1,
    val baseDelayMs: Long = 350L,
    val maxDelayMs: Long = 6_000L
) {
    fun delayForAttempt(attemptIndex: Int, classification: FaultClassification): Long {
        classification.suggestedRetryAfterMs?.let { retryAfter ->
            return retryAfter.coerceAtMost(maxDelayMs)
        }
        val exp = baseDelayMs * (1L shl attemptIndex.coerceIn(0, 6))
        val capped = min(exp, maxDelayMs)
        val jitter = Random.nextLong(0L, (capped / 2L).coerceAtLeast(1L))
        return (capped / 2L + jitter).coerceAtMost(maxDelayMs)
    }
}

/**
 * Thread-safe Circuit Breaker state machine (CLOSED -> OPEN -> HALF_OPEN -> CLOSED)
 * supporting separate provider & model targets (§11).
 */
class CircuitBreakerRegistry(
    private val failureThreshold: Int = 3,
    private val openCooldownMs: Long = 45_000L,
    private val halfOpenSuccessThreshold: Int = 1,
    private val clock: () -> Long = System::currentTimeMillis
) {
    data class EntryState(
        val state: CircuitState = CircuitState.CLOSED,
        val consecutiveFailures: Int = 0,
        val consecutiveHalfOpenSuccesses: Int = 0,
        val openedAtEpochMs: Long? = null,
        val cooldownUntilEpochMs: Long? = null,
        val halfOpenProbeInFlight: Boolean = false
    )

    private val entries = ConcurrentHashMap<String, EntryState>()
    private val lock = Any()

    fun currentState(key: String): EntryState = synchronized(lock) {
        val current = entries[key] ?: EntryState()
        val now = clock()
        if (current.state == CircuitState.OPEN &&
            current.cooldownUntilEpochMs != null &&
            now >= current.cooldownUntilEpochMs
        ) {
            val transitioned = current.copy(state = CircuitState.HALF_OPEN, consecutiveHalfOpenSuccesses = 0)
            entries[key] = transitioned
            return transitioned
        }
        current
    }

    /** Returns true if a request is permitted right now (handles OPEN->HALF_OPEN probe gating). */
    fun allowRequest(key: String): Boolean = synchronized(lock) {
        val now = clock()
        val cur = entries[key] ?: return true
        return when (cur.state) {
            CircuitState.CLOSED -> true
            CircuitState.OPEN -> {
                val cd = cur.cooldownUntilEpochMs ?: (now + openCooldownMs)
                if (now >= cd) {
                    entries[key] = cur.copy(
                        state = CircuitState.HALF_OPEN,
                        consecutiveHalfOpenSuccesses = 0,
                        halfOpenProbeInFlight = true
                    )
                    true
                } else {
                    false
                }
            }
            CircuitState.HALF_OPEN -> {
                if (!cur.halfOpenProbeInFlight) {
                    entries[key] = cur.copy(halfOpenProbeInFlight = true)
                    true
                } else {
                    false
                }
            }
        }
    }

    fun recordSuccess(key: String) = synchronized(lock) {
        val cur = entries[key] ?: return
        when (cur.state) {
            CircuitState.HALF_OPEN -> {
                val succ = cur.consecutiveHalfOpenSuccesses + 1
                if (succ >= halfOpenSuccessThreshold) {
                    entries[key] = EntryState(state = CircuitState.CLOSED)
                } else {
                    entries[key] = cur.copy(
                        consecutiveHalfOpenSuccesses = succ,
                        halfOpenProbeInFlight = false
                    )
                }
            }
            else -> entries[key] = EntryState(state = CircuitState.CLOSED)
        }
    }

    fun recordFailure(key: String, immediateOpen: Boolean = false) = synchronized(lock) {
        val now = clock()
        val cur = entries[key] ?: EntryState()
        val nextFailures = cur.consecutiveFailures + 1
        val shouldOpen = immediateOpen || cur.state == CircuitState.HALF_OPEN || nextFailures >= failureThreshold
        val cooldownMultiplier = when {
            nextFailures <= failureThreshold -> 1L
            nextFailures == failureThreshold + 1 -> 3L
            else -> 8L
        }
        entries[key] = if (shouldOpen) {
            EntryState(
                state = CircuitState.OPEN,
                consecutiveFailures = nextFailures,
                openedAtEpochMs = now,
                cooldownUntilEpochMs = now + (openCooldownMs * cooldownMultiplier),
                halfOpenProbeInFlight = false
            )
        } else {
            cur.copy(
                consecutiveFailures = nextFailures,
                halfOpenProbeInFlight = false
            )
        }
    }

    fun reset(key: String) = synchronized(lock) {
        entries[key] = EntryState(state = CircuitState.CLOSED)
    }

    fun snapshotAll(): Map<String, EntryState> = synchronized(lock) {
        entries.keys.associateWith { currentState(it) }
    }
}
