package com.neuron.ai.data.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.neuron.ai.MainActivity
import com.neuron.ai.R
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps active AI agent tasks running reliably when the user minimizes the app
 * or switches away, and posts an AI-generated summary notification on completion.
 */
class AgentRunService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            releaseWakeLock()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val conversationId = intent?.getStringExtra(EXTRA_CONVERSATION_ID)
        val taskTitle = intent?.getStringExtra(EXTRA_TASK_TITLE)?.takeIf { it.isNotBlank() }
            ?: "Running agent task…"

        acquireWakeLock()
        val notification = buildRunningNotification(conversationId, taskTitle)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    ONGOING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(ONGOING_NOTIFICATION_ID, notification)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        runCatching {
            val wl = wakeLock ?: run {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NeuronAI::AgentRunWakeLock").apply {
                    setReferenceCounted(false)
                }.also { wakeLock = it }
            }
            wl.acquire(15 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun buildRunningNotification(conversationId: String?, taskTitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (!conversationId.isNullOrBlank()) {
                putExtra("navigate_to", "chat/$conversationId")
            }
        }
        val pi = PendingIntent.getActivity(
            this,
            ONGOING_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_RUNNING_ID)
            .setSmallIcon(R.drawable.ic_stat_neuron)
            .setColor(0xFF4F46E5.toInt())
            .setContentTitle("Neuron AI is working")
            .setContentText(taskTitle.take(80))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_RUNNING_ID = "neuron_agent_running"
        private const val CHANNEL_COMPLETE_ID = "neuron_agent_complete"
        private const val ONGOING_NOTIFICATION_ID = 4101
        private const val ACTION_STOP = "com.neuron.ai.agent.STOP_RUN_SERVICE"
        private const val EXTRA_CONVERSATION_ID = "conversation_id"
        private const val EXTRA_TASK_TITLE = "task_title"

        private val activeRunCount = AtomicInteger(0)

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (mgr.getNotificationChannel(CHANNEL_RUNNING_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_RUNNING_ID,
                        "Active AI Tasks",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Keeps ongoing AI tasks running while the app is minimized"
                        setShowBadge(false)
                    }
                )
            }
            if (mgr.getNotificationChannel(CHANNEL_COMPLETE_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_COMPLETE_ID,
                        "Completed AI Tasks",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Notifies with an AI-written summary when a background task finishes"
                    }
                )
            }
        }

        fun beginRun(context: Context?, conversationId: String, taskTitle: String) {
            if (context == null) return
            activeRunCount.incrementAndGet()
            runCatching {
                ensureChannels(context)
                val intent = Intent(context, AgentRunService::class.java).apply {
                    putExtra(EXTRA_CONVERSATION_ID, conversationId)
                    putExtra(EXTRA_TASK_TITLE, taskTitle)
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun endRun(context: Context?) {
            if (context == null) return
            val remaining = activeRunCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
            if (remaining > 0) return
            runCatching {
                context.stopService(Intent(context, AgentRunService::class.java))
            }
        }

        suspend fun notifyTaskCompleted(
            context: Context?,
            conversationId: String,
            userPrompt: String,
            assistantReply: String?,
            errorMessage: String?,
            provider: AIProvider?,
            modelId: String?,
            settingsRepository: SettingsRepository? = null,
            fastCandidateProvider: (suspend () -> Pair<AIProvider, String>?)? = null
        ) {
            if (context == null) return
            val enabled = settingsRepository?.notificationsEnabled?.first() ?: true
            if (!enabled) return
            val isFailure = !errorMessage.isNullOrBlank()
            if (isFailure && settingsRepository?.notifyOnError?.first() == false) return
            if (!isFailure && settingsRepository?.notifyOnComplete?.first() == false) return
            val notifyWhen = settingsRepository?.notifyWhenMode?.first() ?: "minimized"
            if (notifyWhen != "always" && AppLifecycleTracker.isInForeground.value) return
            val stylePrompt = settingsRepository?.notificationStylePrompt?.first()?.trim().orEmpty()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val permGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                val enabledInOs = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
                if (!permGranted && !enabledInOs) return
            }

            ensureChannels(context)
            val resolvedCandidate = if (provider != null && !modelId.isNullOrBlank()) {
                provider to modelId
            } else {
                runCatching { fastCandidateProvider?.invoke() }.getOrNull()
            }
            val summary = AgentNotificationSummary.build(
                userPrompt = userPrompt,
                assistantReply = assistantReply,
                errorMessage = errorMessage,
                provider = resolvedCandidate?.first,
                modelId = resolvedCandidate?.second,
                customStylePrompt = stylePrompt,
                backupCandidateProvider = fastCandidateProvider
            ) ?: return
            val (title, body) = summary

            runCatching {
                val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return
                val openIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra("navigate_to", "chat/$conversationId")
                }
                val notifId = 5000 + (conversationId.hashCode() and 0x0FFF)
                val pi = PendingIntent.getActivity(
                    context,
                    notifId,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(context, CHANNEL_COMPLETE_ID)
                    .setSmallIcon(R.drawable.ic_stat_neuron)
                    .setColor(0xFF4F46E5.toInt())
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
                mgr.notify(notifId, notif)
            }
        }
    }
}

/**
 * Generates an AI-authored push notification title & summary tailored to the user's
 * task and actual outcome. Never copies raw response headings or first/second lines.
 */
internal object AgentNotificationSummary {

    private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?</think>|<think>.*$")

    suspend fun build(
        userPrompt: String,
        assistantReply: String?,
        errorMessage: String?,
        provider: AIProvider?,
        modelId: String?,
        customStylePrompt: String = "",
        backupCandidateProvider: (suspend () -> Pair<AIProvider, String>?)? = null
    ): Pair<String, String>? {
        val offlineFallbackTitle = if (errorMessage != null) "Task needs attention" else "Ready in Neuron AI"
        val cleanTopic = userPrompt
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(52)
        val offlineFallbackBody = when {
            !errorMessage.isNullOrBlank() ->
                "Task failed${if (cleanTopic.isNotBlank()) " ($cleanTopic)" else ""}: ${errorMessage.trim().take(100)}"
            cleanTopic.isNotBlank() ->
                "Finished your request about \"$cleanTopic\" — tap to open."
            else -> "Your task finished — tap to view in Neuron AI."
        }

        val candidates = buildList {
            if (provider != null && !modelId.isNullOrBlank()) add(provider to modelId)
            val backup = runCatching { backupCandidateProvider?.invoke() }.getOrNull()
            if (backup != null && backup.second != modelId) add(backup)
        }
        if (candidates.isEmpty()) {
            return offlineFallbackTitle to offlineFallbackBody
        }

        val outcome = if (!errorMessage.isNullOrBlank()) {
            "Task failed with: ${errorMessage.take(350)}"
        } else {
            "Task answer:\n${assistantReply.orEmpty().take(1_000)}"
        }
        val customSection = if (customStylePrompt.isNotBlank()) {
            """
            User notification rules (MUST follow when and how to notify):
            ${customStylePrompt.take(500)}
            If these rules explicitly say not to send a notification for this task, reply with only: SKIP
            """.trimIndent()
        } else ""
        val prompt = """
            You are writing a mobile push notification from Neuron AI to the user who left the app while their task ran.
            Match the user's language/tone (e.g. Hinglish/Hindi/English).
            - Summarize what you accomplished or found in your OWN words — NEVER copy line 1 or markdown headings verbatim.
            - Be specific and helpful in 1 crisp sentence.
            $customSection
            Format strictly as two lines (unless outputting SKIP):
            TITLE: <2 to 5 words headline>
            BODY: <1 crisp personalized notification sentence, max 140 chars>

            User request:
            ${userPrompt.trim().take(320)}

            $outcome
        """.trimIndent()

        var rawGenerated: String? = null
        for ((candProvider, candModel) in candidates) {
            val attempt = withTimeoutOrNull(12_000L) {
                runCatching {
                    candProvider.complete(
                        CompletionRequest(
                            model = Model(id = candModel, displayName = candModel),
                            messages = listOf(
                                ChatMessage(
                                    role = ChatMessage.Role.SYSTEM,
                                    content = "Write concise mobile push notifications in the exact TITLE:/BODY: format (or SKIP if user rule forbids notifying). Never think out loud."
                                ),
                                ChatMessage(role = ChatMessage.Role.USER, content = prompt)
                            ),
                            temperature = 0.25,
                            maxOutputTokens = 400,
                            reasoningEffort = "low"
                        )
                    ).message.content
                }.getOrNull()
            }?.replace(THINK_BLOCK_REGEX, " ")?.trim()?.takeIf { it.isNotBlank() }
            if (attempt != null) {
                rawGenerated = attempt
                break
            }
        }

        val generated = rawGenerated ?: return offlineFallbackTitle to offlineFallbackBody

        if (customStylePrompt.isNotBlank() &&
            generated.startsWith("SKIP", ignoreCase = true)
        ) {
            return null
        }

        val parsedTitle = generated.lineSequence()
            .firstOrNull { it.trim().startsWith("TITLE:", ignoreCase = true) }
            ?.substringAfter(":")?.trim()?.trim('"', '*', '`')
            ?.take(60)
            ?.takeIf { it.isNotBlank() }
        val parsedBody = generated.lineSequence()
            .firstOrNull { it.trim().startsWith("BODY:", ignoreCase = true) }
            ?.substringAfter(":")?.trim()?.trim('"', '*', '`')
            ?.take(180)
            ?.takeIf { it.isNotBlank() }

        if (parsedTitle != null && parsedBody != null) {
            return parsedTitle to parsedBody
        }
        // If AI wrote a crisp plain notification without TITLE:/BODY: labels, still use the AI text cleanly!
        val plainLines = generated.lineSequence()
            .map { it.trim().trim('"', '*', '#', '-', '`') }
            .filter { it.isNotBlank() }
            .toList()
        if (plainLines.isNotEmpty()) {
            val body = (parsedBody ?: plainLines.last()).take(160)
            val title = (parsedTitle ?: if (plainLines.size > 1) plainLines.first().take(52) else offlineFallbackTitle)
            return title to body
        }
        return offlineFallbackTitle to offlineFallbackBody
    }
}
