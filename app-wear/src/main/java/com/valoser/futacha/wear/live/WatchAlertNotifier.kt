package com.valoser.futacha.wear.live

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchAlertIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.notification.AppNotifications
import com.valoser.futacha.shared.notification.NotificationPost
import com.valoser.futacha.shared.notification.NotificationSeen
import com.valoser.futacha.shared.notification.LockedAlertTitles
import com.valoser.futacha.shared.notification.RecentAlerts
import kotlinx.coroutines.delay
import com.valoser.futacha.wear.R
import com.valoser.futacha.wear.WearLog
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
    // canPostNotifications() checks POST_NOTIFICATIONS before anything is posted through AppNotifications.
    /**
     * [shown]: called once the system shows the alert (not when it took the post: it may drop it, or apply it late), to
     * tell the phone; null when the phone did not ask (an older phone). Looked for [SHOWN_LOOKS] times, [SHOWN_PAUSE_MILLIS]
     * apart; not seen by then, the phone is not told, and bridges its own alert.
     */
    fun notify(context: Context, alert: WatchAlert, shown: (() -> Unit)? = null) {
        val appContext = context.applicationContext
        if (alert.matches.isEmpty() || !canPostNotifications(appContext)) return
        ensureChannel(appContext)
        val first = alert.matches.first()
        val title = watchAlertTitle(alert.matches.size, alert.totalMatches)
        // Detected before the phone said its lock was set: no boards or titles, even arriving now.
        val titlesHidden = titlesHiddenFor(alert.detectedAtMillis)
        val body = when {
            titlesHidden -> WATCH_ALERT_COUNT_ONLY_BODY
            alert.matches.size == 1 && (alert.totalMatches ?: 1) <= 1 -> "${first.boardName}: ${first.title}"
            else -> "${first.boardName}: ${first.title} ほか"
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
        // Each alert keeps its own id (like the phone), so a second one does not replace the first unseen. The id is
        // issued (and kept on disk) on its own queue, off the listener's thread; one that could not be kept is not used.
        alertScope.launch {
            WatchAlertIds.of(appContext).issue()
                .onSuccess { id ->
                    val notifications = AppNotifications.of(appContext)
                    val answer = notifications.post(id, notification)
                    // The phone's lock set while this was made: made count-only once shown (LockedAlertTitles).
                    titles(appContext).posted(id, answer, notification)
                    // The phone's alert is bridged to the watch when the watch has none of its own.
                    if (answer is NotificationPost.Refused) WearLog.w("WatchAlertNotifier", "The alert could not be posted: ${answer.kind}")
                    if (answer is NotificationPost.Accepted && shown != null && seenWithin(notifications, id, answer)) shown()
                }
                .onFailure { WearLog.w("WatchAlertNotifier", "The alert was not posted: no id could be kept (${it::class.simpleName})") }
        }
    }

    private suspend fun seenWithin(notifications: AppNotifications<android.app.Notification>, id: Int, post: NotificationPost.Accepted): Boolean {
        repeat(SHOWN_LOOKS) { look ->
            if (notifications.seen(id, post) == NotificationSeen.SHOWN) return true
            if (look < SHOWN_LOOKS - 1) delay(SHOWN_PAUSE_MILLIS)
        }
        return false
    }

    /**
     * The phone clock up to which alerts show no titles: set when the phone says its app lock is set
     * ([hideShownTitles]), cleared by an alert detected after it (the lock was taken off since). Kept in memory only:
     * the phone says it again when the watch comes back in reach.
     */
    @Volatile private var titlesHiddenUpTo: Long? = null

    @Synchronized
    private fun titlesHiddenFor(detectedAtMillis: Long): Boolean {
        val upTo = titlesHiddenUpTo ?: return false
        if (detectedAtMillis > upTo) {
            titlesHiddenUpTo = null
            return false
        }
        return true
    }

    private fun titlesHidden(): Boolean = titlesHiddenUpTo != null

    @Volatile private var lockedTitles: LockedAlertTitles<android.app.Notification>? = null

    private fun titles(context: Context): LockedAlertTitles<android.app.Notification> =
        lockedTitles ?: synchronized(this) {
            lockedTitles ?: LockedAlertTitles(
                AppNotifications.of(context), ::titlesHidden, { shown -> countOnlyCopyOf(context, shown) }, RecentAlerts(), alertScope,
            ).also { lockedTitles = it }
        }

    /**
     * The phone says its app lock is set ([com.valoser.futacha.shared.watch.WATCH_TITLES_HIDDEN_PATH]) at its clock
     * [phoneMillis]: every alert shown with titles, or about to be, becomes count-only, off the caller's thread.
     */
    fun hideShownTitles(context: Context, phoneMillis: Long) {
        val appContext = context.applicationContext
        synchronized(this) { titlesHiddenUpTo = maxOf(titlesHiddenUpTo ?: phoneMillis, phoneMillis) }
        alertScope.launch {
            val done = titles(appContext).hideAll()
            if (done.listUnreadable) WearLog.w("WatchAlertNotifier", "The shown alerts could not be listed; some may keep their titles")
        }
    }

    /** [shown] without boards or titles, or null when it is not a watch-word alert that shows them. */
    private fun countOnlyCopyOf(context: Context, shown: android.app.Notification): android.app.Notification? {
        val body = shown.extras?.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
        if (shown.channelId != CHANNEL_ID || shown.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0 || body == WATCH_ALERT_COUNT_ONLY_BODY) {
            return null
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_futacha)
            .setContentTitle(shown.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE))
            .setContentText(WATCH_ALERT_COUNT_ONLY_BODY)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(shown.publicVersion)
            .setContentIntent(shown.contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    /** What an alert says in place of boards and titles while the phone's app lock is set. */
    internal const val WATCH_ALERT_COUNT_ONLY_BODY = "スマホのアプリで確認してください"

    /** Up to 2 s for the system to show an alert before the phone is told it shows. */
    internal const val SHOWN_LOOKS = 10
    internal const val SHOWN_PAUSE_MILLIS = 200L

    /** The alerts' own lifetime: the listener's thread is free at once, and an alert in progress ends with the process. */
    private val alertJob = SupervisorJob()
    private val alertScope = CoroutineScope(alertJob + Dispatchers.Default)

    /** Waits for the alerts begun so far (for tests: the post happens off the caller's thread). */
    internal suspend fun awaitAlerts() = alertJob.children.toList().joinAll()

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
}
