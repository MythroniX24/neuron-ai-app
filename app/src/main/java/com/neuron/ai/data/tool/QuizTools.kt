package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.study.QuizParser
import com.neuron.ai.data.study.QuizRepository
import kotlinx.coroutines.flow.first
import java.util.Locale

/**
 * Interactive Quiz & Mock Test Arena tools (#14).
 */
object QuizTools {

    fun all(repo: QuizRepository): List<Tool> = listOf(
        CreateQuiz(repo),
        QuizHistory(repo)
    )

    class CreateQuiz(private val repo: QuizRepository) : Tool {
        override val id = QuizParser.TOOL_ID
        override val title = "Creating interactive quiz"
        override val description =
            "Saves an interactive timed MCQ quiz / mock exam into Quiz Arena (with optional timer & negative marking). " +
                "To also render the live interactive quiz card inline inside the chat reply, include a fenced ```quiz JSON block."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "title": { "type": "string", "description": "Quiz title" },
                "topic": { "type": "string", "description": "Subject or exam category" },
                "timeLimitMinutes": { "type": "integer", "description": "Duration in minutes (1-180)" },
                "negativeMarking": { "type": "number", "description": "Penalty per wrong answer (e.g. 0.25 or 0)" },
                "questions": {
                  "type": "array",
                  "minItems": 1,
                  "maxItems": 50,
                  "items": {
                    "type": "object",
                    "properties": {
                      "prompt": { "type": "string" },
                      "options": { "type": "array", "items": { "type": "string" }, "minItems": 2, "maxItems": 6 },
                      "correctIndex": { "type": "integer", "description": "0-based index of the correct option" },
                      "explanation": { "type": "string" }
                    },
                    "required": ["prompt", "options", "correctIndex"]
                  }
                }
              },
              "required": ["title", "questions"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val spec = QuizParser.parse(argumentsJson)
                ?: return ToolResult.Failure("Invalid quiz payload. Provide 'title' and 'questions' with 'prompt', 'options' (>=2), and 'correctIndex'.")
            val saved = repo.saveQuiz(spec)
            return ToolResult.Success(
                "Saved quiz '${saved.spec.title}' (${saved.spec.questions.size} questions, ${saved.spec.timeLimitMinutes} min, id=${saved.id}) to Quiz Arena. " +
                    "Embed a ```quiz JSON block with the questions in your response so the user can take it right in chat!"
            )
        }
    }

    class QuizHistory(private val repo: QuizRepository) : Tool {
        override val id = "quiz.history"
        override val title = "Checking quiz history"
        override val description = "Lists saved quizzes and best/attempt scores from Quiz Arena."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val items = repo.sessions.first()
            if (items.isEmpty()) return ToolResult.Success("No saved quizzes yet.")
            val lines = items.joinToString("\n") { s ->
                val best = s.bestScorePercent?.let { String.format(Locale.US, "%.0f%%", it) } ?: "unattempted"
                "- [${s.id}] ${s.spec.title} (${s.spec.topic}) · ${s.spec.questions.size}Q · best=$best · attempts=${s.attemptsCount}"
            }
            return ToolResult.Success("Saved quizzes (${items.size}):\n$lines")
        }
    }
}
