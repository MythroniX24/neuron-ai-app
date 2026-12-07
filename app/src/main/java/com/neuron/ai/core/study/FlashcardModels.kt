package com.neuron.ai.core.study

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.max
import kotlin.math.roundToInt

/** Spaced-repetition grading button matching SM-2 intervals. */
enum class ReviewRating(val quality: Int, val label: String) {
    AGAIN(1, "Again"),
    HARD(3, "Hard"),
    GOOD(4, "Good"),
    EASY(5, "Easy")
}

@Serializable
data class FlashcardItemPayload(
    val front: String,
    val back: String,
    val hint: String? = null,
    val tags: List<String> = emptyList()
)

@Serializable
data class FlashcardDeckPayload(
    val title: String,
    val topic: String = "",
    val cards: List<FlashcardItemPayload>
)

data class FlashcardDeck(
    val id: String,
    val title: String,
    val topic: String,
    val conversationId: String? = null,
    val cardCount: Int,
    val dueCount: Int,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

data class Flashcard(
    val id: String,
    val deckId: String,
    val front: String,
    val back: String,
    val hint: String? = null,
    val tags: List<String> = emptyList(),
    val easeFactor: Double = 2.5,
    val intervalDays: Int = 0,
    val repetitions: Int = 0,
    val nextReviewAtEpochMs: Long = 0L,
    val lastReviewedAtEpochMs: Long? = null
) {
    fun isDue(nowMs: Long = System.currentTimeMillis()): Boolean =
        nextReviewAtEpochMs <= nowMs
}

/**
 * Pure SM-2 spaced-repetition scheduler. Deterministic & Android-free.
 */
object SpacedRepetition {
    private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
    private const val TEN_MINUTES_MS = 10L * 60L * 1000L

    fun schedule(
        card: Flashcard,
        rating: ReviewRating,
        nowMs: Long = System.currentTimeMillis()
    ): Flashcard {
        val q = rating.quality
        val nextEase = max(
            1.3,
            card.easeFactor + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))
        )

        if (q < 3) {
            return card.copy(
                easeFactor = nextEase,
                intervalDays = 0,
                repetitions = 0,
                nextReviewAtEpochMs = nowMs + TEN_MINUTES_MS,
                lastReviewedAtEpochMs = nowMs
            )
        }

        val nextReps = card.repetitions + 1
        val baseInterval = when (card.repetitions) {
            0 -> 1
            1 -> 6
            else -> max(1, (card.intervalDays * nextEase).roundToInt())
        }
        val adjustedInterval = when (rating) {
            ReviewRating.HARD -> max(1, (baseInterval * 0.8).roundToInt())
            ReviewRating.GOOD -> baseInterval
            ReviewRating.EASY -> max(baseInterval + 1, (baseInterval * 1.3).roundToInt())
            ReviewRating.AGAIN -> 0
        }
        return card.copy(
            easeFactor = nextEase,
            intervalDays = adjustedInterval,
            repetitions = nextReps,
            nextReviewAtEpochMs = nowMs + adjustedInterval * ONE_DAY_MS,
            lastReviewedAtEpochMs = nowMs
        )
    }

    fun nextIntervalPreview(card: Flashcard, rating: ReviewRating): String {
        val next = schedule(card, rating, nowMs = 0L)
        return when {
            next.intervalDays <= 0 -> "10m"
            next.intervalDays == 1 -> "1d"
            next.intervalDays < 30 -> "${next.intervalDays}d"
            next.intervalDays < 365 -> "${next.intervalDays / 30}mo"
            else -> "${next.intervalDays / 365}y"
        }
    }
}

object FlashcardParser {
    const val TOOL_ID = "study.create_deck"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(rawJson: String): FlashcardDeckPayload? {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null
        val title = (root["title"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotBlank() } ?: "Study Flashcards"
        val topic = (root["topic"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val cardsArray = (root["cards"] as? JsonArray) ?: (root["flashcards"] as? JsonArray)
            ?: return null
        val cards = cardsArray.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val front = ((obj["front"] ?: obj["question"] ?: obj["term"]) as? JsonPrimitive)
                ?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val back = ((obj["back"] ?: obj["answer"] ?: obj["definition"]) as? JsonPrimitive)
                ?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val hint = (obj["hint"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            val tags = (obj["tags"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { t -> t.isNotBlank() } }
                .orEmpty()
            FlashcardItemPayload(front = front, back = back, hint = hint, tags = tags)
        }
        if (cards.isEmpty()) return null
        return FlashcardDeckPayload(title = title, topic = topic, cards = cards.take(50))
    }
}
