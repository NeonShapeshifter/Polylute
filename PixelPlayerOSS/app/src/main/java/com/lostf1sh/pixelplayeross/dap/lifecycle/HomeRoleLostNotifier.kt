package com.lostf1sh.pixelplayeross.dap.lifecycle

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.volume.SafetyMaxRefusalNotifier
import timber.log.Timber

/** The two things the keeper needs from a notification, so it runs on the JVM with no device (B84). */
internal interface HomeRoleNotice {
    /** Whether a notification posted now could be seen: permission, the app's toggle and the channel. */
    fun canShow(): Boolean

    fun show()

    fun cancel()
}

/**
 * B84: "Polylute is no longer your home app", after an update took the role. Same manners as [com.lostf1sh.pixelplayeross.data.volume.FixedOutputNoticeNotifier]
 * and on the same existing channel ([SafetyMaxRefusalNotifier.CHANNEL_ID]): one quiet notification with one id, no sound, no vibration, no heads-up, and
 * nothing at all when notifications are off. Tapping it opens Polylute, whose resume is what asks for the role ([HomeRoleKeeper.onOpen]); it
 * stays until it is tapped, dismissed, or the role is back (an update is not something to miss in 30 seconds).
 */
internal class HomeRoleLostNotifier(private val context: Context) : HomeRoleNotice {

    override fun canShow(): Boolean {
        val appContext = context.applicationContext
        if (!canPost(appContext, NotificationManagerCompat.from(appContext))) return false
        val channel = appContext.getSystemService(NotificationManager::class.java)?.getNotificationChannel(SafetyMaxRefusalNotifier.CHANNEL_ID)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    // canShow() is the POST_NOTIFICATIONS check; lint cannot follow a guard through a helper.
    @SuppressLint("MissingPermission")
    override fun show() {
        val appContext = context.applicationContext
        val manager = NotificationManagerCompat.from(appContext)
        if (!canPost(appContext, manager)) return
        ensureChannel(appContext)
        val open = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.let {
            PendingIntent.getActivity(appContext, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notification = NotificationCompat.Builder(appContext, SafetyMaxRefusalNotifier.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_polylute)
            .setContentTitle(appContext.getString(R.string.home_role_lost_title))
            .setContentText(appContext.getString(R.string.home_role_lost_text))
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
            .onFailure { Timber.tag(TAG).w(it, "Unable to post the home role notice") }
    }

    override fun cancel() {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(NOTIFICATION_ID) }
    }

    private fun canPost(context: Context, manager: NotificationManagerCompat): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    // The same channel the other quiet notices use; created here too, so the order of the two does not matter.
    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(SafetyMaxRefusalNotifier.CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                SafetyMaxRefusalNotifier.CHANNEL_ID,
                context.getString(R.string.safety_max_notice_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
    }

    internal companion object {
        private const val TAG = "HomeRoleNotice"
        const val NOTIFICATION_ID = 0x5AFD
    }
}
