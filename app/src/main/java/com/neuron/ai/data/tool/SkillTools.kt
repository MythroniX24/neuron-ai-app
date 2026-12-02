package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.skills.SkillDefinition
import com.neuron.ai.core.skills.SkillMarkdownCodec
import com.neuron.ai.core.skills.SkillSource
import com.neuron.ai.core.skills.SkillStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * AI tools for discovering, loading ("Using skill"), creating, and editing
 * user skills (`SKILL.md` personal intelligence modules).
 */
object SkillTools {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parseObj(args: String) = runCatching {
        json.parseToJsonElement(args).jsonObject
    }.getOrNull()

    private fun str(obj: kotlinx.serialization.json.JsonObject?, vararg keys: String): String? {
        if (obj == null) return null
        for (k in keys) {
            val v = (obj[k] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun tags(obj: kotlinx.serialization.json.JsonObject?): List<String>? {
        val el = obj?.get("tags") ?: return null
        return when (el) {
            is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotBlank() }
            is JsonPrimitive -> el.contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() }
            else -> null
        }
    }

    class UseSkill(private val store: SkillStore) : Tool {
        override val id = "skill.use"
        override val title = "Using skill"
        override val description =
            "Loads and activates an installed personal skill by id or name so you can follow its exact workflow and instructions."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"skill":{"type":"string","description":"Skill id or exact name"}},"required":["skill"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson)
            val query = str(obj, "skill", "name", "id")
                ?: return ToolResult.Failure("Missing required argument: skill")
            val match = store.findSkill(query)
                ?: return ToolResult.Failure("Skill '$query' is not installed. Call skill.list to inspect installed skills.")
            if (!match.enabled) {
                return ToolResult.Failure("Skill '${match.name}' is currently disabled by the user in Personal Intelligence.")
            }
            return ToolResult.Success(
                buildString {
                    appendLine("Active Skill: ${match.name} (id: ${match.id})")
                    appendLine("Description: ${match.description}")
                    if (match.tags.isNotEmpty()) {
                        appendLine("Tags: ${match.tags.joinToString(", ")}")
                    }
                    appendLine()
                    appendLine("INSTRUCTIONS:")
                    append(match.instructions)
                }
            )
        }
    }

    class ListSkills(private val store: SkillStore) : Tool {
        override val id = "skill.list"
        override val title = "Checking skills"
        override val description =
            "Lists installed user skills (id, name, description, enabled state, tags)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"includeDisabled":{"type":"boolean"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson)
            val includeDisabled = (obj?.get("includeDisabled") as? JsonPrimitive)?.booleanOrNull ?: true
            val all = store.skills.value.filter { includeDisabled || it.enabled }
            if (all.isEmpty()) {
                return ToolResult.Success("No skills are currently installed.")
            }
            return ToolResult.Success(
                all.joinToString("\n\n") { skill ->
                    val status = if (skill.enabled) "enabled" else "disabled"
                    val tagLine = if (skill.tags.isNotEmpty()) " | tags: ${skill.tags.joinToString(", ")}" else ""
                    "• ${skill.name} (id: ${skill.id}) [$status]$tagLine\n  ${skill.description}"
                }
            )
        }
    }

    class CreateSkill(private val store: SkillStore) : Tool {
        override val id = "skill.create"
        override val title = "Creating skill"
        override val description =
            "Creates and saves a new personal AI skill with name, description, tags, and detailed Markdown instructions."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"name":{"type":"string"},"description":{"type":"string"},"instructions":{"type":"string"},"tags":{"type":"array","items":{"type":"string"}}},"required":["name","description","instructions"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson)
            val name = str(obj, "name", "skill")
                ?: return ToolResult.Failure("Missing required argument: name")
            val description = str(obj, "description")
                ?: return ToolResult.Failure("Missing required argument: description")
            val instructions = str(obj, "instructions")
                ?: return ToolResult.Failure("Missing required argument: instructions")
            val tagList = tags(obj) ?: emptyList()

            val id = SkillMarkdownCodec.slugify(name)
            val saved = store.saveSkill(
                SkillDefinition(
                    id = id,
                    name = name,
                    description = description,
                    instructions = instructions,
                    tags = tagList,
                    enabled = true,
                    source = SkillSource.AI_CREATED
                )
            )
            return ToolResult.Success(
                "Skill saved and enabled: ${saved.name} (id: ${saved.id})\nDescription: ${saved.description}"
            )
        }
    }

    class EditSkill(private val store: SkillStore) : Tool {
        override val id = "skill.edit"
        override val title = "Updating skill"
        override val description =
            "Edits an existing installed skill's name, description, instructions, tags, or enabled flag as per user needs."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"skill":{"type":"string","description":"Existing skill id or name"},"name":{"type":"string"},"description":{"type":"string"},"instructions":{"type":"string"},"tags":{"type":"array","items":{"type":"string"}},"enabled":{"type":"boolean"}},"required":["skill"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson)
            val target = str(obj, "skill", "id", "name")
                ?: return ToolResult.Failure("Missing required argument: skill")
            val existing = store.findSkill(target)
                ?: return ToolResult.Failure("Skill '$target' not found.")
            val newName = str(obj, "name")
            val newDesc = str(obj, "description")
            val newInstr = str(obj, "instructions")
            val newTags = tags(obj)
            val newEnabled = (obj?.get("enabled") as? JsonPrimitive)?.booleanOrNull

            val updated = store.updateSkill(
                idOrName = existing.id,
                name = newName,
                description = newDesc,
                instructions = newInstr,
                tags = newTags,
                enabled = newEnabled
            ) ?: return ToolResult.Failure("Could not update skill '${existing.id}'.")

            return ToolResult.Success(
                "Updated skill: ${updated.name} (id: ${updated.id}, enabled=${updated.enabled})\nDescription: ${updated.description}"
            )
        }
    }

    fun all(store: SkillStore): List<Tool> = listOf(
        UseSkill(store),
        ListSkills(store),
        CreateSkill(store),
        EditSkill(store)
    )
}
