package com.valoser.futacha.shared.audio

import com.valoser.futacha.shared.util.closeEach
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Holds OS playback protection for a user-started speech session, including gaps between replies. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AndroidSpeechPlaybackService : Service() {
    private var latestStartId = 0
    private var stopping = false
    private val destroyed = CompletableDeferred<Unit>()
    /** 9-4: a media3 session over [ReadAloudPlayer]; what the notification, Bluetooth and the watch see. */
    private var mediaSession: MediaSession? = null
    private var player: ReadAloudPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var pausedForFocusLoss = false
    /** Paused for this app's own video with sound (L117); resumed when the video stops. */
    private var pausedForAppVideo = false
    /**
     * Headphones unplugged (L161): the reading stops, as a player stops rather than going on through the speaker, and
     * as iOS does on that route change. Also when it was paused for this app's video, which pauses for the same event,
     * so the reading does not come back through the speaker once the video lets it go.
     */
    private var noisyReceiver: android.content.BroadcastReceiver? = null
    /**
     * Phase 9 follow-up: every lease is closed but a reader is still registered (ふたちゃ and 互換 close theirs when
     * paused). The session and notification stay, so the reading can be resumed from the notification, the lock
     * screen, Bluetooth or the watch; the wake lock, the audio focus and the noisy receiver are let go. The service
     * stays in the foreground (as media3's own service does for its default 10 minutes), so a resume that starts a
     * new lease never has to start a foreground service from the background. Ends after [PAUSED_HOLD_MILLIS], on
     * stop or a swipe of the notification, or when the reader goes away.
     */
    private var holdingPaused = false
    /** startForeground has run and the service has not begun to stop. */
    private var inForeground = false
    private val endPausedHold = Runnable { if (holdingPaused) finishPlayback() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_STOP) {
            // While held paused there is no lease to stop: the paused reader is told directly.
            if (holdingPaused && sessions.isEmpty()) ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Stop)
            stopSessions()
            finishPlayback()
            return START_NOT_STICKY
        }
        instance = this
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "読み上げ", NotificationManager.IMPORTANCE_LOW))
            val launch = com.valoser.futacha.shared.util.appOpenIntent(this).let {
                PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            if (mediaSession == null) {
                val readAloudPlayer = ReadAloudPlayer(Looper.getMainLooper()) { stopSessions(); finishPlayback() }
                player = readAloudPlayer
                mediaSession = MediaSession.Builder(this, readAloudPlayer)
                    .setId(SESSION_ID)
                    .apply { launch?.let(::setSessionActivity) }
                    .setCallback(object : MediaSession.Callback {
                        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo) =
                            if (acceptsController(session, controller, packageName)) super.onConnect(session, controller)
                            else MediaSession.ConnectionResult.reject()
                    })
                    .build()
                readAloudPlayer.setActive(true)
            }
            if (sessions.isNotEmpty()) leavePausedHold()
            val notification = buildNotification(paused = holdingPaused)
            // Fulfil every startForegroundService promise, even if its owner stopped during startup.
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NOTIFICATION_ID, notification)
            inForeground = true
            if (sessions.isEmpty()) {
                onNoLease()
                return START_NOT_STICKY
            }
            startLeases()
        } catch (failure: Exception) {
            // A failure before startForeground (the channel, the session) still keeps the promise of
            // startForegroundService before the service stops: unkept, Android 12+ ends the app for it.
            if (!inForeground) keepForegroundPromise()
            failLeases(failure)
        }
        return START_NOT_STICKY
    }

    /** The plainest foreground notification (no media session), so a failed start still fulfils startForegroundService. */
    private fun keepForegroundPromise() {
        try {
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(com.valoser.futacha.shared.R.drawable.ic_read_aloud_notification)
                .setContentTitle("ふたちゃ 読み上げ")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NOTIFICATION_ID, notification)
            inForeground = true
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // nothing more can be done; the stop follows
            com.valoser.futacha.shared.util.Logger.w("SpeechPlayback", "The read-aloud service could not enter the foreground after a failed start: ${failure.javaClass.simpleName}")
        }
    }

    /** Takes the focus, the noisy receiver and the wake lock for the current leases and lets their readers start. */
    private fun startLeases() {
        // A reading started while this app's video is heard takes the focus as any reading does; the video pauses
        // for it, and the readings paused for the video resume when it lets go of its hold.
        if (focus == null && !requestSpeechFocus()) {
            throw IOException("他の音声を再生中のため読み上げを開始できません")
        }
        if (noisyReceiver == null) {
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onAudioBecomingNoisy()
                }
            }
            val filter = android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            // A protected broadcast: only the system sends it, and a receiver not exported still gets the system's.
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(receiver, filter)
            noisyReceiver = receiver
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "futacha:read-aloud").apply {
                    setReferenceCounted(false)
                }
        }
        renewWakeLockNow()
        sessions.values.forEach { it.ready.complete(Unit) }
    }

    private fun failLeases(failure: Exception) {
        val pending = sessions.values.toList()
        sessions.clear()
        pending.forEach {
            if (!it.ready.completeExceptionally(failure)) it.onStop()
        }
        finishPlayback()
    }

    private val notifications by lazy { com.valoser.futacha.shared.notification.AppNotifications.of(this) }

    /**
     * 読み上げ中 / 一時停止中 on the notification. It carries no thread's text, so a refusal is logged and the reading goes
     * on (thrown, it failed the reading); the next change of state posts it again.
     */
    private fun postStateNotification(paused: Boolean) {
        val answer = notifications.post(NOTIFICATION_ID, buildNotification(paused = paused))
        if (answer is com.valoser.futacha.shared.notification.NotificationPost.Refused) {
            com.valoser.futacha.shared.util.Logger.w("SpeechPlayback", "The reading notification could not be posted: ${answer.kind}")
        }
    }

    /**
     * Phase 9 audit 4: a lease taken while this service is already in the foreground (a resume from the paused hold,
     * often from the watch or the notification with the app in the background) starts here, without
     * startForegroundService, which Android 12+ refuses from the background.
     */
    private fun resumeInForeground() {
        try {
            leavePausedHold()
            postStateNotification(paused = false)
            startLeases()
        } catch (failure: Exception) {
            failLeases(failure)
        }
    }

    /**
     * Only a permanent loss (another player took the focus for good) ends the
     * reading. A short interruption (a call, a navigation prompt) pauses it and
     * resumes on GAIN; if the focus does not come back in time the reading stops
     * like before. A "can duck" loss (a navigation prompt, a notification sound)
     * pauses it the same way: the system does not lower speech for us (it only
     * tells a CONTENT_TYPE_SPEECH player, and the TTS engine plays in its own
     * process), so it would talk over the prompt (audit 2026-12-08 S16-01).
     */
    /**
     * 9-4: the CPU is kept awake for [WAKE_LOCK_TIMEOUT_MILLIS] from the last sign of reading (a start, each utterance,
     * each move the reader publishes), not without end: a reading that hangs no longer holds the device awake.
     * Not reference counted, so acquiring again only moves the time limit.
     */
    private fun buildNotification(paused: Boolean): android.app.Notification {
        val launch = com.valoser.futacha.shared.util.appOpenIntent(this).let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val stop = PendingIntent.getService(this, 0, Intent(this, AndroidSpeechPlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(com.valoser.futacha.shared.R.drawable.ic_read_aloud_notification)
            .setContentTitle("ふたちゃ 読み上げ")
            .setContentText(readAloudNotificationText(paused))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "停止", stop)
            // A swipe (allowed on API 34+ even for a foreground notification) ends the reading as 停止 does.
            .setDeleteIntent(stop)
            .setStyle(MediaStyleNotificationHelper.MediaStyle(mediaSession!!).setShowActionsInCompactView(0))
        launch?.let(notification::setContentIntent)
        return notification.build()
    }

    /**
     * The last lease is gone. A reader that says it is paused keeps the session (the paused hold); with no reader,
     * finish. A reader still saying it plays is stopping or moving on (a stop, a skip, the next reply): the
     * notification is left as it is for [NO_LEASE_GRACE_MILLIS], so a stop does not flash 一時停止中 and a move that
     * takes a new lease goes on; a pause published a moment after its lease closed still enters the hold.
     */
    private fun onNoLease() {
        if (stopping) return
        val reader = ReadAloudMediaControl.current()?.takeUnless { it.idle }
        if (reader == null || mediaSession == null) {
            finishPlayback()
            return
        }
        if (!holdingPaused && reader.isPlaying) {
            mainHandler.removeCallbacks(endWithoutPause)
            mainHandler.postDelayed(endWithoutPause, NO_LEASE_GRACE_MILLIS)
            return
        }
        enterPausedHold()
    }

    private val endWithoutPause = Runnable { if (sessions.isEmpty() && !holdingPaused) finishPlayback() }

    private fun enterPausedHold() {
        mainHandler.removeCallbacks(endWithoutPause)
        if (!holdingPaused) {
            holdingPaused = true
            clearFocusPause()
            pausedForAppVideo = false
            noisyReceiver?.let { val _ = runCatching { unregisterReceiver(it) } }
            noisyReceiver = null
            wakeLock?.let { if (it.isHeld) it.release() }
            focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
            focus = null
            postStateNotification(paused = true)
        }
        mainHandler.removeCallbacks(endPausedHold)
        mainHandler.postDelayed(endPausedHold, PAUSED_HOLD_MILLIS)
    }

    private fun leavePausedHold() {
        holdingPaused = false
        mainHandler.removeCallbacks(endWithoutPause)
        mainHandler.removeCallbacks(endPausedHold)
    }

    /** The reader went away (finished, stopped, left the screen) while held: nothing is left to resume. */
    private fun onReaderChanged() {
        if (stopping || sessions.isNotEmpty()) return
        // A screen that only has a thread open (idle) has nothing to resume.
        val reader = ReadAloudMediaControl.current()?.takeUnless { it.idle }
        if (holdingPaused && reader == null) finishPlayback()
        else if (!holdingPaused && inForeground && reader != null && !reader.isPlaying) enterPausedHold()
        else if (!holdingPaused && inForeground && reader == null) finishPlayback()
    }

    private fun renewWakeLockNow() {
        if (stopping || holdingPaused) return
        wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MILLIS)
    }

    private fun onAudioFocusChange(change: Int) {
        // Abandoning focus can leave a callback already queued on main after this service stopped.
        if (instance !== this || stopping) return
        when (speechFocusChangeAction(change)) {
            SpeechFocusAction.STOP -> {
                clearFocusPause()
                stopSessions()
                finishPlayback()
            }
            SpeechFocusAction.PAUSE -> {
                val pausable = sessions.values.toList()
                if (pausable.isEmpty() || pausable.any { it.onFocusPause == null || it.onFocusResume == null }) {
                    clearFocusPause()
                    stopSessions()
                    finishPlayback()
                    return
                }
                if (!pausedForFocusLoss) {
                    pausedForFocusLoss = true
                    pausable.forEach { it.onFocusPause?.invoke() }
                }
                mainHandler.removeCallbacks(giveUpAfterFocusLoss)
                mainHandler.postDelayed(giveUpAfterFocusLoss, FOCUS_LOSS_GIVE_UP_MILLIS)
            }
            SpeechFocusAction.RESUME -> {
                mainHandler.removeCallbacks(giveUpAfterFocusLoss)
                if (pausedForFocusLoss) {
                    pausedForFocusLoss = false
                    sessions.values.toList().forEach { it.onFocusResume?.invoke() }
                }
            }
            SpeechFocusAction.IGNORE -> Unit
        }
    }

    private fun requestSpeechFocus(): Boolean {
        val request = buildSpeechFocusRequest { change -> onAudioFocusChange(change) }
        if (getSystemService(AudioManager::class.java).requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return false
        }
        focus = request
        return true
    }

    /**
     * This app's own video is about to be heard (L117): the reading pauses where it is and gives the focus up, so
     * the video's request does not end it as another player's would. Sessions that cannot pause are left to that
     * request, as before.
     */
    private fun pauseForAppVideo() {
        val current = sessions.values.toList()
        if (current.isEmpty() || current.any { it.onFocusPause == null || it.onFocusResume == null }) return
        mainHandler.removeCallbacks(giveUpAfterFocusLoss)
        if (!pausedForFocusLoss) current.forEach { it.onFocusPause?.invoke() }
        pausedForFocusLoss = false
        pausedForAppVideo = true
        focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focus = null
    }

    /** The video is no longer heard: the reading takes the focus back and goes on from where it paused. */
    private fun resumeAfterAppVideo() {
        if (!pausedForAppVideo) return
        pausedForAppVideo = false
        if (sessions.isEmpty()) {
            finishPlayback()
        } else if (focus == null && !requestSpeechFocus()) {
            // Another app holds the focus now (a call): stop, as a reading that could not start does.
            stopSessions()
            finishPlayback()
        } else {
            sessions.values.toList().forEach { it.onFocusResume?.invoke() }
        }
    }

    private val giveUpAfterFocusLoss = Runnable {
        clearFocusPause()
        stopSessions()
        finishPlayback()
    }

    private fun clearFocusPause() {
        mainHandler.removeCallbacks(giveUpAfterFocusLoss)
        pausedForFocusLoss = false
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSessions()
        finishPlayback()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        stopSessions()
        releaseResources()
        super.onDestroy()
        destroyed.complete(Unit)
    }

    private fun finishPlayback() {
        if (stopping || !stopSelfResult(latestStartId)) return
        leavePausedHold()
        stopping = true
        inForeground = false
        releaseResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    // Every step runs even when one before it fails (a wake lock already let go, a focus the system dropped): written
    // one after another, a failure left the session and the player held.
    private fun releaseResources() = closeEach(
        { mainHandler.removeCallbacks(endPausedHold) },
        { mainHandler.removeCallbacks(endWithoutPause) },
        { clearFocusPause() },
        { pausedForAppVideo = false },
        // Not registered (already let go) is no failure, as before.
        { noisyReceiver?.let { receiver -> noisyReceiver = null; val _ = runCatching { unregisterReceiver(receiver) } } },
        { wakeLock?.let { lock -> wakeLock = null; if (lock.isHeld) lock.release() } },
        { focus?.let { request -> focus = null; getSystemService(AudioManager::class.java).abandonAudioFocusRequest(request) } },
        { player?.setActive(false) },
        { mediaSession?.let { session -> mediaSession = null; session.release() } },
        { player?.let { made -> player = null; made.release() } },
    )

    companion object {
        internal const val ACTION_STOP = "com.valoser.futacha.STOP_READ_ALOUD"
        private const val CHANNEL = "read_aloud"
        private const val NOTIFICATION_ID = 4204
        private const val SESSION_ID = "FutachaReadAloud"

        /**
         * 9-4: who may connect to the read-aloud session. This app itself; controllers the system trusts (System UI,
         * Bluetooth, the Wear OS companion and other notification listeners, which hold MEDIA_CONTENT_CONTROL or are
         * enabled listeners); Android Auto. An identified untrusted app is refused. Before API 28 the platform
         * cannot name a legacy controller (it arrives as LEGACY_CONTROLLER_PACKAGE_NAME), and the platform session
         * is the only way Bluetooth and the lock screen reach the reading there, so that one is let through, as the
         * framework session before 9-4 let everyone through. The session is not exported as a service.
         */
        @VisibleForTesting
        internal fun acceptsController(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            ownPackage: String,
            sdk: Int = Build.VERSION.SDK_INT
        ): Boolean =
            controller.packageName == ownPackage ||
                controller.isTrusted ||
                session.isMediaNotificationController(controller) ||
                session.isAutoCompanionController(controller) ||
                session.isAutomotiveController(controller) ||
                (sdk < 28 && controller.packageName == MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME)
        /** Twice the longest per-utterance speak timeout, so one long post never outlasts it. */
        internal const val WAKE_LOCK_TIMEOUT_MILLIS = TEXT_SPEAKER_MAX_TIMEOUT_MS * 2
        /** Shorter than the shortest per-utterance speak timeout, so giving up is a stop, not an error. */
        private const val FOCUS_LOSS_GIVE_UP_MILLIS = 25_000L
        private data class Session(
            val ready: CompletableDeferred<Unit>,
            val onStop: () -> Unit,
            val onFocusPause: (() -> Unit)? = null,
            val onFocusResume: (() -> Unit)? = null
        )
        private val sessions = ConcurrentHashMap<String, Session>()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instance: AndroidSpeechPlaybackService? = null

        /**
         * [onFocusPause] / [onFocusResume] let a session survive a short audio-focus
         * interruption; a session that passes neither is stopped by any focus loss.
         */
        internal suspend fun acquire(
            context: Context,
            onFocusPause: (() -> Unit)? = null,
            onFocusResume: (() -> Unit)? = null,
            // Last, so that `acquire(context) { ... }` still hands the trailing lambda to the stop callback.
            onStop: () -> Unit
        ): AutoCloseable {
            val id = UUID.randomUUID().toString()
            val session = Session(CompletableDeferred(), onStop, onFocusPause, onFocusResume)
            try {
                withTimeout(5_000) {
                    withContext(Dispatchers.Main.immediate) {
                        // A service already asked to stop must finish destroying before it owns another session.
                        // Otherwise its late onDestroy removes the new reading, or stopSelf swallows a pending FGS
                        // start and Android kills the process for not reaching startForeground.
                        instance?.takeIf { it.stopping }?.destroyed?.await()
                        ensureActive()
                        sessions[id] = session
                        val running = instance?.takeIf { !it.stopping && it.inForeground }
                        if (running != null) {
                            running.resumeInForeground()
                        } else {
                            try {
                                context.startForegroundService(Intent(context, AndroidSpeechPlaybackService::class.java))
                            } catch (refused: IllegalStateException) {
                                // ForegroundServiceStartNotAllowedException (API 31+): started from the background.
                                // The reader fails as any reading that cannot start does, instead of crashing.
                                throw IOException("バックグラウンドからは読み上げを開始できません", refused)
                            }
                        }
                    }
                    session.ready.await()
                }
                return AutoCloseable { release(id) }
            } catch (timeout: TimeoutCancellationException) {
                release(id)
                // A TimeoutCancellationException is a CancellationException, which
                // the caller treats as the user's stop and ends silently.
                throw IOException("読み上げの準備がタイムアウトしました", timeout)
            } catch (failure: Throwable) {
                release(id)
                throw failure
            }
        }

        /** Main thread only, like the service's own callbacks. */
        private val appVideoHolds = AppVideoHolds(
            onFirst = { instance?.pauseForAppVideo() },
            onLast = { instance?.resumeAfterAppVideo() },
        )

        /** Called by the speakers before each utterance, and on each reader move: keeps the CPU awake a while longer. */
        internal fun keepAwake() {
            val renew = Runnable { instance?.renewWakeLockNow() }
            if (Looper.myLooper() == Looper.getMainLooper()) renew.run() else mainHandler.post(renew)
        }

        /** How long a paused reading keeps its notification and media session (the default of media3's own service). */
        internal const val PAUSED_HOLD_MILLIS = 10 * 60_000L

        /** How long the last lease's close waits for a reader still saying it plays to pause, move on or go away. */
        internal const val NO_LEASE_GRACE_MILLIS = 2_000L

        init {
            ReadAloudMediaControl.addListener {
                keepAwake()
                val changed = Runnable { instance?.onReaderChanged() }
                if (Looper.myLooper() == Looper.getMainLooper()) changed.run() else mainHandler.post(changed)
            }
        }

        /** Whether the running service listens for headphones being unplugged (for tests; main thread). */
        @VisibleForTesting
        internal fun listensForNoisyForTest(): Boolean = instance?.noisyReceiver != null

        /** What the headphones-unplugged broadcast does (L161); the broadcast is the system's own, so tests call this. */
        internal fun onAudioBecomingNoisy() {
            val noisy = Runnable { instance?.let { service -> stopSessions(); service.finishPlayback() } }
            if (Looper.myLooper() == Looper.getMainLooper()) noisy.run() else mainHandler.post(noisy)
        }

        /**
         * Held by this app's video player while it is heard (L117). The reading aloud pauses while any is held and
         * resumes when the last is closed. Call on the main thread, before the video requests the audio focus.
         */
        internal fun holdForAppVideo(): AutoCloseable {
            check(Looper.myLooper() == Looper.getMainLooper()) { "holdForAppVideo must be called on the main thread" }
            val hold = appVideoHolds.hold()
            return AutoCloseable {
                val close = Runnable { hold.close() }
                if (Looper.myLooper() == Looper.getMainLooper()) close.run() else mainHandler.post(close)
            }
        }

        private fun release(id: String) {
            val close = Runnable {
                // All registration, removal, snapshots and callbacks are on main. A concurrent removal could race
                // Kotlin's size==1 toList fast path and throw NoSuchElementException while processing focus loss.
                sessions.remove(id)
                if (sessions.isEmpty()) instance?.onNoLease()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) close.run() else mainHandler.post(close)
        }

        private fun stopSessions() {
            val current = sessions.values.toList()
            sessions.clear()
            current.forEach {
                it.ready.cancel(CancellationException("読み上げを停止しました"))
                it.onStop()
            }
        }
    }
}

/** The read-aloud notification's line: while reading, or while paused with the session kept for a resume. */
internal fun readAloudNotificationText(paused: Boolean): String =
    if (paused) "一時停止中（通知から再開できます）" else "画面を消しても読み上げを続けます"

internal enum class SpeechFocusAction { STOP, PAUSE, RESUME, IGNORE }

/** What the reading does on a focus change: a "can duck" loss pauses like a short loss (S16-01). */
internal fun speechFocusChangeAction(change: Int): SpeechFocusAction = when (change) {
    AudioManager.AUDIOFOCUS_LOSS -> SpeechFocusAction.STOP
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> SpeechFocusAction.PAUSE
    AudioManager.AUDIOFOCUS_GAIN -> SpeechFocusAction.RESUME
    else -> SpeechFocusAction.IGNORE
}

/** The reading's focus request; it pauses rather than being ducked, so the system sends "can duck" to us (S16-01). */
internal fun buildSpeechFocusRequest(listener: (Int) -> Unit): AudioFocusRequest =
    AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(speechAudioAttributes())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { change -> listener(change) }.build()

internal fun speechAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

/**
 * The video players heard at once (main thread only): [onFirst] when the first is held, [onLast] when the last is let
 * go. Each hold is let go once however often it is closed. The hold is counted only together with the means to let it
 * go: when [onFirst] fails, the hold is let go before the failure goes on (counted first and paused after, a failing
 * pause left the count at 1 with nothing to close it, and the reading never came back after any later video).
 */
internal class AppVideoHolds(private val onFirst: () -> Unit, private val onLast: () -> Unit) {
    private var held = 0

    val count: Int get() = held

    fun hold(): AutoCloseable {
        held += 1
        var closed = false
        val hold = AutoCloseable {
            if (!closed) {
                closed = true
                held -= 1
                if (held == 0) onLast()
            }
        }
        if (held == 1) {
            try {
                onFirst()
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                closed = true
                held -= 1
                throw failure
            }
        }
        return hold
    }
}
