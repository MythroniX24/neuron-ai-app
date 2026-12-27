package com.neuron.ai.core.schedule

import java.security.MessageDigest

enum class WatchdogMode {
    WEB_DIFF,
    GITHUB_RELEASE,
    PRICE_DROP
}

data class WatchdogMonitor(
    val id: String,
    val title: String,
    val targetUrl: String,
    val mode: WatchdogMode = WatchdogMode.WEB_DIFF,
    val targetThreshold: Double? = null,
    val intervalMinutes: Int = 60,
    val enabled: Boolean = true,
    val lastSnapshotHash: String? = null,
    val lastSnapshotText: String? = null,
    val lastCheckedAtEpochMs: Long? = null,
    val lastChangedAtEpochMs: Long? = null,
    val lastDiffSummary: String? = null,
    val createdAtEpochMs: Long
)

data class WatchdogCheckResult(
    val changed: Boolean,
    val shouldNotify: Boolean,
    val summary: String,
    val newHash: String,
    val normalizedText: String,
    val detectedPrice: Double? = null
)

sealed class WatchdogCheckOutcome {
    data class Checked(val result: WatchdogCheckResult) : WatchdogCheckOutcome()
    data object SkippedOrDeleted : WatchdogCheckOutcome()
    data class PermanentError(val reason: String) : WatchdogCheckOutcome()
    data object TransientError : WatchdogCheckOutcome()
}

/**
 * Pure normalization, SHA-256 hashing, numeric price extraction, and line-level
 * diff summary builder for live Web / GitHub / Price Watchdogs.
 */
object WatchdogDiff {

    private val whitespaceRegex = Regex("""[ \t]+""")
    private val priceRegex = Regex("""(?i)(?:₹|rs\.?|inr|\$|usd|€|eur|£)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")

    fun normalizeSnapshot(rawText: String): String =
        rawText.lineSequence()
            .map { whitespaceRegex.replace(it.trim(), " ") }
            .filter { it.length >= 3 }
            .take(400)
            .joinToString("\n")

    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun extractLowestPrice(text: String): Double? =
        priceRegex.findAll(text)
            .mapNotNull { m ->
                m.groupValues[1].replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }
            }
            .minOrNull()

    fun evaluate(
        monitor: WatchdogMonitor,
        rawText: String
    ): WatchdogCheckResult {
        val normalized = normalizeSnapshot(rawText)
        val newHash = sha256(normalized)
        val previousHash = monitor.lastSnapshotHash
        val previousText = monitor.lastSnapshotText
        val detectedPrice = if (monitor.mode == WatchdogMode.PRICE_DROP) {
            extractLowestPrice(normalized)
        } else {
            null
        }

        // First baseline capture: save hash cleanly without triggering an initial false alarm.
        if (previousHash.isNullOrBlank()) {
            val baseSummary = when {
                detectedPrice != null -> "Baseline captured (detected price: ${formatPrice(detectedPrice)})"
                else -> "Baseline snapshot captured (${normalized.lines().size} lines)"
            }
            return WatchdogCheckResult(
                changed = false,
                shouldNotify = false,
                summary = baseSummary,
                newHash = newHash,
                normalizedText = normalized.take(8_000),
                detectedPrice = detectedPrice
            )
        }

        if (newHash == previousHash) {
            return WatchdogCheckResult(
                changed = false,
                shouldNotify = false,
                summary = "No change detected",
                newHash = newHash,
                normalizedText = normalized.take(8_000),
                detectedPrice = detectedPrice
            )
        }

        val oldLines = previousText.orEmpty().lines().toSet()
        val newLines = normalized.lines().toSet()
        val added = (newLines - oldLines).take(4)
        val removed = (oldLines - newLines).take(2)
        val diffDetail = buildString {
            if (detectedPrice != null) {
                append("Price: ${formatPrice(detectedPrice)}. ")
            }
            if (added.isNotEmpty()) {
                append("New: ${added.joinToString(" | ").take(220)}")
            } else if (removed.isNotEmpty()) {
                append("Removed: ${removed.joinToString(" | ").take(180)}")
            } else {
                append("Content updated")
            }
        }

        val shouldNotify = when (monitor.mode) {
            WatchdogMode.PRICE_DROP -> {
                val threshold = monitor.targetThreshold
                val prevPrice = previousText?.let { extractLowestPrice(it) }
                when {
                    threshold != null && detectedPrice != null -> detectedPrice <= threshold
                    prevPrice != null && detectedPrice != null -> detectedPrice < prevPrice
                    else -> true
                }
            }
            WatchdogMode.WEB_DIFF, WatchdogMode.GITHUB_RELEASE -> true
        }

        return WatchdogCheckResult(
            changed = true,
            shouldNotify = shouldNotify,
            summary = diffDetail.trim(),
            newHash = newHash,
            normalizedText = normalized.take(8_000),
            detectedPrice = detectedPrice
        )
    }

    private fun formatPrice(price: Double): String =
        if (price % 1.0 == 0.0) price.toLong().toString() else "%.2f".format(price)
}
