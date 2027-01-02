package com.neuron.ai.data.context

import com.neuron.ai.context.compaction.CompactionCheckpointStore
import com.neuron.ai.context.compaction.SealedCheckpoint
import com.neuron.ai.context.compaction.StructuredState
import com.neuron.ai.context.model.ContextItem
import com.neuron.ai.context.model.ContextPriority
import com.neuron.ai.context.model.ContextSourceType
import com.neuron.ai.context.orchestrator.ContextOrchestrator
import com.neuron.ai.context.providers.RagPassageCandidate
import com.neuron.ai.context.providers.WorkspaceContextSnapshot
import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.intelligence.SemanticRouterEngine
import com.neuron.ai.core.memory.MemoryEntry
import com.neuron.ai.core.memory.MemoryType
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.data.db.CompactionCheckpointEntity
import com.neuron.ai.data.db.ContextStorageDao
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.MessageCodec
import com.neuron.ai.data.db.RagDao
import com.neuron.ai.data.db.SemanticVectorEntity
import com.neuron.ai.data.db.toDomain
import com.neuron.ai.data.memory.MemoryManager
import com.neuron.ai.data.workspace.RepoMapIndexer
import com.neuron.ai.data.workspace.WorkspaceManagerImpl
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * Persists sealed 20-message rolling compaction checkpoints in Room so
 * multi-turn long conversations keep full historical continuity without
 * busting KV-cache prefixes.
 */
class RoomCompactionCheckpointStore(
    private val dao: ContextStorageDao,
    private val json: Json
) : CompactionCheckpointStore {

    @Serializable
    private data class SerializedState(
        val goal: String,
        val decisions: List<String>,
        val toolOutcomes: List<String>,
        val sourceCount: Int,
        val instructions: List<String> = emptyList(),
        val ongoingTasks: List<String> = emptyList(),
        val filesAndSymbols: List<String> = emptyList()
    )

    override suspend fun loadCheckpoints(conversationId: String): List<SealedCheckpoint> =
        dao.checkpointsForConversation(conversationId).mapNotNull { entity ->
            runCatching {
                val dto = json.decodeFromString(SerializedState.serializer(), entity.stateJson)
                SealedCheckpoint(
                    id = entity.id,
                    conversationId = entity.conversationId,
                    startIdx = entity.startIdx,
                    endIdx = entity.endIdx,
                    segmentHash = entity.segmentHash,
                    state = StructuredState(
                        goal = dto.goal,
                        decisions = dto.decisions,
                        toolOutcomes = dto.toolOutcomes,
                        sourceCount = dto.sourceCount,
                        instructions = dto.instructions,
                        ongoingTasks = dto.ongoingTasks,
                        filesAndSymbols = dto.filesAndSymbols
                    )
                )
            }.getOrNull()
        }

    override suspend fun saveCheckpoint(checkpoint: SealedCheckpoint) {
        val dto = SerializedState(
            goal = checkpoint.state.goal,
            decisions = checkpoint.state.decisions,
            toolOutcomes = checkpoint.state.toolOutcomes,
            sourceCount = checkpoint.state.sourceCount,
            instructions = checkpoint.state.instructions,
            ongoingTasks = checkpoint.state.ongoingTasks,
            filesAndSymbols = checkpoint.state.filesAndSymbols
        )
        dao.upsertCheckpoint(
            CompactionCheckpointEntity(
                id = checkpoint.id,
                conversationId = checkpoint.conversationId,
                startIdx = checkpoint.startIdx,
                endIdx = checkpoint.endIdx,
                segmentHash = checkpoint.segmentHash,
                stateJson = json.encodeToString(SerializedState.serializer(), dto),
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }
}

/**
 * Caches compact 384-dim ONNX (`multilingual-e5-small`) embeddings in Room
 * so repeated queries rank thousands of memories/RAG chunks/messages via fast
 * dot-products (<2 ms) instead of running live ONNX per candidate on every turn.
 */
class SemanticVectorIndex(
    private val dao: ContextStorageDao,
    private val semanticRouterEngine: SemanticRouterEngine
) {

    suspend fun rankOrIndex(
        ownerType: String,
        scopeKey: String,
        items: List<Triple<String, String, String>>, // (ownerId, scope, text)
        query: String,
        maxNewEmbeddingsPerCall: Int = 12
    ): Map<String, Double> {
        if (items.isEmpty() || query.isBlank()) return emptyMap()
        val queryVec = semanticRouterEngine.embed(query, isPassage = false) ?: return emptyMap()

        val existing = dao.vectorsForScope(ownerType, scopeKey)
            .associateBy { it.ownerId }
            .toMutableMap()

        val toUpsert = mutableListOf<SemanticVectorEntity>()
        val results = LinkedHashMap<String, Double>()
        var computed = 0

        for ((ownerId, itemScope, text) in items) {
            if (text.isBlank()) continue
            val hash = text.hashCode().toString(16) + ":" + text.length
            val cached = existing[ownerId]?.takeIf { it.contentHash == hash }
            val vec = if (cached != null) {
                unpackFloats(cached.vectorBlob)
            } else if (computed < maxNewEmbeddingsPerCall) {
                computed++
                semanticRouterEngine.embed(text.take(800), isPassage = true)?.also { fresh ->
                    toUpsert += SemanticVectorEntity(
                        id = "$ownerType:$ownerId",
                        ownerType = ownerType,
                        ownerId = ownerId,
                        scopeKey = itemScope,
                        contentHash = hash,
                        vectorBlob = packFloats(fresh),
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                }
            } else null

            if (vec != null && vec.size == queryVec.size) {
                results[ownerId] = cosine(queryVec, vec).coerceIn(0.0, 1.0)
            }
        }

        if (toUpsert.isNotEmpty()) {
            runCatching { dao.upsertVectors(toUpsert) }
        }
        return results
    }

    companion object {
        internal fun packFloats(vec: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            vec.forEach { buf.putFloat(it) }
            return buf.array()
        }

        internal fun unpackFloats(bytes: ByteArray): FloatArray {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val arr = FloatArray(bytes.size / 4)
            for (i in arr.indices) arr[i] = buf.float
            return arr
        }

        internal fun cosine(a: FloatArray, b: FloatArray): Double {
            var dot = 0.0
            var na = 0.0
            var nb = 0.0
            for (i in a.indices) {
                val va = a[i].toDouble()
                val vb = b[i].toDouble()
                dot += va * vb
                na += va * va
                nb += vb * vb
            }
            val denom = sqrt(na) * sqrt(nb)
            return if (denom <= 1e-9) 0.0 else dot / denom
        }
    }
}

/**
 * Coordinates FTS4 full-DB message search + Memory vector search + RAG retrieval
 * with Reciprocal Rank Fusion (RRF), live workspace/editor snapshots, and
 * revision counters for content-addressed cache invalidation.
 */
class ContextCoordinatorBridge(
    private val conversationDao: ConversationDao,
    private val ragDao: RagDao,
    private val memoryManager: MemoryManager,
    private val workspaceManager: WorkspaceManagerImpl,
    private val vectorIndex: SemanticVectorIndex,
    private val json: Json,
    private val semanticEnabledProvider: suspend () -> Boolean
) {
    val memoryRevision = AtomicLong(1L)
    val workspaceRevision = AtomicLong(1L)
    val ragRevision = AtomicLong(1L)

    data class EditorTelemetry(
        val activeFilePath: String? = null,
        val openTabPaths: List<String> = emptyList(),
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    private val editorByConversation = ConcurrentHashMap<String, EditorTelemetry>()

    fun updateEditorTelemetry(conversationId: String, activeFilePath: String?, openTabPaths: List<String>) {
        editorByConversation[conversationId] = EditorTelemetry(activeFilePath, openTabPaths)
        workspaceRevision.incrementAndGet()
    }

    fun bumpMemoryRevision() { memoryRevision.incrementAndGet() }
    fun bumpWorkspaceRevision() { workspaceRevision.incrementAndGet() }
    fun bumpRagRevision() { ragRevision.incrementAndGet() }

    fun revisions(): Triple<Long, Long, Long> =
        Triple(memoryRevision.get(), workspaceRevision.get(), ragRevision.get())

    suspend fun searchMemoryForContext(
        query: String,
        conversationId: String,
        workspaceId: String?,
        limit: Int
    ): List<MemoryEntry> {
        val all = memoryManager.entries.first()
        val scoped = all.filter { entry ->
            !entry.key.startsWith("previous_") && when (entry.type) {
                MemoryType.USER_PREFERENCE -> entry.scopeId == "global"
                MemoryType.PROJECT -> workspaceId != null && entry.scopeId == workspaceId
                MemoryType.CONVERSATION, MemoryType.TASK ->
                    entry.scopeId == "global" ||
                        entry.scopeId == conversationId ||
                        (workspaceId != null && entry.scopeId == workspaceId)
            }
        }
        if (scoped.isEmpty()) return emptyList()

        val semanticSims = if (semanticEnabledProvider() && query.isNotBlank()) {
            runCatching {
                vectorIndex.rankOrIndex(
                    ownerType = "memory",
                    scopeKey = workspaceId ?: conversationId,
                    items = scoped.map { Triple(it.id, it.scopeId, "${it.key}: ${it.value}") },
                    query = query,
                    maxNewEmbeddingsPerCall = 16
                )
            }.getOrElse { emptyMap() }
        } else emptyMap()

        val lexicalRanked = scoped.map { entry ->
            val sc = ContextReconstructionEngine.scoreHybridWithSemantic(
                query = query,
                content = entry.value,
                title = entry.key,
                timestampMs = entry.updatedAtEpochMs,
                semanticSimilarity = semanticSims[entry.id]
            )
            entry to sc.score
        }.sortedByDescending { it.second }

        val semanticRanked = semanticSims.entries
            .sortedByDescending { it.value }
            .map { it.key }

        val rrfScores = ContextReconstructionEngine.fuseReciprocalRank(
            listOf(
                1.0 to lexicalRanked.map { it.first.id },
                1.1 to semanticRanked
            )
        )

        val scoreById = lexicalRanked.associate { it.first.id to it.second }
        return scoped
            .filter { (scoreById[it.id] ?: 0.0) > 0.25 || (semanticSims[it.id] ?: 0.0) >= 0.45 }
            .sortedByDescending { rrfScores[it.id] ?: 0.0 }
            .take(limit)
    }

    suspend fun searchRagForContext(query: String, limit: Int): List<RagPassageCandidate> {
        val chunks = ragDao.getAllChunks()
        if (chunks.isEmpty() || query.isBlank()) return emptyList()

        val semanticSims = if (semanticEnabledProvider()) {
            runCatching {
                vectorIndex.rankOrIndex(
                    ownerType = "rag",
                    scopeKey = "global",
                    items = chunks.take(120).map { Triple(it.id, "global", "${it.title}\n${it.content}") },
                    query = query,
                    maxNewEmbeddingsPerCall = 10
                )
            }.getOrElse { emptyMap() }
        } else emptyMap()

        return chunks.mapNotNull { chunk ->
            val sc = ContextReconstructionEngine.scoreHybridWithSemantic(
                query = query,
                content = chunk.content,
                title = chunk.title,
                semanticSimilarity = semanticSims[chunk.id]
            )
            val sem = semanticSims[chunk.id] ?: 0.0
            if (sc.matchedTerms == 0 && !sc.exactMatch && sem < 0.48) return@mapNotNull null
            RagPassageCandidate(
                chunkId = chunk.id,
                title = chunk.title,
                location = "Section ${chunk.chunkIndex + 1}",
                snippet = sc.snippet,
                score = (sc.score / 20.0).toFloat().coerceIn(0f, 1f)
            )
        }
            .sortedByDescending { it.score }
            .take(limit)
    }

    suspend fun loadWorkspaceSnapshot(workspaceId: String?, conversationId: String): WorkspaceContextSnapshot? {
        if (workspaceId == null) return null
        val conv = conversationDao.getConversation(conversationId)
        val ws = workspaceManager.workspaces.first().firstOrNull { it.id == workspaceId }
            ?: return null
        val rootDir = File(ws.rootPath)
        val markers = if (rootDir.isDirectory) {
            listOf("build.gradle.kts", "build.gradle", "package.json", "pyproject.toml", "Cargo.toml", "go.mod", "pom.xml", ".git")
                .filter { File(rootDir, it).exists() }
        } else emptyList()
        val recentFiles = if (rootDir.isDirectory) {
            runCatching {
                rootDir.listFiles()
                    ?.asSequence()
                    ?.filter { !it.name.startsWith(".") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(12)
                    ?.map { if (it.isDirectory) "${it.name}/" else it.name }
                    ?.toList()
                    .orEmpty()
            }.getOrDefault(emptyList())
        } else emptyList()
        val editor = editorByConversation[conversationId]
        val modeLabel = if (ws.id == WorkspaceManagerImpl.APP_WORKSPACE_ID) "App Workspace" else "Folder Workspace"
        val repoMapSummary = if (rootDir.isDirectory) {
            runCatching {
                val idx = RepoMapIndexer.refreshForRoot(rootDir, forceFull = false, maxFiles = 200)
                RepoMapIndexer.renderCompactSummary(idx, maxTokens = 260)
            }.getOrNull()
        } else null

        return WorkspaceContextSnapshot(
            workspaceId = ws.id,
            name = ws.name,
            rootPath = ws.rootPath,
            modeLabel = modeLabel,
            allowOutsideWorkspace = conv?.allowOutsideWorkspace ?: true,
            activeFilePath = editor?.activeFilePath,
            openTabPaths = editor?.openTabPaths.orEmpty(),
            projectMarkers = markers,
            recentFiles = recentFiles,
            repoMapSummary = repoMapSummary
        )
    }

    suspend fun recallCrossChatHistory(
        currentConvId: String,
        workspaceId: String?,
        query: String
    ): ContextOrchestrator.HistoricalRecallResult {
        val convs = conversationDao.allConversationsOnce()
            .filter { it.id != currentConvId }
            .associateBy { it.id }

        val ftsQuery = buildSafeFtsQuery(query)
        val ftsHits = if (ftsQuery.isNotBlank()) {
            runCatching { conversationDao.searchMessagesFts(ftsQuery, 60) }.getOrDefault(emptyList())
        } else emptyList()

        val recentFallback = conversationDao.recentSearchableMessages(200)
        val pool = (ftsHits + recentFallback)
            .distinctBy { it.id }
            .filter { it.conversationId != currentConvId }

        val ftsOrderIds = ftsHits.map { it.id }

        val semanticSims = if (semanticEnabledProvider() && pool.isNotEmpty()) {
            runCatching {
                vectorIndex.rankOrIndex(
                    ownerType = "message",
                    scopeKey = "global",
                    items = pool.take(40).map { Triple(it.id, it.conversationId, it.content) },
                    query = query,
                    maxNewEmbeddingsPerCall = 12
                )
            }.getOrElse { emptyMap() }
        } else emptyMap()

        val scoredCandidates = pool.mapNotNull { entity ->
            val convTitle = convs[entity.conversationId]?.title ?: "Past Chat"
            val score = ContextReconstructionEngine.scoreHybridWithSemantic(
                query = query,
                content = entity.content,
                title = convTitle,
                timestampMs = entity.createdAtEpochMs,
                semanticSimilarity = semanticSims[entity.id]
            )
            val isFtsHit = entity.id in ftsOrderIds
            val sem = semanticSims[entity.id] ?: 0.0
            if (score.score <= 0.0 || (!isFtsHit && score.matchedTerms == 0 && !score.exactMatch && sem < 0.55)) {
                null
            } else {
                Triple(entity, convTitle, score)
            }
        }

        val lexicalIds = scoredCandidates.sortedByDescending { it.third.score }.map { it.first.id }
        val semanticIds = semanticSims.entries.sortedByDescending { it.value }.map { it.key }
        val rrf = ContextReconstructionEngine.fuseReciprocalRank(
            listOf(
                1.2 to ftsOrderIds,
                1.0 to lexicalIds,
                1.1 to semanticIds
            )
        )

        val scoredMsgs = scoredCandidates
            .sortedByDescending { rrf[it.first.id] ?: it.third.score }
            .take(5)

        val memHits = searchMemoryForContext(
            query = query,
            conversationId = currentConvId,
            workspaceId = workspaceId,
            limit = 6
        )

        val codec = MessageCodec(json)
        val domainHits = scoredMsgs.map { it.first.toDomain(codec) }
        val decisions = ContextReconstructionEngine.reconstructDecisions(
            messages = domainHits,
            memories = memHits,
            query = query,
            maxDecisions = 6
        )

        val items = mutableListOf<ContextItem>()
        val ops = mutableListOf<ContextOrchestrator.ContextOperationEvent>()

        if (scoredMsgs.isNotEmpty()) {
            val matchedChats = scoredMsgs.map { it.second }.distinct()
            val snippetText = scoredMsgs.joinToString("\n") { (_, title, sc) ->
                "- [$title]: ${sc.snippet}"
            }
            items += ContextItem(
                id = "recall-chats-$currentConvId",
                sourceType = ContextSourceType.MEMORY,
                sourceId = currentConvId,
                priority = ContextPriority.MEMORY,
                relevanceScore = 0.85f,
                content = "Historical Conversation Matches:\n$snippetText",
                timestampMs = scoredMsgs.maxOf { it.first.createdAtEpochMs },
                conversationId = currentConvId,
                wireRole = ChatMessage.Role.SYSTEM,
                isEphemeralTurnContext = true
            )
            ops += ContextOrchestrator.ContextOperationEvent(
                type = ContextOrchestrator.ContextOpType.CONVERSATION_SEARCH,
                title = "Conversation Search",
                detail = "Matched ${matchedChats.size} past thread(s): ${matchedChats.joinToString(", ")}",
                summaryMeta = "${matchedChats.size} chats"
            )
            ops += ContextOrchestrator.ContextOperationEvent(
                type = ContextOrchestrator.ContextOpType.HISTORICAL_RETRIEVAL,
                title = "Historical Message Retrieval",
                detail = scoredMsgs.joinToString("\n") { (_, title, sc) -> "• [$title] ${sc.snippet}" },
                summaryMeta = "${scoredMsgs.size} messages"
            )
        }

        if (decisions.isNotEmpty()) {
            val decText = decisions.joinToString("\n") { dec ->
                val status = if (dec.status == ContextReconstructionEngine.DecisionStatus.OUTDATED) {
                    "[OUTDATED]"
                } else {
                    "[ACTIVE]"
                }
                "- $status (${dec.topic}): ${dec.statement}"
            }
            items += ContextItem(
                id = "reconstruct-$currentConvId",
                sourceType = ContextSourceType.MEMORY,
                sourceId = currentConvId,
                priority = ContextPriority.MEMORY,
                relevanceScore = 0.9f,
                content = "Reconstructed Historical Decisions (Active vs Outdated):\n$decText",
                timestampMs = decisions.maxOf { it.timestampMs },
                conversationId = currentConvId,
                wireRole = ChatMessage.Role.SYSTEM,
                isEphemeralTurnContext = true
            )
            ops += ContextOrchestrator.ContextOperationEvent(
                type = ContextOrchestrator.ContextOpType.CONTEXT_RECONSTRUCTION,
                title = "Context Reconstruction",
                detail = decText,
                summaryMeta = "${decisions.size} decisions"
            )
        }

        return ContextOrchestrator.HistoricalRecallResult(items = items, operations = ops)
    }

    companion object {
        /** Builds a safe SQLite FTS4 MATCH expression using tokenized prefix wildcards. */
        internal fun buildSafeFtsQuery(raw: String): String {
            val terms = ContextReconstructionEngine.tokenizeAndStem(raw)
                .map { it.replace(Regex("[^a-z0-9]"), "") }
                .filter { it.length >= 2 }
                .distinct()
                .take(8)
            if (terms.isEmpty()) return ""
            return terms.joinToString(" OR ") { "$it*" }
        }
    }
}
