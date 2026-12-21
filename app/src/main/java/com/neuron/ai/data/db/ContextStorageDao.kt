package com.neuron.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface ContextStorageDao {

    @Query("SELECT * FROM compaction_checkpoints WHERE conversationId = :conversationId ORDER BY startIdx ASC")
    suspend fun checkpointsForConversation(conversationId: String): List<CompactionCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(entity: CompactionCheckpointEntity)

    @Query("DELETE FROM compaction_checkpoints WHERE conversationId = :conversationId")
    suspend fun clearCheckpoints(conversationId: String)

    @Query("SELECT * FROM semantic_vectors WHERE ownerType = :ownerType")
    suspend fun vectorsForType(ownerType: String): List<SemanticVectorEntity>

    @Query("SELECT * FROM semantic_vectors WHERE ownerType = :ownerType AND (scopeKey = :scopeKey OR scopeKey = 'global')")
    suspend fun vectorsForScope(ownerType: String, scopeKey: String): List<SemanticVectorEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVectors(entities: List<SemanticVectorEntity>)

    @Query("DELETE FROM semantic_vectors WHERE ownerType = :ownerType AND ownerId = :ownerId")
    suspend fun deleteVector(ownerType: String, ownerId: String)
}
