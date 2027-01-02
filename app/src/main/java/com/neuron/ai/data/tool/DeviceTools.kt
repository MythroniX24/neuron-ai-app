package com.neuron.ai.data.tool

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.AlarmClock
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.permissions.Capability
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Permission-gated Android OS & device tools: live system status, clipboard,
 * alarms/timers, app launcher, and crisp offline QR code generation.
 */
object DeviceTools {

    private val json = Json { ignoreUnknownKeys = true }

    fun all(
        context: Context,
        dispatchers: DispatcherProvider,
        virtualScreenProvider: (() -> com.neuron.ai.data.device.vscreen.VirtualScreenEngine?)? = null,
        deviceControlManagerProvider: (() -> com.neuron.ai.data.device.DeviceControlManager?)? = null
    ): List<Tool> = listOf(
        DeviceStatus(context, dispatchers),
        ClipboardRead(context, dispatchers),
        ClipboardWrite(context, dispatchers),
        SetAlarm(context, dispatchers),
        SetTimer(context, dispatchers),
        LaunchApp(context, dispatchers, virtualScreenProvider),
        GenerateQr(context, dispatchers)
    ) + if (virtualScreenProvider != null) {
        VirtualScreenTools.all(context, dispatchers, virtualScreenProvider, deviceControlManagerProvider)
    } else {
        emptyList()
    }

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.content
            ?.let { com.neuron.ai.data.agent.TextToolCallParser.stripProtocolValueTags(it) }
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    private fun intVal(obj: JsonObject, key: String): Int? =
        (obj[key] as? JsonPrimitive)?.content
            ?.let { com.neuron.ai.data.agent.TextToolCallParser.stripProtocolValueTags(it) }
            ?.trim()
            ?.let { raw -> raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt() }

    class DeviceStatus(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "device.status"
        override val title = "Checking device status"
        override val description =
            "Reads live Android device health: battery level & charging, RAM, storage free, thermal state, and network type."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val battIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
            val plugged = (battIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val availMb = memInfo.availMem / (1024 * 1024)
            val totalMb = memInfo.totalMem / (1024 * 1024)

            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            val totalGb = stat.totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                when (pm?.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_NONE -> "Cool"
                    PowerManager.THERMAL_STATUS_LIGHT -> "Warm"
                    PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
                    PowerManager.THERMAL_STATUS_SEVERE,
                    PowerManager.THERMAL_STATUS_CRITICAL -> "Hot"
                    else -> "Normal"
                }
            } else "Normal"

            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            val net = when {
                caps == null -> "Offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Connected"
            }

            val report = buildString {
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                if (pct >= 0) appendLine("Battery: $pct% (${if (plugged) "Charging" else "On battery"})")
                appendLine("RAM: $availMb MB available / $totalMb MB total")
                appendLine(String.format(Locale.US, "Storage: %.1f GB free / %.1f GB total", freeGb, totalGb))
                appendLine("Thermal: $thermal")
                append("Network: $net")
            }
            ToolResult.Success(report)
        }
    }

    class ClipboardRead(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "device.clipboard_read"
        override val title = "Reading clipboard"
        override val description = "Reads the current plain text copied on the Android system clipboard."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.main) {
            val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@withContext ToolResult.Failure("Clipboard service unavailable.")
            val clip = mgr.primaryClip
            val text = if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
            } else ""
            if (text.isBlank()) {
                ToolResult.Success("Clipboard is empty.")
            } else {
                ToolResult.Success(text.take(8_000))
            }
        }
    }

    class ClipboardWrite(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "device.clipboard_write"
        override val title = "Copying to clipboard"
        override val description = "Copies text onto the Android system clipboard so the user can paste it anywhere."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"text":{"type":"string","description":"Text to copy to clipboard"},"label":{"type":"string","description":"Optional short label"}},"required":["text"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.main) {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return@withContext ToolResult.Failure("Invalid arguments.")
            val text = str(obj, "text") ?: return@withContext ToolResult.Failure("Missing text to copy.")
            val label = str(obj, "label") ?: "Neuron AI"
            val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@withContext ToolResult.Failure("Clipboard service unavailable.")
            mgr.setPrimaryClip(ClipData.newPlainText(label, text))
            ToolResult.Success("Copied ${text.length} character(s) to clipboard.")
        }
    }

    class SetAlarm(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "device.set_alarm"
        override val title = "Setting alarm"
        override val description = "Sets an Android system alarm for a specific 24-hour time (hour, minute) and optional label."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"hour":{"type":"integer","description":"Hour (0-23)"},"minute":{"type":"integer","description":"Minute (0-59)"},"message":{"type":"string","description":"Alarm label"}},"required":["hour","minute"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.main) {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return@withContext ToolResult.Failure("Invalid arguments.")
            val hour = intVal(obj, "hour")?.coerceIn(0, 23)
                ?: return@withContext ToolResult.Failure("Missing valid hour (0-23).")
            val minute = intVal(obj, "minute")?.coerceIn(0, 59) ?: 0
            val message = str(obj, "message") ?: "Neuron AI Alarm"

            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return@withContext runCatching {
                context.startActivity(intent)
                val formatted = String.format(Locale.US, "%02d:%02d", hour, minute)
                ToolResult.Success("Set alarm '$message' for $formatted.")
            }.getOrElse { err ->
                ToolResult.Failure("Could not set alarm: ${err.message}")
            }
        }
    }

    class SetTimer(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "device.set_timer"
        override val title = "Setting timer"
        override val description = "Starts an Android countdown timer for a number of seconds and optional label."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"seconds":{"type":"integer","description":"Duration in seconds"},"message":{"type":"string","description":"Timer label"}},"required":["seconds"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.main) {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return@withContext ToolResult.Failure("Invalid arguments.")
            val seconds = intVal(obj, "seconds")?.coerceAtLeast(1)
                ?: return@withContext ToolResult.Failure("Missing timer seconds.")
            val message = str(obj, "message") ?: "Neuron Timer"

            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return@withContext runCatching {
                context.startActivity(intent)
                ToolResult.Success("Started timer '$message' for ${seconds}s.")
            }.getOrElse { err ->
                ToolResult.Failure("Could not start timer: ${err.message}")
            }
        }
    }

    class LaunchApp(
        private val context: Context,
        private val dispatchers: DispatcherProvider,
        private val virtualScreenProvider: (() -> com.neuron.ai.data.device.vscreen.VirtualScreenEngine?)? = null
    ) : Tool {
        override val id = "device.launch_app"
        override val title = "Opening app"
        override val description =
            "Finds an installed Android app by name or package id and opens it. Automatically launches inside the " +
                "active Virtual Screen when ready (preserving all app accounts & data), or pass display='main'/'virtual' and mode='root'/'keep'/'restart'."
        override val requiredCapabilities = setOf(Capability.EXECUTE)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "app": { "type": "string", "description": "App name (e.g. YouTube, Chrome, Settings) or package name" },
                "display": { "type": "string", "enum": ["auto", "virtual", "main"], "description": "Target display ('auto' defaults to Virtual Screen when ready)" },
                "mode": { "type": "string", "enum": ["root", "keep", "restart"], "description": "root=fresh task, keep=bring existing forward, restart=force-stop first" },
                "activity": { "type": "string", "description": "Optional explicit Activity component" }
              },
              "required": ["app"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val query = str(obj, "app") ?: str(obj, "name")
                ?: return ToolResult.Failure("Missing app name.")

            val engine = virtualScreenProvider?.invoke()
            if (engine != null) {
                val res = engine.launchApp(
                    appQuery = query,
                    target = str(obj, "display") ?: "auto",
                    mode = str(obj, "mode") ?: "root",
                    explicitActivity = str(obj, "activity")
                )
                return if (res.ok) ToolResult.Success("${res.message} [${res.durationMs}ms · ${res.backend}]")
                else ToolResult.Failure(res.message)
            }

            val resolvedTarget = withContext(dispatchers.io) {
                val pm = context.packageManager
                val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(mainIntent, 0)
                val match = resolved.firstOrNull { info ->
                    info.activityInfo.packageName.equals(query, ignoreCase = true) ||
                        info.loadLabel(pm).toString().equals(query, ignoreCase = true)
                } ?: resolved.firstOrNull { info ->
                    info.loadLabel(pm).toString().contains(query, ignoreCase = true) ||
                        info.activityInfo.packageName.contains(query, ignoreCase = true)
                } ?: return@withContext null
                val label = match.loadLabel(pm).toString()
                val pkg = match.activityInfo.packageName
                val intent = pm.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                Triple(label, pkg, intent)
            } ?: return ToolResult.Failure("Installed app matching '$query' not found.")

            val (label, pkg, launchIntent) = resolvedTarget
            if (launchIntent == null) {
                return ToolResult.Failure("Cannot launch '$label'.")
            }
            return withContext(dispatchers.main) {
                runCatching {
                    context.startActivity(launchIntent)
                    ToolResult.Success("Opened $label ($pkg).")
                }.getOrElse { err ->
                    ToolResult.Failure("Cannot launch '$label': ${err.message ?: "activity start failed"}")
                }
            }
        }
    }

    class GenerateQr(
        private val context: Context,
        private val dispatchers: DispatcherProvider
    ) : Tool {
        override val id = "device.qr_generate"
        override val title = "Generating QR code"
        override val description =
            "Generates a scannable QR code PNG file for any text, URL, Wi-Fi string, or payment URI and returns the image path."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"content":{"type":"string","description":"Text or URL to encode"},"title":{"type":"string","description":"Optional filename label"}},"required":["content"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return@withContext ToolResult.Failure("Invalid arguments.")
            val content = str(obj, "content") ?: str(obj, "text")
                ?: return@withContext ToolResult.Failure("Missing QR content.")
            val label = str(obj, "title")?.replace(Regex("[^a-zA-Z0-9_-]+"), "_")?.trim('_').orEmpty()
                .ifBlank { "qr_${System.currentTimeMillis() % 100_000}" }

            val size = 640
            val hints = mapOf(EncodeHintType.MARGIN to 2)
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }

            val dir = File(context.filesDir, "qr_codes").apply { mkdirs() }
            val outFile = File(dir, "$label.png")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            bmp.recycle()

            val fileUri = "file://${outFile.absolutePath}"
            ToolResult.Success(
                "Generated QR code at $fileUri\nTo show it inline in your reply, include:\n![QR Code]($fileUri)"
            )
        }
    }
}
