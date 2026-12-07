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
