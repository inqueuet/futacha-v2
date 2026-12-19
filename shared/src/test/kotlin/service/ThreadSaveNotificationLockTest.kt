package com.valoser.futacha.shared.service

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import com.valoser.futacha.shared.notification.FakeNotificationSystem
import com.valoser.futacha.shared.notification.FakeNotificationSystem.Answer
import com.valoser.futacha.shared.notification.NotificationPost
import kotlinx.coroutines.delay
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals

/**
 * Audit 2026-12-08 G27: setting the app lock during a save changed only a flag; the progress notification was built
 * again only when progress came (700 ms apart) or the next save began, so a save whose progress stood still kept
 * showing the thread's title. The notification is now posted again when the flag changes, and made again until the system
 * is seen to show it (FakeNotificationSystem makes each of Android's answers).
 */
class ThreadSaveNotificationLockTest {
    private suspend fun settle() = repeat(5) { yield() }

    private val id = 4101

    @Test
    fun theNotificationIsPostedAgainWhenTheLockIsSetWhileTheProgressStandsStill() = runBlocking {
        val progress = MutableStateFlow<String?>("50%")
        val hidden = MutableStateFlow(false)
        val system = FakeNotificationSystem<Pair<String?, Boolean>>()
        var lastAt = 0L
        val now = 10_000L
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            collectSaveProgressNotifications(
                progress = progress,
                hidden = hidden,
                start = SaveNotificationAsked(false, null),
                nowMillis = { now },
                lastPostedAt = { lastAt },
                markPosted = { lastAt = it },
                settleMillis = 0L,
                seen = { system.notifications.seen(id, it) },
            ) { p, h -> system.notifications.post(id, p to h) }
        }
        settle()
        assertEquals(listOf<Pair<String?, Boolean>>("50%" to false), system.asked.map { it.first })

        // The lock is set at the same moment (well inside the 700 ms), with no new progress.
        hidden.value = true
        settle()
        assertEquals(listOf<Pair<String?, Boolean>>("50%" to false, "50%" to true), system.asked.map { it.first })

        // Progress inside the interval is still held back, as before.
        progress.value = "51%"
        settle()
        assertEquals(2, system.asked.size)
        job.cancel()
    }

    /**
     * What the notification shows changes only when the system is seen to show the post. A hide the system refuses, or
     * takes without an error and drops (Android drops an update of an app that updates too fast), or applies late, is
     * made again while the progress stands still (null, or no new value), until the system shows it; before, a taken
     * post was taken as shown and the title stayed under the lock.
     */
    @Test
    fun aHideNotShownIsMadeAgainUntilTheSystemShowsItWhateverTheProgress() = runBlocking {
        for (still in listOf<String?>(null, "50%")) for (way in listOf(Answer.REFUSE, Answer.DROP, Answer.LATE)) for (times in 1..3) {
            val label = "progress $still, $way $times times"
            val progress = MutableStateFlow(still)
            val hidden = MutableStateFlow(false)
            var left = times
            val system = FakeNotificationSystem<Boolean>(decide = { h -> if (h && left > 0) { left--; way } else Answer.SHOW })
            val start = system.notifications.post(id, false) as NotificationPost.Accepted
            var lastAt = 0L
            val job = launch {
                collectSaveProgressNotifications(
                    progress = progress, hidden = hidden, start = SaveNotificationAsked(false, start),
                    nowMillis = { 10_000L }, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                    settleMillis = 5L, retryDelayMillis = { 1L },
                    seen = { system.notifications.seen(id, it) },
                ) { _, h -> system.notifications.post(id, h) }
            }
            delay(50)
            hidden.value = true
            val deadline = System.currentTimeMillis() + 5_000
            while (system.shown[id] != true && System.currentTimeMillis() < deadline) delay(5)
            job.cancel()
            assertEquals(true, system.shown[id], "$label: the title stays under the lock")
            assertEquals(times, system.count(way), label)
        }
    }

    /** A late post that the system applies within the settle time is seen, and not made again. */
    @Test
    fun aLatePostAppliedWithinTheSettleTimeIsNotMadeAgain() = runBlocking {
        val system = FakeNotificationSystem<Boolean>(decide = { Answer.LATE })
        val hidden = MutableStateFlow(false)
        var lastAt = 10_000L
        val job = launch {
            collectSaveProgressNotifications(
                progress = MutableStateFlow<String?>(null), hidden = hidden, start = SaveNotificationAsked(false, null),
                nowMillis = { 10_000L }, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                settleMillis = 200L, retryDelayMillis = { 1L },
                seen = { system.notifications.seen(id, it) },
            ) { _, h -> system.notifications.post(id, h) }
        }
        val applier = launch { while (true) { delay(20); system.applyLate() } }
        delay(100)
        hidden.value = true
        delay(600)
        job.cancel()
        applier.cancel()
        assertEquals(true, system.shown[id])
        assertEquals(listOf(false, true), system.asked.map { it.first })
    }

    /** The collector starts from what the foreground notification was asked to show, not from the flag's value when it starts. */
    @Test
    fun aLockSetBetweenTheForegroundStartAndTheCollectorIsPosted() = runBlocking {
        val system = FakeNotificationSystem<Boolean>()
        val start = system.notifications.post(id, false) as NotificationPost.Accepted
        var lastAt = 10_000L // a progress post was just made: only a change of what is shown posts now
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            collectSaveProgressNotifications(
                progress = MutableStateFlow<String?>(null), hidden = MutableStateFlow(true),
                start = SaveNotificationAsked(false, start),
                nowMillis = { 10_000L }, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                settleMillis = 0L, seen = { system.notifications.seen(id, it) },
            ) { _, h -> system.notifications.post(id, h) }
        }
        settle()
        job.cancel()
        assertEquals(listOf(false, true), system.asked.map { it.first })
    }

    /** The foreground notification's own post is seen first: when the system shows it, it is not made again. */
    @Test
    fun aForegroundStartTheSystemShowsIsNotMadeAgainAndOneItDroppedIs() = runBlocking {
        for (way in listOf(Answer.SHOW, Answer.DROP)) {
            val system = FakeNotificationSystem<Boolean>(mutableListOf(way))
            system.showUnmarked(id, false) // the notification before: the title
            val start = system.notifications.post(id, true) as NotificationPost.Accepted
            var lastAt = 10_000L
            val job = launch {
                collectSaveProgressNotifications(
                    progress = MutableStateFlow<String?>(null), hidden = MutableStateFlow(true),
                    start = SaveNotificationAsked(true, start),
                    nowMillis = { 10_000L }, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                    settleMillis = 5L, retryDelayMillis = { 1L }, seen = { system.notifications.seen(id, it) },
                ) { _, h -> system.notifications.post(id, h) }
            }
            delay(200)
            job.cancel()
            assertEquals(true, system.shown[id], "$way")
            assertEquals(if (way == Answer.SHOW) 1 else 2, system.asked.size, "$way")
        }
    }

    /** A hide the person removes before it is seen shows no title: it is not made again (that would bring it back). */
    @Test
    fun aHideRemovedBeforeItIsSeenIsNotBroughtBack() = runBlocking {
        val system = FakeNotificationSystem<Boolean>()
        val start = system.notifications.post(id, false) as NotificationPost.Accepted
        val hidden = MutableStateFlow(false)
        var lastAt = 10_000L
        val job = launch {
            collectSaveProgressNotifications(
                progress = MutableStateFlow<String?>(null), hidden = hidden, start = SaveNotificationAsked(false, start),
                nowMillis = { 10_000L }, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                settleMillis = 100L, retryDelayMillis = { 1L }, seen = { system.notifications.seen(id, it) },
            ) { _, h -> system.notifications.post(id, h).also { if (h) system.remove(id) } }
        }
        delay(150)
        hidden.value = true
        delay(500)
        job.cancel()
        assertEquals(null, system.shown[id])
        assertEquals(listOf(false, true), system.asked.map { it.first })
    }

    /** A request that changes while a refused post waits to be tried again: the newest one is what gets shown. */
    @Test
    fun theNewestRequestWinsOverARetryInProgress() = runBlocking {
        val hidden = MutableStateFlow(false)
        var refuseHides = true
        val system = FakeNotificationSystem<Boolean>(decide = { h -> if (h && refuseHides) Answer.REFUSE else Answer.SHOW })
        val start = system.notifications.post(id, false) as NotificationPost.Accepted
        var lastAt = 0L
        val job = launch {
            collectSaveProgressNotifications(
                progress = MutableStateFlow<String?>(null), hidden = hidden, start = SaveNotificationAsked(false, start),
                nowMillis = { 10_000L }, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                settleMillis = 5L, retryDelayMillis = { 20L }, seen = { system.notifications.seen(id, it) },
            ) { _, h -> system.notifications.post(id, h) }
        }
        hidden.value = true
        delay(60)
        hidden.value = false // unlocked again while the hide is refused: nothing needs posting
        delay(60)
        refuseHides = false
        delay(60)
        job.cancel()
        val taken = system.asked.filter { it.second == Answer.SHOW }.map { it.first }
        assertTrue(true !in taken, "a hide asked before the unlock was posted after it: $taken")
        assertEquals(false, system.shown[id])
    }

    @Test
    fun theFlagIsReadAsAFlow() {
        val before = AndroidThreadSaveForegroundService.detailsHidden
        try {
            TitlesOutsideTheApp.setLockSet(false)
            assertEquals(false, AndroidThreadSaveForegroundService.detailsHiddenFlow.value)
            TitlesOutsideTheApp.setLockSet(true)
            assertEquals(true, AndroidThreadSaveForegroundService.detailsHiddenFlow.value)
        } finally {
            TitlesOutsideTheApp.setLockSet(before)
        }
    }
}
