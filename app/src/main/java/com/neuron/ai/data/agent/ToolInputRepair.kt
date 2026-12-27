package com.neuron.ai.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Schema-guided tool-argument repair pipeline (inspired by OpenCode's
 * `ToolInputRepairPlugin`).
 *
 * Repairs harmless LLM formatting mistakes BEFORE rejecting a call:
 * - Strips markdown ```json fences around arguments
 * - Maps common parameter aliases (`filePath`/`file` -> `path`, `cmd`/`script` -> `command`)
 * - Coerces stringified booleans/numbers/JSON-arrays (`"[\"kt\"]"` -> `["kt"]`)
 * - Wraps scalar string into single-element array when schema expects `"array"`
 * - Strips `null` optional fields
 */
object ToolInputRepair {

    private val json = Json { ignoreUnknownKeys = true }

    data class RepairResult(
        val json: String,
        val wasRepaired: Boolean,
        val changes: List<String> = emptyList(),
        val missingRequired: List<String> = emptyList()
    )

    private val fieldAliases = mapOf(
        "path" to listOf("filePath", "file_path", "file", "targetPath", "target_file"),
        "command" to listOf("cmd", "shell", "script"),
        "query" to listOf("q", "pattern", "searchQuery", "search_query"),
        "pattern" to listOf("query", "regex", "search", "q"),
        "content" to listOf("text", "body", "code", "contents"),
        "oldText" to listOf("old_text", "oldString", "old_string", "search"),
        "newText" to listOf("new_text", "newString", "new_string", "replacement"),
        "patchText" to listOf("patch", "diff", "input"),
        "id" to listOf("elementId", "ref"),
        "url" to listOf("href", "link", "pageUrl", "targetUrl"),
        "start_line" to listOf("startLine", "fromLine", "lineStart"),
        "end_line" to listOf("endLine", "toLine", "lineEnd")
    )

    fun repair(
        rawArgumentsJson: String,
        parametersSchemaJson: String
    ): RepairResult {
        val changes = mutableListOf<String>()
        var cleaned = TextToolCallParser.stripProtocolValueTags(rawArgumentsJson).trim()
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.removePrefix("```json").removePrefix("```")
                .substringBeforeLast("```").trim()
            changes += "stripped_fence"
        }
        if (cleaned.isEmpty()) cleaned = "{}"

        // Unwrap double-encoded JSON string arguments like `"{\"path\":\"a.kt\"}"`.
        val parsedRoot = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
        if (parsedRoot is JsonPrimitive && parsedRoot.isString) {
            val unwrapped = parsedRoot.content.trim()
            if (unwrapped.startsWith("{")) {
                cleaned = unwrapped
                changes += "unwrapped_json_string"
            }
        }

        val parsedObj = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull()
            ?: runCatching {
                // Attempt single-missing-brace recovery
                val balanced = if (cleaned.startsWith("{") && !cleaned.endsWith("}")) "$cleaned}" else cleaned
                json.parseToJsonElement(balanced).jsonObject
            }.getOrNull()
            ?: return RepairResult(
                json = rawArgumentsJson,
                wasRepaired = false,
                changes = emptyList(),
                missingRequired = emptyList()
            )

        val schemaObj = runCatching { json.parseToJsonElement(parametersSchemaJson).jsonObject }.getOrNull()
        val schemaProps = schemaObj?.get("properties")?.let { runCatching { it.jsonObject }.getOrNull() }
        val requiredKeys = (schemaObj?.get("required") as? JsonArray)
            ?.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            ?.toSet()
            ?: emptySet()

        val out = LinkedHashMap<String, JsonElement>(parsedObj)

        // 1. Strip null values on non-required optional fields
        val nullKeys = out.entries.filter { it.value is JsonNull && it.key !in requiredKeys }.map { it.key }
        if (nullKeys.isNotEmpty()) {
            nullKeys.forEach { out.remove(it) }
            changes += "stripped_nulls(${nullKeys.joinToString(",")})"
        }

        // 2. Apply schema-aware alias mapping when canonical key is expected but missing
        if (schemaProps != null) {
            for ((canonical, aliases) in fieldAliases) {
                if (schemaProps.containsKey(canonical) && !out.containsKey(canonical)) {
                    val matchedAlias = aliases.firstOrNull { out.containsKey(it) }
                    if (matchedAlias != null) {
                        out[canonical] = out.remove(matchedAlias)!!
                        changes += "alias($matchedAlias->$canonical)"
                    }
                }
            }

            // 3. Coerce mismatched scalar/container types guided by schema properties
            for ((propKey, propSchemaEl) in schemaProps) {
                val current = out[propKey] ?: continue
                val expectedType = (propSchemaEl as? JsonObject)
                    ?.get("type")?.jsonPrimitive?.contentOrNull
                    ?: continue
                val coerced = coerceValue(current, expectedType)
                if (coerced != null && coerced !== current) {
                    out[propKey] = coerced
                    changes += "coerced($propKey->$expectedType)"
                }
            }
        }

        val missing = requiredKeys.filter { key ->
            val el = out[key]
            el == null || el is JsonNull || (el is JsonPrimitive && el.isString && el.content.isBlank())
        }

        val resultJson = if (changes.isEmpty()) {
            cleaned
        } else {
            JsonObject(out).toString()
        }
        return RepairResult(
            json = resultJson,
            wasRepaired = changes.isNotEmpty(),
            changes = changes,
            missingRequired = missing
        )
    }

    private fun coerceValue(value: JsonElement, expectedType: String): JsonElement? {
        if (value !is JsonPrimitive || !value.isString) return null
        val text = value.content.trim()
        return when (expectedType.lowercase()) {
            "boolean" -> when (text.lowercase()) {
                "true" -> JsonPrimitive(true)
                "false" -> JsonPrimitive(false)
                else -> null
            }
            "integer" -> text.toLongOrNull()?.let { JsonPrimitive(it) }
            "number" -> text.toDoubleOrNull()?.let { JsonPrimitive(it) }
            "array" -> {
                if (text.startsWith("[") && text.endsWith("]")) {
                    runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull()
                } else if (text.isNotEmpty()) {
                    JsonArray(listOf(JsonPrimitive(text)))
                } else null
            }
            "object" -> {
                if (text.startsWith("{") && text.endsWith("}")) {
                    runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                } else null
            }
            else -> null
        }
    }
}
