package com.valoser.futacha

import androidx.core.content.edit
import android.app.Activity
import android.content.Context
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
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

/** Owns the Android-only Google Play in-app update lifecycle. */
internal class AndroidInAppUpdateController(
    private val activity: ComponentActivity,
    private val onFlexibleUpdateDownloaded: () -> Unit,
    private val onFlexibleUpdateCompletionFailed: () -> Unit,
    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(activity)
) {
    private var updateCheckInFlight = false
    private var newUpdateCheckPending = false
    private var pendingCheckAllowsOptionalUpdate = true
    private var flowInFlight = false

    // Read with the Activity's start, in the background, so the file is loaded before Play's callbacks need it.
    private val flowRecord = InAppUpdateFlowRecord(activity.applicationContext)

    private val installStateListener = InstallStateUpdatedListener { state ->
        when (state.installStatus()) {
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

    fun register() {
        appUpdateManager.registerListener(installStateListener)
    }

    /**
     * Set by [unregister] (onDestroy). Play's Task callbacks are not tied to the Activity, so one still in flight must
     * not start a flow on the dead Activity or clear the record the next Activity relies on (audit 54).
     */
    private var destroyed = false

    fun unregister() {
        destroyed = true
        appUpdateManager.unregisterListener(installStateListener)
    }

    /** Checks once per Activity instance for a newly available Play update. */
    fun checkForNewUpdate(allowOptionalUpdate: Boolean = true) {
        if (updateCheckInFlight) {
            newUpdateCheckPending = true
            pendingCheckAllowsOptionalUpdate = allowOptionalUpdate
            return
        }
        requestUpdateInfo(
            allowStartingNewUpdate = true,
            allowOptionalUpdate = allowOptionalUpdate
        )
    }

    /** Restores an interrupted immediate flow and detects a downloaded flexible update. */
    fun resumeUpdateIfNeeded() {
        requestUpdateInfo(
            allowStartingNewUpdate = false,
            allowOptionalUpdate = false
        )
    }

    private fun onUpdateFlowResult(resultCode: Int) {
        if (destroyed) return
        if (resultCode != Activity.RESULT_OK) {
            flowInFlight = false
            clearFlowRecord()
            Logger.w(TAG, "In-app update flow ended with result code $resultCode")
        }
    }

    private fun recordFlow(kind: AndroidInAppUpdateKind, info: AppUpdateInfo) {
        flowRecord.set(encodeInAppUpdateFlowRecord(kind, info.availableVersionCode()))
    }

    private fun clearFlowRecord() {
        flowRecord.set(null)
    }

    fun completeFlexibleUpdate() {
        appUpdateManager.completeUpdate()
            .addOnFailureListener { error ->
                Logger.w(TAG, "Could not complete flexible in-app update: ${error.message}")
                onFlexibleUpdateCompletionFailed()
            }
    }

    private fun requestUpdateInfo(
        allowStartingNewUpdate: Boolean,
        allowOptionalUpdate: Boolean
    ) {
        if (destroyed || updateCheckInFlight || flowInFlight) return
        updateCheckInFlight = true
        appUpdateManager.appUpdateInfo
            .addOnSuccessListener { info ->
                flowRecord.whenLoaded(activity) { onUpdateInfo(info, allowStartingNewUpdate, allowOptionalUpdate) }
            }
            .addOnFailureListener { error ->
                updateCheckInFlight = false
                if (destroyed) return@addOnFailureListener
                // This is expected for sideloaded/debug builds and devices without Play.
                Logger.w(TAG, "Google Play in-app update check unavailable: ${error.message}")
                runPendingNewUpdateCheck()
            }
    }

    private fun onUpdateInfo(info: AppUpdateInfo, allowStartingNewUpdate: Boolean, allowOptionalUpdate: Boolean) {
        updateCheckInFlight = false
        if (destroyed) return
        val installStatus = info.installStatus()
        if (installStatus == InstallStatus.CANCELED || installStatus == InstallStatus.FAILED) {
            clearFlowRecord()
        }
        val action = resolveAndroidInAppUpdateAction(
            installStatus = installStatus,
            updateAvailability = info.updateAvailability(),
            flexibleFlowRecorded = isFlexibleInAppUpdateFlowRecordFor(
                flowRecord.value,
                info.availableVersionCode()
            ),
            allowStartingNewUpdate = allowStartingNewUpdate
        )
        when (action) {
            AndroidInAppUpdateAction.SHOW_DOWNLOADED -> {
                flowInFlight = false
                onFlexibleUpdateDownloaded()
            }
            // The registered install listener reports the finished download.
            AndroidInAppUpdateAction.AWAIT_FLEXIBLE_DOWNLOAD -> Unit
            AndroidInAppUpdateAction.RESUME_IMMEDIATE -> resumeImmediateUpdate(info)
            AndroidInAppUpdateAction.START_NEW -> startNewUpdate(info, allowOptionalUpdate)
            AndroidInAppUpdateAction.NONE -> Unit
        }
        runPendingNewUpdateCheck()
    }

    private fun runPendingNewUpdateCheck() {
        if (!newUpdateCheckPending || flowInFlight) return
        newUpdateCheckPending = false
        val allowOptionalUpdate = pendingCheckAllowsOptionalUpdate
        pendingCheckAllowsOptionalUpdate = true
        requestUpdateInfo(
            allowStartingNewUpdate = true,
            allowOptionalUpdate = allowOptionalUpdate
        )
    }

    private fun startNewUpdate(info: AppUpdateInfo, allowOptionalUpdate: Boolean) {
        val isEmergencyUpdate = isAndroidInAppUpdateEmergency(
            stalenessDays = info.clientVersionStalenessDays(),
            updatePriority = info.updatePriority()
        )
        if (!allowOptionalUpdate && !isEmergencyUpdate) {
            return
        }
        val kind = selectAndroidInAppUpdateKind(
            stalenessDays = info.clientVersionStalenessDays(),
            updatePriority = info.updatePriority(),
            flexibleAllowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE),
            immediateAllowed = info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
        ) ?: return
        startUpdate(info, kind)
    }

    private fun resumeImmediateUpdate(info: AppUpdateInfo) {
        if (info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
            startUpdate(info, AndroidInAppUpdateKind.IMMEDIATE)
        }
    }

    private fun startUpdate(info: AppUpdateInfo, kind: AndroidInAppUpdateKind) {
        val appUpdateType = when (kind) {
            AndroidInAppUpdateKind.FLEXIBLE -> AppUpdateType.FLEXIBLE
            AndroidInAppUpdateKind.IMMEDIATE -> AppUpdateType.IMMEDIATE
        }
        flowInFlight = true
        recordFlow(kind, info)
        runCatching {
            appUpdateManager.startUpdateFlow(
                info,
                activity,
                AppUpdateOptions.newBuilder(appUpdateType).build()
            )
        }.onFailure { error ->
            flowInFlight = false
            clearFlowRecord()
            Logger.w(TAG, "Could not start $kind in-app update: ${error.message}")
        }.onSuccess { resultTask ->
            resultTask
                .addOnSuccessListener(::onUpdateFlowResult)
                .addOnFailureListener { error ->
                    flowInFlight = false
                    if (destroyed) return@addOnFailureListener
                    clearFlowRecord()
                    Logger.w(TAG, "$kind in-app update failed: ${error.message}")
                }
        }
    }

    private companion object {
        const val TAG = "AndroidInAppUpdate"
    }
}

/**
 * The record of the update flow this app started, kept in a small settings file. It is read once in the background;
 * Play's callbacks, on the main thread, read the copy in memory ([whenLoaded] waits for the read when it is not done
 * yet). Writes change the copy at once and reach the file in the background, one after another in order.
 */
private class InAppUpdateFlowRecord(context: Context) {
    private val files = Dispatchers.IO.limitedParallelism(1)
    // Not tied to an Activity: a record written as one closes still reaches the file.
    private val scope = CoroutineScope(SupervisorJob() + files)
    private val preferences by lazy { context.getSharedPreferences(FLOW_RECORD_PREFERENCES, Context.MODE_PRIVATE) }
    @Volatile
    private var setSinceStart = false
    // A record set before the read finished is newer than the file's.
    private val loaded = scope.async { preferences.getString(KEY_STARTED_FLOW, null).also { if (!setSinceStart) value = it } }

    @Volatile
    var value: String? = null
        private set

    fun set(record: String?) {
        setSinceStart = true
        value = record
        scope.launch { preferences.edit { if (record == null) remove(KEY_STARTED_FLOW) else putString(KEY_STARTED_FLOW, record) } }
    }

    /** Runs [action] on the main thread once the record is read: at once when it already is. */
    fun whenLoaded(activity: ComponentActivity, action: () -> Unit) {
        if (loaded.isCompleted) {
            action()
        } else {
            activity.lifecycleScope.launch { loaded.await(); action() }
        }
    }

    private companion object {
        const val FLOW_RECORD_PREFERENCES = "in_app_update"
        const val KEY_STARTED_FLOW = "started_flow"
    }
}
