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
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NeuronAI::AgentRunWakeLock").apply {
                setReferenceCounted(false)
                acquire(15 * 60 * 1000L)
            }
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
            .setSmallIcon(R.mipmap.ic_launcher)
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
            val remaining = activeRunCount.decrementAndGet().coerceAtLeast(0)
            if (remaining > 0) return
            runCatching {
                val intent = Intent(context, AgentRunService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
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
            settingsRepository: SettingsRepository? = null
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
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }

            ensureChannels(context)
            val summary = AgentNotificationSummary.build(
                userPrompt = userPrompt,
                assistantReply = assistantReply,
                errorMessage = errorMessage,
                provider = provider,
                modelId = modelId,
                customStylePrompt = stylePrompt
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
                    .setSmallIcon(R.mipmap.ic_launcher)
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
 * Generates an AI-tailored notification title & summary message matching the
 * user's task and outcome (with clean deterministic fallback if offline/local).
 */
internal object AgentNotificationSummary {

    suspend fun build(
        userPrompt: String,
        assistantReply: String?,
        errorMessage: String?,
        provider: AIProvider?,
        modelId: String?,
        customStylePrompt: String = ""
    ): Pair<String, String>? {
        val fallbackTitle = if (errorMessage != null) "Task needs attention" else "Task completed"
        val fallbackBody = when {
            !errorMessage.isNullOrBlank() ->
                "${userPrompt.trim().take(50)}: ${errorMessage.trim().take(120)}"
            !assistantReply.isNullOrBlank() ->
                assistantReply.lineSequence()
                    .map { it.trim().trim('#', '*', '-', ' ') }
                    .firstOrNull { it.isNotBlank() }
                    ?.take(140)
                    ?: "Your response is ready in Neuron AI."
            else -> "Your task finished in Neuron AI."
        }

        if (provider == null || modelId.isNullOrBlank()) {
            return fallbackTitle to fallbackBody
        }

        val outcome = if (!errorMessage.isNullOrBlank()) {
            "Task failed with: ${errorMessage.take(300)}"
        } else {
            "Task answer:\n${assistantReply.orEmpty().take(700)}"
        }
        val customSection = if (customStylePrompt.isNotBlank()) {
            """
            User notification rules (MUST follow when and how to notify):
            ${customStylePrompt.take(500)}
            If these rules explicitly say not to send a notification for this task, reply with only: SKIP
            """.trimIndent()
        } else ""
        val prompt = """
            Write a personalized push notification for a completed user task.
            User's language/tone should match their request.
            $customSection
            Format strictly as two lines (unless outputting SKIP):
            TITLE: <max 6 words summarizing the task status>
            BODY: <1 crisp sentence summarizing the actual outcome/result, max 130 chars>

            User request:
            ${userPrompt.trim().take(300)}

            $outcome
        """.trimIndent()

        val generated = withTimeoutOrNull(4_500L) {
            runCatching {
                provider.complete(
                    CompletionRequest(
                        model = Model(id = modelId, displayName = modelId),
                        messages = listOf(
                            ChatMessage(
                                role = ChatMessage.Role.SYSTEM,
                                content = "Write concise mobile push notifications in the exact TITLE:/BODY: format (or SKIP if user rule forbids notifying)."
                            ),
                            ChatMessage(role = ChatMessage.Role.USER, content = prompt)
                        ),
                        temperature = 0.25,
                        maxOutputTokens = 160
                    )
                ).message.content
            }.getOrNull()
        } ?: return fallbackTitle to fallbackBody

        if (customStylePrompt.isNotBlank() &&
            generated.trim().startsWith("SKIP", ignoreCase = true)
        ) {
            return null
        }

        val title = generated.lineSequence()
            .firstOrNull { it.trim().startsWith("TITLE:", ignoreCase = true) }
            ?.substringAfter(":")?.trim()?.trim('"', '*')
            ?.take(60)
            ?.takeIf { it.isNotBlank() }
            ?: fallbackTitle
        val body = generated.lineSequence()
            .firstOrNull { it.trim().startsWith("BODY:", ignoreCase = true) }
            ?.substringAfter(":")?.trim()?.trim('"', '*')
            ?.take(180)
            ?.takeIf { it.isNotBlank() }
            ?: fallbackBody
        return title to body
    }
}
