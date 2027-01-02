package com.neuron.ai.data.search

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.intelligence.SemanticEngineState
import com.neuron.ai.core.intelligence.SemanticRouterEngine
import com.neuron.ai.core.search.Bm25ChatSearchEngine
import com.neuron.ai.data.context.SemanticVectorIndex
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.MessageEntity
import com.neuron.ai.data.db.ProjectDao
import kotlinx.coroutines.withContext

/**
 * Fast 2-stage Hybrid Chat Search Repository:
 * 1. Pulls ALL matching historical messages across the entire conversation database using
 *    Room SQLite FTS4 (`messages_fts`) + substring lookup + project metadata.
 * 2. Scores conversations & messages with Okapi BM25 ([Bm25ChatSearchEngine]), optionally
 *    re-ranking with ONNX (`multilingual-e5-small`) embeddings via Reciprocal Rank Fusion.
 */
class HybridChatSearchRepository(
    private val conversationDao: ConversationDao,
    private val projectDao: ProjectDao,
    private val dispatchers: DispatcherProvider,
    private val vectorIndex: SemanticVectorIndex? = null,
    private val semanticRouterEngine: SemanticRouterEngine? = null
) {

    suspend fun search(
        query: String,
        filter: Bm25ChatSearchEngine.SearchFilter = Bm25ChatSearchEngine.SearchFilter.ALL,
        projectFilterId: String? = null,
        limit: Int = 40
    ): List<Bm25ChatSearchEngine.ChatSearchHit> = withContext(dispatchers.io) {
        val cleanQuery = query.trim()
        val conversations = conversationDao.allConversationsOnce()
        if (conversations.isEmpty()) return@withContext emptyList()

        val projectsById = projectDao.allProjectsOnce().associateBy { it.id }

        // Gather messages quickly: FTS4 index + recent baseline + exact substring fallback for short tokens
        val recentPool = conversationDao.recentSearchableMessages(limit = 450)
        val extraPool = if (cleanQuery.isNotBlank()) {
            val ftsQuery = Bm25ChatSearchEngine.buildFtsMatchQuery(cleanQuery)
            val ftsHits = if (ftsQuery != null) {
                runCatching { conversationDao.searchMessagesFts(ftsQuery, limit = 180) }.getOrDefault(emptyList())
            } else emptyList()
            val subToken = cleanQuery.split(Regex("\\s+")).firstOrNull { it.isNotBlank() } ?: cleanQuery
            val subHits = runCatching {
                conversationDao.searchMessagesBySubstring(subToken, limit = 120)
            }.getOrDefault(emptyList())
            ftsHits + subHits
        } else {
            emptyList()
        }

        val messagesByConv: Map<String, List<MessageEntity>> = (extraPool + recentPool)
            .distinctBy { it.id }
            .groupBy { it.conversationId }

        val inputs = conversations.map { conv ->
            val proj = conv.projectId?.let { projectsById[it] }
            val msgDocs = messagesByConv[conv.id].orEmpty().map { m ->
                Bm25ChatSearchEngine.IndexedMessageDoc(
                    messageId = m.id,
                    role = m.role,
                    content = m.content,
                    createdAtEpochMs = m.createdAtEpochMs
                )
            }
            Bm25ChatSearchEngine.ConversationSearchInput(
                conversationId = conv.id,
                title = conv.title,
                pinned = conv.pinned,
                updatedAtEpochMs = conv.updatedAtEpochMs,
                projectId = conv.projectId,
                projectName = proj?.name,
                projectColorHex = proj?.colorHex,
                messages = msgDocs
            )
        }

        // Optional AI ONNX semantic vector boost when model is loaded in RAM
        val semanticMap: Map<String, Double> = if (
            cleanQuery.length >= 3 &&
            vectorIndex != null &&
            semanticRouterEngine?.status?.value?.state == SemanticEngineState.READY_ONNX
        ) {
            runCatching {
                val items = inputs.take(80).map { c ->
                    val summary = buildString {
                        append(c.title)
                        if (!c.projectName.isNullOrBlank()) append(" [").append(c.projectName).append("]")
                        val body = c.messages.takeLast(4).joinToString(" | ") { it.content.take(240) }
                        if (body.isNotBlank()) append(" — ").append(body)
                    }
                    Triple(c.conversationId, "chat_search", summary)
                }
                vectorIndex.rankOrIndex(
                    ownerType = "chat_search",
                    scopeKey = "global",
                    items = items,
                    query = cleanQuery,
                    maxNewEmbeddingsPerCall = 12
                )
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        Bm25ChatSearchEngine.rankConversations(
            query = cleanQuery,
            candidates = inputs,
            semanticScoresByConvId = semanticMap,
            filter = filter,
            projectFilterId = projectFilterId,
            limit = limit
        )
    }
}
