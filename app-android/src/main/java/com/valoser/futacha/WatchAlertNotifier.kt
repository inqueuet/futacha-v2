package com.valoser.futacha

import androidx.core.content.edit
import androidx.core.net.toUri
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
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch

internal class WatchAlertNotifier(
    private val context: Context,
    /** P12-14: with the app lock on, no board or thread title is posted (as the continue-reading shortcut). */
    private val detailsHidden: () -> Boolean = { appLockSet(context) },
) {
    /** An id of its own for one run's alert (posted again under it by [notifyAlongsideWatchSend]). */
    fun newNotificationId(): Int = nextNotificationId(context)

    /** Whether the alert leaves out the boards and titles (the app lock is set, or could not be read). */
    fun hidesDetails(): Boolean = detailsHidden()

    // canNotify() performs the runtime POST_NOTIFICATIONS check. The lint
    // checker cannot follow that helper through NotificationManagerCompat, so
    // keep the suppression local to this guarded notification boundary.
    /**
     * [watchShowsItsOwn]: the caller also sent the watch its own alert (WatchSyncManager.sendWatchAlert), so a watch
     * with the app leaves this one out of bridging (12-7(b)). Gemini 12-07 H-07: only that caller says so; every other
     * run (としあき(仮), ふたばー風, ふたったー風, the shared patrol) sends nothing to the watch, and its alert is bridged.
     */
    @SuppressLint("MissingPermission")
    fun notifyMatches(
        entries: List<CatalogWatchAlertMatch>,
        watchShowsItsOwn: Boolean = false,
        notificationId: Int = nextNotificationId(context),
    ): Boolean {
        val notificationManager = NotificationManagerCompat.from(context)
        if (entries.isEmpty() || !canNotify() || !notificationManager.areNotificationsEnabled()) {
            return false
        }
        ensureChannel()
        val first = entries.first()
        val title = if (entries.size == 1) {
            "監視ワードに一致しました"
        } else {
            "監視ワードに ${entries.size} 件一致しました"
        }
        val hidden = detailsHidden()
        val body = when {
            hidden -> WATCH_ALERT_HIDDEN_BODY
            entries.size == 1 -> "${first.boardName}: ${first.title}"
            else -> "${first.boardName}: ${first.title} ほか"
        }
        // Every run posts under its own id ([notificationId]), so a later run never replaces the
        // previous one before the user saw it, and each match is listed (the
        // ledger records all of them as notified).
        val style = NotificationCompat.InboxStyle()
            .setBigContentTitle(title)
        if (!hidden) entries.take(MAX_INBOX_LINES).forEach { style.addLine("${it.boardName}: ${it.title}") }
        if (!hidden && entries.size > MAX_INBOX_LINES) {
            style.setSummaryText("ほか ${entries.size - MAX_INBOX_LINES} 件")
        }
        // P12-14: a lock screen that hides private content shows this, without the board or the thread.
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .build()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(if (hidden) null else style)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setContentIntent(contentPendingIntent(notificationId, entries))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        // 12-7(b): a watch with the app shows its own alert and leaves this tag out of bridging.
        if (watchShowsItsOwn) {
            builder.extend(NotificationCompat.WearableExtender().setBridgeTag(com.valoser.futacha.shared.watch.WATCH_ALERT_BRIDGE_TAG))
        }
        val notification = builder.build()

        return runCatching {
            notificationManager.notify(notificationId, notification)
        }.isSuccess
    }

    /**
     * Whether notifications are turned off by the user (runtime permission or app
     * setting). Retrying such a match later cannot deliver it either.
     */
    fun isDeliveryDisabled(): Boolean =
        !canNotify() || !NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun canNotify(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    /** One match opens its thread; several matches just resume the app. */
    private fun contentPendingIntent(
        requestCode: Int,
        entries: List<CatalogWatchAlertMatch>
    ): PendingIntent {
        val threadIntent = entries.singleOrNull()?.let { match ->
            watchAlertThreadUrl(match.boardUrl, match.threadId)
                ?.let { url -> buildWatchAlertThreadContentIntent(context, url) }
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            threadIntent ?: buildWatchAlertContentIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "監視ワード",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "監視ワードに一致した新着スレを通知します"
            }
        )
    }

    private companion object {
        const val WATCH_ALERT_HIDDEN_BODY = "アプリを開いて確認してください"

        /**
         * Whether the app lock is set. Read from the preference (a worker may post before the app's collectors ran);
         * a store that cannot be read in time counts as set, so a title is never shown by mistake.
         */
        fun appLockSet(context: Context): Boolean {
            val store = (context.applicationContext as? FutachaApplication)?.let { runCatching { it.appStateStore }.getOrNull() }
                ?: return true
            return runCatching {
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(APP_LOCK_READ_TIMEOUT_MILLIS) {
                        store.appLockPasswordHash.first().let { !it.isNullOrBlank() }
                    }
                }
            }.getOrNull() ?: true
        }

        const val APP_LOCK_READ_TIMEOUT_MILLIS = 2_000L
        const val CHANNEL_ID = "watch_alerts"
        const val MAX_INBOX_LINES = 5
        private val notificationIdLock = Any()

        /**
         * Seconds since the epoch, distinct per run and never the fixed id of older versions; the last one is kept
         * across process restarts (audit 72), as the content intent's request code uses it too.
         */
        fun nextNotificationId(context: android.content.Context): Int = synchronized(notificationIdLock) {
            val prefs = context.applicationContext.getSharedPreferences(
                com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_PREFS, android.content.Context.MODE_PRIVATE
            )
            val next = com.valoser.futacha.shared.watch.nextWatchAlertNotificationId(
                System.currentTimeMillis(),
                prefs.getInt(com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_KEY, 0)
            )
            prefs.edit(commit = true) { putInt(com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_KEY, next) }
            next
        }
    }
}

/**
 * The thread page a single watch match points at, in the form MainActivity
 * accepts as an external thread link (a trusted 2chan host and
 * `/<board>/res/<number>.htm`); null when it cannot be built safely.
 */
internal fun watchAlertThreadUrl(boardUrl: String, threadId: String): String? {
    com.valoser.futacha.shared.classic.aimogeWatchThreadUrlOf(boardUrl, threadId)?.let { return it }
    if (threadId.isEmpty() || !threadId.all { it in '0'..'9' }) return null
    val trimmed = boardUrl.trim().substringBefore('#').substringBefore('?')
    val scheme = listOf("https://", "http://").firstOrNull { trimmed.startsWith(it, ignoreCase = true) }
        ?: return null
    val rest = trimmed.substring(scheme.length)
    val host = rest.substringBefore('/').substringBefore(':')
    if (!isTrustedFutabaDeepLinkHost(host)) return null
    val path = rest.substringAfter('/', "")
    // A board URL may end in a page (futaba.php / futaba.htm) rather than a directory.
    val dir = if (path.substringAfterLast('/').contains('.')) path.substringBeforeLast('/', "") else path
    val board = dir.trim('/')
    if (board.isEmpty() || board.contains("/res")) return null
    return "$scheme$host/$board/res/$threadId.htm"
}

/** Opens one thread through the same external-link path a 2chan link would take. */
internal fun buildWatchAlertThreadContentIntent(context: Context, threadUrl: String): Intent =
    Intent(Intent.ACTION_VIEW, threadUrl.toUri(), context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

/**
 * A watch alert is profile-neutral: tapping an old Modern notification may resume
 * the current root, but must not carry a profile override or replay a thread URL.
 */
internal fun buildWatchAlertContentIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

/**
 * Gemini 12-07 r2 R2-M07: the phone's alert stays off a watch only while the watch's own alert is on its way ([send]);
 * when that send fails (the watch out of reach, an error, the run stopped), the same notification is posted again
 * without the bridge tag, so the watch shows the phone's (setOnlyAlertOnce: the phone does not alert twice).
 */
internal fun notifyAlongsideWatchSend(send: kotlinx.coroutines.Deferred<Boolean>?, post: (watchShowsItsOwn: Boolean) -> Boolean): Boolean {
    val notified = post(send != null)
    if (notified && send != null) {
        send.invokeOnCompletion { cause ->
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            val delivered = cause == null && runCatching { send.getCompleted() }.getOrDefault(false)
            // The phone's own alert, once more after the watch missed it: a refused post has nothing left to tell.
            if (!delivered) {
                val _ = runCatching { post(false) }
            }
        }
    }
    return notified
}
