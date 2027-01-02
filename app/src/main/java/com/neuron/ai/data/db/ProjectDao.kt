package com.neuron.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {

    @Query("SELECT * FROM projects ORDER BY updatedAtEpochMs DESC")
    fun observeProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY updatedAtEpochMs DESC")
    suspend fun allProjectsOnce(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun getProject(id: String): ProjectEntity?

    @Query("SELECT * FROM projects WHERE id = :id")
    fun observeProject(id: String): Flow<ProjectEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: ProjectEntity)

    @Query("UPDATE projects SET workspaceId = :workspaceId, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun setProjectWorkspace(id: String, workspaceId: String?, updatedAt: Long)

    @Query("UPDATE projects SET knowledgePrompt = :knowledgePrompt, knowledgeFilesJson = :knowledgeFilesJson, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun setProjectKnowledge(
        id: String,
        knowledgePrompt: String,
        knowledgeFilesJson: String,
        updatedAt: Long
    )

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteProject(id: String)
}
