package com.valoser.futacha.wear.live

import androidx.core.content.edit
import android.annotation.SuppressLint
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
import androidx.core.content.ContextCompat
import com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_KEY
import com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_PREFS
import com.valoser.futacha.shared.watch.nextWatchAlertNotificationId
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.wear.R
import com.valoser.futacha.wear.WearMainActivity

/**
 * The phone sends at most this many matches (WatchSyncManager WATCH_ALERT_MAX_MATCHES). A phone before 11-9 sends no
 * total, so a full list from it means "this many or more" (audit 73: the watch said 8 when the phone matched 163).
 */
internal const val WATCH_ALERT_RECEIVED_MATCHES_CAP = 8

/** [total] is the phone's full count when it sends one (11-9); without it a full list means "this many or more". */
internal fun watchAlertTitle(count: Int, total: Int? = null): String = when {
    total != null && total > 1 -> "監視ワードに $total 件一致"
    total != null -> "監視ワードに一致"
    count <= 1 -> "監視ワードに一致"
    count >= WATCH_ALERT_RECEIVED_MATCHES_CAP -> "監視ワードに $count 件以上一致"
    else -> "監視ワードに $count 件一致"
}

object WatchAlertNotifier {
    // canPostNotifications() performs the runtime permission check before this
    // call. Keep the suppression local because lint cannot follow that helper
    // through NotificationManagerCompat.
    @SuppressLint("MissingPermission")
    fun notify(context: Context, alert: WatchAlert) {
        val appContext = context.applicationContext
        if (alert.matches.isEmpty() || !canPostNotifications(appContext)) return
        ensureChannel(appContext)
        val first = alert.matches.first()
        val title = watchAlertTitle(alert.matches.size, alert.totalMatches)
        val body = if (alert.matches.size == 1 && (alert.totalMatches ?: 1) <= 1) {
            "${first.boardName}: ${first.title}"
        } else {
            "${first.boardName}: ${first.title} ほか"
        }
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_futacha)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            // P12-14: a lock screen that hides private content shows only the count.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(appContext, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_futacha)
                    .setContentTitle(title)
                    .build()
            )
            // Tapping the alert opens the watch app (it did nothing before).
            .setContentIntent(buildContentIntent(appContext))
            .setAutoCancel(true)
            .build()
        // Each alert keeps its own id (like the phone), so a second one does not replace the first unseen.
        NotificationManagerCompat.from(appContext).notify(nextNotificationId(appContext), notification)
    }

    private fun buildContentIntent(context: Context): PendingIntent {
        val intent = Intent(context, WearMainActivity::class.java)
            // No NEW_TASK: PendingIntent.getActivity starts a task itself (lint WearRecents).
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun canPostNotifications(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureChannel(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "監視ワード",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "スマホ側で検知した監視ワード一致を通知します"
            }
        )
    }

    internal const val CHANNEL_ID = "watch_alerts"
    private val notificationIdLock = Any()

    /** The epoch second or the next free id; the last one is kept across process restarts (audit 72). */
    internal fun nextNotificationId(context: Context, nowMillis: Long = System.currentTimeMillis()): Int =
        synchronized(notificationIdLock) {
            val prefs = context.applicationContext.getSharedPreferences(WATCH_ALERT_NOTIFICATION_ID_PREFS, Context.MODE_PRIVATE)
            val next = nextWatchAlertNotificationId(nowMillis, prefs.getInt(WATCH_ALERT_NOTIFICATION_ID_KEY, 0))
            prefs.edit(commit = true) { putInt(WATCH_ALERT_NOTIFICATION_ID_KEY, next) }
            next
        }
}
