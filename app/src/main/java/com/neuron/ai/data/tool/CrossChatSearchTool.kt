package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.db.ConversationDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.text.DateFormat
import java.util.Date

/**
 * Cross-Chat Memory & Search tool (#17): searches across ALL saved conversations
 * and messages in Room so the user can ask "check my earlier chats about Docker / Python"
 * or reference past threads seamlessly.
 */
class CrossChatSearchTool(
    private val dao: ConversationDao,
    private val dispatchers: DispatcherProvider
) : Tool {

    override val id = "chat.search"
    override val title = "Searching past chats"
    override val description =
        "Searches across ALL past Neuron conversations and messages by keywords or conversation title, " +
            "returning matching excerpts, conversation titles, IDs, and timestamps."
    override val requiredCapabilities = emptySet<Capability>()
    override val riskLevel = RiskLevel.SAFE
    override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "query": { "type": "string", "description": "Keywords, error text, topic, or past chat title" },
            "maxResults": { "type": "integer", "description": "Max matching messages/threads to return (default 8)" }
          },
          "required": ["query"]
        }
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return@withContext ToolResult.Failure("Invalid arguments: provide 'query'.")
        val query = (obj["query"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            ?: return@withContext ToolResult.Failure("Missing required argument: query")
        val maxResults = (obj["maxResults"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
            ?.coerceIn(1, 20) ?: 8

        val terms = query.lowercase().split(Regex("""\s+""")).filter { it.length >= 2 }.ifEmpty { listOf(query.lowercase()) }
        val convMap = dao.observeConversations().first().associateBy { it.id }
        val recentMsgs = dao.recentSearchableMessages(600)

        data class ScoredMatch(
            val conversationTitle: String,
            val conversationId: String,
            val role: String,
            val snippet: String,
            val timestampMs: Long,
            val score: Int
        )

        val scored = recentMsgs.mapNotNull { msg ->
            val lowerText = msg.content.lowercase()
            val convTitle = convMap[msg.conversationId]?.title ?: "Untitled Chat"
            val lowerTitle = convTitle.lowercase()
            var score = 0
            if (lowerText.contains(query.lowercase())) score += 8
            if (lowerTitle.contains(query.lowercase())) score += 6
            for (t in terms) {
                if (lowerText.contains(t)) score += 3
                if (lowerTitle.contains(t)) score += 2
            }
            if (score == 0) return@mapNotNull null
            ScoredMatch(
                conversationTitle = convTitle,
                conversationId = msg.conversationId,
                role = msg.role,
                snippet = extractBestSnippet(msg.content, terms),
                timestampMs = msg.createdAtEpochMs,
                score = score
            )
        }.sortedWith(compareByDescending<ScoredMatch> { it.score }.thenByDescending { it.timestampMs })
            .take(maxResults)

        if (scored.isEmpty()) {
            return@withContext ToolResult.Success("No matching past conversations found for \"$query\".")
        }

        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val out = buildString {
            appendLine("Found ${scored.size} match(es) across past chats:")
            scored.forEachIndexed { idx, hit ->
                appendLine("\n${idx + 1}. [${hit.conversationTitle}] (${hit.role}, ${fmt.format(Date(hit.timestampMs))}, id=${hit.conversationId})")
                appendLine("   ${hit.snippet}")
            }
        }
        ToolResult.Success(out.trim())
    }

    private fun extractBestSnippet(content: String, terms: List<String>): String {
        val compact = content.replace(Regex("\\s+"), " ").trim()
        if (compact.length <= 280) return compact
        val firstHit = terms.mapNotNull { t ->
            compact.indexOf(t, ignoreCase = true).takeIf { it >= 0 }
        }.minOrNull() ?: 0
        val start = (firstHit - 80).coerceAtLeast(0)
        val end = (start + 280).coerceAtMost(compact.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < compact.length) "…" else ""
        return prefix + compact.substring(start, end) + suffix
    }
}
