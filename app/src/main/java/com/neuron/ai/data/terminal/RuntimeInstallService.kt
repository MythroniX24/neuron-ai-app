package com.neuron.ai.data.terminal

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
import com.neuron.ai.NeuronApplication
import com.neuron.ai.R
import com.neuron.ai.data.provider.OmniRouteStatus
import com.neuron.ai.ui.navigation.Routes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Foreground service that keeps Linux/Package setup ([LinuxBootstrapInstaller]) and
 * OmniRoute gateway installation ([com.neuron.ai.data.provider.OmniRouteManager]) alive
 * in the background with live progress-bar notifications and completion alerts.
 */
class RuntimeInstallService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var setupWasActive = false
    private var omniWasActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        acquireWakeLock()
        runCatching {
            startForegroundCompat(
                NOTIF_ID_PRIMARY,
                buildSetupNotification(LinuxInstallState.Idle, placeholder = true)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (applicationContext as? NeuronApplication)?.container
        when (intent?.action) {
            ACTION_CANCEL_SETUP -> {
                container?.linuxBootstrapInstaller?.cancelInstall()
                if (container == null || observerJob?.isActive != true) {
                    releaseWakeLock()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
                    else @Suppress("DEPRECATION") stopForeground(true)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_OMNIROUTE -> {
                container?.omniRouteManager?.cancelInstall()
                if (container == null || observerJob?.isActive != true) {
                    releaseWakeLock()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
                    else @Suppress("DEPRECATION") stopForeground(true)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }

        if (observerJob?.isActive != true && container != null) {
            observerJob = scope.launch {
                observeInstalls(container.linuxBootstrapInstaller, container.omniRouteManager)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun observeInstalls(
        linuxInstaller: LinuxBootstrapInstaller,
        omniManager: com.neuron.ai.data.provider.OmniRouteManager
    ) {
        combine(linuxInstaller.installState, omniManager.status) { linuxState, omniStatus ->
            linuxState to omniStatus
        }.collect { (linuxState, omniStatus) ->
            val setupActive = linuxState.isActive()
            val omniActive = omniStatus.busy && omniStatus.isInstallOrDownloadFlow

            // Setup state transitions -> completion notification
            if (setupWasActive && !setupActive) {
                when (linuxState) {
                    is LinuxInstallState.Completed -> postResultNotification(
                        notifId = NOTIF_ID_SETUP_DONE,
                        title = "${linuxState.distro.displayName} Setup Complete",
                        body = linuxState.verificationOutput.ifBlank { "Linux, Python & Git ready." },
                        route = Routes.ONBOARDING
                    )
                    is LinuxInstallState.Error -> postResultNotification(
                        notifId = NOTIF_ID_SETUP_DONE,
                        title = "${linuxState.distro.displayName} Setup Failed",
                        body = linuxState.message,
                        route = Routes.ONBOARDING
                    )
                    else -> Unit
                }
            }

            // OmniRoute state transitions -> completion notification
            if (omniWasActive && !omniActive) {
                when {
                    omniStatus.installed && omniStatus.lastError.isNullOrBlank() -> postResultNotification(
                        notifId = NOTIF_ID_OMNI_DONE,
                        title = "OmniRoute Gateway Installed",
                        body = "Ready to start on port ${omniStatus.port} and import models.",
                        route = Routes.OMNIROUTE
                    )
                    !omniStatus.lastError.isNullOrBlank() -> postResultNotification(
                        notifId = NOTIF_ID_OMNI_DONE,
                        title = "OmniRoute Installation Issue",
                        body = omniStatus.lastError.orEmpty(),
                        route = Routes.OMNIROUTE
                    )
                }
            }

            setupWasActive = setupActive
            omniWasActive = omniActive

            val nm = notificationManager()
            if (!setupActive && !omniActive) {
                nm.cancel(NOTIF_ID_OMNI_PROGRESS)
                releaseWakeLock()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
                stopSelf()
                return@collect
            }

            if (setupActive && omniActive) {
                runCatching {
                    nm.notify(NOTIF_ID_PRIMARY, buildSetupNotification(linuxState))
                    nm.notify(NOTIF_ID_OMNI_PROGRESS, buildOmniRouteNotification(omniStatus))
                }
            } else if (setupActive) {
                nm.cancel(NOTIF_ID_OMNI_PROGRESS)
                runCatching { nm.notify(NOTIF_ID_PRIMARY, buildSetupNotification(linuxState)) }
            } else {
                nm.cancel(NOTIF_ID_OMNI_PROGRESS)
                runCatching { nm.notify(NOTIF_ID_PRIMARY, buildOmniRouteNotification(omniStatus)) }
            }
        }
    }

    private fun LinuxInstallState.isActive(): Boolean =
        this is LinuxInstallState.Downloading ||
            this is LinuxInstallState.Extracting ||
            this is LinuxInstallState.Verifying ||
            this is LinuxInstallState.InstallingTools

    private fun buildSetupNotification(
        state: LinuxInstallState,
        placeholder: Boolean = false
    ): Notification {
        val title: String
        val body: String
        val progress: Int
        val indeterminate: Boolean

        when (state) {
            is LinuxInstallState.Downloading -> {
                val speed = if (state.speedBytesPerSec > 0L) {
                    String.format(Locale.US, " · %.1f MB/s", state.speedBytesPerSec / (1024f * 1024f))
                } else ""
                title = "Installing ${state.distro.displayName} (${state.overallPercent}%)"
                body = if (state.totalBytes > 0L) {
                    String.format(
                        Locale.US,
                        "Downloading %.1f / %.1f MB (%d%%)%s",
                        state.bytesRead / (1024f * 1024f),
                        state.totalBytes / (1024f * 1024f),
                        state.percent,
                        speed
                    )
                } else {
                    String.format(Locale.US, "Downloading %.1f MB%s", state.bytesRead / (1024f * 1024f), speed)
                }
                progress = state.overallPercent.coerceIn(0, 100)
                indeterminate = state.totalBytes <= 0L
            }
            is LinuxInstallState.Extracting -> {
                title = "Installing ${state.distro.displayName} (${state.overallPercent}%)"
                body = "${state.message} (${state.percent}%)"
                progress = state.overallPercent.coerceIn(0, 100)
                indeterminate = false
            }
            is LinuxInstallState.Verifying -> {
                title = "Verifying ${state.distro.displayName} (${state.overallPercent}%)"
                body = "Testing PRoot shell & permissions…"
                progress = state.overallPercent.coerceIn(0, 100)
                indeterminate = false
            }
            is LinuxInstallState.InstallingTools -> {
                title = "Installing Linux Packages (${state.overallPercent}%)"
                body = state.itemTitle
                progress = state.overallPercent.coerceIn(0, 100)
                indeterminate = false
            }
            else -> {
                title = if (placeholder) "Preparing Installer" else "Linux Setup"
                body = "Starting background installation…"
                progress = 0
                indeterminate = true
            }
        }

        val cancelPi = PendingIntent.getService(
            this,
            901,
            Intent(this, RuntimeInstallService::class.java).apply { action = ACTION_CANCEL_SETUP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, progress, indeterminate)
            .setContentIntent(openRoutePendingIntent(Routes.ONBOARDING, 911))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun buildOmniRouteNotification(status: OmniRouteStatus): Notification {
        val pct = status.progressPercent
        val title = if (pct != null) "Installing OmniRoute ($pct%)" else "Installing OmniRoute Gateway"
        val body = status.statusMessage ?: "Installing Node.js & OmniRoute in background…"

        val cancelPi = PendingIntent.getService(
            this,
            902,
            Intent(this, RuntimeInstallService::class.java).apply { action = ACTION_CANCEL_OMNIROUTE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, (pct ?: 0).coerceIn(0, 100), pct == null)
            .setContentIntent(openRoutePendingIntent(Routes.OMNIROUTE, 912))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun postResultNotification(notifId: Int, title: String, body: String, route: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        runCatching {
            val notif = NotificationCompat.Builder(this, CHANNEL_DONE_ID)
                .setSmallIcon(R.drawable.ic_stat_neuron)
                .setColor(0xFF4F46E5.toInt())
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(openRoutePendingIntent(route, notifId))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            notificationManager().notify(notifId, notif)
        }
    }

    private fun openRoutePendingIntent(route: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("navigate_to", route)
        }
        return PendingIntent.getActivity(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun startForegroundCompat(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(id, notification)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NeuronAI::RuntimeInstallWakeLock").apply {
                setReferenceCounted(false)
                acquire(20 * 60 * 1000L)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        observerJob?.cancel()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_PROGRESS_ID = "neuron_runtime_installs"
        private const val CHANNEL_DONE_ID = "neuron_runtime_install_done"
        private const val NOTIF_ID_PRIMARY = 4721
        private const val NOTIF_ID_OMNI_PROGRESS = 4722
        private const val NOTIF_ID_SETUP_DONE = 4723
        private const val NOTIF_ID_OMNI_DONE = 4724

        private const val ACTION_CANCEL_SETUP = "com.neuron.ai.runtime.CANCEL_SETUP"
        private const val ACTION_CANCEL_OMNIROUTE = "com.neuron.ai.runtime.CANCEL_OMNIROUTE"

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (mgr.getNotificationChannel(CHANNEL_PROGRESS_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_PROGRESS_ID,
                        "Runtime & Package Installs",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Live background progress bar for Linux packages and OmniRoute installation"
                        setShowBadge(false)
                    }
                )
            }
            if (mgr.getNotificationChannel(CHANNEL_DONE_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_DONE_ID,
                        "Setup Completions",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Alerts when background Linux or OmniRoute setup finishes or fails"
                    }
                )
            }
        }

        fun ensureRunning(context: Context?) {
            if (context == null) return
            runCatching {
                ensureChannels(context)
                val intent = Intent(context, RuntimeInstallService::class.java)
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
