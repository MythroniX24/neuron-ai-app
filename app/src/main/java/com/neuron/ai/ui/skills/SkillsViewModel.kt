package com.neuron.ai.ui.skills

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.skills.RemoteSkillSummary
import com.neuron.ai.core.skills.SkillDefinition
import com.neuron.ai.core.skills.SkillMarkdownCodec
import com.neuron.ai.core.skills.SkillSource
import com.neuron.ai.core.skills.SkillStore
import com.neuron.ai.data.skills.GitHubSkillsCatalog
import com.neuron.ai.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SkillsViewModel(
    private val skillStore: SkillStore,
    private val catalog: GitHubSkillsCatalog
) : ViewModel() {

    val installedSkills: StateFlow<List<SkillDefinition>> = skillStore.skills

    private val _remoteSkills = MutableStateFlow<List<RemoteSkillSummary>>(catalog.loadCached())
    val remoteSkills: StateFlow<List<RemoteSkillSummary>> = _remoteSkills.asStateFlow()

    private val _isLoadingRemote = MutableStateFlow(false)
    val isLoadingRemote: StateFlow<Boolean> = _isLoadingRemote.asStateFlow()

    private val _installingUrls = MutableStateFlow<Set<String>>(emptySet())
    val installingUrls: StateFlow<Set<String>> = _installingUrls.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun loadCatalog(forceRefresh: Boolean = false) {
        if (_isLoadingRemote.value) return
        viewModelScope.launch {
            _isLoadingRemote.value = true
            _errorMessage.value = null
            catalog.fetchCatalog(forceRefresh = forceRefresh)
                .onSuccess { list -> _remoteSkills.value = list }
                .onFailure { err -> _errorMessage.value = err.message ?: "Failed to load GitHub skills" }
            _isLoadingRemote.value = false
        }
    }

    fun searchRemote(query: String) {
        viewModelScope.launch {
            _isLoadingRemote.value = true
            _errorMessage.value = null
            catalog.searchGitHub(query)
                .onSuccess { list -> _remoteSkills.value = list }
                .onFailure { err -> _errorMessage.value = err.message ?: "GitHub search failed" }
            _isLoadingRemote.value = false
        }
    }

    fun installRemoteSkill(remote: RemoteSkillSummary) {
        viewModelScope.launch {
            _installingUrls.value = _installingUrls.value + remote.rawUrl
            _errorMessage.value = null
            catalog.downloadRawMarkdown(remote.rawUrl)
                .onSuccess { md ->
                    val saved = skillStore.importFromMarkdown(
                        markdown = md,
                        fallbackId = remote.id,
                        source = SkillSource.GITHUB,
                        sourceRepo = remote.repo,
                        sourcePath = remote.path,
                        sourceUrl = remote.htmlUrl
                    )
                    _statusMessage.value = "Installed: ${saved.name}"
                }
                .onFailure { err ->
                    _errorMessage.value = err.message ?: "Install failed"
                }
            _installingUrls.value = _installingUrls.value - remote.rawUrl
        }
    }

    fun toggleEnabled(skill: SkillDefinition) {
        viewModelScope.launch {
            skillStore.setSkillEnabled(skill.id, !skill.enabled)
        }
    }

    fun deleteSkill(skillId: String) {
        viewModelScope.launch {
            skillStore.deleteSkill(skillId)
            _statusMessage.value = "Skill deleted"
        }
    }

    fun saveCustomSkill(
        existingId: String?,
        name: String,
        description: String,
        instructions: String,
        tagsRaw: String,
        enabled: Boolean,
        onSaved: () -> Unit
    ) {
        viewModelScope.launch {
            val cleanName = name.trim()
            if (cleanName.isBlank() || instructions.isBlank()) {
                _errorMessage.value = "Name and instructions are required"
                return@launch
            }
            val tags = tagsRaw.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
            if (!existingId.isNullOrBlank()) {
                skillStore.updateSkill(
                    idOrName = existingId,
                    name = cleanName,
                    description = description.trim().ifBlank { cleanName },
                    instructions = instructions.trim(),
                    tags = tags,
                    enabled = enabled
                )
            } else {
                skillStore.saveSkill(
                    SkillDefinition(
                        id = SkillMarkdownCodec.slugify(cleanName),
                        name = cleanName,
                        description = description.trim().ifBlank { cleanName },
                        instructions = instructions.trim(),
                        tags = tags,
                        enabled = enabled,
                        source = SkillSource.USER_CREATED
                    )
                )
            }
            onSaved()
        }
    }

    fun findById(id: String?): SkillDefinition? =
        if (id.isNullOrBlank()) null else skillStore.findSkill(id)

    fun clearNotices() {
        _statusMessage.value = null
        _errorMessage.value = null
    }

    companion object {
        const val MAKE_SKILL_WITH_AI_PROMPT =
            "I want to create a new custom skill. Before building it, ask me what the skill should do, when you should trigger it, and any rules or output format I want. Once I reply, create and save the skill for me."
    }
}

class SkillsViewModelFactory(
    private val container: AppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return SkillsViewModel(container.skillStore, container.gitHubSkillsCatalog) as T
    }
}
