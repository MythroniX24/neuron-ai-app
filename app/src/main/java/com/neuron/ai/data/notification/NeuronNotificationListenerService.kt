package com.neuron.ai.data.notification

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import com.neuron.ai.data.db.CapturedNotificationEntity
import com.neuron.ai.data.db.NeuronDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Opt-in Notification Listener (#10) that buffers recent notifications into Room
 * when the user grants Android Notification Access, enabling clean daily digests
 * and priority message summaries without exposing data to external servers unless queried.
 */
class NeuronNotificationListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        val pkg = item.packageName ?: return
        if (pkg == applicationContext.packageName || pkg == "android" || pkg == "com.android.systemui") {
            return
        }
        val notif = item.notification ?: return
        // Skip silent ongoing progress bars (downloads, foreground service tickers)
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val appName = runCatching {
            val pm = applicationContext.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))

        val category = classifyNotification(title, text, notif.category)
        val entity = CapturedNotificationEntity(
            id = "${pkg}:${item.id}:${item.postTime}",
            packageName = pkg,
            appName = appName,
            title = title.take(160),
            text = text.take(500),
            category = category,
            postedAtEpochMs = item.postTime
        )
        scope.launch {
            runCatching {
                val dao = NeuronDatabase.get(applicationContext).notificationLogDao()
                dao.upsert(entity)
                dao.pruneOld()
            }
        }
    }

    companion object {
        private val OTP_REGEX = Regex("""(?i)\b(otp|verification code|one[- ]time|2fa|pin is)\b""")
        private val PROMO_REGEX = Regex("""(?i)\b(sale|discount|% off|offer|cashback|newsletter|deal)\b""")

        fun classifyNotification(title: String, text: String, androidCategory: String?): String {
            val combined = "$title $text"
            return when {
                OTP_REGEX.containsMatchIn(combined) -> "OTP/Security"
                PROMO_REGEX.containsMatchIn(combined) || androidCategory == Notification.CATEGORY_PROMO -> "Promo"
                androidCategory == Notification.CATEGORY_MESSAGE ||
                    androidCategory == Notification.CATEGORY_EMAIL ||
                    androidCategory == Notification.CATEGORY_CALL -> "Personal/Message"
                else -> "General"
            }
        }

        fun isAccessEnabled(context: Context): Boolean =
            runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(context)
                    .contains(context.packageName)
            }.getOrDefault(false)

        fun notificationListenerSettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                putExtra(
                    ":settings:fragment_args_key",
                    ComponentName(context, NeuronNotificationListenerService::class.java).flattenToString()
                )
            }
    }
}
