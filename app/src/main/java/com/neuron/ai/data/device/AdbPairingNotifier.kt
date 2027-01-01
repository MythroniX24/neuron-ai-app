package com.neuron.ai.data.device

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.neuron.ai.MainActivity
import com.neuron.ai.R

/**
 * Interactive Wireless Debugging notification prompt (Shizuku-style inline reply).
 * Lets the user keep Android's "Pair device with pairing code" dialog open without
 * split-screen: pull down the notification shade and type the 6-digit code directly.
 */
object AdbPairingNotifier {

    const val CHANNEL_ID = "neuron_adb_pairing"
    const val NOTIFICATION_ID = 4401
    const val ACTION_SUBMIT_CODE = "com.neuron.ai.ADB_PAIRING_SUBMIT_CODE"
    const val ACTION_CANCEL = "com.neuron.ai.ADB_PAIRING_CANCEL"
    const val KEY_PAIRING_CODE = "adb_pairing_code"

    fun hasNotificationPermission(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "ADB Wireless Pairing",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Inline reply prompt for Android Wireless Debugging pairing codes"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    fun showSearchingOrReady(
        context: Context,
        pairHostPort: String?,
        connectHostPort: String?,
        feedbackMessage: String? = null
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannel(context)

        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel(
                if (pairHostPort != null) "6-digit pairing code"
                else "6-digit code (or port code)"
            )
            .build()

        val submitFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

        val submitIntent = Intent(context, AdbPairingReceiver::class.java).apply {
            action = ACTION_SUBMIT_CODE
        }
        val submitPending = PendingIntent.getBroadcast(context, 1, submitIntent, submitFlags)

        val cancelIntent = Intent(context, AdbPairingReceiver::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPending = PendingIntent.getBroadcast(
            context,
            2,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val openPending = PendingIntent.getActivity(
            context,
            3,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = when {
            feedbackMessage != null -> feedbackMessage
            pairHostPort != null -> "Pairing service found ($pairHostPort)"
            else -> "Searching for Wireless Debugging…"
        }
        val body = when {
            pairHostPort != null ->
                "Pull down and tap Enter Code to submit the 6-digit code while keeping Android's dialog open."
            connectHostPort != null ->
                "Connect endpoint $connectHostPort detected. Tap 'Pair device with pairing code' in Developer Options."
            else ->
                "Open Developer Options → Wireless debugging → Pair device with pairing code."
        }

        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Enter Pairing Code",
            submitPending
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_neuron)
            .setColor(0xFF4F46E5.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(replyAction)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", cancelPending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    fun showResult(context: Context, success: Boolean, title: String, detail: String) {
        if (!hasNotificationPermission(context)) return
        ensureChannel(context)
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val openPending = PendingIntent.getActivity(
            context,
            4,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_neuron)
            .setColor(0xFF4F46E5.toInt())
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    fun cancel(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }
}
