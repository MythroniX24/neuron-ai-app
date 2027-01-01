package com.neuron.ai.data.tool

import com.neuron.ai.context.retrieval.ContextReconstructionEngine
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.MessageCodec
import com.neuron.ai.data.db.toDomain
import com.neuron.ai.data.memory.MemoryManager
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.text.DateFormat
import java.util.Date

/**
 * Long-Term Memory & Historical Recall toolset:
 * exposes `search_conversations`, `search_messages`, `get_conversation`,
 * `get_message_context`, and `search_memory` so the AI can independently
 * search past chats, inspect message windows, and reconstruct active vs
 * outdated historical decisions without mutating Room history.
 */
object HistoricalContextTools {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parseArgs(raw: String): JsonObject? =
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

    private fun intArg(obj: JsonObject, key: String): Int? =
        (obj[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    private fun longArg(obj: JsonObject, key: String): Long? =
        (obj[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    private fun boolArg(obj: JsonObject, key: String): Boolean? =
        (obj[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() }

    class SearchConversations(
        private val dao: ConversationDao,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "search_conversations"
        override val title = "Conversation Search"
        override val description =
            "Searches across all past conversations using keyword, semantic stem/synonym, and temporal scoring. " +
                "Returns matching conversation IDs, titles, dates, and best message excerpts."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "query": { "type": "string", "description": "Topic, keywords, decision, or chat title" },
                "sinceDays": { "type": "integer", "description": "Optional temporal filter: only conversations updated within N days" },
                "maxResults": { "type": "integer", "description": "Max conversations to return (default 8)" }
              },
              "required": ["query"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val args = parseArgs(argumentsJson) ?: return@withContext ToolResult.Failure("Invalid JSON arguments.")
            val query = str(args, "query") ?: return@withContext ToolResult.Failure("Missing required 'query'.")
            val sinceDays = intArg(args, "sinceDays")?.coerceAtLeast(1)
            val maxResults = intArg(args, "maxResults")?.coerceIn(1, 20) ?: 8
            val nowMs = System.currentTimeMillis()
            val minEpochMs = sinceDays?.let { nowMs - it.toLong() * 86_400_000L } ?: 0L

            val conversations = dao.allConversationsOnce().filter { it.updatedAtEpochMs >= minEpochMs }
            if (conversations.isEmpty()) {
                return@withContext ToolResult.Success("No saved conversations match the temporal window.")
            }

            // Pull recent searchable messages plus targeted LIKE matches so older archived chats are also reached
            val recentPool = dao.recentSearchableMessages(600)
            val queryFirstToken = query.split(Regex("\\s+")).firstOrNull { it.length >= 3 } ?: query
            val substringPool = dao.searchMessagesBySubstring(queryFirstToken, 120)
            val messagesByConv = (recentPool + substringPool)
                .distinctBy { it.id }
                .groupBy { it.conversationId }

            data class ConvHit(
                val id: String,
                val title: String,
                val updatedAt: Long,
                val score: Double,
                val bestSnippet: String,
                val hitCount: Int
            )

            val hits = conversations.mapNotNull { conv ->
                val titleScored = ContextReconstructionEngine.scoreHybrid(
                    query = query,
                    content = conv.title,
                    title = conv.title,
                    timestampMs = conv.updatedAtEpochMs,
                    nowMs = nowMs
                )
                val msgs = messagesByConv[conv.id].orEmpty()
                val msgScored = msgs.mapNotNull { m ->
                    val s = ContextReconstructionEngine.scoreHybrid(
                        query = query,
                        content = m.content,
                        title = conv.title,
                        timestampMs = m.createdAtEpochMs,
                        nowMs = nowMs
                    )
                    if (s.score > 0.0) m to s else null
                }
                val totalScore = titleScored.score * 1.4 +
                    (msgScored.maxOfOrNull { it.second.score } ?: 0.0) +
                    (msgScored.size.coerceAtMost(5) * 1.2)
                if (totalScore <= 0.0 || (titleScored.matchedTerms == 0 && msgScored.isEmpty())) {
                    return@mapNotNull null
                }
                val bestExcerpt = msgScored.maxByOrNull { it.second.score }?.second?.snippet
                    ?: conv.title
                ConvHit(
                    id = conv.id,
                    title = conv.title,
                    updatedAt = conv.updatedAtEpochMs,
                    score = totalScore,
                    bestSnippet = bestExcerpt,
                    hitCount = msgScored.size
                )
            }.sortedWith(compareByDescending<ConvHit> { it.score }.thenByDescending { it.updatedAt })
                .take(maxResults)

            if (hits.isEmpty()) {
                return@withContext ToolResult.Success("No matching conversations found for \"$query\".")
            }

            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            val text = buildString {
                appendLine("Found ${hits.size} conversation(s) matching \"$query\":")
                hits.forEachIndexed { idx, hit ->
                    appendLine("\n${idx + 1}. ${hit.title} (id=${hit.id}, updated=${fmt.format(Date(hit.updatedAt))}, matches=${hit.hitCount}, relevance=${String.format("%.1f", hit.score)})")
                    appendLine("   Excerpt: ${hit.bestSnippet}")
                }
            }
            ToolResult.Success(text.trim())
        }
    }

    class SearchMessages(
        private val dao: ConversationDao,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "search_messages"
        override val title = "Searching historical messages"
        override val description =
            "Searches individual historical messages across all chats or one conversationId using keyword, " +
                "semantic stem/synonym, and temporal relevance scoring."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "query": { "type": "string", "description": "Search keywords, phrase, error text, or decision topic" },
                "conversationId": { "type": "string", "description": "Optional conversation ID filter" },
                "role": { "type": "string", "enum": ["USER", "ASSISTANT"], "description": "Optional role filter" },
                "sinceDays": { "type": "integer", "description": "Only search messages from the last N days" },
                "maxResults": { "type": "integer", "description": "Max messages to return (default 10)" }
              },
              "required": ["query"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val args = parseArgs(argumentsJson) ?: return@withContext ToolResult.Failure("Invalid JSON arguments.")
            val query = str(args, "query") ?: return@withContext ToolResult.Failure("Missing required 'query'.")
            val convIdFilter = str(args, "conversationId")
            val roleFilter = str(args, "role")?.uppercase()
            val sinceDays = intArg(args, "sinceDays")?.coerceAtLeast(1)
            val maxResults = intArg(args, "maxResults")?.coerceIn(1, 25) ?: 10
            val nowMs = System.currentTimeMillis()
            val minEpochMs = sinceDays?.let { nowMs - it.toLong() * 86_400_000L } ?: 0L

            val convMap = dao.allConversationsOnce().associateBy { it.id }
            val pool = if (convIdFilter != null) {
                dao.getMessages(convIdFilter)
            } else {
                val recent = dao.recentSearchableMessages(650)
                val firstTok = query.split(Regex("\\s+")).firstOrNull { it.length >= 3 } ?: query
                val targeted = dao.searchMessagesBySubstring(firstTok, 150)
                (recent + targeted).distinctBy { it.id }
            }

            data class MsgHit(
                val messageId: String,
                val conversationId: String,
                val conversationTitle: String,
                val role: String,
                val timestampMs: Long,
                val score: Double,
                val snippet: String
            )

            val hits = pool.asSequence()
                .filter { it.createdAtEpochMs >= minEpochMs }
                .filter { roleFilter == null || it.role.equals(roleFilter, ignoreCase = true) }
                .mapNotNull { entity ->
                    val title = convMap[entity.conversationId]?.title ?: "Untitled Chat"
                    val res = ContextReconstructionEngine.scoreHybrid(
                        query = query,
                        content = entity.content,
                        title = title,
                        timestampMs = entity.createdAtEpochMs,
                        nowMs = nowMs
                    )
                    if (res.score <= 0.0 || res.matchedTerms == 0 && !res.exactMatch) null
                    else MsgHit(
                        messageId = entity.id,
                        conversationId = entity.conversationId,
                        conversationTitle = title,
                        role = entity.role,
                        timestampMs = entity.createdAtEpochMs,
                        score = res.score,
                        snippet = res.snippet
                    )
                }
                .sortedWith(compareByDescending<MsgHit> { it.score }.thenByDescending { it.timestampMs })
                .take(maxResults)
                .toList()

            if (hits.isEmpty()) {
                return@withContext ToolResult.Success("No historical messages matched \"$query\".")
            }

            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            val text = buildString {
                appendLine("Found ${hits.size} historical message(s):")
                hits.forEachIndexed { idx, hit ->
                    appendLine("\n${idx + 1}. msgId=${hit.messageId} | [${hit.conversationTitle}] (${hit.conversationId}) | ${hit.role} · ${fmt.format(Date(hit.timestampMs))}")
                    appendLine("   ${hit.snippet}")
                }
            }
            ToolResult.Success(text.trim())
        }
    }

    class GetConversation(
        private val dao: ConversationDao,
        private val dispatchers: DispatcherProvider,
        private val spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null
    ) : Tool {
        override val id = "get_conversation"
        override val title = "Reading conversation history"
        override val description =
            "Reads messages from a past conversation by conversationId without modifying history. " +
                "Supports offset/limit pagination, order ('newest' or 'oldest'), and maxSnippetChars."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "conversationId": { "type": "string", "description": "Target conversation ID from search_conversations" },
                "limit": { "type": "integer", "description": "Max messages to return (default 20, max 50)" },
                "offset": { "type": "integer", "description": "Message offset from start/end (default 0)" },
                "order": { "type": "string", "enum": ["oldest", "newest"], "description": "Sort order (default oldest)" },
                "includeTools": { "type": "boolean", "description": "Include TOOL role messages (default false)" },
                "maxSnippetChars": { "type": "integer", "description": "Max chars per message snippet (default 600, max 3000)" }
              },
              "required": ["conversationId"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val args = parseArgs(argumentsJson) ?: return@withContext ToolResult.Failure("Invalid JSON arguments.")
            val convId = str(args, "conversationId")
                ?: return@withContext ToolResult.Failure("Missing required 'conversationId'.")
            val limit = intArg(args, "limit")?.coerceIn(1, 50) ?: 20
            val offset = intArg(args, "offset")?.coerceAtLeast(0) ?: 0
            val order = str(args, "order")?.lowercase() ?: "oldest"
            val includeTools = boolArg(args, "includeTools") ?: false
            val maxSnippetChars = intArg(args, "maxSnippetChars")?.coerceIn(120, 3_000) ?: 600

            val conv = dao.getConversation(convId)
                ?: return@withContext ToolResult.Failure("Conversation '$convId' not found.")
            val rawAll = dao.getMessages(convId)
            val filtered = rawAll.filter { includeTools || !it.role.equals("TOOL", ignoreCase = true) }
            val ordered = if (order == "newest") filtered.asReversed() else filtered
            val slice = ordered.drop(offset).take(limit)
            val codec = MessageCodec(json)
            val domainById = rawAll.associate { it.id to it.toDomain(codec) }

            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            var clippedAny = false
            val fullText = buildString {
                val scopeLabel = if (includeTools) "messages" else "text messages"
                appendLine(
                    "Conversation: ${conv.title} (id=${conv.id}, showing ${slice.size} of ${filtered.size} $scopeLabel " +
                        "(${rawAll.size} total incl. tool messages) from offset $offset):"
                )
                slice.forEach { m ->
                    val rawClean = m.content.replace(Regex("\\s+"), " ").trim()
                    val body = when {
                        rawClean.isNotBlank() -> {
                            if (rawClean.length > maxSnippetChars) clippedAny = true
                            rawClean
                        }
                        m.role.equals("ASSISTANT", ignoreCase = true) -> {
                            val steps = domainById[m.id]?.metadata?.agentSteps.orEmpty()
                            val toolNames = steps
                                .mapNotNull { it.toolId?.takeIf(String::isNotBlank) }
                                .map { it.replace('.', '_') }
                                .distinct()
                            if (toolNames.isNotEmpty()) {
                                "→ Called: ${toolNames.joinToString(", ")}"
                            } else {
                                "→ [Tool turn without final prose]"
                            }
                        }
                        m.role.equals("TOOL", ignoreCase = true) -> {
                            val tName = domainById[m.id]?.metadata?.toolName ?: "tool"
                            "[$tName empty output]"
                        }
                        else -> "(empty)"
                    }
                    appendLine("\n[${m.id} | ${m.role} | ${fmt.format(Date(m.createdAtEpochMs))}]")
                    appendLine(body)
                }
            }.trim()

            if (!clippedAny && fullText.length <= 4_500) {
                return@withContext ToolResult.Success(fullText)
            }
            val clippedText = buildString {
                val scopeLabel = if (includeTools) "messages" else "text messages"
                appendLine(
                    "Conversation: ${conv.title} (id=${conv.id}, showing ${slice.size} of ${filtered.size} $scopeLabel " +
                        "(${rawAll.size} total incl. tool messages) from offset $offset):"
                )
                slice.forEach { m ->
                    val rawClean = m.content.replace(Regex("\\s+"), " ").trim()
                    val body = when {
                        rawClean.isNotBlank() -> if (rawClean.length > maxSnippetChars) rawClean.take(maxSnippetChars) + "…" else rawClean
                        m.role.equals("ASSISTANT", ignoreCase = true) -> {
                            val steps = domainById[m.id]?.metadata?.agentSteps.orEmpty()
                            val toolNames = steps
                                .mapNotNull { it.toolId?.takeIf(String::isNotBlank) }
                                .map { it.replace('.', '_') }
                                .distinct()
                            if (toolNames.isNotEmpty()) "→ Called: ${toolNames.joinToString(", ")}" else "→ [Tool turn without final prose]"
                        }
                        m.role.equals("TOOL", ignoreCase = true) -> {
                            val tName = domainById[m.id]?.metadata?.toolName ?: "tool"
                            "[$tName empty output]"
                        }
                        else -> "(empty)"
                    }
                    appendLine("\n[${m.id} | ${m.role} | ${fmt.format(Date(m.createdAtEpochMs))}]")
                    appendLine(body)
                }
            }.trim().take(4_500)
            val cacheUri = spilloverStore?.put(
                conversationId = convId,
                callId = "conv-$offset-$limit-${if (includeTools) "all" else "txt"}",
                toolName = id,
                rawOutput = fullText
            )
            val suffix = if (cacheUri != null) {
                "\n\n(truncated at ${clippedText.length}/${fullText.length} chars — full output cached at: $cacheUri; read with fs.readfile)"
            } else {
                "\n\n(truncated at ${clippedText.length}/${fullText.length} chars — pass higher maxSnippetChars up to 3000)"
            }
            ToolResult.Success(clippedText + suffix)
        }
    }

    class GetMessageContext(
        private val dao: ConversationDao,
        private val memoryManager: MemoryManager,
        private val dispatchers: DispatcherProvider,
        private val spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null
    ) : Tool {
        override val id = "get_message_context"
        override val title = "Context Reconstruction"
        override val description =
            "Retrieves the surrounding conversation window before/after a target messageId AND reconstructs " +
                "active vs superseded historical decisions around that context."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "messageId": { "type": "string", "description": "Target message ID from search_messages" },
                "windowBefore": { "type": "integer", "description": "Number of prior messages to include (default 4)" },
                "windowAfter": { "type": "integer", "description": "Number of following messages to include (default 4)" }
              },
              "required": ["messageId"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val args = parseArgs(argumentsJson) ?: return@withContext ToolResult.Failure("Invalid JSON arguments.")
            val msgId = str(args, "messageId")
                ?: return@withContext ToolResult.Failure("Missing required 'messageId'.")
            val before = intArg(args, "windowBefore")?.coerceIn(0, 15) ?: 4
            val after = intArg(args, "windowAfter")?.coerceIn(0, 15) ?: 4

            val target = dao.getMessage(msgId)
                ?: return@withContext ToolResult.Failure("Message '$msgId' not found.")
            val conv = dao.getConversation(target.conversationId)
            val threadEntities = dao.getMessages(target.conversationId)
            val idx = threadEntities.indexOfFirst { it.id == msgId }
            if (idx < 0) return@withContext ToolResult.Failure("Message '$msgId' missing from thread.")

            val start = (idx - before).coerceAtLeast(0)
            val end = (idx + after + 1).coerceAtMost(threadEntities.size)
            val window = threadEntities.subList(start, end)

            val codec = MessageCodec(json)
            val domainMsgs = threadEntities.map { it.toDomain(codec) }
            val memories = memoryManager.searchMemory(
                query = "",
                workspaceId = conv?.workspaceId,
                conversationId = target.conversationId,
                limit = 16
            ).map { it.entry }
            val decisions = ContextReconstructionEngine.reconstructDecisions(
                messages = domainMsgs,
                memories = memories,
                maxDecisions = 8
            )

            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            var clippedAny = false
            val fullOut = buildString {
                appendLine("Context around message $msgId in [${conv?.title ?: target.conversationId}] (${start + 1}..$end of ${threadEntities.size}):")
                window.forEach { m ->
                    val marker = if (m.id == msgId) " <-- TARGET" else ""
                    val raw = m.content.replace(Regex("\\s+"), " ").trim()
                    if (raw.length > 600) clippedAny = true
                    val body = if (raw.isNotBlank()) raw else if (m.role == "ASSISTANT") "→ [Tool-calling step]" else "(empty)"
                    appendLine("\n[${m.role} | ${fmt.format(Date(m.createdAtEpochMs))}$marker]")
                    appendLine(body)
                }
                if (decisions.isNotEmpty()) {
                    appendLine("\nRECONSTRUCTED DECISIONS IN THIS THREAD:")
                    decisions.forEach { dec ->
                        val tag = if (dec.status == ContextReconstructionEngine.DecisionStatus.OUTDATED) {
                            "[OUTDATED -> superseded by: ${dec.supersededBy?.take(80)}]"
                        } else {
                            "[ACTIVE]"
                        }
                        appendLine("- $tag (${dec.topic}): ${dec.statement}")
                    }
                }
            }.trim()

            if (!clippedAny && fullOut.length <= 4_500) {
                return@withContext ToolResult.Success(fullOut)
            }
            val clippedOut = buildString {
                appendLine("Context around message $msgId in [${conv?.title ?: target.conversationId}] (${start + 1}..$end of ${threadEntities.size}):")
                window.forEach { m ->
                    val marker = if (m.id == msgId) " <-- TARGET" else ""
                    val raw = m.content.replace(Regex("\\s+"), " ").trim()
                    val snippet = when {
                        raw.length > 600 -> raw.take(600) + "…"
                        raw.isNotBlank() -> raw
                        m.role == "ASSISTANT" -> "→ [Tool-calling step]"
                        else -> "(empty)"
                    }
                    appendLine("\n[${m.role} | ${fmt.format(Date(m.createdAtEpochMs))}$marker]")
                    appendLine(snippet)
                }
                if (decisions.isNotEmpty()) {
                    appendLine("\nRECONSTRUCTED DECISIONS IN THIS THREAD:")
                    decisions.forEach { dec ->
                        val tag = if (dec.status == ContextReconstructionEngine.DecisionStatus.OUTDATED) {
                            "[OUTDATED -> superseded by: ${dec.supersededBy?.take(80)}]"
                        } else {
                            "[ACTIVE]"
                        }
                        appendLine("- $tag (${dec.topic}): ${dec.statement}")
                    }
                }
            }.trim().take(4_500)
            val cacheUri = spilloverStore?.put(
                conversationId = target.conversationId,
                callId = "msgctx-$msgId",
                toolName = id,
                rawOutput = fullOut
            )
            val suffix = if (cacheUri != null) {
                "\n\n(truncated at ${clippedOut.length}/${fullOut.length} chars — full output cached at: $cacheUri; read with fs.readfile)"
            } else {
                "\n\n(truncated at ${clippedOut.length}/${fullOut.length} chars)"
            }
            ToolResult.Success(clippedOut + suffix)
        }
    }

    class SearchMemory(
        private val memoryManager: MemoryManager,
        private val workspaceScopeProvider: suspend () -> String?,
        private val conversationIdProvider: () -> String?,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "search_memory"
        override val title = "Searching long-term memory"
        override val description =
            "Searches curated long-term memory (user preferences, project notes, decisions, and prior superseded values) " +
                "using keyword, semantic, and temporal relevance."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "query": { "type": "string", "description": "Keywords or topic to search in long-term memory (empty returns latest entries)" },
                "limit": { "type": "integer", "description": "Max entries to return (default 10)" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val args = parseArgs(argumentsJson) ?: JsonObject(emptyMap())
            val query = str(args, "query").orEmpty()
            val limit = intArg(args, "limit")?.coerceIn(1, 25) ?: 10
            val hits = memoryManager.searchMemory(
                query = query,
                workspaceId = workspaceScopeProvider(),
                conversationId = conversationIdProvider(),
                limit = limit
            )
            if (hits.isEmpty()) {
                return@withContext ToolResult.Success(
                    if (query.isBlank()) "No memories stored yet."
                    else "No matching memories found for \"$query\"."
                )
            }
            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            val out = buildString {
                appendLine("Found ${hits.size} memory entry(ies):")
                hits.forEach { h ->
                    val statusTag = if (h.isSuperseded) "[OUTDATED/PRIOR]" else "[ACTIVE]"
                    appendLine("- $statusTag [${h.entry.type.name}] ${h.entry.key}: ${h.entry.value} (${fmt.format(Date(h.entry.updatedAtEpochMs))})")
                }
            }
            ToolResult.Success(out.trim())
        }
    }

    fun all(
        dao: ConversationDao,
        memoryManager: MemoryManager,
        workspaceScopeProvider: suspend () -> String?,
        conversationIdProvider: () -> String?,
        dispatchers: DispatcherProvider,
        spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null
    ): List<Tool> = listOf(
        SearchConversations(dao, dispatchers),
        SearchMessages(dao, dispatchers),
        GetConversation(dao, dispatchers, spilloverStore),
        GetMessageContext(dao, memoryManager, dispatchers, spilloverStore),
        SearchMemory(memoryManager, workspaceScopeProvider, conversationIdProvider, dispatchers)
    )
}
