package com.neuron.ai.core.skills

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class SkillSource {
    USER_CREATED,
    AI_CREATED,
    GITHUB
}

@Serializable
data class SkillDefinition(
    val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val tags: List<String> = emptyList(),
    val enabled: Boolean = true,
    val source: SkillSource = SkillSource.USER_CREATED,
    val sourceRepo: String? = null,
    val sourcePath: String? = null,
    val sourceUrl: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

data class RemoteSkillSummary(
    val id: String,
    val name: String,
    val description: String,
    val repo: String,
    val path: String,
    val rawUrl: String,
    val htmlUrl: String,
    val stars: Int? = null,
    val author: String = repo.substringBefore('/'),
    val tags: List<String> = emptyList()
)

data class RecommendedSkill(
    val skill: SkillDefinition,
    val score: Float,
    val reason: String
)

interface SkillStore {
    val skills: StateFlow<List<SkillDefinition>>

    fun findSkill(idOrName: String): SkillDefinition?

    suspend fun saveSkill(skill: SkillDefinition): SkillDefinition

    suspend fun updateSkill(
        idOrName: String,
        name: String? = null,
        description: String? = null,
        instructions: String? = null,
        tags: List<String>? = null,
        enabled: Boolean? = null
    ): SkillDefinition?

    suspend fun setSkillEnabled(idOrName: String, enabled: Boolean)

    suspend fun deleteSkill(id: String)

    suspend fun importFromMarkdown(
        markdown: String,
        fallbackId: String,
        source: SkillSource = SkillSource.GITHUB,
        sourceRepo: String? = null,
        sourcePath: String? = null,
        sourceUrl: String? = null
    ): SkillDefinition
}

/** Pure YAML-frontmatter + Markdown codec for SKILL.md files. */
object SkillMarkdownCodec {

    fun slugify(input: String): String = input.trim()
        .lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .ifBlank { "custom-skill-${System.currentTimeMillis() % 100_000}" }

    fun parse(
        markdown: String,
        fallbackId: String = "skill",
        source: SkillSource = SkillSource.USER_CREATED,
        sourceRepo: String? = null,
        sourcePath: String? = null,
        sourceUrl: String? = null,
        enabled: Boolean = true,
        createdAtEpochMs: Long = System.currentTimeMillis(),
        updatedAtEpochMs: Long = System.currentTimeMillis()
    ): SkillDefinition {
        val trimmed = markdown.trim()
        var parsedName: String? = null
        var parsedDesc: String? = null
        val parsedTags = mutableListOf<String>()
        var body = trimmed

        if (trimmed.startsWith("---")) {
            val lines = trimmed.lines()
            val closeIdx = lines.drop(1).indexOfFirst { it.trim() == "---" }
            if (closeIdx >= 0) {
                val yamlLines = lines.subList(1, closeIdx + 1)
                body = lines.drop(closeIdx + 2).joinToString("\n").trim()

                var currentListKey: String? = null
                var currentBlockKey: String? = null
                val blockBuffer = StringBuilder()

                fun flushBlock() {
                    if (currentBlockKey == "description" && blockBuffer.isNotBlank()) {
                        parsedDesc = blockBuffer.toString().trim()
                    }
                    blockBuffer.clear()
                    currentBlockKey = null
                }

                for (rawLine in yamlLines) {
                    val line = rawLine.trimEnd()
                    if (currentBlockKey != null) {
                        if (line.startsWith(" ") || line.startsWith("\t") || line.isBlank()) {
                            if (blockBuffer.isNotEmpty()) blockBuffer.append(' ')
                            blockBuffer.append(line.trim())
                            continue
                        } else {
                            flushBlock()
                        }
                    }

                    val trimmedLine = line.trim()
                    if (trimmedLine.startsWith("- ") && (currentListKey == "tags" || currentListKey == "keywords")) {
                        val tag = trimmedLine.removePrefix("- ").trim().trim('"', '\'')
                        if (tag.isNotBlank()) parsedTags += tag
                        continue
                    }

                    val colonIdx = trimmedLine.indexOf(':')
                    if (colonIdx > 0) {
                        currentListKey = null
                        val key = trimmedLine.substring(0, colonIdx).trim().lowercase()
                        val rawVal = trimmedLine.substring(colonIdx + 1).trim()
                        val cleanVal = rawVal.trim('"', '\'')

                        when (key) {
                            "name", "title" -> if (cleanVal.isNotBlank()) parsedName = cleanVal
                            "description", "summary" -> {
                                if (rawVal == "|" || rawVal == ">" || rawVal == "|-" || rawVal == ">-") {
                                    currentBlockKey = "description"
                                } else if (cleanVal.isNotBlank()) {
                                    parsedDesc = cleanVal
                                }
                            }
                            "tags", "keywords" -> {
                                if (rawVal.isBlank()) {
                                    currentListKey = key
                                } else {
                                    rawVal.removeSurrounding("[", "]")
                                        .split(',')
                                        .map { it.trim().trim('"', '\'') }
                                        .filter { it.isNotBlank() }
                                        .forEach { parsedTags += it }
                                }
                            }
                        }
                    }
                }
                flushBlock()
            }
        }

        // Fallbacks when frontmatter is sparse or missing
        val heading = body.lineSequence()
            .firstOrNull { it.trimStart().startsWith("# ") }
            ?.trimStart()?.removePrefix("# ")?.trim()
        val name = (parsedName ?: heading ?: fallbackId.replace('-', ' ').replaceFirstChar { it.uppercaseChar() })
            .trim()
        val id = slugify(parsedName ?: fallbackId)

        val description = (parsedDesc ?: body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("```") }
            ?: "Custom skill instructions")
            .take(240)

        return SkillDefinition(
            id = id,
            name = name,
            description = description,
            instructions = body.ifBlank { trimmed },
            tags = parsedTags.distinct().take(12),
            enabled = enabled,
            source = source,
            sourceRepo = sourceRepo,
            sourcePath = sourcePath,
            sourceUrl = sourceUrl,
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs
        )
    }

    fun encode(skill: SkillDefinition): String = buildString {
        appendLine("---")
        appendLine("name: ${yamlQuote(skill.name)}")
        appendLine("description: ${yamlQuote(skill.description)}")
        if (skill.tags.isNotEmpty()) {
            appendLine("tags: [${skill.tags.joinToString(", ") { yamlQuote(it) }}]")
        }
        appendLine("---")
        appendLine()
        append(skill.instructions.trim())
        appendLine()
    }

    private fun yamlQuote(value: String): String {
        val clean = value.replace("\n", " ").replace("\"", "\\\"").trim()
        return "\"$clean\""
    }
}

/** Pure skill relevance ranker and prompt formatter. */
object SkillRecommender {

    private val STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "for",
        "from", "help", "how", "i", "in", "is", "it", "me", "my", "of", "on",
        "or", "please", "the", "this", "to", "use", "using", "with", "you", "your",
        "hai", "ko", "ke", "ka", "ki", "me", "se", "aur", "karo", "kar", "banao", "ye", "wo"
    )

    fun tokenize(text: String): Set<String> = text.lowercase()
        .split(Regex("[^a-z0-9_+.-]+"))
        .map { it.trim('.', '-', '_') }
        .filter { it.length >= 2 && it !in STOP_WORDS }
        .toSet()

    fun recommend(
        query: String,
        recentUserTurns: List<String>,
        skills: List<SkillDefinition>,
        maxResults: Int = 3
    ): List<RecommendedSkill> {
        val enabled = skills.filter { it.enabled }
        if (enabled.isEmpty() || query.isBlank()) return emptyList()

        val combinedText = (listOf(query) + recentUserTurns.takeLast(2)).joinToString(" ")
        val lowerCombined = combinedText.lowercase()
        val queryTokens = tokenize(combinedText)

        return enabled.mapNotNull { skill ->
            var score = 0f
            val hits = linkedSetOf<String>()

            val lowerName = skill.name.lowercase()
            val lowerId = skill.id.lowercase()
            if (lowerCombined.contains(lowerName) || lowerCombined.contains(lowerId)) {
                score += 6.0f
                hits += skill.name
            }

            val nameTokens = tokenize(skill.name + " " + skill.id)
            val tagTokens = tokenize(skill.tags.joinToString(" "))
            val descTokens = tokenize(skill.description)
            val bodyTokens = tokenize(skill.instructions.take(1_500))

            queryTokens.forEach { tok ->
                if (tok in nameTokens) {
                    score += 2.6f
                    hits += tok
                }
                if (tok in tagTokens) {
                    score += 2.2f
                    hits += tok
                }
                if (tok in descTokens) {
                    score += 1.2f
                    hits += tok
                }
                if (tok in bodyTokens) {
                    score += 0.45f
                }
            }

            if (score >= 1.5f) {
                val reason = if (hits.isNotEmpty()) {
                    "matched: ${hits.take(4).joinToString(", ")}"
                } else {
                    "context match"
                }
                RecommendedSkill(skill = skill, score = score, reason = reason)
            } else {
                null
            }
        }
            .sortedByDescending { it.score }
            .take(maxResults)
    }

    fun formatPromptSection(
        recommendations: List<RecommendedSkill>,
        allEnabledSkills: List<SkillDefinition>,
        autoRecommendEnabled: Boolean = true
    ): String? {
        if (allEnabledSkills.isEmpty() && !autoRecommendEnabled) return null
        return buildString {
            appendLine("SKILLS SYSTEM (USER PERSONAL INTELLIGENCE):")
            appendLine("You have skill tools: `skill.list`, `skill.use`, `skill.create`, and `skill.edit`.")
            appendLine("- Before executing a specialized task covered by an installed skill, call `skill.use` with its id/name so the user sees `Using skill` in chat and you follow its exact workflow.")
            appendLine("- You may create new skills (`skill.create`) or refine/update existing skills (`skill.edit`) whenever the user asks or wants personalized behavior persisted as a skill.")

            if (autoRecommendEnabled && recommendations.isNotEmpty()) {
                appendLine()
                appendLine("AUTO-RECOMMENDED SKILLS FOR THIS REQUEST (prefer calling `skill.use` now):")
                recommendations.forEach { rec ->
                    appendLine("- `${rec.skill.id}` (${rec.skill.name}) [${rec.reason}]: ${rec.skill.description}")
                }
            }

            if (allEnabledSkills.isNotEmpty()) {
                appendLine()
                appendLine("ENABLED SKILLS CATALOG (${allEnabledSkills.size}):")
                allEnabledSkills.take(30).forEach { s ->
                    val tagSuffix = if (s.tags.isNotEmpty()) " [tags: ${s.tags.take(4).joinToString(", ")}]" else ""
                    appendLine("- `${s.id}` (${s.name}): ${s.description}$tagSuffix")
                }
            }
        }.trim()
    }
}
