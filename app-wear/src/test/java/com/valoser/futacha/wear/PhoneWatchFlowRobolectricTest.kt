package com.valoser.futacha.wear

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import com.valoser.futacha.shared.watch.WatchListKind
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.sync.OnWatchCommandNotSent
import com.valoser.futacha.wear.sync.PhoneReach
import com.valoser.futacha.wear.sync.WatchPhoneCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The real phone watch of the view model, answered through [PhoneReach] in any order: the first lookup of a registration
 * that failed, answering after the next registration, changes nothing (a success voided the new lookup with an old empty
 * answer, a failure marked the phone missing); a registration or lookup that throws at once still ends the run and
 * removes the listener.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneWatchFlowRobolectricTest {
    private class SilentPhone : WatchPhoneCommands {
        override fun requestSnapshot(onNotSent: OnWatchCommandNotSent) = Unit
        override fun requestRefresh(onNotSent: OnWatchCommandNotSent) = Unit
        override fun openBoardOnPhone(boardId: String, boardUrl: String, onNotSent: OnWatchCommandNotSent) = Unit
        override fun openThreadOnPhone(boardId: String, boardUrl: String, threadId: String, onNotSent: OnWatchCommandNotSent) = Unit
        override fun startReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun pauseReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun stopReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun nextReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun previousReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun removeFromWatchList(kind: WatchListKind, key: String, foundAtMillis: Long, onNotSent: OnWatchCommandNotSent) = "c"
    }

    private class Phone : Node {
        override fun getId(): String = "phone"
        override fun getDisplayName(): String = "phone"
        override fun isNearby(): Boolean = true
    }

    private class Info(private val nodes: Set<Node>) : CapabilityInfo {
        override fun getName(): String = "futacha_phone_v2"
        override fun getNodes(): Set<Node> = nodes
    }

    /** Each call is answered by the test, or throws when it is the one named in [throwAt]. */
    private class FakeReach(private val throwAt: String? = null) : PhoneReach {
        val registrations = mutableListOf<TaskCompletionSource<Void>>()
        val lookups = mutableListOf<TaskCompletionSource<CapabilityInfo>>()
        var added = 0
        var removed = 0
        override fun addListener(listener: CapabilityClient.OnCapabilityChangedListener): Task<Void> {
            if (throwAt == "add") throw IllegalStateException("registration")
            added++
            return TaskCompletionSource<Void>().also { registrations += it }.task
        }
        override fun stopListening(listener: CapabilityClient.OnCapabilityChangedListener): Task<Boolean> {
            removed++
            return Tasks.forResult(true)
        }
        override fun reachablePhones(): Task<CapabilityInfo> {
            if (throwAt == "lookup") throw IllegalStateException("lookup")
            return TaskCompletionSource<CapabilityInfo>().also { lookups += it }.task
        }
        override fun connectedNodes(): Task<List<Node>> = Tasks.forResult(listOf(Phone()))
    }

    /** The view models of a test are cleared after it: one left alive takes what the next test's events. */
    private val stores = mutableListOf<ViewModelStore>()

    @After fun clearViewModels() {
        scope.coroutineContext[Job]?.cancel()
        stores.forEach { it.clear() }
        idle()
    }

    private fun viewModel(reach: FakeReach): WearViewModel {
        val store = ViewModelStore().also { stores += it }
        return ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = WearViewModel(
                application = ApplicationProvider.getApplicationContext<Application>(),
                commands = SilentPhone(),
                elapsedRealtime = { 1_000L },
                loadOnStart = false,
                phoneReach = reach,
            ) as T
        })[WearViewModel::class.java]
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the ticks (each asks the system off the main thread) until [done]. */
    private fun tickUntil(done: () -> Boolean) {
        repeat(200) {
            if (done()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(WATCH_NOW_TICK_MILLIS / 10))
            Thread.sleep(5)
        }
        assertTrue("the tick never came", done())
    }

    private val scope = CoroutineScope(Dispatchers.Main)

    private fun watch(model: WearViewModel, ended: MutableList<Result<Unit>>): Job =
        scope.launch { ended += runCatching { model.watchPhoneWhileVisible() } }

    @Test fun anEarlierRegistrationsLookupAnsweringLateDoesNotVoidTheNewOne() {
        val reach = FakeReach()
        val model = viewModel(reach)
        val ended = mutableListOf<Result<Unit>>()
        val job = watch(model, ended)
        idle()
        reach.registrations[0].setException(IllegalStateException("not registered"))
        tickUntil { reach.registrations.size == 2 }
        reach.registrations[1].setResult(null)
        idle()
        // The first registration's lookup answers now, with an old "no phone".
        reach.lookups[0].setResult(Info(emptySet()))
        idle()
        assertFalse("an old lookup changed what the screen shows", model.peer.value.peerChecked)
        reach.lookups[1].setResult(Info(setOf(Phone())))
        idle()
        assertTrue("the new lookup was voided", model.peer.value.hasV2PhoneNode)
        job.cancel(); idle()
    }

    @Test fun anEarlierRegistrationsLookupFailingLateDoesNotMarkThePhoneMissing() {
        val reach = FakeReach()
        val model = viewModel(reach)
        val ended = mutableListOf<Result<Unit>>()
        val job = watch(model, ended)
        idle()
        reach.registrations[0].setException(IllegalStateException("not registered"))
        tickUntil { reach.registrations.size == 2 }
        reach.lookups[0].setException(IllegalStateException("lookup"))
        idle()
        assertFalse(model.peer.value.peerChecked)
        reach.lookups[1].setResult(Info(setOf(Phone())))
        idle()
        assertTrue(model.peer.value.hasV2PhoneNode)
        job.cancel(); idle()
    }

    @Test fun aRegistrationOrLookupThatThrowsAtOnceStillEndsTheRunAndRemovesTheListener() {
        for (stage in listOf("add", "lookup")) {
            val reach = FakeReach(throwAt = stage)
            val model = viewModel(reach)
            val ended = mutableListOf<Result<Unit>>()
            watch(model, ended)
            idle()
            assertEquals(stage, 1, ended.size)
            assertTrue(stage, ended.single().isFailure)
            assertEquals("$stage: the listener is removed once", 1, reach.removed)
        }
    }

    @Test fun aCancelledWatchRemovesTheListenerOnce() {
        val reach = FakeReach()
        val model = viewModel(reach)
        val ended = mutableListOf<Result<Unit>>()
        val job = watch(model, ended)
        idle()
        job.cancel()
        // The tick may be asking the system off the main thread; the run ends once that returns.
        tickUntil { ended.isNotEmpty() }
        assertEquals(1, reach.added)
        assertEquals(1, reach.removed)
    }
}
