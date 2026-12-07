package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.study.FlashcardParser
import com.neuron.ai.data.study.FlashcardRepository
import kotlinx.coroutines.flow.first

/**
 * Interactive Flashcards & Spaced-Repetition Study tools (#16):
 * allows the AI to generate, save, and query SM-2 flashcard decks directly.
 */
object StudyTools {

    fun all(
        repo: FlashcardRepository,
        activeConversationProvider: () -> String? = { null }
    ): List<Tool> = listOf(
        CreateDeck(repo, activeConversationProvider),
        ListDecks(repo),
        DueCards(repo)
    )

    class CreateDeck(
        private val repo: FlashcardRepository,
        private val activeConversationProvider: () -> String?
    ) : Tool {
        override val id = FlashcardParser.TOOL_ID
        override val title = "Creating flashcards"
        override val description =
            "Creates and saves an interactive SM-2 spaced-repetition flashcard deck directly in chat and Study Decks " +
                "(great for study notes, exam prep, language learning, or summarizing a video/article)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "title": { "type": "string", "description": "Deck title (e.g. Organic Chemistry Mechanisms)" },
                "topic": { "type": "string", "description": "Subject or course category" },
                "cards": {
                  "type": "array",
                  "minItems": 1,
                  "maxItems": 40,
                  "items": {
                    "type": "object",
                    "properties": {
                      "front": { "type": "string", "description": "Question, concept, or prompt side" },
                      "back": { "type": "string", "description": "Clear answer or explanation side" },
                      "hint": { "type": "string", "description": "Optional short hint" },
                      "tags": { "type": "array", "items": { "type": "string" } }
                    },
                    "required": ["front", "back"]
                  }
                }
              },
              "required": ["title", "cards"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val payload = FlashcardParser.parse(argumentsJson)
                ?: return ToolResult.Failure("Invalid flashcard deck payload. Provide 'title' and 'cards' array with 'front' and 'back'.")
            val saved = repo.saveDeck(payload, activeConversationProvider())
            return ToolResult.Success(
                "Saved flashcard deck '${saved.title}' (${saved.cardCount} cards, id=${saved.id}). " +
                    "The interactive flip card deck is now displayed to the user."
            )
        }
    }

    class ListDecks(private val repo: FlashcardRepository) : Tool {
        override val id = "study.list_decks"
        override val title = "Listing study decks"
        override val description = "Lists all saved flashcard decks with total cards and due-for-review counts."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val decks = repo.decks.first()
            if (decks.isEmpty()) return ToolResult.Success("No flashcard decks saved yet.")
            val summary = decks.joinToString("\n") { d ->
                "- ${d.title} [${d.topic.ifBlank { "General" }}]: ${d.cardCount} cards (${d.dueCount} due) · id=${d.id}"
            }
            return ToolResult.Success("Saved Flashcard Decks:\n$summary")
        }
    }

    class DueCards(private val repo: FlashcardRepository) : Tool {
        override val id = "study.due_cards"
        override val title = "Checking due flashcards"
        override val description = "Fetches flashcards currently due for spaced-repetition review so the AI can quiz the user."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val due = repo.getDueCards(15)
            if (due.isEmpty()) return ToolResult.Success("All caught up! Zero flashcards due for review right now.")
            val lines = due.mapIndexed { idx, c ->
                "${idx + 1}. Q: ${c.front}\n   A: ${c.back}" + if (!c.hint.isNullOrBlank()) " (Hint: ${c.hint})" else ""
            }
            return ToolResult.Success("Due Flashcards (${due.size}):\n${lines.joinToString("\n")}")
        }
    }
}
