package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiQueuedCommand
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.version.UpdateInfo
import com.valoser.futacha.shared.version.VersionChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

// 11-4 (a): the app lock, the update check and the compatibility AI queue moved from FutachaApp's composition into
// the Activity's ViewModel; these pin what they did there.
@OptIn(ExperimentalCoroutinesApi::class)
class FutachaAppViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private class Checker : VersionChecker {
        var checks = 0
        override val currentVersion = "1.0"
        override suspend fun checkForUpdate(): UpdateInfo {
            checks++
            return UpdateInfo("1.0", "2.$checks", "new")
        }
    }

    private fun TestScope.store() = AppStateStore(BaseInMemoryPlatformStateStorage())

    @Test fun noStoredPasswordOpensTheSessionAndARetryReadsAgain() = runTest(dispatcher) {
        val viewModel = FutachaAppViewModel(store(), compatibilityStore = null, lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())))
        assertEquals(APP_LOCK_HASH_LOADING, viewModel.appLockHash.value)
        advanceUntilIdle()
        assertNull(viewModel.appLockHash.value)
        assertTrue(viewModel.appLockHolder.sessionUnlocked.value)
        // Without a compat store the counter is there at once (process-only).
        assertTrue(viewModel.appLockAttempts.value.loaded)

        viewModel.retryAppLockLoad()
        assertEquals(1, viewModel.appLockLoadAttempt.value)
        advanceUntilIdle()
        assertNull(viewModel.appLockHash.value)
    }

    // Phase 11 audit B5 (design C-9): the ViewModel is kept when the app content leaves composition and comes back
    // (an Activity recreation, a failed mode switch, the network error screen). The unlocked session must not be.
    @Test fun aNewCompositionStartsLockedWhenAPasswordIsSetAndOpenWhenNoneIs() = runTest(dispatcher) {
        val store = store()
        store.setAppLockPassword("audit-password")
        val viewModel = FutachaAppViewModel(store, compatibilityStore = null, lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())))
        viewModel.onAppContentEntersComposition()
        advanceUntilIdle()
        assertTrue(viewModel.appLockHash.value != null && viewModel.appLockHash.value != APP_LOCK_HASH_LOADING)
        assertTrue(!viewModel.appLockHolder.sessionUnlocked.value)
        viewModel.appLockHolder.unlockSession()
        assertTrue(viewModel.appLockHolder.sessionUnlocked.value)

        viewModel.onAppContentEntersComposition()
        assertTrue(!viewModel.appLockHolder.sessionUnlocked.value, "the session stayed unlocked across compositions")

        val open = FutachaAppViewModel(store(), compatibilityStore = null, lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())))
        open.onAppContentEntersComposition()
        advanceUntilIdle()
        assertTrue(open.appLockHolder.sessionUnlocked.value)
        // Coming back with no password does not strand the app on a lock screen nobody can pass.
        open.onAppContentEntersComposition()
        assertTrue(open.appLockHolder.sessionUnlocked.value)
    }

    @Test fun theUpdateCheckRunsOnceAndAgainOnlyWhenTheSettingChanges() = runTest(dispatcher) {
        val checker = Checker()
        val enabled = MutableStateFlow(true)
        val viewModel = FutachaAppViewModel(store(), null, updateCheckEnabled = enabled, lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())))
        viewModel.setVersionChecker(checker)
        viewModel.startUpdateCheck()
        viewModel.startUpdateCheck()
        advanceUntilIdle()
        assertEquals(1, checker.checks)
        assertEquals("2.1", viewModel.updateInfo.value?.latestVersion)

        // Dismissed stays dismissed: a second start (the content shown again) does not ask again.
        viewModel.dismissUpdate()
        viewModel.startUpdateCheck()
        advanceUntilIdle()
        assertNull(viewModel.updateInfo.value)
        assertEquals(1, checker.checks)

        // Turned off, a flexible update is not shown; turned on again, it is asked again.
        enabled.value = false
        advanceUntilIdle()
        assertNull(viewModel.updateInfo.value)
        enabled.value = true
        advanceUntilIdle()
        assertEquals(3, checker.checks)
        assertEquals("2.3", viewModel.updateInfo.value?.latestVersion)
    }

    // Phase 11 audit A1: MainActivity has no checker on the first composition (its network services are not ready
    // yet), so the ViewModel is created and the check started without one. Taken at construction, the checker stayed
    // null and the update notice never appeared.
    @Test fun theUpdateCheckRunsWhenTheCheckerArrivesAfterItWasStarted() = runTest(dispatcher) {
        val checker = Checker()
        val viewModel = FutachaAppViewModel(store(), null, updateCheckEnabled = MutableStateFlow(true), lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())))
        viewModel.startUpdateCheck()
        advanceUntilIdle()
        assertNull(viewModel.updateInfo.value)
        assertEquals(0, checker.checks)

        viewModel.setVersionChecker(checker)
        advanceUntilIdle()
        assertEquals(1, checker.checks)
        assertEquals("2.1", viewModel.updateInfo.value?.latestVersion)

        // The same checker handed over again (a recomposition) does not ask again.
        viewModel.setVersionChecker(checker)
        advanceUntilIdle()
        assertEquals(1, checker.checks)
    }

    @Test fun compatBridgeCommandsAreReceivedOnlyWhileUnlockedAndTakenInOrder() = runTest(dispatcher) {
        val channel = Channel<FutachaAiQueuedCommand>(Channel.UNLIMITED)
        val viewModel = FutachaAppViewModel(store(), null, receiveBridgeCommand = { channel.receive() }, lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())))
        val first = FutachaAiQueuedCommand(FutachaAiCommand(FutachaAiAction.RefreshHistory), TimeSource.Monotonic.markNow(), null)
        val second = FutachaAiQueuedCommand(FutachaAiCommand(FutachaAiAction.OpenBoardList), TimeSource.Monotonic.markNow(), null)
        channel.send(first)
        channel.send(second)
        viewModel.appLockHolder.lockSession()
        viewModel.startCompatBridge()
        viewModel.startCompatBridge()
        advanceUntilIdle()
        // Locked: nothing is taken out of the bridge.
        assertEquals(emptyList(), viewModel.compatBridgeQueue.value)

        viewModel.appLockHolder.openSessionWithoutLock()
        viewModel.appLockHolder.setContentVisible(true)
        advanceUntilIdle()
        assertEquals(listOf(first, second), viewModel.compatBridgeQueue.value)

        // Only the head is consumed; consuming one that is not first changes nothing.
        viewModel.consumeCompatBridge(second)
        assertEquals(listOf(first, second), viewModel.compatBridgeQueue.value)
        viewModel.consumeCompatBridge(first)
        assertEquals(listOf(second), viewModel.compatBridgeQueue.value)
    }
}
