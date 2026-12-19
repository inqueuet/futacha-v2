package com.valoser.futacha

import com.valoser.futacha.shared.notification.FakeNotificationSystem
import com.valoser.futacha.shared.notification.FakeNotificationSystem.Answer
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The phone's alert stays off the watch only while the watch's own alert is on its way; when that send fails or stops,
 * the same alert is posted again for the watch (Gemini 12-07 r2 R2-M07). It is posted again only while it is still
 * shown and the run is current: before, an alert the person had removed (swiped, or tapped: it cancels itself), or one
 * from before a mode change, came back.
 *
 * Every combination: the first post (taken, refused), the watch's send (delivered, failed, stopped), the person (nothing,
 * swipe, tap), the run (current, replaced), the second post (taken, refused), a system that cannot say what it shows, and
 * when the person acts: while the send is on its way, or while the alert is built again (the build reads settings).
 */
class WatchAlertSendFailureTest {
    private enum class Send { DELIVERED, FAILED, STOPPED }
    private enum class Person { NOTHING, SWIPE, TAP }

    /** When the person acts and the run is replaced: while the watch's send is on its way, or while the alert is built again. */
    private enum class Moment { DURING_SEND, WHILE_BUILDING_AGAIN }

    /** A system that shows what it took ([FakeNotificationSystem]): the id and whether the alert carried the bridge tag. */
    private fun system(refuseFirst: Boolean, refuseAgain: Boolean, cannotTell: Boolean = false) = FakeNotificationSystem<String>(
        answers = mutableListOf(if (refuseFirst) Answer.REFUSE else Answer.SHOW, if (refuseAgain) Answer.REFUSE else Answer.SHOW),
        cannotTell = cannotTell,
    )

    private fun FakeNotificationSystem<String>.posts() = asked.filter { it.second == Answer.SHOW }.map { it.first }

    private fun content(watchShowsItsOwn: Boolean) = if (watchShowsItsOwn) "tagged" else "untagged"

    @Test fun everyCombinationPostsAgainOnlyAShownAlertOfTheCurrentRun() {
        var cases = 0
        for (refuseFirst in listOf(false, true)) for (send in Send.entries) for (person in Person.entries)
            for (current in listOf(true, false)) for (refuseAgain in listOf(false, true)) for (cannotTell in listOf(false, true))
                for (moment in Moment.entries) {
                    val system = system(refuseFirst, refuseAgain, cannotTell)
                    var stillCurrent = true
                    fun act() {
                        if (person != Person.NOTHING) system.remove(7) // a swipe, or a tap (auto-cancel)
                        if (!current) stillCurrent = false
                    }
                    val pending = CompletableDeferred<Boolean>()
                    val notified = notifyAlongsideWatchSend(pending, system.notifications, 7, { stillCurrent }, { _, _ -> }) { watchShowsItsOwn ->
                        // Building again reads the permission, the channel and the app lock (up to 2 s): the person may act meanwhile.
                        if (!watchShowsItsOwn && moment == Moment.WHILE_BUILDING_AGAIN) act()
                        content(watchShowsItsOwn)
                    }
                    if (moment == Moment.DURING_SEND) act()
                    when (send) {
                        Send.DELIVERED -> pending.complete(true)
                        Send.FAILED -> pending.complete(false)
                        Send.STOPPED -> pending.cancel()
                    }
                    // The person's action happens in any case by the end (not built again: nothing else acts).
                    if (moment == Moment.WHILE_BUILDING_AGAIN) act()
                    val label = "first refused=$refuseFirst send=$send person=$person current=$current " +
                        "again refused=$refuseAgain cannot tell=$cannotTell at $moment"
                    assertEquals(label, !refuseFirst, notified)
                    val postsAgain = !refuseFirst && send != Send.DELIVERED && person == Person.NOTHING && current && !cannotTell && !refuseAgain
                    val expectedPosts = buildList {
                        if (!refuseFirst) add("tagged")
                        if (postsAgain) add("untagged")
                    }
                    assertEquals(label, expectedPosts, system.posts())
                    val expectedShown = when {
                        refuseFirst || person != Person.NOTHING -> null
                        postsAgain -> "untagged"
                        else -> "tagged"
                    }
                    assertEquals(label, expectedShown, system.shown[7])
                    cases++
                }
        assertEquals(2 * 3 * 3 * 2 * 2 * 2 * 2, cases)
    }

    @Test fun withoutASendThePhonesAlertGoesToTheWatchAsBefore() {
        val system = system(refuseFirst = false, refuseAgain = false)
        val _ = notifyAlongsideWatchSend(null, system.notifications, 7, { true }, { _, _ -> }) { content(it) } // the posts are what is checked
        assertEquals(listOf("untagged"), system.posts())
    }

    @Test fun nothingToPostIsNotNotified() {
        val system = system(refuseFirst = false, refuseAgain = false)
        assertEquals(false, notifyAlongsideWatchSend(CompletableDeferred(), system.notifications, 7, { true }, { _, _ -> }) { null })
        assertEquals(emptyList<String>(), system.posts())
    }
}
