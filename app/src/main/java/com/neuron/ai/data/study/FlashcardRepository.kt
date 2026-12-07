package com.neuron.ai.data.study

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.study.Flashcard
import com.neuron.ai.core.study.FlashcardDeck
import com.neuron.ai.core.study.FlashcardDeckPayload
import com.neuron.ai.core.study.ReviewRating
import com.neuron.ai.core.study.SpacedRepetition
import com.neuron.ai.data.db.FlashcardDao
import com.neuron.ai.data.db.FlashcardDeckEntity
import com.neuron.ai.data.db.FlashcardEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Room-backed repository for AI-generated study decks & SM-2 spaced repetition.
 */
class FlashcardRepository(
    private val dao: FlashcardDao,
    private val dispatchers: DispatcherProvider
) {
    private val json = Json { ignoreUnknownKeys = true }

    val decks: Flow<List<FlashcardDeck>> = combine(
        dao.observeDecks(),
        dao.observeAllCards()
    ) { deckEntities, allCards ->
        val now = System.currentTimeMillis()
        val byDeck = allCards.groupBy { it.deckId }
        deckEntities.map { d ->
            val cards = byDeck[d.id].orEmpty()
            FlashcardDeck(
                id = d.id,
                title = d.title,
                topic = d.topic,
                conversationId = d.conversationId,
                cardCount = cards.size,
                dueCount = cards.count { it.nextReviewAtEpochMs <= now },
                createdAtEpochMs = d.createdAtEpochMs,
                updatedAtEpochMs = d.updatedAtEpochMs
            )
        }
    }

    fun observeCards(deckId: String): Flow<List<Flashcard>> =
        dao.observeCardsForDeck(deckId).combine(dao.observeDecks()) { list, _ ->
            list.map { it.toDomain() }
        }

    suspend fun getCards(deckId: String): List<Flashcard> = withContext(dispatchers.io) {
        dao.getCardsForDeck(deckId).map { it.toDomain() }
    }

    suspend fun getDueCards(limit: Int = 50): List<Flashcard> = withContext(dispatchers.io) {
        dao.getDueCards(System.currentTimeMillis(), limit).map { it.toDomain() }
    }

    suspend fun saveDeck(
        payload: FlashcardDeckPayload,
        conversationId: String? = null
    ): FlashcardDeck = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        val deckId = "deck-" + UUID.randomUUID().toString().take(8)
        val deckEntity = FlashcardDeckEntity(
            id = deckId,
            title = payload.title,
            topic = payload.topic,
            conversationId = conversationId,
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
        val cardEntities = payload.cards.mapIndexed { idx, c ->
            FlashcardEntity(
                id = "fc-$deckId-$idx-" + UUID.randomUUID().toString().take(4),
                deckId = deckId,
                front = c.front,
                back = c.back,
                hint = c.hint,
                tagsJson = json.encodeToString(c.tags),
                easeFactor = 2.5,
                intervalDays = 0,
                repetitions = 0,
                nextReviewAtEpochMs = now,
                lastReviewedAtEpochMs = null
            )
        }
        dao.saveDeckWithCards(deckEntity, cardEntities)
        FlashcardDeck(
            id = deckId,
            title = deckEntity.title,
            topic = deckEntity.topic,
            conversationId = conversationId,
            cardCount = cardEntities.size,
            dueCount = cardEntities.size,
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
    }

    suspend fun reviewCard(cardId: String, rating: ReviewRating): Flashcard? = withContext(dispatchers.io) {
        val current = dao.getCard(cardId)?.toDomain() ?: return@withContext null
        val updated = SpacedRepetition.schedule(current, rating)
        dao.upsertCard(updated.toEntity())
        updated
    }

    suspend fun deleteDeck(deckId: String) = withContext(dispatchers.io) {
        dao.removeDeckAndCards(deckId)
    }

    private fun FlashcardEntity.toDomain(): Flashcard = Flashcard(
        id = id,
        deckId = deckId,
        front = front,
        back = back,
        hint = hint,
        tags = runCatching { json.decodeFromString<List<String>>(tagsJson) }.getOrDefault(emptyList()),
        easeFactor = easeFactor,
        intervalDays = intervalDays,
        repetitions = repetitions,
        nextReviewAtEpochMs = nextReviewAtEpochMs,
        lastReviewedAtEpochMs = lastReviewedAtEpochMs
    )

    private fun Flashcard.toEntity(): FlashcardEntity = FlashcardEntity(
        id = id,
        deckId = deckId,
        front = front,
        back = back,
        hint = hint,
        tagsJson = json.encodeToString(tags),
        easeFactor = easeFactor,
        intervalDays = intervalDays,
        repetitions = repetitions,
        nextReviewAtEpochMs = nextReviewAtEpochMs,
        lastReviewedAtEpochMs = lastReviewedAtEpochMs
    )
}
