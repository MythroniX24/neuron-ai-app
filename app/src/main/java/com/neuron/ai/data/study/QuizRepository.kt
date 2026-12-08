package com.neuron.ai.data.study

import com.neuron.ai.core.study.QuizParser
import com.neuron.ai.core.study.QuizSpec
import com.neuron.ai.core.study.SavedQuizSession
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.data.db.QuizDao
import com.neuron.ai.data.db.QuizSessionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Persistence layer for Quiz & Mock Test Arena (#14).
 */
class QuizRepository(
    private val dao: QuizDao,
    private val dispatchers: DispatcherProvider
) {
    val sessions: Flow<List<SavedQuizSession>> = dao.observeAll().map { rows ->
        rows.mapNotNull { it.toDomain() }
    }

    suspend fun saveQuiz(spec: QuizSpec): SavedQuizSession = withContext(dispatchers.io) {
        val id = spec.id.ifBlank { UUID.randomUUID().toString() }
        val normalized = spec.copy(id = id)
        val existing = dao.getById(id)
        val now = System.currentTimeMillis()
        val entity = QuizSessionEntity(
            id = id,
            title = normalized.title,
            topic = normalized.topic,
            specJson = QuizParser.encodeSpec(normalized),
            bestScorePercent = existing?.bestScorePercent,
            attemptsCount = existing?.attemptsCount ?: 0,
            lastAttemptAtEpochMs = existing?.lastAttemptAtEpochMs,
            createdAtEpochMs = existing?.createdAtEpochMs ?: now
        )
        dao.upsert(entity)
        entity.toDomain()!!
    }

    suspend fun recordAttempt(
        spec: QuizSpec,
        scorePercent: Double
    ): SavedQuizSession = withContext(dispatchers.io) {
        val id = spec.id.ifBlank {
            "inline_${spec.title.hashCode()}_${spec.questions.size}"
        }
        val existing = dao.getById(id)
        val now = System.currentTimeMillis()
        val best = maxOf(existing?.bestScorePercent ?: 0.0, scorePercent)
        val normalized = spec.copy(id = id)
        val entity = QuizSessionEntity(
            id = id,
            title = normalized.title,
            topic = normalized.topic,
            specJson = existing?.specJson ?: QuizParser.encodeSpec(normalized),
            bestScorePercent = best,
            attemptsCount = (existing?.attemptsCount ?: 0) + 1,
            lastAttemptAtEpochMs = now,
            createdAtEpochMs = existing?.createdAtEpochMs ?: now
        )
        dao.upsert(entity)
        entity.toDomain()!!
    }

    suspend fun deleteQuiz(id: String) = withContext(dispatchers.io) {
        dao.delete(id)
    }

    private fun QuizSessionEntity.toDomain(): SavedQuizSession? {
        val spec = QuizParser.decodeSpec(specJson) ?: return null
        return SavedQuizSession(
            id = id,
            spec = spec.copy(id = id),
            bestScorePercent = bestScorePercent,
            attemptsCount = attemptsCount,
            lastAttemptAtEpochMs = lastAttemptAtEpochMs,
            createdAtEpochMs = createdAtEpochMs
        )
    }
}
