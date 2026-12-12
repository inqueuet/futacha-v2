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
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AndroidThreadSaveForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var progressJob: Job? = null
    private var sessionWatchJob: Job? = null
    private var activeSessionId: String? = null
    private var lastStartId = 0

    /** Gemini 12-07 §3-1: replaceable so a test can refuse it as Android 15 does (P12-21). */
    internal var enterForeground: (Int, Notification) -> Unit = { id, notification -> startForeground(id, notification) }

    /** Posts the progress notification; replaceable so a test can make the system refuse it. */
    internal var postNotification: (Int, Notification) -> Unit = { id, notification -> notificationManager().notify(id, notification) }

    /**
     * The progress and next-save notifications: one the system refuses is logged and skipped. Thrown, it ended the
     * progress updates, or (switching to the next save) left the locks held, and with no handler it crashed the app.
     */
    @Suppress("TooGenericExceptionCaught") // whatever the system throws for a notification, the save goes on
    private fun postNotificationSafely(notification: Notification) {
        try {
            postNotification(NOTIFICATION_ID, notification)
        } catch (refused: RuntimeException) {
            Logger.w(TAG, "The save notification could not be posted: ${refused::class.simpleName}")
        }
    }
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastNotificationAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        lastStartId = startId
        val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID).orEmpty()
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
        try {
            enterForeground(
                NOTIFICATION_ID,
                when {
                    save != null -> buildProgressNotification(sessionId, save.title, save.progress.value)
                    current != null -> buildProgressNotification(currentId, current.title, current.progress.value)
                    else -> buildFinishingNotification()
                }
            )
        } catch (e: RuntimeException) {
            // Android 15+ refuses a new dataSync foreground service once the
            // daily time limit is used up (ForegroundServiceStartNotAllowedException).
            // The save keeps running unprotected; do not crash the app over it.
            Logger.w(TAG, "Thread save foreground protection unavailable: ${e::class.simpleName}")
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
            save != null -> activate(sessionId, save)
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
        stopSelf()
        if (interrupted > 0) {
            val _ = runCatching { notifySaveInterrupted(this) }
        }
    }

    override fun onDestroy() {
        progressJob?.cancel()
        sessionWatchJob?.cancel()
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    private fun activate(sessionId: String, save: AndroidProtectedThreadSave) {
        activeSessionId = sessionId
        acquireLocks()
        progressJob?.cancel()
        progressJob = scope.launch {
            collectSaveProgressNotifications(
                progress = save.progress,
                hidden = detailsHiddenState,
                nowMillis = SystemClock::elapsedRealtime,
                lastPostedAt = { lastNotificationAt },
                markPosted = { lastNotificationAt = it }
            ) { progress, hidden ->
                postNotificationSafely(buildProgressNotification(sessionId, save.title, progress, hidden))
            }
        }
        sessionWatchJob?.cancel()
        sessionWatchJob = scope.launch {
            AndroidProtectedThreadSaveRegistry.sessions.first { sessionId !in it }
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
            postNotificationSafely(buildProgressNotification(nextId, next.title, next.progress.value))
            activate(nextId, next)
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
        detailsHidden: Boolean = AndroidThreadSaveForegroundService.detailsHidden
    ): Notification {
        val percent = progress?.getOverallProgressPercentage()?.coerceIn(0, 100) ?: 0
        val cancelIntent = PendingIntent.getService(
            this,
            sessionId.hashCode(),
            Intent(this, AndroidThreadSaveForegroundService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_SESSION_ID, sessionId)
            },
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
            if (wakeLock?.isHeld != true) wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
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
        var detailsHidden: Boolean
            get() = detailsHiddenState.value
            set(value) { detailsHiddenState.value = value }

        /**
         * [detailsHidden] as a flow: the shown progress notification is posted again when it changes (audit 2026-12-08
         * G27: setting the lock mid-save left the title there while the progress stood still).
         */
        private val detailsHiddenState = MutableStateFlow(true)
        internal val detailsHiddenFlow: StateFlow<Boolean> = detailsHiddenState.asStateFlow()
        private const val CHANNEL_ID = "thread_save"
        private const val NOTIFICATION_ID = 4101
        private const val NOTIFICATION_ID_DONE = 4102
        private const val WAKE_LOCK_TIMEOUT_MS = 10_800_000L
        private const val WAKE_LOCK_TAG = "futacha:threadsave"
        private const val TAG = "ThreadSaveService"
        private const val THREAD_SAVE_TIMEOUT_REASON = "スレ保存が端末の実行時間制限に達したため中断しました"

        private fun notifySaveInterrupted(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(
                NOTIFICATION_ID_DONE,
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("スレ保存を中断しました")
                    .setContentText(THREAD_SAVE_TIMEOUT_REASON)
                    .setAutoCancel(true)
                    .build()
            )
        }

        fun notifySaveDone(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "スレ保存", NotificationManager.IMPORTANCE_LOW).apply {
                    description = THREAD_SAVE_NOTIFICATION_CHANNEL_DESCRIPTION
                }
            )
            manager.notify(
                NOTIFICATION_ID_DONE,
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("スレ保存完了")
                    .setContentText("保存が完了しました")
                    .setAutoCancel(true)
                    .build()
            )
        }
    }
}

const val THREAD_SAVE_NOTIFICATION_CHANNEL_DESCRIPTION =
    "スレッドをzipに保存している間だけ表示されます"

/**
 * Posts the save's progress notification from [progress] and [hidden] (the app lock's "leave the title out"): progress
 * at most once per [intervalMillis] as before, and at once when [hidden] changes, so a lock set mid-save takes the
 * title off even while the progress stands still (audit 2026-12-08 G27).
 */
internal suspend fun <P : Any> collectSaveProgressNotifications(
    progress: Flow<P?>,
    hidden: Flow<Boolean>,
    nowMillis: () -> Long,
    lastPostedAt: () -> Long,
    markPosted: (Long) -> Unit,
    intervalMillis: Long = SAVE_PROGRESS_NOTIFICATION_INTERVAL_MS,
    post: (P?, Boolean) -> Unit
) {
    var postedHidden: Boolean? = null
    combine(progress, hidden) { p, h -> p to h }.collectLatest { (current, hiddenNow) ->
        val now = nowMillis()
        val hiddenChanged = postedHidden != null && hiddenNow != postedHidden
        if (postedHidden == null) postedHidden = hiddenNow
        if (!hiddenChanged && (current == null || now - lastPostedAt() < intervalMillis)) return@collectLatest
        markPosted(now)
        postedHidden = hiddenNow
        post(current, hiddenNow)
    }
}

internal const val SAVE_PROGRESS_NOTIFICATION_INTERVAL_MS = 700L
