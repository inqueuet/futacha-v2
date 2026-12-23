package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.util.closeEach
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.valoser.futacha.shared.ai.FutachaAiCommandBridge
import com.valoser.futacha.shared.ai.FutachaAiQueuedCommand
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.version.UpdateInfo
import com.valoser.futacha.shared.version.VersionChecker
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "FutachaAppViewModel"
internal const val APP_LOCK_HASH_LOADING = "__futacha_app_lock_loading__"
internal const val APP_LOCK_HASH_ERROR = "__futacha_app_lock_error__"

/** The wrong-password counter as the lock screen needs it: loaded yet, and what was stored. */
internal data class AppLockAttemptsUi(val loaded: Boolean, val state: AppLockAttemptState)

/**
 * The app-wide state above the mode split (11-4 (a), docs/archive/v2-phase11-design-11-4.md): the app lock, the update check
 * and the compatibility mode's share of the AI command bridge. Owned by the Activity, which shows one mode for its
 * whole life (a mode switch starts a new Activity), so it lives as long as the mode on screen.
 */
internal class FutachaAppViewModel(
    stateStore: AppStateStore,
    compatibilityStore: ClassicStore?,
    private val updateCheckEnabled: kotlinx.coroutines.flow.Flow<Boolean> = stateStore.isUpdateCheckEnabled,
    private val receiveBridgeCommand: suspend () -> FutachaAiQueuedCommand = { FutachaAiCommandBridge.receiveQueued() },
    createSpeechRuntime: () -> com.valoser.futacha.shared.audio.SpeechRuntime = {
        error("This host gives the app no speech runtime")
    },
    createAnalysisModels: (com.valoser.futacha.shared.media.MediaFeatureGate) -> com.valoser.futacha.shared.media.analysis.ModelStore = {
        error("This host gives the app no analysis model store")
    },
    /** Where the saves a person's tries make run: they end even when the activity goes (the ViewModel's scope ends then). */
    private val lastingWork: com.valoser.futacha.shared.ui.LastingWork,
) : ViewModel() {
    /**
     * 12-6: the gate of the image and video features (editors, prompts), kept with the model store it guards. Before,
     * FutachaApp's content remembered it per state store; this ViewModel is per state store too. The content still
     * sets it from the settings and turns it off when it leaves composition, which ends what the old permits run.
     */
    val mediaFeatureGate = com.valoser.futacha.shared.media.MediaFeatureGate()

    private val analysisModelsValue = lazy { createAnalysisModels(mediaFeatureGate) }

    /**
     * 12-6: the editors' model store (downloads, imports, verification), made on first use and closed with this
     * ViewModel. Before, the content remembered it and closed it when it left composition; now the gate the content
     * turns off there cancels its work instead, and the store stays for the content that comes back.
     */
    val analysisModels: com.valoser.futacha.shared.media.analysis.ModelStore
        get() = analysisModelsValue.value

    private val speechRuntimeValue = lazy(createSpeechRuntime)

    /**
     * 12-6: the read-aloud runtime of every mode (the voice data, the VOICEVOX engines, the fallback notice), made on
     * first use and closed with this ViewModel. Before, FutachaApp's content remembered it and closed it when it left
     * composition; [onAppContentLeavesComposition] keeps what that did to the reading and the voice download.
     */
    val speechRuntime: com.valoser.futacha.shared.audio.SpeechRuntime
        get() = speechRuntimeValue.value

    /**
     * The app content leaves composition while this ViewModel stays (the network error screen and its retry, a mode
     * switch that failed). Nothing goes on being read, and a voice download stops (it kept its resumable bytes), as
     * when the content closed its own runtime. A voice deletion that already began finishes (it reverts the voice
     * setting first and must not stop half way; leaving the settings screen does not stop it either).
     */
    fun onAppContentLeavesComposition() {
        if (!speechRuntimeValue.isInitialized()) return
        speechRuntime.stop()
        speechRuntime.cancelVoiceAssetDownload()
    }

    override fun onCleared() {
        closeEach(
            { if (speechRuntimeValue.isInitialized()) speechRuntime.close() },
            { if (analysisModelsValue.isInitialized()) analysisModels.close() },
        )
    }

    /** The session flag lives outside composition: Android pauses recomposition after ON_STOP (C-1). */
    val appLockHolder = FutachaAppLockHolder()

    /**
     * The app content enters composition: the session starts locked, as it did while the holder was remembered there
     * (before 11-4 a new composition made a new, locked holder). This ViewModel outlives a composition: it is kept
     * across an Activity recreation, and across the app content leaving and coming back inside one Activity (a mode
     * switch that failed, the network error screen and its retry). Without this an unlocked session stayed unlocked
     * there, which docs/archive/v2-phase11-design.md 11-4 (C-9) rules out (Phase 11 audit B5). No password: opened at once.
     */
    fun onAppContentEntersComposition() {
        appLockHolder.lockSession()
        if (appLockHash.value == null) appLockHolder.openSessionWithoutLock()
    }

    private val _appLockLoadAttempt = MutableStateFlow(0)
    /** Bumped by the lock screen's retry; the native policy subscription restarts with it too. */
    val appLockLoadAttempt: StateFlow<Int> = _appLockLoadAttempt.asStateFlow()

    /** The stored hash, or [APP_LOCK_HASH_LOADING] while it is read and [APP_LOCK_HASH_ERROR] when it failed. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val appLockHash: StateFlow<String?> = _appLockLoadAttempt
        .transformLatest {
            emit(APP_LOCK_HASH_LOADING)
            emitAll(
                stateStore.appLockPasswordHash.catch { error ->
                    if (error is CancellationException) throw error
                    Logger.e(TAG, "Failed to load app lock password hash", error)
                    emit(APP_LOCK_HASH_ERROR)
                }
            )
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, APP_LOCK_HASH_LOADING)

    fun retryAppLockLoad() {
        _appLockLoadAttempt.update { it + 1 }
    }

    // The wrong-password counter / cool-down is kept in the shared compat store (all modes pass the same one) so a
    // force-stop does not reset it; without a store it lives for the process only.
    private val appLockAttemptsStorage = compatibilityStore?.let(::createAppLockAttemptsStorage)

    val appLockAttempts: StateFlow<AppLockAttemptsUi> = flow {
        val storage = appLockAttemptsStorage
        if (storage == null) emit(AppLockAttemptsUi(loaded = true, state = AppLockAttemptState()))
        else emit(AppLockAttemptsUi(loaded = true, state = storage.load()))
    }.stateIn(
        viewModelScope, SharingStarted.Eagerly,
        AppLockAttemptsUi(loaded = appLockAttemptsStorage == null, state = AppLockAttemptState())
    )

    /**
     * Saved on the lasting work: neither leaving the lock screen nor backing out of the activity (which ends the
     * ViewModel's scope) cuts a save short, so a wrong password's count is never lost by leaving quickly.
     */
    fun saveAppLockAttempts(state: AppLockAttemptState) {
        val storage = appLockAttemptsStorage ?: return
        // The answer (written or not) is for the storage's own bookkeeping; the state on the screen is the one shown.
        lastingWork.launch { val _ = storage.save(state) }
    }

    init {
        viewModelScope.launch {
            appLockHash.collect { if (it == null) appLockHolder.openSessionWithoutLock() }
        }
    }

    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    /** An update to tell about; null once dismissed, or when there is none. */
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()
    private var updateCheck: Job? = null

    // Not a constructor value: the Activity has no checker until its network services are ready, which is after the
    // first composition creates this ViewModel. Taken at construction it stayed null for the Activity's whole life
    // and the update notice never came (Phase 11 audit, A1).
    private val versionChecker = MutableStateFlow<VersionChecker?>(null)

    /** The checker as the Activity has it now; null until its network services are ready. */
    fun setVersionChecker(checker: VersionChecker?) {
        versionChecker.value = checker
    }

    /**
     * Starts the update check once the app content is first shown; again when the checker arrives or changes, and on
     * each change of the setting (as the LaunchedEffect(versionChecker, updateCheckEnabled) before 11-4 did).
     */
    fun startUpdateCheck() {
        if (updateCheck != null) return
        updateCheck = viewModelScope.launch {
            combine(versionChecker, updateCheckEnabled.distinctUntilChanged()) { checker, enabled -> checker to enabled }
                .collectLatest { (checker, enabled) ->
                    _updateInfo.value = fetchFutachaUpdateInfoIfEnabled(enabled = enabled, versionChecker = checker) {
                        Logger.e(TAG, "Version check failed", it)
                    }
                }
        }
    }

    fun dismissUpdate() {
        _updateInfo.value = null
    }

    private val _compatBridgeQueue = MutableStateFlow<List<FutachaAiQueuedCommand>>(emptyList())
    /**
     * The compatibility mode's AI commands from the bridge (C-3): received only while unlocked, each with its arrival
     * time so one that waited behind a relock is dropped as in the modern mode (C-1).
     */
    val compatBridgeQueue: StateFlow<List<FutachaAiQueuedCommand>> = _compatBridgeQueue.asStateFlow()
    private var compatBridge: Job? = null

    fun startCompatBridge() {
        if (compatBridge != null) return
        compatBridge = viewModelScope.launch {
            while (true) {
                appLockHolder.awaitUnlocked()
                val queued = receiveBridgeCommand()
                _compatBridgeQueue.update { enqueuePlatformAiCommand(it, queued) }
            }
        }
    }

    /** Takes [head] off the queue if it is still first. */
    fun consumeCompatBridge(head: FutachaAiQueuedCommand) {
        _compatBridgeQueue.update { queue -> if (queue.firstOrNull() === head) consumePlatformAiCommand(queue, head) else queue }
    }

    companion object {
        /**
         * The key in the Activity's store: per mode, and per state store so a test that hosts the app again with
         * another store does not get the first one's state.
         */
        fun key(profile: com.valoser.futacha.shared.mode.ExperienceProfile, stateStore: AppStateStore): String =
            "FutachaApp:${profile.name}:${System.identityHashCode(stateStore)}"
    }
}
