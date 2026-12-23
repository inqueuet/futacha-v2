@file:MustUseReturnValues

package com.valoser.futacha

import com.valoser.futacha.shared.watch.WatchAlertIds
import androidx.core.content.edit
import androidx.core.net.toUri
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
import com.valoser.futacha.shared.notification.AppNotifications
import com.valoser.futacha.shared.notification.NotificationPost
import com.valoser.futacha.shared.notification.AlertTitlesHidden
import com.valoser.futacha.shared.notification.LockedAlertTitles
import com.valoser.futacha.shared.notification.RecentAlerts
import android.app.Notification

internal class WatchAlertNotifier(
    context: Context,
    /** Where each alert's id comes from: kept on disk before it is given. */
    private val ids: WatchAlertIds = WatchAlertIds.of(context),
    /** P12-14: with the app lock on, no board or thread title is posted (as the continue-reading shortcut). */
    private val detailsHidden: () -> Boolean = { appLockSet(context) },
) {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    /** The app's notifications (posts answer whether the system took them). */
    val notifications: AppNotifications<Notification> by lazy { AppNotifications.of(context) }

    /** Keeps the titles off once the app lock is set, against an alert posted at any moment ([afterPost], [hideShownDetails]). */
    private val titles: LockedAlertTitles<Notification> by lazy {
        LockedAlertTitles(notifications, detailsHidden, ::hiddenCopyOf, recentAlerts, afterPostScope)
    }

    /** After every post of an alert: one built before the app lock was set and posted after it loses its titles. */
    fun afterPost(id: Int, answer: NotificationPost, posted: Notification) = titles.posted(id, answer, posted)

    /**
     * An id of its own for one run's alert (posted again under it by [notifyAlongsideWatchSend]), kept on disk before it
     * is given; a failure when it could not be kept (then nothing is posted).
     */
    suspend fun newNotificationId(): Result<Int> = ids.issue()

    /** Whether the alert leaves out the boards and titles (the app lock is set, or could not be read). */
    fun hidesDetails(): Boolean = detailsHidden()

    // buildMatches checks POST_NOTIFICATIONS (canNotify) before anything is posted through AppNotifications.
    /**
     * [watchShowsItsOwn]: the caller also sent the watch its own alert (WatchSyncManager.sendWatchAlert), so a watch
     * with the app leaves this one out of bridging (12-7(b)). Gemini 12-07 H-07: only that caller says so; every other
     * run (としあき(仮), ふたばー風, ふたったー風, the shared patrol) sends nothing to the watch, and its alert is bridged.
     */
    suspend fun notifyMatches(
        entries: List<CatalogWatchAlertMatch>,
        watchShowsItsOwn: Boolean = false,
        /** null: a new one ([newNotificationId]); none kept means nothing posted. */
        notificationId: Int? = null,
    ): Boolean {
        val id = notificationId ?: newNotificationId().getOrElse { return false }
        val notification = buildMatches(entries, watchShowsItsOwn, id) ?: return false
        val answer = notifications.post(id, notification)
        afterPost(id, answer, notification)
        return answer is NotificationPost.Accepted
    }

    /**
     * Posts an alert with an id of its own, when the run is still the current one and the person still wants the alerts:
     * both are looked at after everything that takes time (the wait for a turn, the ledger, the id), right before [post].
     * Alerts turned off are recorded as told ([WatchAlertPosting.Unwanted]) and never come later. An id that could not be
     * kept, or a switch that could not be read (it throws), leaves the matches new for the next run.
     */
    suspend fun postWhileWanted(
        isCurrent: () -> Boolean,
        wanted: suspend () -> Boolean,
        post: suspend (notificationId: Int) -> Boolean,
    ): WatchAlertPosting {
        if (!isCurrent()) return WatchAlertPosting.NotPosted
        val id = newNotificationId().getOrElse { return WatchAlertPosting.NotPosted }
        if (!wanted()) return WatchAlertPosting.Unwanted
        if (!isCurrent()) return WatchAlertPosting.NotPosted
        return postingOf(post(id))
    }

    /** The alert for [entries], or null when nothing can be posted (no entries, notifications not allowed). */
    fun buildMatches(
        entries: List<CatalogWatchAlertMatch>,
        watchShowsItsOwn: Boolean,
        notificationId: Int,
    ): Notification? {
        if (entries.isEmpty() || !canNotify() || !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return null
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
        return builder.build()
    }

    /**
     * Posts again, without boards or titles, every watch-word alert still shown with them, while [detailsHidden]: the
     * alerts posted before the app lock was set (the lock is set later, or the app starts with it set) kept the thread
     * titles in the shade, the body and the expanded lines. Each keeps its id, its count title, what a tap opens and its
     * bridging, and makes no sound again. An alert already hidden, another channel's notification, or one removed
     * meanwhile is left as it is. The alerts this process posted lately are taken too, though the system may not show
     * them yet; a list the system cannot give is asked again, and a copy refused every time is removed instead
     * ([LockedAlertTitles.hideAll]).
     */
    suspend fun hideShownDetails(): AlertTitlesHidden = titles.hideAll()

    /** [shown] without boards or titles, or null when it is not a watch-word alert that shows them. */
    private fun hiddenCopyOf(shown: Notification): Notification? {
        val body = shown.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        if (!isWatchAlertWithTitles(shown.channelId, shown.flags, body)) return null
        val title = shown.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "監視ワードに一致しました"
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(WATCH_ALERT_HIDDEN_BODY)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(shown.publicVersion)
            .setContentIntent(shown.contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        NotificationCompat.WearableExtender(shown).bridgeTag?.let { tag ->
            builder.extend(NotificationCompat.WearableExtender().setBridgeTag(tag))
        }
        return builder.build()
    }

    /**
     * Whether notifications are turned off by the user (runtime permission or app
     * setting). Retrying such a match later cannot deliver it either.
     */
    fun isDeliveryDisabled(): Boolean =
        !canNotify() || !NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** What became of a post that was tried: [posted], or blocked by the person's setting, or to be tried again. */
    fun postingOf(posted: Boolean): WatchAlertPosting = when {
        posted -> WatchAlertPosting.Posted
        isDeliveryDisabled() -> WatchAlertPosting.Blocked
        else -> WatchAlertPosting.NotPosted
    }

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
        const val WATCH_ALERT_HIDDEN_BODY = WATCH_ALERT_COUNT_ONLY_BODY

        /** The alerts this process posted lately, for the lock's pass (the system shows a post a little later). */
        val recentAlerts = RecentAlerts<Notification>()

        /** Where a post's check after the lock runs: off the posting thread, for the life of the process. */
        val afterPostScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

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
        const val CHANNEL_ID = WATCH_ALERT_CHANNEL_ID
        const val MAX_INBOX_LINES = 5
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
internal fun <N> notifyAlongsideWatchSend(
    send: kotlinx.coroutines.Deferred<Boolean>?,
    notifications: AppNotifications<N>,
    notificationId: Int,
    /** Whether the run that found the matches is still the current one (no mode change, no newer run). */
    stillCurrent: () -> Boolean,
    /** After each post, with the answer and the content ([WatchAlertNotifier.afterPost]: the app lock set meanwhile). */
    afterPost: (answer: NotificationPost, posted: N) -> Unit,
    build: (watchShowsItsOwn: Boolean) -> N?,
): Boolean {
    val first = build(send != null) ?: return false
    val firstAnswer = notifications.post(notificationId, first)
    afterPost(firstAnswer, first)
    val notified = firstAnswer is NotificationPost.Accepted
    if (notified && send != null) {
        send.invokeOnCompletion { cause ->
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            val delivered = cause == null && runCatching { send.getCompleted() }.getOrDefault(false)
            if (!delivered) {
                // Posted again only while the alert is still shown and the run is current: one the person removed
                // (swiped, or tapped: it cancels itself), or one from before a mode change, is never brought back. A
                // refused or skipped post leaves the phone's alert as it was: nothing the person saw is lost.
                var rebuilt: N? = null
                val again = notifications.postAgainWhileShown(notificationId, stillCurrent) { build(false).also { rebuilt = it } }
                rebuilt?.let { afterPost(again, it) }
            }
        }
    }
    return notified
}

/**
 * What a delivery of watch-word matches came to. All but [NotPosted] record the matches as notified ([Unwanted]: the
 * person turned these alerts off before the post): notifications the
 * person turned off cannot be delivered by trying again, and trying sent the watch its alert at every run (one of the
 * three deliveries did not count it). [NotPosted] leaves them new for the next run. A delivery says which, so none can
 * leave the turned-off case out.
 */
enum class WatchAlertPosting { Posted, Blocked, Unwanted, NotPosted }

/**
 * Whether a notification the system shows is one of the phone's watch-word alerts that still shows boards or titles:
 * on the alerts' channel, not made count-only already, and not a group summary. The app posts no summary of its own:
 * the system groups an app's notifications under a summary of its own making (id Integer.MAX_VALUE, on the channel of
 * the notifications it groups). Taken for an alert, the lock's pass posted a count-only alert under the system's id
 * (seen on the emulator).
 */
internal fun isWatchAlertWithTitles(channelId: String?, flags: Int, body: String?): Boolean =
    channelId == WATCH_ALERT_CHANNEL_ID &&
        flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
        body != WATCH_ALERT_COUNT_ONLY_BODY

internal const val WATCH_ALERT_CHANNEL_ID = "watch_alerts"
internal const val WATCH_ALERT_COUNT_ONLY_BODY = "アプリを開いて確認してください"
