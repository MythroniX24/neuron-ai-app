package com.neuron.ai.data.tool

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.db.NotificationLogDao
import com.neuron.ai.data.notification.NeuronNotificationListenerService
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone

/**
 * Smart Android Context Actions (#10):
 * - Opt-in Notification Digest (`android.notifications_digest`)
 * - Local Calendar Read & Event Creation (`android.calendar_read`, `android.calendar_add`)
 * - Contacts Lookup (`android.contacts_search`)
 */
object AndroidContextTools {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun all(
        context: Context,
        notificationDao: NotificationLogDao,
        dispatchers: DispatcherProvider
    ): List<Tool> = listOf(
        NotificationsDigest(context, notificationDao, dispatchers),
        CalendarRead(context, dispatchers),
        CalendarAdd(context, dispatchers),
        ContactsSearch(context, dispatchers)
    )

    class NotificationsDigest(
        private val context: Context,
        private val dao: NotificationLogDao,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "android.notifications_digest"
        override val title = "Reading notifications"
        override val description =
            "Reads buffered device notifications captured by Neuron's opt-in Notification Reader " +
                "(classified into Personal/Message, OTP/Security, Promo, and General) for morning digests or inbox catch-up."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "limit": { "type": "integer", "description": "Max recent notifications to inspect (default 30)" },
                "includePromos": { "type": "boolean", "description": "Include promotional notifications (default false)" },
                "appFilter": { "type": "string", "description": "Optional app name filter (e.g. WhatsApp, Gmail)" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            if (!NeuronNotificationListenerService.isAccessEnabled(context)) {
                return@withContext ToolResult.Failure(
                    "PERMISSION_MISSING[NOTIFICATION_ACCESS]: Notification Reader access is disabled. " +
                        "Ask the user to tap Settings → Notifications → Notification Access and grant access to Neuron AI."
                )
            }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val limit = (obj?.get("limit") as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
                ?.coerceIn(1, 100) ?: 30
            val includePromos = (obj?.get("includePromos") as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val appFilter = (obj?.get("appFilter") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

            val all = dao.getRecent(100)
                .filter { includePromos || it.category != "Promo" }
                .filter { appFilter == null || it.appName.contains(appFilter, ignoreCase = true) || it.packageName.contains(appFilter, ignoreCase = true) }
                .take(limit)

            if (all.isEmpty()) {
                return@withContext ToolResult.Success("No matching recent notifications captured yet.")
            }

            val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            val grouped = all.groupBy { it.category }
            val report = buildString {
                appendLine("Captured Notifications (${all.size} item(s)):")
                grouped.forEach { (cat, list) ->
                    appendLine("\n[$cat · ${list.size}]")
                    list.forEach { item ->
                        appendLine("- ${item.appName} (${fmt.format(Date(item.postedAtEpochMs))}): ${item.title} — ${item.text}")
                    }
                }
            }
            ToolResult.Success(report.trim())
        }
    }

    class CalendarRead(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "android.calendar_read"
        override val title = "Checking calendar"
        override val description = "Reads upcoming events from the user's Android device calendar."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "daysAhead": { "type": "integer", "description": "How many days ahead to check (1-60, default 7)" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                return@withContext ToolResult.Failure(
                    "PERMISSION_MISSING[READ_CALENDAR]: Calendar read permission is denied. " +
                        "Instruct the user to grant Calendar access in Android Settings → Apps → Neuron AI → Permissions."
                )
            }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val daysAhead = (obj?.get("daysAhead") as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
                ?.coerceIn(1, 60) ?: 7
            val now = System.currentTimeMillis()
            val end = now + daysAhead * 24L * 60L * 60L * 1000L

            val projection = arrayOf(
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.EVENT_LOCATION
            )
            val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ? AND ${CalendarContract.Events.DELETED} = 0"
            val selectionArgs = arrayOf(now.toString(), end.toString())
            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            val rows = mutableListOf<String>()

            runCatching {
                context.contentResolver.query(
                    CalendarContract.Events.CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    "${CalendarContract.Events.DTSTART} ASC"
                )?.use { cursor ->
                    while (cursor.moveToNext() && rows.size < 40) {
                        val title = cursor.getString(0).orEmpty().ifBlank { "(No title)" }
                        val startMs = cursor.getLong(1)
                        val loc = cursor.getString(3).orEmpty()
                        rows += "- ${fmt.format(Date(startMs))}: $title" + if (loc.isNotBlank()) " @ $loc" else ""
                    }
                }
            }.onFailure { err ->
                return@withContext ToolResult.Failure("Failed to read calendar: ${err.message}")
            }

            if (rows.isEmpty()) ToolResult.Success("No calendar events found in the next $daysAhead day(s).")
            else ToolResult.Success("Upcoming events ($daysAhead day window):\n${rows.joinToString("\n")}")
        }
    }

    class CalendarAdd(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "android.calendar_add"
        override val title = "Adding calendar event"
        override val description = "Creates a new event on the user's primary Android device calendar (asks confirmation first)."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.DESTRUCTIVE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "title": { "type": "string", "description": "Event title" },
                "startEpochMs": { "type": "integer", "description": "Start timestamp in epoch milliseconds" },
                "durationMinutes": { "type": "integer", "description": "Duration in minutes (default 60)" },
                "description": { "type": "string", "description": "Optional notes" },
                "location": { "type": "string", "description": "Optional event location" }
              },
              "required": ["title", "startEpochMs"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                return@withContext ToolResult.Failure("WRITE_CALENDAR permission is not granted. Ask the user to grant Calendar permission in Android App Settings.")
            }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return@withContext ToolResult.Failure("Invalid arguments.")
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return@withContext ToolResult.Failure("Missing required argument: title")
            val startMs = (obj["startEpochMs"] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
                ?: return@withContext ToolResult.Failure("Missing valid startEpochMs")
            val durationMin = (obj["durationMinutes"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
                ?.coerceIn(5, 1440) ?: 60
            val desc = (obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val loc = (obj["location"] as? JsonPrimitive)?.contentOrNull.orEmpty()

            val calId = runCatching {
                context.contentResolver.query(
                    CalendarContract.Calendars.CONTENT_URI,
                    arrayOf(CalendarContract.Calendars._ID),
                    "${CalendarContract.Calendars.VISIBLE} = 1",
                    null,
                    null
                )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
            }.getOrNull() ?: 1L

            val values = ContentValues().apply {
                put(CalendarContract.Events.DTSTART, startMs)
                put(CalendarContract.Events.DTEND, startMs + durationMin * 60_000L)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DESCRIPTION, desc)
                put(CalendarContract.Events.EVENT_LOCATION, loc)
                put(CalendarContract.Events.CALENDAR_ID, calId)
                put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            }

            return@withContext runCatching {
                context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                ToolResult.Success("Added calendar event '$title' at ${fmt.format(Date(startMs))} (${durationMin}m).")
            }.getOrElse { err ->
                ToolResult.Failure("Could not insert calendar event: ${err.message}")
            }
        }
    }

    class ContactsSearch(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "android.contacts_search"
        override val title = "Searching contacts"
        override val description = "Looks up contact display names and phone numbers by name query."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "query": { "type": "string", "description": "Contact name or partial number" }
              },
              "required": ["query"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return@withContext ToolResult.Failure("READ_CONTACTS permission is not granted. Ask the user to grant Contacts permission in Android App Settings.")
            }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val query = (obj?.get("query") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return@withContext ToolResult.Failure("Missing required argument: query")

            val results = mutableListOf<String>()
            runCatching {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?",
                    arrayOf("%$query%", "%$query%"),
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
                )?.use { c ->
                    while (c.moveToNext() && results.size < 20) {
                        val name = c.getString(0).orEmpty()
                        val number = c.getString(1).orEmpty()
                        results += "- $name: $number"
                    }
                }
            }.onFailure { err ->
                return@withContext ToolResult.Failure("Contacts query failed: ${err.message}")
            }

            if (results.isEmpty()) ToolResult.Success("No contacts matching '$query'.")
            else ToolResult.Success("Matching contacts:\n${results.distinct().joinToString("\n")}")
        }
    }
}
