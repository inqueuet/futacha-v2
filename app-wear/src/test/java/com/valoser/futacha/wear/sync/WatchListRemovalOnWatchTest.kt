package com.valoser.futacha.wear.sync

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchList
import com.valoser.futacha.shared.watch.WatchListItem
import com.valoser.futacha.shared.watch.WatchListKind
import com.valoser.futacha.shared.watch.WatchListRemoveAnswer
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.WATCH_COMMAND_UNCONFIRMED_NOTICE
import com.valoser.futacha.wear.WATCH_NOT_CONNECTED_NOTICE
import com.valoser.futacha.wear.WearViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * A delete from the watch's list: the row shows what the phone has, marked while the delete waits; each ending (removed,
 * refused, not sent, no answer) ends the wait once and says what the person needs to know. An item left out of a list is
 * no answer: the delete waits on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchListRemovalOnWatchTest {
    private val cat = WatchListItem("https://may.2chan.net/b/res/1.htm", "may-b", "https://may.2chan.net/b/", "1", "猫", "虹裏", "猫", 1L, true)
    private val dog = cat.copy(key = "https://may.2chan.net/b/res/2.htm", threadId = "2", title = "犬")

    private fun list(vararg patrol: WatchListItem, answers: List<WatchListRemoveAnswer> = emptyList()) =
        WatchList(emptyList(), patrol.toList(), 0, patrol.size, titlesHidden = false, removeAnswers = answers)

    private fun snapshot(list: WatchList?) = WatchSnapshot(1L, emptyList(), emptyList(), emptyList(), 0, 0, watchList = list)

    private class Phone(private val notSent: WatchCommandNotSent? = null, private val notSentLater: Boolean = false) : WatchPhoneCommands {
        val removes = mutableListOf<Pair<WatchListKind, String>>()
        val foundAts = mutableListOf<Long>()
        val later = mutableListOf<() -> Unit>()
        private var next = 0
        override fun requestSnapshot(onNotSent: OnWatchCommandNotSent) = Unit
        override fun requestRefresh(onNotSent: OnWatchCommandNotSent) = Unit
        override fun openBoardOnPhone(boardId: String, boardUrl: String, onNotSent: OnWatchCommandNotSent) = Unit
        override fun openThreadOnPhone(boardId: String, boardUrl: String, threadId: String, onNotSent: OnWatchCommandNotSent) = Unit
        override fun startReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun pauseReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun stopReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun nextReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun previousReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) = Unit
        override fun removeFromWatchList(kind: WatchListKind, key: String, foundAtMillis: Long, onNotSent: OnWatchCommandNotSent): String {
            removes += kind to key
            foundAts += foundAtMillis
            notSent?.let { reason -> if (notSentLater) later += { onNotSent(reason) } else onNotSent(reason) }
            return "c-${++next}"
        }
    }

    private var now = 1_000L
    // Cleared at the end: a ViewModel left alive keeps collecting, and would take the next test's notices.
    private val viewModels = ViewModelStore()
    private fun viewModel(phone: Phone): WearViewModel = ViewModelProvider(viewModels, object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            WearViewModel(ApplicationProvider.getApplicationContext<Application>(), phone, { now }, loadOnStart = false) as T
    })[WearViewModel::class.java]
    private fun show(list: WatchList?) {
        WatchSnapshotStoreAccess.restore(WatchSnapshotStoreAccess.Held(snapshot(list), null, emptySet()))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun removing(vm: WearViewModel) = vm.removingFromWatchList.value.map { it.key }

    @Before fun start() = WatchSnapshotStoreAccess.forget()
    @After fun end() {
        viewModels.clear()
        WatchSnapshotStoreAccess.forget()
    }

    @Test fun theRowGoesOnlyWhenTheListFromThePhoneLeavesItOut() {
        val phone = Phone()
        val vm = viewModel(phone)
        show(list(cat, dog))
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        vm.removeFromWatchList(WatchListKind.Patrol, cat) // a second tap while it waits sends nothing
        assertEquals(listOf(WatchListKind.Patrol to cat.key), phone.removes)
        // The delete names which result of the address the watch showed.
        assertEquals(listOf(cat.foundAtMillis), phone.foundAts)
        assertEquals(listOf(cat.key), removing(vm))
        show(list(cat, dog)) // a list built before the delete: still waiting
        assertEquals(listOf(cat.key), removing(vm))
        show(list(dog, answers = listOf(WatchListRemoveAnswer("c-1", true))))
        assertEquals(emptyList<String>(), removing(vm))
    }

    @Test fun aRefusedDeleteKeepsTheRowAndSaysSo() {
        val vm = viewModel(Phone())
        show(list(cat))
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        show(list(cat, answers = listOf(WatchListRemoveAnswer("c-1", false))))
        assertEquals(emptyList<String>(), removing(vm))
        assertEquals(WATCH_LIST_NOT_REMOVED_NOTICE, vm.statusMessage.value)
    }

    @Test fun noAnswerInTimeEndsTheWaitAndSaysSo() {
        val vm = viewModel(Phone())
        show(list(cat))
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        now += WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS))
        assertEquals(emptyList<String>(), removing(vm))
        assertEquals(WATCH_LIST_NO_ANSWER_NOTICE, vm.statusMessage.value)
    }

    @Test fun aDeleteNotSentDoesNotWait() {
        val vm = viewModel(Phone(notSent = WatchCommandNotSent.NotConnected))
        show(list(cat))
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        assertEquals(emptyList<String>(), removing(vm))
        assertEquals(WATCH_NOT_CONNECTED_NOTICE, vm.statusMessage.value)
    }

    /** "Not sent" can also come after the delete started waiting (the phone looked up, then the send failed). */
    @Test fun aDeleteNotSentLaterEndsItsWait() {
        val phone = Phone(notSent = WatchCommandNotSent.NotConnected, notSentLater = true)
        val vm = viewModel(phone)
        show(list(cat))
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        assertEquals(listOf(cat.key), removing(vm))
        phone.later.forEach { it() }
        assertEquals(emptyList<String>(), removing(vm))
        assertEquals(WATCH_NOT_CONNECTED_NOTICE, vm.statusMessage.value)
    }

    /** A send handed over with no answer in time may still arrive: the delete keeps waiting for the phone's answer. */
    @Test fun aDeleteWhoseSendIsUnconfirmedKeepsWaiting() {
        val phone = Phone(notSent = WatchCommandNotSent.Unconfirmed, notSentLater = true)
        val vm = viewModel(phone)
        show(list(cat))
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        phone.later.forEach { it() }
        assertEquals(listOf(cat.key), removing(vm))
        assertEquals(WATCH_COMMAND_UNCONFIRMED_NOTICE, vm.statusMessage.value)
        // The phone's answer to the delete ends the wait.
        show(list(answers = listOf(WatchListRemoveAnswer("c-1", true))))
        assertEquals(emptyList<String>(), removing(vm))
    }

    /** Only an item of a list a phone sent is deleted: an older phone sends no list and could not read the command. */
    @Test fun nothingIsSentForAnItemNotInTheListFromThePhone() {
        val phone = Phone()
        val vm = viewModel(phone)
        show(null)
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        show(list(dog))
        vm.removeFromWatchList(WatchListKind.Patrol, cat)
        vm.removeFromWatchList(WatchListKind.WatchWordMatch, dog) // in the other heading only
        assertEquals(emptyList<Pair<WatchListKind, String>>(), phone.removes)
    }

    /**
     * The phone leaves items out of the list for its size, its count and the lock: an item left out is no answer, and a
     * failure answered after it was left out is still said. Before, the wait ended when the item left the list.
     */
    @Test fun anItemLeftOutOfTheListStillWaitsForItsAnswer() {
        val removals = PendingWatchListRemovals()
        removals.sent(PendingWatchListRemoval("c-1", WatchListKind.Patrol, cat.key, 0L))
        removals.sent(PendingWatchListRemoval("c-2", WatchListKind.Patrol, dog.key, 0L))
        assertEquals(emptyList<String>(), removals.answered(list(dog)))
        assertEquals(emptyList<String>(), removals.answered(null))
        val locked = WatchList(emptyList(), emptyList(), 0, 2, titlesHidden = true)
        assertEquals(emptyList<String>(), removals.answered(locked))
        assertEquals(listOf("c-1", "c-2"), removals.pending.value.map { it.commandId })
        assertEquals(listOf(WATCH_LIST_NOT_REMOVED_NOTICE), removals.answered(locked.copy(removeAnswers = listOf(WatchListRemoveAnswer("c-1", false)))))
        assertEquals(listOf("c-2"), removals.pending.value.map { it.commandId })
        assertEquals(listOf(WATCH_LIST_NO_ANSWER_NOTICE), removals.expire(Long.MAX_VALUE))
    }
}
