package com.valoser.futacha

import com.valoser.futacha.shared.util.PreferencesCommit
import com.valoser.futacha.shared.util.commitEdits
import android.app.Activity
import android.content.Context
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import androidx.activity.ComponentActivity
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.valoser.futacha.shared.util.Logger

internal const val FLEXIBLE_UPDATE_STALENESS_DAYS = 0
internal const val IMMEDIATE_UPDATE_STALENESS_DAYS = 7
internal const val IMMEDIATE_UPDATE_PRIORITY = 4

internal enum class AndroidInAppUpdateKind {
    FLEXIBLE,
    IMMEDIATE
}

internal fun isAndroidInAppUpdateEmergency(
    stalenessDays: Int?,
    updatePriority: Int
): Boolean = updatePriority >= IMMEDIATE_UPDATE_PRIORITY ||
    (stalenessDays ?: -1) >= IMMEDIATE_UPDATE_STALENESS_DAYS

/**
 * Chooses the least disruptive Play update flow that is currently allowed.
 *
 * A null staleness value means Google Play cannot report the age, not that the
 * update is new, so it falls back to a flexible update instead of silently
 * ignoring an available release.
 */
internal fun selectAndroidInAppUpdateKind(
    stalenessDays: Int?,
    updatePriority: Int,
    flexibleAllowed: Boolean,
    immediateAllowed: Boolean
): AndroidInAppUpdateKind? {
    val needsImmediateUpdate = isAndroidInAppUpdateEmergency(stalenessDays, updatePriority)
    return when {
        immediateAllowed && needsImmediateUpdate -> AndroidInAppUpdateKind.IMMEDIATE
        flexibleAllowed && (
            needsImmediateUpdate || stalenessDays == null ||
                stalenessDays >= FLEXIBLE_UPDATE_STALENESS_DAYS
            ) -> AndroidInAppUpdateKind.FLEXIBLE
        else -> null
    }
}

internal enum class AndroidInAppUpdateAction {
    SHOW_DOWNLOADED,
    AWAIT_FLEXIBLE_DOWNLOAD,
    RESUME_IMMEDIATE,
    START_NEW,
    NONE
}

private fun isFlexibleDownloadActive(installStatus: Int): Boolean =
    installStatus == InstallStatus.PENDING ||
        installStatus == InstallStatus.DOWNLOADING ||
        installStatus == InstallStatus.INSTALLING

/**
 * Decides what an update check does with Play's state (G-9).
 *
 * Play reports a flexible download started by an earlier screen or process as
 * a developer-triggered update in progress, the same as an interrupted
 * immediate flow. Resuming it as immediate replaced the background download
 * with the full-screen flow, so a flow recorded as flexible is left to finish
 * and reports through the install listener instead.
 */
internal fun resolveAndroidInAppUpdateAction(
    installStatus: Int,
    updateAvailability: Int,
    flexibleFlowRecorded: Boolean,
    allowStartingNewUpdate: Boolean
): AndroidInAppUpdateAction = when {
    installStatus == InstallStatus.DOWNLOADED -> AndroidInAppUpdateAction.SHOW_DOWNLOADED
    updateAvailability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS ->
        if (flexibleFlowRecorded) {
            if (isFlexibleDownloadActive(installStatus)) AndroidInAppUpdateAction.AWAIT_FLEXIBLE_DOWNLOAD
            else AndroidInAppUpdateAction.NONE
        } else {
            AndroidInAppUpdateAction.RESUME_IMMEDIATE
        }
    updateAvailability == UpdateAvailability.UPDATE_AVAILABLE && isFlexibleDownloadActive(installStatus) ->
        AndroidInAppUpdateAction.AWAIT_FLEXIBLE_DOWNLOAD
    allowStartingNewUpdate && updateAvailability == UpdateAvailability.UPDATE_AVAILABLE ->
        AndroidInAppUpdateAction.START_NEW
    else -> AndroidInAppUpdateAction.NONE
}

/** The started flow is persisted per offered version: a new process must not resume a flexible flow as immediate. */
internal fun encodeInAppUpdateFlowRecord(kind: AndroidInAppUpdateKind, availableVersionCode: Int): String =
    "${kind.name}:$availableVersionCode"

internal fun isFlexibleInAppUpdateFlowRecordFor(record: String?, availableVersionCode: Int): Boolean =
    record == encodeInAppUpdateFlowRecord(AndroidInAppUpdateKind.FLEXIBLE, availableVersionCode)

/**
 * What an update check needs of Play's answer, apart from Play's own class (which a test cannot make); [play] is Play's
 * answer itself, handed back to start a flow.
 */
internal class PlayUpdateInfo(
    val installStatus: Int,
    val updateAvailability: Int,
    val availableVersionCode: Int,
    val stalenessDays: Int?,
    val updatePriority: Int,
    val flexibleAllowed: Boolean,
    val immediateAllowed: Boolean,
    val play: Any? = null,
)

/** Google Play's in-app updates, as the controller uses them. Every answer comes on the main thread. */
internal interface PlayUpdates {
    fun register(onInstallStatus: (Int) -> Unit)
    fun unregister()
    fun info(onAnswer: (PlayUpdateInfo) -> Unit, onFailure: (Exception) -> Unit)

    /** Starts Play's flow: false when it could not; else [onResult] gets the Activity result code, or [onFailure]. */
    fun startFlow(info: PlayUpdateInfo, kind: AndroidInAppUpdateKind, onResult: (Int) -> Unit, onFailure: (Exception) -> Unit): Boolean
    fun complete(onFailure: (Exception) -> Unit)
}

/**
 * [PlayUpdates] through Play's [AppUpdateManager], flows started on [activity]. Play's answers are not tied to the
 * Activity: every one that comes after [unregister] (onDestroy) is dropped here, so nothing starts on a dead screen or
 * offers "try again" on it.
 */
internal class PlayCoreUpdates(
    private val activity: Activity,
    private val manager: AppUpdateManager = AppUpdateManagerFactory.create(activity),
) : PlayUpdates {
    private var listener: InstallStateUpdatedListener? = null
    private var destroyed = false

    override fun register(onInstallStatus: (Int) -> Unit) {
        val registered = InstallStateUpdatedListener { state -> onInstallStatus(state.installStatus()) }
        listener = registered
        manager.registerListener(registered)
    }

    override fun unregister() {
        destroyed = true
        listener?.let(manager::unregisterListener)
        listener = null
    }

    override fun info(onAnswer: (PlayUpdateInfo) -> Unit, onFailure: (Exception) -> Unit) {
        manager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (destroyed) return@addOnSuccessListener
                onAnswer(
                    PlayUpdateInfo(
                        installStatus = info.installStatus(),
                        updateAvailability = info.updateAvailability(),
                        availableVersionCode = info.availableVersionCode(),
                        stalenessDays = info.clientVersionStalenessDays(),
                        updatePriority = info.updatePriority(),
                        flexibleAllowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE),
                        immediateAllowed = info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE),
                        play = info,
                    )
                )
            }
            .addOnFailureListener { error -> if (!destroyed) onFailure(error) }
    }

    override fun startFlow(
        info: PlayUpdateInfo,
        kind: AndroidInAppUpdateKind,
        onResult: (Int) -> Unit,
        onFailure: (Exception) -> Unit,
    ): Boolean {
        val playInfo = info.play as? AppUpdateInfo ?: return false
        val type = when (kind) {
            AndroidInAppUpdateKind.FLEXIBLE -> AppUpdateType.FLEXIBLE
            AndroidInAppUpdateKind.IMMEDIATE -> AppUpdateType.IMMEDIATE
        }
        val started = try {
            manager.startUpdateFlow(playInfo, activity, AppUpdateOptions.newBuilder(type).build())
        } catch (@Suppress("TooGenericExceptionCaught") error: RuntimeException) { // Play refused to start: told as not started
            Logger.w(TAG, "Could not start $kind in-app update: ${error.message}")
            return false
        }
        started
            .addOnSuccessListener { code -> if (!destroyed) onResult(code) }
            .addOnFailureListener { error -> if (!destroyed) onFailure(error) }
        return true
    }

    override fun complete(onFailure: (Exception) -> Unit) {
        manager.completeUpdate().addOnFailureListener { error ->
            if (destroyed) return@addOnFailureListener
            onFailure(error)
        }
    }

    private companion object {
        const val TAG = "AndroidInAppUpdate"
    }
}

/**
 * Owns the Google Play in-app update of one Activity; main thread only.
 *
 * - A check asked while one is in flight runs after it (a new-update check wins over a resume check).
 * - Every resume asks Play and rebuilds the state from its answer, a flow in flight included: a flow that ended without
 *   telling (an OK result, then no install status) no longer stops later checks. Only the start of a new flow is held
 *   back while one is in flight.
 * - A flow starts only while the Activity is resumed: an answer that comes once it left starts nothing, and the check is
 *   asked again at the next resume.
 * - The record of the started flow is one per process ([InAppUpdateFlowRecord.of]), so a recreated Activity reads what
 *   the one before wrote, in order.
 */
internal class AndroidInAppUpdateController(
    private val lifecycle: Lifecycle,
    private val play: PlayUpdates,
    private val flowRecord: InAppUpdateFlowRecord,
    private val onFlexibleUpdateDownloaded: () -> Unit,
    private val onFlexibleUpdateCompletionFailed: () -> Unit,
) {
    private data class Check(val allowStartingNewUpdate: Boolean, val allowOptionalUpdate: Boolean)

    private var checkInFlight = false
    private var nextCheck: Check? = null
    private var checkWhenResumed: Check? = null
    private var flowInFlight = false

    /**
     * Set by [unregister] (onDestroy). Play's answers are not tied to the Activity, so one still in flight must not start
     * a flow on the dead Activity or clear the record the next Activity relies on.
     */
    private var destroyed = false

    fun register() {
        play.register(::onInstallStatus)
    }

    fun unregister() {
        destroyed = true
        play.unregister()
    }

    /** Checks for a newly available Play update; a flow starts only if none is in flight. */
    fun checkForNewUpdate(allowOptionalUpdate: Boolean = true) {
        ask(Check(allowStartingNewUpdate = true, allowOptionalUpdate = allowOptionalUpdate))
    }

    /** Rebuilds the state from Play (downloaded, failed, in flight) and runs a check held until the Activity resumed. */
    fun resumeUpdateIfNeeded() {
        val held = checkWhenResumed
        checkWhenResumed = null
        ask(held ?: Check(allowStartingNewUpdate = false, allowOptionalUpdate = false))
    }

    fun completeFlexibleUpdate() {
        play.complete { error ->
            // Play answers after the activity may be gone: its "try again" offer is not shown on a dead screen.
            if (destroyed) return@complete
            Logger.w(TAG, "Could not complete flexible in-app update: ${error.message}")
            onFlexibleUpdateCompletionFailed()
        }
    }

    private fun ask(check: Check) {
        if (destroyed) return
        if (checkInFlight) {
            nextCheck = laterOf(nextCheck, check)
            return
        }
        checkInFlight = true
        play.info(
            onAnswer = { info -> flowRecord.whenLoaded { onUpdateInfo(info, check) } },
            onFailure = { error ->
                checkInFlight = false
                if (destroyed) return@info
                // This is expected for sideloaded/debug builds and devices without Play.
                Logger.w(TAG, "Google Play in-app update check unavailable: ${error.message}")
                runNextCheck()
            },
        )
    }

    /** A resume check never replaces a waiting new-update check; a new-update check replaces any. */
    private fun laterOf(waiting: Check?, asked: Check): Check =
        if (waiting != null && !asked.allowStartingNewUpdate) waiting else asked

    private fun runNextCheck() {
        val next = nextCheck ?: return
        nextCheck = null
        ask(next)
    }

    private fun onUpdateInfo(info: PlayUpdateInfo, check: Check) {
        checkInFlight = false
        if (destroyed) return
        if (info.installStatus == InstallStatus.CANCELED || info.installStatus == InstallStatus.FAILED) {
            clearFlowRecord()
        }
        val flexibleFlowRecorded = when (val record = flowRecord.current) {
            is InAppUpdateFlowRecord.Read.Value -> isFlexibleInAppUpdateFlowRecordFor(record.record, info.availableVersionCode)
            // Not known: the flow in progress is taken as a flexible one, left to finish, never taken over full screen.
            InAppUpdateFlowRecord.Read.NotYet, InAppUpdateFlowRecord.Read.Unreadable -> true
        }
        val action = resolveAndroidInAppUpdateAction(
            installStatus = info.installStatus,
            updateAvailability = info.updateAvailability,
            flexibleFlowRecorded = flexibleFlowRecorded,
            allowStartingNewUpdate = check.allowStartingNewUpdate && !flowInFlight,
        )
        when (action) {
            AndroidInAppUpdateAction.SHOW_DOWNLOADED -> {
                flowInFlight = false
                onFlexibleUpdateDownloaded()
            }
            // A download is going: the registered install listener reports its end.
            AndroidInAppUpdateAction.AWAIT_FLEXIBLE_DOWNLOAD -> flowInFlight = true
            AndroidInAppUpdateAction.RESUME_IMMEDIATE -> {
                flowInFlight = false
                if (info.immediateAllowed) startWhenResumed(info, AndroidInAppUpdateKind.IMMEDIATE, check)
            }
            AndroidInAppUpdateAction.START_NEW -> startNewUpdate(info, check)
            // Play has no flow of this app going: one thought in flight ended without telling. Only while the screen is
            // resumed: while it is not, Play's own screen may be on top with the flow not yet begun.
            AndroidInAppUpdateAction.NONE ->
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) flowInFlight = false
        }
        runNextCheck()
    }

    private fun startNewUpdate(info: PlayUpdateInfo, check: Check) {
        val isEmergencyUpdate = isAndroidInAppUpdateEmergency(info.stalenessDays, info.updatePriority)
        if (!check.allowOptionalUpdate && !isEmergencyUpdate) return
        val kind = selectAndroidInAppUpdateKind(
            stalenessDays = info.stalenessDays,
            updatePriority = info.updatePriority,
            flexibleAllowed = info.flexibleAllowed,
            immediateAllowed = info.immediateAllowed,
        ) ?: return
        startWhenResumed(info, kind, check)
    }

    private fun startWhenResumed(info: PlayUpdateInfo, kind: AndroidInAppUpdateKind, check: Check) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            // Left before Play answered: nothing starts on a screen not shown; asked again at the next resume.
            checkWhenResumed = laterOf(checkWhenResumed, check)
            return
        }
        flowInFlight = true
        flowRecord.set(encodeInAppUpdateFlowRecord(kind, info.availableVersionCode))
        val started = play.startFlow(
            info,
            kind,
            onResult = ::onUpdateFlowResult,
            onFailure = { error ->
                flowInFlight = false
                if (destroyed) return@startFlow
                clearFlowRecord()
                Logger.w(TAG, "$kind in-app update failed: ${error.message}")
            },
        )
        if (!started) {
            flowInFlight = false
            clearFlowRecord()
        }
    }

    private fun onUpdateFlowResult(resultCode: Int) {
        if (destroyed) return
        if (resultCode != Activity.RESULT_OK) {
            flowInFlight = false
            clearFlowRecord()
            Logger.w(TAG, "In-app update flow ended with result code $resultCode")
        }
    }

    private fun onInstallStatus(status: Int) {
        when (status) {
            InstallStatus.DOWNLOADED -> {
                flowInFlight = false
                onFlexibleUpdateDownloaded()
            }
            InstallStatus.CANCELED,
            InstallStatus.FAILED,
            InstallStatus.INSTALLED -> {
                flowInFlight = false
                clearFlowRecord()
            }
        }
    }

    private fun clearFlowRecord() {
        flowRecord.set(null)
    }

    companion object {
        private const val TAG = "AndroidInAppUpdate"

        /** The controller of [activity], with Play's own manager unless one is given (tests give Play's fake). */
        fun forActivity(
            activity: ComponentActivity,
            onFlexibleUpdateDownloaded: () -> Unit,
            onFlexibleUpdateCompletionFailed: () -> Unit,
            appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(activity),
        ) = AndroidInAppUpdateController(
            lifecycle = activity.lifecycle,
            play = PlayCoreUpdates(activity, appUpdateManager),
            flowRecord = InAppUpdateFlowRecord.of(activity.applicationContext),
            onFlexibleUpdateDownloaded = onFlexibleUpdateDownloaded,
            onFlexibleUpdateCompletionFailed = onFlexibleUpdateCompletionFailed,
        )
    }
}

/** Where the flow record lives: a small settings file in the app. */
internal interface InAppUpdateFlowStore {
    fun read(): String?
    fun write(record: String?)
}

/**
 * The record of the update flow this app started, one per process: every Activity (a recreated one too) reads and
 * writes the same copy, and the file is read once and written in order on one writer, never on the main thread.
 *
 * - [current] tells "not read yet" and "could not be read" apart from a record that was read ([Read]).
 * - [set] changes the copy at once; a set before the read finished is newer than the file, so the read does not replace it.
 * - [whenLoaded] runs its action at once when the record is known (read, set, or found unreadable), else on [main] once
 *   the read ends.
 */
internal class InAppUpdateFlowRecord(
    private val store: InAppUpdateFlowStore,
    private val writer: java.util.concurrent.Executor,
    private val main: java.util.concurrent.Executor,
) {
    sealed interface Read {
        data object NotYet : Read
        data class Value(val record: String?) : Read
        data object Unreadable : Read
    }

    private val lock = Any()
    private var read: Read = Read.NotYet
    private val waiting = ArrayList<() -> Unit>()

    init {
        writer.execute {
            val fromFile = try {
                Read.Value(store.read())
            } catch (@Suppress("TooGenericExceptionCaught") error: RuntimeException) { // an unreadable file is its own case
                Logger.w(TAG, "Could not read the in-app update record: ${error.message}")
                Read.Unreadable
            }
            val toRun = synchronized(lock) {
                if (read == Read.NotYet) read = fromFile
                waiting.toList().also { waiting.clear() }
            }
            if (toRun.isNotEmpty()) main.execute { toRun.forEach { it() } }
        }
    }

    val current: Read get() = synchronized(lock) { read }

    fun set(record: String?) {
        synchronized(lock) { read = Read.Value(record) }
        writer.execute {
            try {
                store.write(record)
            } catch (@Suppress("TooGenericExceptionCaught") error: RuntimeException) { // the copy stays; the next set writes again
                Logger.w(TAG, "Could not write the in-app update record: ${error.message}")
            }
        }
    }

    fun whenLoaded(action: () -> Unit) {
        val now = synchronized(lock) { (read != Read.NotYet).also { known -> if (!known) waiting += action } }
        if (now) action()
    }

    companion object {
        private const val TAG = "AndroidInAppUpdate"
        private const val FLOW_RECORD_PREFERENCES = "in_app_update"
        private const val KEY_STARTED_FLOW = "started_flow"

        @Volatile
        private var app: InAppUpdateFlowRecord? = null

        /** The process's one record. */
        fun of(context: Context): InAppUpdateFlowRecord {
            app?.let { return it }
            val appContext = context.applicationContext
            // Made outside the lock: only the choice of the one record is under it (its read is queued on the writer).
            val made = lazy {
                InAppUpdateFlowRecord(
                    store = preferencesFlowStore(appContext),
                    writer = Dispatchers.IO.limitedParallelism(1).asExecutor(),
                    main = androidx.core.content.ContextCompat.getMainExecutor(appContext),
                )
            }
            return synchronized(this) { app ?: made.value.also { app = it } }
        }

        private fun preferencesFlowStore(appContext: Context): InAppUpdateFlowStore = object : InAppUpdateFlowStore {
            private val preferences by lazy { appContext.getSharedPreferences(FLOW_RECORD_PREFERENCES, Context.MODE_PRIVATE) }
            override fun read(): String? = preferences.getString(KEY_STARTED_FLOW, null)
            // On the record's own writer thread, written before it returns: the update restarts the app, and `apply()`
            // could leave the record unwritten when the process ended.
            override fun write(record: String?) {
                val written = preferences.commitEdits { if (record == null) remove(KEY_STARTED_FLOW) else putString(KEY_STARTED_FLOW, record) }
                when (written) {
                    PreferencesCommit.Written -> Unit
                    is PreferencesCommit.NotWritten -> Logger.w(TAG, "The started update's record could not be written")
                }
            }
        }
    }
}
