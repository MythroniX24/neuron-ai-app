package com.neuron.ai.core.project

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * A file or snippet attached to a [Project]'s dedicated knowledge base.
 */
@Serializable
data class ProjectKnowledgeFile(
    val id: String,
    val name: String,
    val localPath: String,
    val mimeType: String = "text/plain",
    val charCount: Int = 0,
    val preview: String = "",
    val addedAtEpochMs: Long = 0L
)

/**
 * User-created AI Project containing scoped knowledge instructions/files,
 * project-only encrypted secrets, an optional bound Workspace for Code & File Editor,
 * and dedicated conversations.
 */
data class Project(
    val id: String,
    val name: String,
    val description: String = "",
    val knowledgePrompt: String = "",
    val knowledgeFiles: List<ProjectKnowledgeFile> = emptyList(),
    val workspaceId: String? = null,
    val colorHex: Long = 0xFF2563EBL,
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L
)

interface ProjectRepository {
    val projects: Flow<List<Project>>

    suspend fun getProject(projectId: String): Project?
    fun observeProject(projectId: String): Flow<Project?>

    suspend fun createProject(
        name: String,
        description: String = "",
        knowledgePrompt: String = "",
        workspaceId: String? = null,
        colorHex: Long = 0xFF2563EBL
    ): Project

    suspend fun updateProject(project: Project)

    suspend fun setProjectWorkspace(projectId: String, workspaceId: String?)

    suspend fun setProjectKnowledge(
        projectId: String,
        knowledgePrompt: String,
        knowledgeFiles: List<ProjectKnowledgeFile>
    )

    suspend fun deleteProject(projectId: String)
}
