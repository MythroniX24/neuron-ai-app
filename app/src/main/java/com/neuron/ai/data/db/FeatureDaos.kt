package com.neuron.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ScheduledTaskDao {
    @Query("SELECT * FROM scheduled_tasks ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<ScheduledTaskEntity>>

    @Query("SELECT * FROM scheduled_tasks ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<ScheduledTaskEntity>

    @Query("SELECT * FROM scheduled_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ScheduledTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: ScheduledTaskEntity)

    @Query("DELETE FROM scheduled_tasks WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface RagDao {
    @Query("SELECT * FROM rag_documents ORDER BY createdAtEpochMs DESC")
    fun observeDocuments(): Flow<List<RagDocumentEntity>>

    @Query("SELECT * FROM rag_documents ORDER BY createdAtEpochMs DESC")
    suspend fun getAllDocuments(): List<RagDocumentEntity>

    @Query("SELECT * FROM rag_chunks")
    suspend fun getAllChunks(): List<RagChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(doc: RagDocumentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<RagChunkEntity>)

    @Query("DELETE FROM rag_chunks WHERE documentId = :documentId")
    suspend fun deleteChunksByDocument(documentId: String)

    @Query("DELETE FROM rag_documents WHERE id = :documentId")
    suspend fun deleteDocument(documentId: String)

    @Transaction
    suspend fun replaceDocumentAndChunks(doc: RagDocumentEntity, chunks: List<RagChunkEntity>) {
        deleteChunksByDocument(doc.id)
        insertDocument(doc)
        if (chunks.isNotEmpty()) insertChunks(chunks)
    }

    @Transaction
    suspend fun removeDocumentAndChunks(documentId: String) {
        deleteChunksByDocument(documentId)
        deleteDocument(documentId)
    }
}

@Dao
interface McpDao {
    @Query("SELECT * FROM mcp_servers ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<McpServerEntity>>

    @Query("SELECT * FROM mcp_servers ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): McpServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(server: McpServerEntity)

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface FlashcardDao {
    @Query("SELECT * FROM flashcard_decks ORDER BY updatedAtEpochMs DESC")
    fun observeDecks(): Flow<List<FlashcardDeckEntity>>

    @Query("SELECT * FROM flashcard_decks ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllDecks(): List<FlashcardDeckEntity>

    @Query("SELECT * FROM flashcard_decks WHERE id = :id LIMIT 1")
    suspend fun getDeck(id: String): FlashcardDeckEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDeck(deck: FlashcardDeckEntity)

    @Query("DELETE FROM flashcard_decks WHERE id = :deckId")
    suspend fun deleteDeck(deckId: String)

    @Query("SELECT * FROM flashcards ORDER BY nextReviewAtEpochMs ASC")
    fun observeAllCards(): Flow<List<FlashcardEntity>>

    @Query("SELECT * FROM flashcards WHERE deckId = :deckId ORDER BY nextReviewAtEpochMs ASC")
    fun observeCardsForDeck(deckId: String): Flow<List<FlashcardEntity>>

    @Query("SELECT * FROM flashcards WHERE deckId = :deckId ORDER BY nextReviewAtEpochMs ASC")
    suspend fun getCardsForDeck(deckId: String): List<FlashcardEntity>

    @Query("SELECT * FROM flashcards WHERE id = :id LIMIT 1")
    suspend fun getCard(id: String): FlashcardEntity?

    @Query("SELECT * FROM flashcards WHERE nextReviewAtEpochMs <= :nowMs ORDER BY nextReviewAtEpochMs ASC LIMIT :limit")
    suspend fun getDueCards(nowMs: Long, limit: Int = 50): List<FlashcardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCards(cards: List<FlashcardEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCard(card: FlashcardEntity)

    @Query("DELETE FROM flashcards WHERE deckId = :deckId")
    suspend fun deleteCardsForDeck(deckId: String)

    @Transaction
    suspend fun saveDeckWithCards(deck: FlashcardDeckEntity, cards: List<FlashcardEntity>) {
        upsertDeck(deck)
        if (cards.isNotEmpty()) upsertCards(cards)
    }

    @Transaction
    suspend fun removeDeckAndCards(deckId: String) {
        deleteCardsForDeck(deckId)
        deleteDeck(deckId)
    }
}

@Dao
interface WatchdogDao {
    @Query("SELECT * FROM watchdogs ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<WatchdogEntity>>

    @Query("SELECT * FROM watchdogs ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<WatchdogEntity>

    @Query("SELECT * FROM watchdogs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): WatchdogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(watchdog: WatchdogEntity)

    @Query("DELETE FROM watchdogs WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface NotificationLogDao {
    @Query("SELECT * FROM captured_notifications ORDER BY postedAtEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<CapturedNotificationEntity>>

    @Query("SELECT * FROM captured_notifications ORDER BY postedAtEpochMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 100): List<CapturedNotificationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: CapturedNotificationEntity)

    @Query("DELETE FROM captured_notifications WHERE id NOT IN (SELECT id FROM captured_notifications ORDER BY postedAtEpochMs DESC LIMIT 150)")
    suspend fun pruneOld()

    @Query("DELETE FROM captured_notifications")
    suspend fun clearAll()
}

@Dao
interface QuizDao {
    @Query("SELECT * FROM quiz_sessions ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<QuizSessionEntity>>

    @Query("SELECT * FROM quiz_sessions ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<QuizSessionEntity>

    @Query("SELECT * FROM quiz_sessions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): QuizSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: QuizSessionEntity)

    @Query("DELETE FROM quiz_sessions WHERE id = :id")
    suspend fun delete(id: String)
}
