package com.valoser.futacha.shared.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.notification.AppNotifications
import com.valoser.futacha.shared.notification.NotificationPost
import com.valoser.futacha.shared.notification.NotificationSeen
import com.valoser.futacha.shared.notification.notificationRetryDelayMillis
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AndroidThreadSaveForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var progressJob: Job? = null
    private var sessionWatchJob: Job? = null
    private var activeSessionId: String? = null
    private var lastStartId = 0

    /** Gemini 12-07 §3-1: replaceable so a test can refuse it as Android 15 does (P12-21). */
    internal var enterForeground: (Int, Notification) -> Unit = { id, notification -> startForeground(id, notification) }

    /** The app's notifications; replaceable so a test can make the system refuse a post. */
    internal var notifications: AppNotifications<Notification>? = null
    private fun notifications(): AppNotifications<Notification> = notifications ?: AppNotifications.of(this).also { notifications = it }

    /**
     * The progress and next-save notifications. A refused one is logged and its answer returned: thrown, it ended the
     * progress updates, or (switching to the next save) left the locks held; swallowed, the collector took a title the
     * app lock asked to hide as gone while the system still showed it.
     */
    private fun postProgress(notification: Notification): NotificationPost =
        notifications().post(NOTIFICATION_ID, notification).also { answer ->
            if (answer is NotificationPost.Refused) Logger.w(TAG, "The save notification could not be posted: ${answer.kind}")
        }
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastNotificationAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        lastStartId = startId
        // An extra that does not unparcel reads as no session (the same as a start without one), not a crash.
        val sessionId = runCatching { intent?.getStringExtra(EXTRA_SESSION_ID) }.getOrNull().orEmpty()
        when (intent?.action) {
            ACTION_CANCEL -> {
                // Cancel requests come from the notification through startService,
                // so no foreground promise is pending. The save's finally removes
                // the session and the removal watcher stops the service.
                AndroidProtectedThreadSaveRegistry.cancel(sessionId)
                stopIfIdle()
                return START_NOT_STICKY
            }
            ACTION_FINISH, ACTION_STOP -> {
                stopIfIdle()
                return START_NOT_STICKY
            }
        }

        // Every start request comes from startForegroundService. Android crashes
        // the app when such a service stops before calling startForeground, so go
        // foreground first, even when the save already finished and removed its
        // session before this command was delivered.
        val save = AndroidProtectedThreadSaveRegistry.get(sessionId)
        val currentId = activeSessionId
        val current = currentId?.let(AndroidProtectedThreadSaveRegistry::get)
        // What the foreground notification asks, read once: the collector starts from it, not from a later value. It
        // goes through the notification part (marked), so the collector can see whether the system shows it.
        val hiddenAtStart = detailsHidden
        val entered = notifications().postVia(
            NOTIFICATION_ID,
            when {
                save != null -> buildProgressNotification(sessionId, save.title, save.progress.value, hiddenAtStart)
                current != null -> buildProgressNotification(currentId, current.title, current.progress.value, hiddenAtStart)
                else -> buildFinishingNotification()
            },
            enterForeground
        )
        if (entered is NotificationPost.Refused) {
            // Android 15+ refuses a new dataSync foreground service once the
            // daily time limit is used up (ForegroundServiceStartNotAllowedException).
            // The save keeps running unprotected; do not crash the app over it.
            Logger.w(TAG, "Thread save foreground protection unavailable: ${entered.kind}")
            // P12-21: stopIfIdle() picked up this very save (still registered) and took the locks and the
            // notification without being in the foreground, and never stopped. Not in the foreground already for an
            // earlier save, the service just stops.
            if (activeSessionId == null) {
                releaseLocks()
                stopSelfResult(lastStartId)
            }
            return START_NOT_STICKY
        }
        when {
            save != null -> activate(sessionId, save, SaveNotificationAsked(hiddenAtStart, entered as? NotificationPost.Accepted))
            current != null -> Unit
            else -> stopIfIdle()
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ caps dataSync foreground services at 6 hours per 24 hours
     * and crashes the app (ForegroundServiceDidNotStopInTimeException) unless
     * the service stops within a few seconds of this callback. A save that is
     * still running this long is stuck, so cancel it, tell the user why, and
     * stop immediately. Lower API levels never call this.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        val interrupted = AndroidProtectedThreadSaveRegistry.cancelAll(THREAD_SAVE_TIMEOUT_REASON)
        activeSessionId = null
        progressJob?.cancel()
        progressJob = null
        sessionWatchJob?.cancel()
        sessionWatchJob = null
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        // With the latest start id, as stopIfIdle: a save asked just now (its start still queued) keeps the service, and
        // its start calls startForeground. A bare stopSelf ended it under that start, and Android then ended the app.
        val _ = stopSelfResult(lastStartId)
        if (interrupted > 0) {
            notifySaveInterrupted()
        }
    }

    override fun onDestroy() {
        progressJob?.cancel()
        sessionWatchJob?.cancel()
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    /** [start]: what the notification on screen was last asked to show, and the post that asked it. */
    private fun activate(sessionId: String, save: AndroidProtectedThreadSave, start: SaveNotificationAsked) {
        activeSessionId = sessionId
        acquireLocks()
        progressJob?.cancel()
        progressJob = scope.launch {
            collectSaveProgressNotifications(
                progress = save.progress,
                hidden = TitlesOutsideTheApp.hidden,
                start = start,
                nowMillis = SystemClock::elapsedRealtime,
                lastPostedAt = { lastNotificationAt },
                markPosted = { lastNotificationAt = it },
                seen = { post -> notifications().seen(NOTIFICATION_ID, post) }
            ) { progress, hidden ->
                postProgress(buildProgressNotification(sessionId, save.title, progress, hidden))
            }
        }
        sessionWatchJob?.cancel()
        sessionWatchJob = scope.launch {
            // The wake lock's time limit (a guard against a lock left behind) is started again while this save runs:
            // a save past the first 3 hours went on without it, the CPU free to sleep under the download.
            val renewing = launch {
                while (true) {
                    delay(WAKE_LOCK_RENEW_MS)
                    acquireLocks()
                }
            }
            AndroidProtectedThreadSaveRegistry.sessions.first { sessionId !in it }
            renewing.cancel()
            if (activeSessionId == sessionId) activeSessionId = null
            stopIfIdle()
        }
    }

    /**
     * Stops only when no save is active. stopSelfResult with the latest start id
     * keeps the service alive when a newer start request is still queued; that
     * request will call startForeground again before anything can stop it.
     */
    private fun stopIfIdle() {
        val currentId = activeSessionId
        if (currentId != null && AndroidProtectedThreadSaveRegistry.get(currentId) != null) return
        val nextId = AndroidProtectedThreadSaveRegistry.sessions.value.keys.firstOrNull()
        val next = nextId?.let(AndroidProtectedThreadSaveRegistry::get)
        if (next != null) {
            val hidden = detailsHidden
            val shown = postProgress(buildProgressNotification(nextId, next.title, next.progress.value, hidden))
            activate(nextId, next, SaveNotificationAsked(hidden, shown as? NotificationPost.Accepted))
            return
        }
        activeSessionId = null
        progressJob?.cancel()
        progressJob = null
        sessionWatchJob?.cancel()
        sessionWatchJob = null
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastStartId)
    }

    private fun createChannel() {
        notificationManager().createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "スレ保存", NotificationManager.IMPORTANCE_LOW).apply {
                description = THREAD_SAVE_NOTIFICATION_CHANNEL_DESCRIPTION
            }
        )
    }

    private fun buildProgressNotification(
        sessionId: String,
        title: String,
        progress: SaveProgress?,
        // No default: each post says whether the title is left out (the app lock), and remembers what it posted.
        detailsHidden: Boolean,
    ): Notification {
        val percent = progress?.getOverallProgressPercentage()?.coerceIn(0, 100) ?: 0
        val cancelIntent = PendingIntent.getService(
            this,
            sessionId.hashCode(),
            threadSaveCancelIntent(this, sessionId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("スレを保存中")
            // P12-14: with the app lock on, the thread's title is not posted (as the continue-reading shortcut).
            .setContentText(if (detailsHidden) null else title.ifBlank { progress?.currentItem.orEmpty() })
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("スレを保存中")
                    .build()
            )
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, progress == null)
            .addAction(Notification.Action.Builder(null, "キャンセル", cancelIntent).build())
            .build()
    }

    private fun buildFinishingNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("スレ保存を終了しています")
            .setOnlyAlertOnce(true)
            .build()

    private fun acquireLocks() {
        val _ = runCatching {
            val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply { setReferenceCounted(false) }
            wakeLock = lock
            // Not counted: taking it again (the next save, a renewal) starts its time limit again, as one hold.
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
        // Phase 14 11-D5: WIFI_MODE_FULL_HIGH_PERF does nothing from Android 14 (API 34, deprecated as
        // "non-functional"), and the low-latency mode is for a screen-on foreground app, not a download; so the
        // Wi-Fi lock is taken only where it still works. The partial wake lock keeps the CPU up on every version.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) acquireWifiLock()
    }

    private fun acquireWifiLock() {
        val _ = runCatching {
            @Suppress("DEPRECATION")
            if (wifiLock?.isHeld != true) wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WAKE_LOCK_TAG)
                ?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }
    }

    private fun releaseLocks() {
        val _ = runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        val _ = runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        wakeLock = null
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun notifySaveInterrupted() {
        val answer = notifications().post(
            NOTIFICATION_ID_DONE,
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("スレ保存を中断しました")
                .setContentText(THREAD_SAVE_TIMEOUT_REASON)
                .setAutoCancel(true)
                .build()
        )
        // Nothing else to tell: the save is already cancelled with its reason.
        if (answer is NotificationPost.Refused) Logger.w(TAG, "The interrupted notification could not be posted: ${answer.kind}")
    }

    companion object {
        const val ACTION_START = "com.valoser.futacha.action.THREAD_SAVE_START"
        const val ACTION_CANCEL = "com.valoser.futacha.action.THREAD_SAVE_CANCEL"
        const val ACTION_FINISH = "com.valoser.futacha.action.THREAD_SAVE_FINISH"
        const val ACTION_STOP = "com.valoser.futacha.action.THREAD_SAVE_STOP"
        const val EXTRA_SESSION_ID = "thread_save_session_id"

        /**
         * P12-14: set by the app while its lock is set; the progress notification then leaves out the title. Gemini
         * 12-07 M-10: hidden until the app has read whether the lock is set (a save started first showed the title).
         */
        val detailsHidden: Boolean
            get() = TitlesOutsideTheApp.hidden.value

        /**
         * [detailsHidden] as a flow: the shown progress notification is posted again when it changes (audit 2026-12-08
         * G27: setting the lock mid-save left the title there while the progress stood still). True until read.
         */
        internal val detailsHiddenFlow: StateFlow<Boolean> = TitlesOutsideTheApp.hidden
        private const val CHANNEL_ID = "thread_save"
        private const val NOTIFICATION_ID = 4101
        private const val NOTIFICATION_ID_DONE = 4102
        private const val WAKE_LOCK_TIMEOUT_MS = 10_800_000L
        /** Well inside [WAKE_LOCK_TIMEOUT_MS], so a late renewal (a busy main thread) still finds the lock held. */
        private const val WAKE_LOCK_RENEW_MS = 3_600_000L
        private const val WAKE_LOCK_TAG = "futacha:threadsave"
        private const val TAG = "ThreadSaveService"
        private const val THREAD_SAVE_TIMEOUT_REASON = "スレ保存が端末の実行時間制限に達したため中断しました"

        /** The words of the note a save leaves: 「完了」 only for one that saved everything. */
        internal fun endedNoteWords(end: ProtectedSaveEnd): Pair<String, String> = when (end) {
            ProtectedSaveEnd.SAVED -> "スレ保存完了" to "保存が完了しました"
            ProtectedSaveEnd.PARTLY -> "スレ保存完了（一部を除く）" to "保存できなかった物があります。アプリで確認してください"
            ProtectedSaveEnd.NOT_SAVED -> "スレを保存できませんでした" to "アプリで確認してください"
        }

        internal fun notifySaveEnded(context: Context, end: ProtectedSaveEnd) {
            val (title, text) = endedNoteWords(end)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "スレ保存", NotificationManager.IMPORTANCE_LOW).apply {
                    description = THREAD_SAVE_NOTIFICATION_CHANNEL_DESCRIPTION
                }
            )
            val answer = AppNotifications.of(context).post(
                NOTIFICATION_ID_DONE,
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(
                        if (end == ProtectedSaveEnd.NOT_SAVED) android.R.drawable.stat_notify_error
                        else android.R.drawable.stat_sys_download_done
                    )
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .build()
            )
            // A note the system refuses has nothing left to do: the save has ended, and the app says how when it is opened.
            if (answer is NotificationPost.Refused) Logger.w(TAG, "The done notification could not be posted: ${answer.kind}")
        }
    }
}

const val THREAD_SAVE_NOTIFICATION_CHANNEL_DESCRIPTION =
    "スレッドをzipに保存している間だけ表示されます"

/** What the save notification was last asked to show ([hidden]: the title left out), and the post that asked it, if taken. */
internal data class SaveNotificationAsked(val hidden: Boolean, val post: NotificationPost.Accepted?)

/**
 * Posts the save's progress notification from [progress] and [hidden] (the app lock's "leave the title out"): progress
 * at most once per [intervalMillis] as before, and at once when what the notification is seen to show differs from what
 * [hidden] asks, so a lock set mid-save takes the title off even while the progress stands still (audit 2026-12-08 G27).
 *
 * What is shown is only what the system is seen to show: a post that changes [hidden] is checked [settleMillis] after the
 * system took it ([seen]), because Android drops an update of an app that updates too fast without an error, and applies
 * a post a little later. A post not seen ([NotificationSeen.OTHER], [NotificationSeen.UNKNOWN]), or refused, is made
 * again after [retryDelayMillis], whether or not progress comes, until it is seen or [hidden] changes again. A
 * notification seen gone (the person removed it) shows no title either, and is not brought back for it. [start] is the
 * foreground notification's post, checked the same way before anything is posted again. A progress tick that keeps
 * [hidden] as seen is posted once, as before. Once the system took a post that changes [hidden], what it shows is not
 * known until that post is seen: a change back meanwhile is posted at once, never held to the progress interval.
 * Seeing and posting again go on whatever the progress does: only a change of [hidden] restarts them (each tick
 * restarted them before, so progress moving faster than [settleMillis] kept a dropped hide from ever being made again).
 */
internal suspend fun <P : Any> collectSaveProgressNotifications(
    progress: Flow<P?>,
    hidden: Flow<Boolean>,
    start: SaveNotificationAsked,
    nowMillis: () -> Long,
    lastPostedAt: () -> Long,
    markPosted: (Long) -> Unit,
    intervalMillis: Long = SAVE_PROGRESS_NOTIFICATION_INTERVAL_MS,
    settleMillis: Long = SAVE_NOTIFICATION_SETTLE_MS,
    retryDelayMillis: (attempt: Int) -> Long = ::notificationRetryDelayMillis,
    seen: (NotificationPost.Accepted) -> NotificationSeen,
    post: (P?, Boolean) -> NotificationPost
) {
    // What the system was seen to show (null: not seen yet), and the newest taken post not yet seen.
    var seenHidden: Boolean? = null
    var unseen: SaveNotificationAsked? = start.takeIf { it.post != null }
    // After [settleMillis], whether the system shows [asked]'s post (or nothing): then that is what is shown.
    suspend fun settled(asked: SaveNotificationAsked): Boolean {
        delay(settleMillis)
        return when (seen(asked.post ?: return false)) {
            NotificationSeen.SHOWN, NotificationSeen.GONE -> {
                seenHidden = asked.hidden
                unseen = null
                true
            }
            NotificationSeen.OTHER, NotificationSeen.UNKNOWN -> false
        }
    }
    coroutineScope {
        // The newest progress, read when a post is made. Progress moves many times a second (each post converted, each
        // file fetched): as a key of the loop below, every tick cancelled the settle wait and the retries, so the start
        // was never seen (the progress stood still) and a hide the system dropped was never made again.
        val latest = progress.stateIn(this)
        // Only a change of [hidden] restarts the work: a change back meanwhile is posted at once.
        hidden.distinctUntilChanged().collectLatest { hiddenNow ->
            if (seenHidden != hiddenNow) {
                // A post of this very state may be on its way: see it before posting again.
                val alreadySeen = unseen?.takeIf { it.hidden == hiddenNow }?.let { settled(it) } == true
                var attempt = 0
                while (!alreadySeen) {
                    markPosted(nowMillis())
                    val answer = post(latest.value, hiddenNow)
                    if (answer is NotificationPost.Accepted) {
                        val asked = SaveNotificationAsked(hiddenNow, answer)
                        unseen = asked
                        // The system took a post of the other state: it may show it already, or later. What was seen is
                        // no longer known until this post is seen (a lock set again before then waited for the progress
                        // interval, and a progress standing still left the title shown).
                        seenHidden = null
                        if (settled(asked)) break
                    }
                    delay(retryDelayMillis(attempt++))
                }
            }
            // Shown as asked: each progress tick is posted, no more often than [intervalMillis].
            latest.collect { current ->
                if (current == null || nowMillis() - lastPostedAt() < intervalMillis) return@collect
                markPosted(nowMillis())
                val _ = post(current, hiddenNow) // a tick of what is shown already; a lost one is replaced by the next
            }
        }
    }
}

/** How long the system is given to apply a post before it is looked for among what it shows. */
internal const val SAVE_NOTIFICATION_SETTLE_MS = 1_000L

internal const val SAVE_PROGRESS_NOTIFICATION_INTERVAL_MS = 700L

/**
 * The cancel button's intent for one save. The save's id is its data, so two saves are two pending intents whatever their
 * request codes: the code is the id's hash, and two ids with the same hash shared one intent, whose extras the later
 * save replaced (FLAG_UPDATE_CURRENT), so the first save's button cancelled the second.
 */
internal fun threadSaveCancelIntent(context: android.content.Context, sessionId: String): Intent =
    Intent(context, AndroidThreadSaveForegroundService::class.java).apply {
        action = AndroidThreadSaveForegroundService.ACTION_CANCEL
        data = android.net.Uri.Builder().scheme("futacha-save").opaquePart(sessionId).build()
        putExtra(AndroidThreadSaveForegroundService.EXTRA_SESSION_ID, sessionId)
    }
