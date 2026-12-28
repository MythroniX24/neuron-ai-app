package com.neuron.ai.data.skills

import android.content.Context
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.skills.SkillDefinition
import com.neuron.ai.core.skills.SkillMarkdownCodec
import com.neuron.ai.core.skills.SkillSource
import com.neuron.ai.core.skills.SkillStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class SkillIndexFile(
    val skills: List<SkillDefinition> = emptyList()
)

/**
 * Persistent file-backed skill store under `filesDir/skills/<id>/SKILL.md` with
 * an atomic `index.json` cache so skills survive restarts cleanly and can be
 * inspected/edited as genuine SKILL.md files.
 */
class SkillRepositoryImpl(
    context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    deferInitialLoad: Boolean = false
) : SkillStore {

    private val skillsRoot: File by lazy { File(context.filesDir, "skills").apply { mkdirs() } }
    private val indexFile: File by lazy { File(skillsRoot, "skills_index.json") }
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    @Volatile
    private var loadedFromDisk = false

    private val _skills = MutableStateFlow(
        if (deferInitialLoad) emptyList() else loadInitialSkills().also { loadedFromDisk = true }
    )
    override val skills: StateFlow<List<SkillDefinition>> = _skills.asStateFlow()

    suspend fun ensureLoaded() = withContext(dispatchers.io) {
        mutex.withLock {
            if (!loadedFromDisk) {
                _skills.value = loadInitialSkills()
                loadedFromDisk = true
            }
        }
    }

    private fun ensureLoadedSyncIfNeeded() {
        if (!loadedFromDisk) {
            _skills.value = loadInitialSkills()
            loadedFromDisk = true
        }
    }

    override fun findSkill(idOrName: String): SkillDefinition? {
        val needle = idOrName.trim()
        if (needle.isBlank()) return null
        val slugNeedle = SkillMarkdownCodec.slugify(needle)
        val current = _skills.value
        return current.firstOrNull { it.id.equals(needle, ignoreCase = true) }
            ?: current.firstOrNull { it.name.equals(needle, ignoreCase = true) }
            ?: current.firstOrNull { it.id.equals(slugNeedle, ignoreCase = true) }
            ?: current.firstOrNull {
                it.name.contains(needle, ignoreCase = true) ||
                    it.id.contains(slugNeedle, ignoreCase = true)
            }
    }

    override suspend fun saveSkill(skill: SkillDefinition): SkillDefinition = withContext(dispatchers.io) {
        mutex.withLock {
            ensureLoadedSyncIfNeeded()
            val now = System.currentTimeMillis()
            val cleanId = SkillMarkdownCodec.slugify(skill.id.ifBlank { skill.name })
            val existing = _skills.value.firstOrNull { it.id == cleanId }
            val normalized = skill.copy(
                id = cleanId,
                name = skill.name.trim().ifBlank { cleanId },
                description = skill.description.trim().ifBlank { "Custom skill" },
                instructions = skill.instructions.trim(),
                tags = skill.tags.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
                createdAtEpochMs = existing?.createdAtEpochMs ?: skill.createdAtEpochMs.takeIf { it > 0L } ?: now,
                updatedAtEpochMs = now
            )
            writeSkillMarkdownFile(normalized)
            val updatedList = (_skills.value.filterNot { it.id == cleanId } + normalized)
                .sortedByDescending { it.updatedAtEpochMs }
            persistIndexLocked(updatedList)
            _skills.value = updatedList
            normalized
        }
    }

    override suspend fun updateSkill(
        idOrName: String,
        name: String?,
        description: String?,
        instructions: String?,
        tags: List<String>?,
        enabled: Boolean?
    ): SkillDefinition? = withContext(dispatchers.io) {
        mutex.withLock {
            ensureLoadedSyncIfNeeded()
            val target = findSkill(idOrName) ?: return@withContext null
            val now = System.currentTimeMillis()
            val updated = target.copy(
                name = name?.trim()?.takeIf { it.isNotBlank() } ?: target.name,
                description = description?.trim()?.takeIf { it.isNotBlank() } ?: target.description,
                instructions = instructions?.trim()?.takeIf { it.isNotBlank() } ?: target.instructions,
                tags = tags?.map { it.trim() }?.filter { it.isNotBlank() }?.distinct() ?: target.tags,
                enabled = enabled ?: target.enabled,
                updatedAtEpochMs = now
            )
            writeSkillMarkdownFile(updated)
            val updatedList = (_skills.value.filterNot { it.id == target.id } + updated)
                .sortedByDescending { it.updatedAtEpochMs }
            persistIndexLocked(updatedList)
            _skills.value = updatedList
            updated
        }
    }

    override suspend fun setSkillEnabled(idOrName: String, enabled: Boolean) {
        updateSkill(idOrName = idOrName, enabled = enabled)
    }

    override suspend fun deleteSkill(id: String): Unit = withContext(dispatchers.io) {
        mutex.withLock {
            ensureLoadedSyncIfNeeded()
            val dir = File(skillsRoot, id)
            runCatching { dir.deleteRecursively() }
            val updatedList = _skills.value.filterNot { it.id == id }
            persistIndexLocked(updatedList)
            _skills.value = updatedList
        }
    }

    override suspend fun importFromMarkdown(
        markdown: String,
        fallbackId: String,
        source: SkillSource,
        sourceRepo: String?,
        sourcePath: String?,
        sourceUrl: String?
    ): SkillDefinition {
        val parsed = SkillMarkdownCodec.parse(
            markdown = markdown,
            fallbackId = fallbackId,
            source = source,
            sourceRepo = sourceRepo,
            sourcePath = sourcePath,
            sourceUrl = sourceUrl
        )
        return saveSkill(parsed)
    }

    private fun writeSkillMarkdownFile(skill: SkillDefinition) {
        runCatching {
            val dir = File(skillsRoot, skill.id).apply { mkdirs() }
            val file = File(dir, "SKILL.md")
            file.writeText(SkillMarkdownCodec.encode(skill))
        }.onFailure { logger.w("Skills", "Failed writing SKILL.md for ${skill.id}: ${it.message}") }
    }

    private fun persistIndexLocked(list: List<SkillDefinition>) {
        runCatching {
            val tmp = File(skillsRoot, "skills_index.json.tmp")
            tmp.writeText(json.encodeToString(SkillIndexFile(list)))
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { logger.w("Skills", "Failed writing skills index: ${it.message}") }
    }

    private fun loadInitialSkills(): List<SkillDefinition> {
        if (indexFile.isFile) {
            val loaded = runCatching {
                json.decodeFromString<SkillIndexFile>(indexFile.readText()).skills
            }.getOrNull()
            if (loaded != null) return loaded.sortedByDescending { it.updatedAtEpochMs }
        }
        // Recover from SKILL.md subfolders if index was deleted
        val scanned = skillsRoot.listFiles()?.mapNotNull { dir ->
            val mdFile = File(dir, "SKILL.md")
            if (!dir.isDirectory || !mdFile.isFile) return@mapNotNull null
            runCatching {
                SkillMarkdownCodec.parse(
                    markdown = mdFile.readText(),
                    fallbackId = dir.name,
                    createdAtEpochMs = mdFile.lastModified(),
                    updatedAtEpochMs = mdFile.lastModified()
                )
            }.getOrNull()
        }.orEmpty()
        return scanned.sortedByDescending { it.updatedAtEpochMs }
    }
}
