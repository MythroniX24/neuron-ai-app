package com.neuron.ai.core.conversation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Interactive chronological timeline payload (#23) parsed from a fenced
 * ```timeline code block or standalone JSON array of dated events.
 */
data class TimelineEvent(
    val id: String,
    val date: String,
    val title: String,
    val summary: String = "",
    val tag: String? = null,
    val colorHex: String? = null,
    val details: String? = null,
    val milestone: Boolean = false
)

data class TimelinePayload(
    val title: String,
    val subtitle: String? = null,
    val events: List<TimelineEvent>
)

object TimelineParser {
    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(raw: String): TimelinePayload? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val element: JsonElement = runCatching { lenientJson.parseToJsonElement(trimmed) }.getOrNull()
            ?: extractJsonSlice(trimmed)?.let {
                runCatching { lenientJson.parseToJsonElement(it) }.getOrNull()
            }
            ?: return null

        val rootObj: JsonObject?
        val eventsArr: JsonArray?
        when (element) {
            is JsonObject -> {
                rootObj = element
                val nested = element["timeline"] as? JsonObject
                val source = nested ?: element
                eventsArr = (source["events"] ?: source["items"] ?: source["milestones"] ?: source["steps"]) as? JsonArray
            }
            is JsonArray -> {
                rootObj = null
                eventsArr = element
            }
            else -> return null
        }

        if (eventsArr == null || eventsArr.isEmpty()) return null

        val parsedEvents = eventsArr.mapIndexedNotNull { idx, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            val title = obj.str("title") ?: obj.str("label") ?: obj.str("event") ?: obj.str("name")
                ?: return@mapIndexedNotNull null
            val date = obj.str("date") ?: obj.str("year") ?: obj.str("time") ?: obj.str("period")
                ?: obj.str("phase") ?: "Step ${idx + 1}"
            val summary = obj.str("summary") ?: obj.str("description") ?: obj.str("subtitle") ?: ""
            val details = obj.str("details") ?: obj.str("note") ?: obj.str("notes")
            val tag = obj.str("tag") ?: obj.str("category") ?: obj.str("era")
            val colorHex = obj.str("color") ?: obj.str("colorHex")
            val milestone = obj["milestone"]?.jsonPrimitive?.booleanOrNull
                ?: obj["important"]?.jsonPrimitive?.booleanOrNull
                ?: false
            TimelineEvent(
                id = obj.str("id") ?: "ev_$idx",
                date = date,
                title = title,
                summary = summary,
                tag = tag,
                colorHex = colorHex,
                details = details,
                milestone = milestone
            )
        }
        if (parsedEvents.isEmpty()) return null

        val title = rootObj?.str("title") ?: "Chronological Timeline"
        val subtitle = rootObj?.str("subtitle") ?: rootObj?.str("description")
        return TimelinePayload(title = title, subtitle = subtitle, events = parsedEvents)
    }

    private fun extractJsonSlice(text: String): String? {
        val objStart = text.indexOf('{')
        val arrStart = text.indexOf('[')
        val useArr = arrStart >= 0 && (objStart < 0 || arrStart < objStart)
        val start = if (useArr) arrStart else objStart
        val end = text.lastIndexOf(if (useArr) ']' else '}')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else null
    }

    private fun JsonObject.str(key: String): String? =
        this[key]?.takeIf { it !is JsonObject && it !is JsonArray }
            ?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            ?.takeIf { it.isNotBlank() && it != "null" }
}
