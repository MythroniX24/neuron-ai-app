package com.neuron.ai.core.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillModelsTest {

    @Test
    fun `parses and encodes SKILL md frontmatter roundtrip`() {
        val raw = """
            ---
            name: "Android Compose Expert"
            description: "Build accessible Material 3 Compose screens"
            tags: ["android", "compose", "kotlin"]
            ---

            # Instructions
            Always use MaterialTheme tokens and responsive layouts.
        """.trimIndent()

        val parsed = SkillMarkdownCodec.parse(raw)
        assertEquals("android-compose-expert", parsed.id)
        assertEquals("Android Compose Expert", parsed.name)
        assertEquals("Build accessible Material 3 Compose screens", parsed.description)
        assertEquals(listOf("android", "compose", "kotlin"), parsed.tags)
        assertTrue(parsed.instructions.contains("MaterialTheme tokens"))

        val reEncoded = SkillMarkdownCodec.encode(parsed)
        val reparsed = SkillMarkdownCodec.parse(reEncoded)
        assertEquals(parsed.name, reparsed.name)
        assertEquals(parsed.description, reparsed.description)
        assertEquals(parsed.tags, reparsed.tags)
    }

    @Test
    fun `recommender scores matching enabled skills and skips disabled ones`() {
        val composeSkill = SkillDefinition(
            id = "compose-ui",
            name = "Compose UI Architect",
            description = "Design Jetpack Compose Material 3 screens",
            instructions = "Use Modifier order carefully and rememberSaveable.",
            tags = listOf("kotlin", "compose", "android"),
            enabled = true
        )
        val sqlSkill = SkillDefinition(
            id = "sql-tuner",
            name = "SQL Query Tuner",
            description = "Optimize PostgreSQL queries and indexes",
            instructions = "Inspect EXPLAIN ANALYZE plans.",
            tags = listOf("postgres", "sql", "database"),
            enabled = true
        )
        val disabledCompose = composeSkill.copy(id = "old-compose", enabled = false)

        val recs = SkillRecommender.recommend(
            query = "Help me refactor my Android Compose screen",
            recentUserTurns = emptyList(),
            skills = listOf(sqlSkill, disabledCompose, composeSkill)
        )

        assertEquals(1, recs.size)
        assertEquals("compose-ui", recs.first().skill.id)
        assertTrue(recs.first().score >= 1.5f)
        assertFalse(recs.any { it.skill.id == "old-compose" })

        val promptBlock = SkillRecommender.formatPromptSection(
            recommendations = recs,
            allEnabledSkills = listOf(composeSkill, sqlSkill),
            autoRecommendEnabled = true
        )
        assertNotNull(promptBlock)
        assertTrue(promptBlock!!.contains("skill.use"))
        assertTrue(promptBlock.contains("Compose UI Architect"))
    }
}
