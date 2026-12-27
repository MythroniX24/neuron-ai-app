package com.neuron.ai.ui.conversations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.core.conversation.ConversationRepository
import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class ConversationsUiState(
    val isLoading: Boolean = true,
    val conversations: List<Conversation> = emptyList()
)

class ConversationsViewModel(
    private val repository: ConversationRepository,
    private val dispatchers: DispatcherProvider,
    private val onDeleteConversation: (String) -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(ConversationsUiState())
    val uiState: StateFlow<ConversationsUiState> = _uiState.asStateFlow()

    private val query = MutableStateFlow("")

    init {
        viewModelScope.launch(dispatchers.io) {
            @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
            query
                .debounce(200)
                .flatMapLatest { q ->
                    repository.conversations.map { list ->
                        val filtered = if (q.isBlank()) {
                            list
                        } else {
                            val titleMatches = list.filter { conversation ->
                                conversation.title.contains(q, ignoreCase = true)
                            }
                            val deepMatches = runCatching {
                                repository.searchConversations(q)
                            }.getOrDefault(emptyList())
                            (titleMatches + deepMatches.filter { match ->
                                titleMatches.none { it.id == match.id }
                            }).sortedByDescending { it.updatedAtEpochMs }
                        }
                        ConversationsUiState(isLoading = false, conversations = filtered)
                    }
                }
                .catch { _uiState.value = ConversationsUiState(isLoading = false) }
                .collect { _uiState.value = it }
        }
    }

    /** Deep search over titles + message bodies (debounced from the UI). */
    fun search(rawQuery: String) {
        query.value = rawQuery.trim()
    }

    fun rename(conversationId: String, title: String) {
        viewModelScope.launch(dispatchers.io) {
            repository.renameConversation(conversationId, title.trim())
        }
    }

    fun delete(conversationId: String) {
        onDeleteConversation(conversationId)
        viewModelScope.launch(dispatchers.io) {
            repository.deleteConversation(conversationId)
        }
    }
}
