package com.valoser.futacha

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import com.google.android.play.core.splitcompat.SplitCompat
import com.google.android.play.core.splitinstall.SplitInstallException
import com.google.android.play.core.splitinstall.SplitInstallManager
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.google.android.play.core.splitinstall.SplitInstallRequest
import com.google.android.play.core.splitinstall.SplitInstallSessionState
import com.google.android.play.core.splitinstall.model.SplitInstallErrorCode
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import com.valoser.futacha.shared.media.analysis.AiFeatureFailure
import com.valoser.futacha.shared.media.analysis.AiFeatureInstallState
import com.valoser.futacha.shared.media.analysis.AiFeatureInstaller
import com.valoser.futacha.shared.media.analysis.CpuInferenceBackends
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * 11-8: fetches :feature_ai (the ONNX Runtime) from Play. Whether it is there is decided only by
 * [CpuInferenceBackends.current] (its entry class), the same for the GitHub reference app (fused), debug builds (in the base) and
 * a Play install, so `installedModules` is not used. After Play installs it, SplitCompat adds its code and native
 * libraries to the running app and the registry looks for the entry once more.
 */
internal class PlayAiFeatureInstaller(
    context: Context,
    private val manager: SplitInstallManager = SplitInstallManagerFactory.create(context),
    private val nowElapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** Whether the runtime is there; replaced only by tests (a debug build has it in the base). */
    private val runtimePresent: () -> Boolean = { CpuInferenceBackends.current() != null },
    /**
     * Where [install] and [prefetch] do their checks and requests: one at a time, never on the caller's thread
     * (re-audit: the button ran Play's module list, SplitCompat, the runtime's class loading and the listener's
     * registration on the main thread). Tests that follow every step in order pass a direct one.
     */
    private val work: java.util.concurrent.Executor = aiFeatureInstallWork,
) : AiFeatureInstaller, Application.ActivityLifecycleCallbacks {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    private val stateValue = MutableStateFlow<AiFeatureInstallState>(AiFeatureInstallState.Missing)
    override val state: StateFlow<AiFeatureInstallState> = stateValue.asStateFlow()
    @Volatile private var confirmation: SplitInstallSessionState? = null
    @Volatile private var resumed: WeakReference<Activity>? = null
    @Volatile private var listening = false
    /** When Play last told anything about the request (or it was made); a wait without news is not kept for ever. */
    @Volatile private var lastNewsAtMillis = 0L
    private val newsValue = MutableStateFlow(0L)
    override val news: StateFlow<Long> = newsValue.asStateFlow()

    /** Every news (a progress news with the same values too) and every request: the wait for 再試行 starts again here. */
    private fun heardNews() {
        lastNewsAtMillis = nowElapsedMillis()
        newsValue.value = newsValue.value + 1
    }

    override fun millisUntilRequestAllowed(): Long =
        if (shouldRequestInstall(stateValue.value, nowElapsedMillis() - lastNewsAtMillis)) 0L
        else STALE_WAIT_MILLIS - (nowElapsedMillis() - lastNewsAtMillis)
    /**
     * P12-25: the session this process asked for; news of another (an older request's late failure) is not followed.
     * Gemini 12-07 M-03: nor an older request's late answer, nor a final news before the answer names the session.
     */
    private val sessions = AiInstallSessionTracker<SplitInstallSessionState>()

    /**
     * Set while a step runs on [work]. What may be slow (Play's module list, SplitCompat, the runtime's classes) checks
     * it, so a path that reaches them from the caller's thread (a resume, a Play listener on its default main thread)
     * fails every test that takes it.
     */
    private val onWorker = ThreadLocal<Boolean>()
    private fun checkOnWorker() = check(onWorker.get() == true) { "AI feature work outside the installer's worker" }

    /** Play's listeners are handed here: each answer runs as a step of [work], in the order Play gave them. */
    private val worker = java.util.concurrent.Executor { answer -> onWork { answer.run() } }

    private fun present(): Boolean {
        checkOnWorker()
        return runtimePresent()
    }

    /**
     * Play has the module installed but the running app does not see it: a deferred install finished (Play gives no
     * session news for those), or an install whose news this process missed. Adds it to the running app and looks
     * again. `installedModules` is only this hint; whether the runtime is there is still [present].
     */
    private fun adoptInstalledModule(): Boolean {
        checkOnWorker()
        if (present()) return true
        if (MODULE !in runCatching { manager.installedModules }.getOrDefault(emptySet())) return false
        addModuleToTheRunningApp()
        return present()
    }

    /**
     * SplitCompat for the app (code read from disk) here, on [work]; the shown screen's part on the main thread, and only
     * while that screen is still the resumed one (a screen gone meanwhile gets nothing).
     */
    private fun addModuleToTheRunningApp() {
        checkOnWorker()
        // A failure only means the runtime is not seen yet: present() answers that, and the next resume tries again.
        val _ = runCatching { SplitCompat.install(context) }
        resumed?.get()?.let { activity ->
            activity.runOnUiThread {
                if (resumed?.get() === activity) {
                    val _ = runCatching { SplitCompat.installActivity(activity) }
                }
            }
        }
        CpuInferenceBackends.retry()
    }

    /**
     * Registers for Play's news once. Marked only after the registration went through: a registration that throws is
     * tried again by the next request (before, the mark came first and the news never came). Runs on [work] only, so
     * no lock is held across the call to Play.
     */
    private fun listen() {
        if (listening) return
        manager.registerListener(sessionListener)
        listening = true
    }

    /** Play calls this on the main thread; what it does (SplitCompat, the runtime's classes) runs on [work], in order. */
    private val sessionListener = com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener { session ->
        onWork { onSessionState(session) }
    }

    override fun install() = onWork(::installNow)

    private fun installNow() {
        // Play's list of modules (a binder call) and SplitCompat (code read from disk) run before the lock: a caller on
        // the main thread waited for a worker doing them under it. Adding the module twice is harmless.
        if (adoptInstalledModule()) { stateValue.value = AiFeatureInstallState.Installed; return }
        // Whether the runtime is there is looked up before the lock too: its first look loads the module's entry class
        // (code read from disk) under the registry's own monitor. A runtime that arrives between the look and the lock
        // makes one request Play answers at once (nothing to fetch, session 0).
        if (present()) { stateValue.value = AiFeatureInstallState.Installed; return }
        // P12-25: called from the main thread (the prefetch, the button) and from workers (the detector, the
        // segmenter) at once; the check and the request are one step, so only one request starts.
        if (!shouldRequestInstall(stateValue.value, nowElapsedMillis() - lastNewsAtMillis)) return
        // Before any change of state: a registration that throws leaves the state as it was (the step's failure is logged).
        listen()
        val generation = synchronized(this) {
            if (!shouldRequestInstall(stateValue.value, nowElapsedMillis() - lastNewsAtMillis)) return
            confirmation = null
            stateValue.value = AiFeatureInstallState.Pending
            heardNews()
            sessions.newRequest()
        }
        val request = SplitInstallRequest.newBuilder().addModule(MODULE).build()
        // A start that throws before it returns a task reaches no failure listener: the same failure handling takes it.
        val started = try {
            manager.startInstall(request)
        } catch (@Suppress("TooGenericExceptionCaught") failure: RuntimeException) {
            startFailed(generation, failure)
            return
        }
        // The answers run on [work] too (Play's default is the main thread): SplitCompat and the runtime's look are slow.
        started
            .addOnSuccessListener(worker) { sessionId ->
                val answer = sessions.started(generation, sessionId)
                if (answer !is AiInstallSessionTracker.Answer.Started) return@addOnSuccessListener
                // 0: Play says there is nothing to fetch, the module is installed already. No session news follows,
                // so without this the state stayed "preparing" and every later request returned early.
                if (sessionId == 0) stateValue.value = installedOrRestart()
                // Taken by the tracker already: applied as it is (through onSessionState its ended session was dropped).
                answer.heldNews?.let { applySessionState(it) }
            }
            .addOnFailureListener(worker) { failure -> startFailed(generation, failure) }
    }

    /** The request [generation] could not start: thrown at once or answered later, the same handling. */
    private fun startFailed(generation: Int, failure: Exception) {
        if (!sessions.failed(generation)) return
        val code = (failure as? SplitInstallException)?.errorCode ?: SplitInstallErrorCode.INTERNAL_ERROR
        Logger.w(TAG, "startInstall failed: $code")
        if (!present()) stateValue.value = AiFeatureInstallState.Failed(failureOf(code))
    }

    /** After Play reports the module installed: usable now, or only after the app is opened again. */
    private fun installedOrRestart(): AiFeatureInstallState {
        addModuleToTheRunningApp()
        return if (present()) AiFeatureInstallState.Installed else AiFeatureInstallState.Failed(AiFeatureFailure.RESTART_NEEDED)
    }

    override fun confirm() {
        val session = confirmation ?: return
        val activity = resumed?.get() ?: return
        val started = runCatching { manager.startConfirmationDialogForResult(session, activity, CONFIRMATION_REQUEST) }
        started.exceptionOrNull()?.let { Logger.w(TAG, "confirmation dialog failed: ${it::class.simpleName}") }
        if (started.getOrNull() == false) Logger.w(TAG, "confirmation dialog not started")
        confirmationFailure(started)?.let { failed ->
            // P12-25: the session's confirmation can expire (the app was away). Kept, only 確認する was offered and
            // failed every time; 再試行 makes a new request instead.
            confirmation = null
            stateValue.value = failed
        }
    }

    override fun prefetch(modelsInstalled: Boolean) = onWork { prefetchNow(modelsInstalled) }

    /** Runs [step] on [work]; what it throws is logged there (on a worker thread it would end the app). */
    private fun onWork(step: () -> Unit) = work.execute {
        // A direct executor (tests) may run one step inside another: the outer step's mark comes back after.
        val outer = onWorker.get()
        onWorker.set(true)
        try {
            step()
        } catch (@Suppress("TooGenericExceptionCaught") failure: RuntimeException) {
            Logger.e(TAG, "AI feature install step failed: ${failure::class.simpleName}")
        } finally {
            onWorker.set(outer)
        }
    }

    private fun prefetchNow(modelsInstalled: Boolean) {
        if (present()) return
        // Play fetches it when the network and power suit.
        manager.deferredInstall(listOf(MODULE))
            .addOnFailureListener { Logger.w(TAG, "deferredInstall failed: ${it::class.simpleName}") }
        // Someone coming from a build that had it, with models: fetch it now, but never over metered data (about 14 MB).
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        if (modelsInstalled && connectivity != null && !connectivity.isActiveNetworkMetered && connectivity.activeNetwork != null) {
            installNow()
        }
    }

    private fun onSessionState(session: SplitInstallSessionState) {
        if (MODULE !in session.moduleNames()) return
        // P12-25: another session's news (an older request's late FAILED or CANCELED) does not undo this one, and a
        // failure after the runtime is there does not hide it.
        if (!sessions.accepts(session.sessionId(), isFinalSessionStatus(session.status()), session)) return
        applySessionState(session)
    }

    /** Shows [session]'s news, one the tracker took. */
    private fun applySessionState(session: SplitInstallSessionState) {
        val status = session.status()
        if (present() && (status == SplitInstallSessionStatus.FAILED || status == SplitInstallSessionStatus.CANCELED)) return
        heardNews()
        if (status != SplitInstallSessionStatus.REQUIRES_USER_CONFIRMATION) confirmation = null
        stateValue.value = when (status) {
            SplitInstallSessionStatus.PENDING -> AiFeatureInstallState.Pending
            SplitInstallSessionStatus.DOWNLOADING ->
                AiFeatureInstallState.Downloading(session.bytesDownloaded(), session.totalBytesToDownload())
            SplitInstallSessionStatus.DOWNLOADED, SplitInstallSessionStatus.INSTALLING -> AiFeatureInstallState.Installing
            SplitInstallSessionStatus.REQUIRES_USER_CONFIRMATION -> {
                // Nothing in the background: the model dialog asks when the person opens it.
                confirmation = session
                AiFeatureInstallState.NeedsConfirmation
            }
            SplitInstallSessionStatus.INSTALLED -> installedOrRestart()
            SplitInstallSessionStatus.FAILED -> AiFeatureInstallState.Failed(failureOf(session.errorCode()))
            SplitInstallSessionStatus.CANCELED -> AiFeatureInstallState.Missing
            else -> stateValue.value
        }
    }

    override fun onActivityResumed(activity: Activity) {
        resumed = WeakReference(activity)
        // A deferred install Play finished while the app was away: taken in when the app comes back, on [work] (Play's
        // module list, SplitCompat and the runtime's classes ran on the main thread at every resume before).
        // P12-25: after a failure too (a request that failed for the network while the deferred one went on).
        onWork {
            val waiting = stateValue.value == AiFeatureInstallState.Missing || stateValue.value is AiFeatureInstallState.Failed
            if (waiting && !present() && adoptInstalledModule()) {
                stateValue.value = AiFeatureInstallState.Installed
            }
        }
    }
    override fun onActivityPaused(activity: Activity) { if (resumed?.get() === activity) resumed = null }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    companion object {
        const val MODULE = "feature_ai"
        private const val TAG = "AiFeature"
        private const val CONFIRMATION_REQUEST = 0x411
        /** A request Play has said nothing about for this long may be made again. */
        internal const val STALE_WAIT_MILLIS = 60_000L

        /**
         * Whether "取り込む"/"再試行" makes a new request in [state]: not while one is under way, unless Play has said
         * nothing about it for [STALE_WAIT_MILLIS] (a request whose news never came left the state "preparing" and
         * every later request returned early until the process ended; Phase 11 audit).
         */
        fun shouldRequestInstall(state: AiFeatureInstallState, sinceLastNewsMillis: Long): Boolean = when (state) {
            AiFeatureInstallState.Pending, AiFeatureInstallState.Installing, is AiFeatureInstallState.Downloading ->
                sinceLastNewsMillis >= STALE_WAIT_MILLIS
            else -> true
        }

        /**
         * What 確認する leaves when Play could not show its confirmation: a failure (再試行 makes a new request), or
         * null when the dialog was started. Gemini 12-07 r2 follow-up: Play answers false when it cannot start it,
         * not only with an exception; the state stayed "needs confirmation" and the only button did nothing.
         */
        internal fun confirmationFailure(started: Result<Boolean>): AiFeatureInstallState? =
            if (started.getOrNull() == true) null else AiFeatureInstallState.Failed(AiFeatureFailure.OTHER)

        /** A session's end: nothing of the session follows it (an older DOWNLOADING delivered late is dropped). */
        internal fun isFinalSessionStatus(status: Int): Boolean = when (status) {
            SplitInstallSessionStatus.FAILED, SplitInstallSessionStatus.CANCELED, SplitInstallSessionStatus.INSTALLED -> true
            else -> false
        }

        fun failureOf(code: Int): AiFeatureFailure = when (code) {
            SplitInstallErrorCode.NETWORK_ERROR -> AiFeatureFailure.NETWORK
            SplitInstallErrorCode.INSUFFICIENT_STORAGE -> AiFeatureFailure.STORAGE
            // MODULE_UNAVAILABLE: Play is there but has no such module for this install (a base reference app put on by hand).
            SplitInstallErrorCode.PLAY_STORE_NOT_FOUND, SplitInstallErrorCode.APP_NOT_OWNED, SplitInstallErrorCode.API_NOT_AVAILABLE,
            SplitInstallErrorCode.MODULE_UNAVAILABLE ->
                AiFeatureFailure.NOT_FROM_PLAY
            else -> AiFeatureFailure.OTHER
        }
    }
}

/** The installer's own worker: one at a time, on the IO threads. */
private val aiFeatureInstallWork: java.util.concurrent.Executor =
    kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1, "ai-feature-install").asExecutor()
