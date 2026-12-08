package com.neuron.ai.core.study

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.max

/**
 * Interactive Quiz & Mock Test Arena domain models (#14).
 */
@Serializable
data class QuizQuestion(
    val id: String,
    val prompt: String,
    val options: List<String>,
    val correctIndex: Int,
    val explanation: String = "",
    val topicTag: String? = null
)

@Serializable
data class QuizSpec(
    val id: String = "",
    val title: String,
    val topic: String = "General",
    val timeLimitMinutes: Int = 5,
    val negativeMarking: Double = 0.0,
    val questions: List<QuizQuestion>
) {
    fun scoreAttempt(selectedIndices: Map<Int, Int>, applyNegativeMarking: Boolean): QuizScoreSummary {
        var correct = 0
        var wrong = 0
        var skipped = 0
        for (idx in questions.indices) {
            val pick = selectedIndices[idx]
            if (pick == null) {
                skipped++
            } else if (pick == questions[idx].correctIndex) {
                correct++
            } else {
                wrong++
            }
        }
        val penalty = if (applyNegativeMarking && negativeMarking > 0.0) wrong * negativeMarking else 0.0
        val rawScore = max(0.0, correct.toDouble() - penalty)
        val total = questions.size.coerceAtLeast(1)
        val percentage = ((rawScore / total) * 100.0).coerceIn(0.0, 100.0)
        return QuizScoreSummary(
            correctCount = correct,
            wrongCount = wrong,
            skippedCount = skipped,
            totalQuestions = questions.size,
            scorePoints = rawScore,
            percentage = percentage
        )
    }
}

data class QuizScoreSummary(
    val correctCount: Int,
    val wrongCount: Int,
    val skippedCount: Int,
    val totalQuestions: Int,
    val scorePoints: Double,
    val percentage: Double
)

data class SavedQuizSession(
    val id: String,
    val spec: QuizSpec,
    val bestScorePercent: Double?,
    val attemptsCount: Int,
    val lastAttemptAtEpochMs: Long?,
    val createdAtEpochMs: Long
)

object QuizParser {
    const val TOOL_ID = "quiz.create"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encodeSpec(spec: QuizSpec): String = json.encodeToString(spec)

    fun decodeSpec(raw: String): QuizSpec? =
        runCatching { json.decodeFromString<QuizSpec>(raw) }.getOrNull() ?: parse(raw)

    fun parse(raw: String): QuizSpec? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val elem: JsonElement = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
            ?: extractJsonSlice(trimmed)?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
            ?: return null

        val rootObj = elem as? JsonObject ?: return null
        val qArr = (rootObj["questions"] ?: rootObj["quiz"] ?: rootObj["items"]) as? JsonArray
            ?: return null
        if (qArr.isEmpty()) return null

        val parsedQuestions = qArr.mapIndexedNotNull { idx, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            val prompt = obj.str("prompt") ?: obj.str("question") ?: obj.str("q") ?: return@mapIndexedNotNull null
            val rawOpts = (obj["options"] ?: obj["choices"]) as? JsonArray ?: return@mapIndexedNotNull null
            val options = rawOpts.mapNotNull { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                .filter { it.isNotBlank() }
            if (options.size < 2) return@mapIndexedNotNull null

            val explicitIdx = (obj["correctIndex"] ?: obj["answerIndex"])?.let {
                runCatching { it.jsonPrimitive.intOrNull }.getOrNull()
            }
            val answerStr = obj.str("correctAnswer") ?: obj.str("answer") ?: obj.str("correct")
            val resolvedIndex = when {
                explicitIdx != null && explicitIdx in options.indices -> explicitIdx
                !answerStr.isNullOrBlank() -> resolveAnswerIndex(answerStr, options)
                else -> 0
            }
            QuizQuestion(
                id = obj.str("id") ?: "q_$idx",
                prompt = prompt,
                options = options,
                correctIndex = resolvedIndex,
                explanation = obj.str("explanation") ?: obj.str("rationale") ?: "",
                topicTag = obj.str("topicTag") ?: obj.str("tag")
            )
        }
        if (parsedQuestions.isEmpty()) return null

        val title = rootObj.str("title") ?: "Interactive Quiz"
        val topic = rootObj.str("topic") ?: rootObj.str("subject") ?: "General"
        val timeMin = (rootObj["timeLimitMinutes"] ?: rootObj["durationMinutes"] ?: rootObj["minutes"])
            ?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
            ?.coerceIn(1, 180)
            ?: parsedQuestions.size.coerceIn(2, 60)
        val negMarking = (rootObj["negativeMarking"] ?: rootObj["penalty"])
            ?.let {
                val prim = it.jsonPrimitive
                when {
                    prim.doubleOrNull != null -> prim.doubleOrNull
                    prim.booleanOrNull == true -> 0.25
                    else -> 0.0
                }
            }
            ?.coerceIn(0.0, 2.0)
            ?: 0.0

        return QuizSpec(
            id = rootObj.str("id").orEmpty(),
            title = title,
            topic = topic,
            timeLimitMinutes = timeMin,
            negativeMarking = negMarking,
            questions = parsedQuestions
        )
    }

    private fun resolveAnswerIndex(answer: String, options: List<String>): Int {
        val exact = options.indexOfFirst { it.equals(answer.trim(), ignoreCase = true) }
        if (exact >= 0) return exact
        val letter = answer.trim().uppercase()
        if (letter.length == 1 && letter[0] in 'A'..'H') {
            val idx = letter[0] - 'A'
            if (idx in options.indices) return idx
        }
        val num = answer.trim().toIntOrNull()
        if (num != null && num in 1..options.size) return num - 1
        return 0
    }

    private fun extractJsonSlice(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else null
    }

    private fun JsonObject.str(key: String): String? =
        this[key]?.takeIf { it !is JsonObject && it !is JsonArray }
            ?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            ?.takeIf { it.isNotBlank() && it != "null" }
}
