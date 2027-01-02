package com.neuron.ai.data.project

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.project.Project
import com.neuron.ai.core.project.ProjectKnowledgeFile
import com.neuron.ai.core.project.ProjectRepository
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.ProjectDao
import com.neuron.ai.data.db.ProjectKnowledgeCodec
import com.neuron.ai.data.db.toDomain
import com.neuron.ai.data.db.toEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Room-backed repository for AI Projects, owning project metadata, scoped knowledge
 * files/prompts, workspace synchronization across project chats, and cleanup of
 * project-isolated secrets on deletion.
 */
class RoomProjectRepository(
    private val projectDao: ProjectDao,
    private val conversationDao: ConversationDao,
    private val filesDir: File,
    private val dispatchers: DispatcherProvider,
    json: Json,
    private val secretsVault: GlobalSecretsVault? = null,
    private val clock: () -> Long = System::currentTimeMillis
) : ProjectRepository {

    private val io = dispatchers.io
    private val codec = ProjectKnowledgeCodec(json)

    override val projects: Flow<List<Project>> =
        projectDao.observeProjects()
            .map { list -> list.map { it.toDomain(codec) } }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()

    override suspend fun getProject(projectId: String): Project? = withContext(io) {
        projectDao.getProject(projectId)?.toDomain(codec)
    }

    override fun observeProject(projectId: String): Flow<Project?> =
        projectDao.observeProject(projectId)
            .map { it?.toDomain(codec) }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()

    override suspend fun createProject(
        name: String,
        description: String,
        knowledgePrompt: String,
        workspaceId: String?,
        colorHex: Long
    ): Project = withContext(io) {
        val now = clock()
        val project = Project(
            id = "proj-" + UUID.randomUUID().toString().take(8),
            name = name.trim().ifBlank { "Untitled Project" },
            description = description.trim(),
            knowledgePrompt = knowledgePrompt.trim(),
            knowledgeFiles = emptyList(),
            workspaceId = workspaceId,
            colorHex = colorHex,
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
        projectDao.upsertProject(project.toEntity(codec))
        project
    }

    override suspend fun updateProject(project: Project) = withContext(io) {
        val existing = projectDao.getProject(project.id)?.toDomain(codec)
        val updated = project.copy(updatedAtEpochMs = clock())
        projectDao.upsertProject(updated.toEntity(codec))
        if (existing == null || existing.workspaceId != updated.workspaceId) {
            conversationDao.setConversationsWorkspaceForProject(updated.id, updated.workspaceId)
        }
    }

    override suspend fun setProjectWorkspace(projectId: String, workspaceId: String?) = withContext(io) {
        projectDao.setProjectWorkspace(projectId, workspaceId, clock())
        conversationDao.setConversationsWorkspaceForProject(projectId, workspaceId)
    }

    override suspend fun setProjectKnowledge(
        projectId: String,
        knowledgePrompt: String,
        knowledgeFiles: List<ProjectKnowledgeFile>
    ) = withContext(io) {
        projectDao.setProjectKnowledge(
            id = projectId,
            knowledgePrompt = knowledgePrompt.trim(),
            knowledgeFilesJson = codec.encode(knowledgeFiles),
            updatedAt = clock()
        )
    }

    suspend fun importKnowledgeTextFile(
        projectId: String,
        fileName: String,
        content: String,
        mimeType: String = "text/plain"
    ): ProjectKnowledgeFile = withContext(io) {
        val safeName = fileName.trim().ifBlank { "note.txt" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dir = File(filesDir, "projects/$projectId/knowledge").apply { mkdirs() }
        val fileId = "pk-" + UUID.randomUUID().toString().take(8)
        val target = File(dir, "${fileId}_$safeName")
        target.writeText(content, Charsets.UTF_8)
        val item = ProjectKnowledgeFile(
            id = fileId,
            name = fileName.trim().ifBlank { safeName },
            localPath = target.absolutePath,
            mimeType = mimeType,
            charCount = content.length,
            preview = content.trim().replace(Regex("\\s+"), " ").take(160),
            addedAtEpochMs = clock()
        )
        val existing = projectDao.getProject(projectId)?.toDomain(codec)
        if (existing != null) {
            val nextFiles = existing.knowledgeFiles + item
            projectDao.setProjectKnowledge(
                id = projectId,
                knowledgePrompt = existing.knowledgePrompt,
                knowledgeFilesJson = codec.encode(nextFiles),
                updatedAt = clock()
            )
        }
        item
    }

    suspend fun removeKnowledgeFile(projectId: String, fileId: String) = withContext(io) {
        val existing = projectDao.getProject(projectId)?.toDomain(codec) ?: return@withContext
        val target = existing.knowledgeFiles.firstOrNull { it.id == fileId }
        if (target != null) {
            runCatching { File(target.localPath).delete() }
        }
        val nextFiles = existing.knowledgeFiles.filterNot { it.id == fileId }
        projectDao.setProjectKnowledge(
            id = projectId,
            knowledgePrompt = existing.knowledgePrompt,
            knowledgeFilesJson = codec.encode(nextFiles),
            updatedAt = clock()
        )
    }

    override suspend fun deleteProject(projectId: String) = withContext(io) {
        conversationDao.clearProjectFromConversations(projectId)
        projectDao.deleteProject(projectId)
        runCatching { File(filesDir, "projects/$projectId").deleteRecursively() }
        secretsVault?.deleteSecretsForProject(projectId)
        Unit
    }
}
