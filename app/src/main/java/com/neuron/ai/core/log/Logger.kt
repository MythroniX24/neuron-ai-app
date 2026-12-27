package com.neuron.ai.core.log

import android.util.Log

/**
 * Logging facade. All logging in the app must go through this interface so we can
 * swap implementations (file logging, crash reporting) and keep one redaction policy.
 */
interface Logger {
    fun d(tag: String, message: String)
    fun w(tag: String, message: String, error: Throwable? = null)
    fun e(tag: String, message: String, error: Throwable? = null)
}

private val SENSITIVE_KEY_NAMES = listOf(
    "key", "token", "secret", "password", "credential", "authorization"
)

private val REDACTION_PATTERNS = SENSITIVE_KEY_NAMES.map { name ->
    Regex("""(?i)(["']?\b\w*$name\w*\b["']?\s*[:=]\s*["']?(?:Bearer\s+)?)([^\s"',}\]]+)""")
} + listOf(
    Regex("""(?i)(Bearer\s+)([A-Za-z0-9._\-]{8,})"""),
    Regex("""\b(sk-[A-Za-z0-9_\-]{12,}|ghp_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,}|AIza[0-9A-Za-z\-_]{20,}|ya29\.[0-9A-Za-z\-_]{20,})\b""")
)

/**
 * Replaces credential values (`api_key=abc123`, JSON keys, Bearer tokens, and
 * common API token prefixes) with `***` before anything reaches the log buffer.
 */
fun redactSecrets(message: String): String {
    var result = message
    REDACTION_PATTERNS.forEach { pattern ->
        result = pattern.replace(result) { match ->
            val prefix = if (match.groupValues.size > 2 && match.groupValues[1].isNotEmpty() && !match.value.startsWith("sk-") && !match.value.startsWith("ghp_") && !match.value.startsWith("github_pat_") && !match.value.startsWith("AIza") && !match.value.startsWith("ya29.")) {
                match.groupValues[1]
            } else ""
            "${prefix}***"
        }
    }
    return result
}

class AndroidLogger(private val baseTag: String = "NeuronAI") : Logger {

    override fun d(tag: String, message: String) {
        Log.d(baseTag, redactSecrets("[$tag] $message"))
    }

    override fun w(tag: String, message: String, error: Throwable?) {
        val redacted = redactSecrets("[$tag] $message")
        if (error != null) {
            Log.w(baseTag, "$redacted\n${redactSecrets(Log.getStackTraceString(error))}")
        } else {
            Log.w(baseTag, redacted)
        }
    }

    override fun e(tag: String, message: String, error: Throwable?) {
        val redacted = redactSecrets("[$tag] $message")
        if (error != null) {
            Log.e(baseTag, "$redacted\n${redactSecrets(Log.getStackTraceString(error))}")
        } else {
            Log.e(baseTag, redacted)
        }
    }
}
