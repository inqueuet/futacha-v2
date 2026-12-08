package com.valoser.futacha.wear

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.sync.OnWatchCommandNotSent
import com.valoser.futacha.wear.sync.WatchCommandNotSent
import com.valoser.futacha.wear.sync.WatchPhoneCommands
import com.valoser.futacha.wear.sync.WATCH_PEER_CAPABILITY_GRACE_MILLIS
import com.valoser.futacha.wear.sync.WatchPeerState
import com.valoser.futacha.wear.sync.WatchPhoneModeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WearViewModelRobolectricTest {
    /** A phone that is never reached: every request reports at once that it was not sent ("not connected" by default). */
    private class UnreachablePhone(private val reason: WatchCommandNotSent = WatchCommandNotSent.NotConnected) : WatchPhoneCommands {
        val sent = mutableListOf<String>()
        override fun requestSnapshot(onNotSent: OnWatchCommandNotSent) { sent += "snapshot"; onNotSent(reason) }
        override fun requestRefresh(onNotSent: OnWatchCommandNotSent) { sent += "refresh"; onNotSent(reason) }
        override fun openBoardOnPhone(boardId: String, boardUrl: String, onNotSent: OnWatchCommandNotSent) { sent += "board"; onNotSent(reason) }
        override fun openThreadOnPhone(boardId: String, boardUrl: String, threadId: String, onNotSent: OnWatchCommandNotSent) { sent += "thread"; onNotSent(reason) }
        override fun startReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) { sent += "start"; onNotSent(reason) }
        override fun pauseReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) { sent += "pause"; onNotSent(reason) }
        override fun stopReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) { sent += "stop"; onNotSent(reason) }
        override fun nextReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) { sent += "next"; onNotSent(reason) }
        override fun previousReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) { sent += "previous"; onNotSent(reason) }
    }

    private fun newViewModel(phone: WatchPhoneCommands) = WearViewModel(
        application = ApplicationProvider.getApplicationContext<Application>(),
        commands = phone,
        elapsedRealtime = { 1_000L },
        loadOnStart = false
    )

    @Test
    fun aCommandWhileDisconnectedSaysNotConnected() {
        val phone = UnreachablePhone()
        val viewModel = newViewModel(phone)
        viewModel.refresh()
        assertEquals(listOf("refresh"), phone.sent)
        assertEquals(WATCH_NOT_CONNECTED_NOTICE, viewModel.statusMessage.value)
    }

    // Audit 07: a command over the size limit was dropped with only a log, so "requested" stayed on the screen.
    @Test
    fun aCommandTooLargeToSendSaysSo() {
        val phone = UnreachablePhone(WatchCommandNotSent.TooLarge)
        val viewModel = newViewModel(phone)
        viewModel.refresh()
        assertEquals(listOf("refresh"), phone.sent)
        assertEquals(WATCH_COMMAND_TOO_LARGE_NOTICE, viewModel.statusMessage.value)
    }

    @Test
    fun theStatusMessageClearsAfterAFewSeconds() {
        val viewModel = newViewModel(UnreachablePhone())
        viewModel.requestSync()
        assertEquals(WATCH_NOT_CONNECTED_NOTICE, viewModel.statusMessage.value)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(WATCH_STATUS_MESSAGE_MILLIS - 100))
        assertEquals(WATCH_NOT_CONNECTED_NOTICE, viewModel.statusMessage.value)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertNull(viewModel.statusMessage.value)
    }

    @Test
    fun aNewDroppedCommandShowsTheDroppedNotice() {
        val viewModel = newViewModel(UnreachablePhone())
        shadowOf(Looper.getMainLooper()).idle()
        WatchPhoneModeStore.recordDroppedCommand()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(WATCH_COMMAND_DROPPED_NOTICE, viewModel.statusMessage.value)
    }

    @Test
    fun reachabilityIsUnknownUntilChecked() {
        val viewModel = newViewModel(UnreachablePhone())
        assertEquals(null, viewModel.isPhoneReachable(viewModel.peer.value))
        assertTrue(viewModel.isPhoneReachable(WearPeerUi(peerChecked = true, hasV2PhoneNode = true)) == true)
    }

    /** Start-up order (audit 3): the version read at launch predates the missing capability. */
    @Test
    fun aV1PhoneIsReportedOutdatedAfterTheGraceRereadsTheSnapshot() {
        var now = 1_000L
        var rereads = 0
        // Cleared at the end, so its dropped-command collector does not outlive the test.
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = WearViewModel(
                application = ApplicationProvider.getApplicationContext<Application>(),
                commands = UnreachablePhone(),
                elapsedRealtime = { now },
                loadOnStart = false,
                rereadPhoneProtocolVersion = { rereads++; WatchPhoneModeStore.recordPhoneProtocolVersion(1, now) }
            ) as T
        })[WearViewModel::class.java]
        // The launch-time read of the persisted v1 snapshot DataItem.
        WatchPhoneModeStore.recordPhoneProtocolVersion(1, now)
        now = 2_000L
        viewModel.onConnectedNodes(hasConnectedNode = true, v2Reachable = false)
        assertEquals(0, rereads)
        now += WATCH_PEER_CAPABILITY_GRACE_MILLIS
        viewModel.rereadPhoneVersionAfterGrace()
        viewModel.rereadPhoneVersionAfterGrace()
        assertEquals(1, rereads)
        viewModel.onConnectedNodes(hasConnectedNode = true, v2Reachable = false)
        assertEquals(
            WatchPeerState.PhoneOutdated,
            viewModel.peerState(viewModel.peer.value, viewModel.phoneProtocolVersion.value)
        )
        store.clear()
    }
}
