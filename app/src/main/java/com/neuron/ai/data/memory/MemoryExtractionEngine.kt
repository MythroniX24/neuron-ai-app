package com.neuron.ai.data.memory

import com.neuron.ai.core.memory.MemoryEntry
import com.neuron.ai.core.memory.MemorySecretFilter
import com.neuron.ai.core.memory.MemoryType
import kotlinx.coroutines.flow.first

/**
 * Automatic non-blocking memory & decision extraction engine:
 * inspects completed conversation turns for durable preferences, project notes,
 * instructions, and decisions — archiving superseded decisions so active vs
 * outdated history stays distinguishable. Never stores secrets or runs if Memory is disabled.
 */
class MemoryExtractionEngine(
    private val memoryManager: MemoryManager
) {

    enum class ExtractionAction { CREATED, UPDATED, SUPERSEDED }

    data class ExtractionRecord(
        val action: ExtractionAction,
        val type: MemoryType,
        val key: String,
        val value: String,
        val previousValue: String? = null
    )

    data class ExtractionCandidate(
        val type: MemoryType,
        val key: String,
        val value: String
    )

    suspend fun extractAndPersist(
        userPrompt: String,
        assistantReply: String,
        conversationId: String,
        workspaceId: String?
    ): List<ExtractionRecord> {
        if (!memoryManager.enabled.first()) return emptyList()

        val candidates = extractCandidates(userPrompt, assistantReply, workspaceId)
        if (candidates.isEmpty()) return emptyList()

        val records = mutableListOf<ExtractionRecord>()
        for (cand in candidates) {
            if (MemorySecretFilter.containsSecret(cand.key) || MemorySecretFilter.containsSecret(cand.value)) {
                continue
            }
            val scopeId = when (cand.type) {
                MemoryType.PROJECT -> workspaceId ?: continue
                MemoryType.CONVERSATION -> conversationId
                else -> SCOPE_GLOBAL
            }
            val existing = memoryManager.recall(cand.type, scopeId, cand.key)
            if (existing != null && existing.value.equals(cand.value, ignoreCase = true)) {
                continue
            }

            if (existing != null && existing.value != cand.value) {
                // Archive superseded value so historical reconstruction can distinguish outdated vs active
                memoryManager.remember(
                    type = MemoryType.CONVERSATION,
                    scopeId = conversationId,
                    key = "previous_${cand.key}",
                    value = existing.value
                )
            }

            val saved = memoryManager.remember(cand.type, scopeId, cand.key, cand.value)
            if (saved != null) {
                records += ExtractionRecord(
                    action = if (existing != null) ExtractionAction.UPDATED else ExtractionAction.CREATED,
                    type = saved.type,
                    key = saved.key,
                    value = saved.value,
                    previousValue = existing?.value
                )
            }
        }
        return records
    }

    companion object {
        private val NAME_REGEX = Regex("(?i)\\b(?:my name is|i am called|call me)\\s+([A-Z][a-zA-Z]{1,24})\\b")
        private val PREFER_REGEX = Regex("(?i)\\b(?:i prefer|always use|never use|please always|remember that i)\\s+([^.\\n!?]{4,90})")
        private val SWITCH_REGEX = Regex("(?i)\\b(?:switch(?:ed)?(?: to)?|decided to use|use|choose|chosen)\\s+(pnpm|npm|yarn|bun|kotlin|jetpack compose|room|sqlite|python|typescript)\\b")
        private val LANG_REGEX = Regex("(?i)\\b(?:reply in|speak in|talk in|write in)\\s+(english|hindi|hinglish|spanish|french|german)\\b")

        /**
         * Pure extraction logic — fast deterministic pattern extraction without
         * extra LLM latency or network cost.
         */
        fun extractCandidates(
            userPrompt: String,
            assistantReply: String,
            workspaceId: String?
        ): List<ExtractionCandidate> {
            val out = LinkedHashMap<String, ExtractionCandidate>()
            val cleanPrompt = userPrompt.trim()
            if (cleanPrompt.isBlank()) return emptyList()

            NAME_REGEX.find(cleanPrompt)?.groupValues?.getOrNull(1)?.trim()?.let { name ->
                out["user_name"] = ExtractionCandidate(MemoryType.USER_PREFERENCE, "user_name", name)
            }

            LANG_REGEX.find(cleanPrompt)?.groupValues?.getOrNull(1)?.trim()?.lowercase()?.let { lang ->
                out["response_language"] = ExtractionCandidate(MemoryType.USER_PREFERENCE, "response_language", lang)
            }

            PREFER_REGEX.find(cleanPrompt)?.groupValues?.getOrNull(1)?.trim()?.let { pref ->
                val topicKey = "pref_" + pref.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24)
                if (topicKey.length > 6) {
                    out[topicKey] = ExtractionCandidate(MemoryType.USER_PREFERENCE, topicKey, pref)
                }
            }

            val combined = "$cleanPrompt\n$assistantReply"
            SWITCH_REGEX.findAll(cleanPrompt).forEach { m ->
                val tech = m.groupValues[1].trim()
                val lower = tech.lowercase()
                val key = when (lower) {
                    "pnpm", "npm", "yarn", "bun" -> "package_manager"
                    "room", "sqlite" -> "database_engine"
                    else -> "preferred_stack"
                }
                val type = if (workspaceId != null) MemoryType.PROJECT else MemoryType.USER_PREFERENCE
                out[key] = ExtractionCandidate(type, key, tech)
            }

            if (workspaceId != null) {
                val repoBuild = Regex("(?i)\\b(gradle\\s+[0-9.]+|minSdk\\s*=\\s*\\d+|targetSdk\\s*=\\s*\\d+)\\b")
                    .find(combined)?.value?.trim()
                if (repoBuild != null) {
                    out["project_build_spec"] = ExtractionCandidate(
                        MemoryType.PROJECT,
                        "project_build_spec",
                        repoBuild
                    )
                }
            }

            return out.values.toList()
        }
    }
}
