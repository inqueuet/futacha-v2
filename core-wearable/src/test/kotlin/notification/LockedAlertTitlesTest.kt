package com.valoser.futacha.shared.notification

import com.valoser.futacha.shared.notification.FakeNotificationSystem.Answer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's watch-word alerts lose their titles once the app lock is set, at every moment the lock can be set against
 * an alert: before it is built, after it is built and before it is posted (the lock's pass has looked already and found
 * nothing: the alert kept its titles before), after it is posted and before the system shows it, and after it shows.
 *
 * Against every answer of the system: shown, shown late, dropped behind an earlier alert; a list of what shows that cannot
 * be read (never, once, every time); the count-only copy refused (never, every time). An earlier process's alert with
 * titles is shown beside it.
 *
 * What must hold at the end, once every late post is applied: no alert of this process shows a title; one whose copy
 * was refused every time is removed; the alerts of before (an earlier process's, and the one a dropped post leaves)
 * lose their titles unless the list could never be read, which the lock's pass says.
 */
class LockedAlertTitlesTest {
    private enum class Moment { BEFORE_BUILD, AFTER_BUILD_BEFORE_POST, AFTER_POST_BEFORE_SHOWN, AFTER_SHOWN }
    private enum class First { SHOWN, LATE, DROPPED }

    private val attempts = 2

    /** The system never says what it shows. */
    private val NEVER = 1_000

    private fun hiddenCopyOf(content: String): String? = if (content.startsWith("titled")) "count only" else null

    @Test fun atEveryMomentTheLockIsSetNoTitleStays() = runBlocking {
        var cases = 0
        val injected = mutableMapOf<String, Int>()
        for (moment in Moment.entries) for (first in First.entries) for (unreadable in listOf(0, 1, NEVER))
            for (refused in listOf(0, attempts + 1)) {
                val system = FakeNotificationSystem<String>()
                system.showUnmarked(2, "titled: earlier process")
                // Dropped: the system keeps showing the alert shown under the id before (with titles, from before the lock).
                if (first == First.DROPPED) system.showUnmarked(1, "titled: older")
                var locked = false
                val titles = LockedAlertTitles(
                    system.notifications, { locked }, ::hiddenCopyOf, RecentAlerts(), CoroutineScope(Dispatchers.Unconfined),
                    pauseMillis = 0, attempts = attempts, listPauses = List(attempts) { 0L },
                )
                // The lock's pass: the system cannot say what it shows for the first [unreadable] looks.
                suspend fun lockAndPass(): AlertTitlesHidden {
                    locked = true
                    system.unreadableLooks = unreadable
                    return titles.hideAll().also { system.unreadableLooks = 0 }
                }
                var pass: AlertTitlesHidden? = null
                if (moment == Moment.BEFORE_BUILD) pass = lockAndPass()
                val content = if (locked) "count only" else "titled: new"
                if (moment == Moment.AFTER_BUILD_BEFORE_POST) pass = lockAndPass()
                system.answers += when (first) {
                    First.SHOWN -> Answer.SHOW
                    First.LATE -> Answer.LATE
                    First.DROPPED -> Answer.DROP
                }
                repeat(refused) { system.answers += Answer.REFUSE }
                titles.posted(1, system.notifications.post(1, content), content)
                if (moment == Moment.AFTER_POST_BEFORE_SHOWN) pass = lockAndPass()
                system.applyLate()
                if (moment == Moment.AFTER_SHOWN) pass = lockAndPass()
                system.applyLate()
                val label = "moment=$moment first=$first unreadable=$unreadable refused=$refused -> $pass, shown ${system.shown}"
                val end = system.shown[1]
                val neverListed = pass!!.listUnreadable
                if (unreadable != NEVER) assertTrue(label, !neverListed)
                // Only an alert of before, never listed, may keep a title (no record of it in this process).
                val keptOlder = neverListed && first == First.DROPPED && moment == Moment.BEFORE_BUILD
                if (keptOlder) assertEquals(label, "titled: older", end)
                else assertTrue(label, end == null || !end.startsWith("titled"))
                if (refused > attempts && moment != Moment.BEFORE_BUILD) assertEquals(label, null, end)
                if (neverListed) {
                    assertEquals(label, "titled: earlier process", system.shown[2])
                } else if (refused == 0) {
                    assertNotEquals(label, "titled: earlier process", system.shown[2])
                }
                injected.merge("moment $moment", 1, Int::plus)
                injected.merge("first $first", 1, Int::plus)
                if (unreadable > 0) injected.merge("unreadable", 1, Int::plus)
                if (neverListed) injected.merge("never listed", 1, Int::plus)
                if (refused > 0) injected.merge("refused", system.count(Answer.REFUSE), Int::plus)
                cases++
            }
        assertEquals(4 * 3 * 3 * 2, cases)
        // Every form of fault was made to happen (zero is not a pass).
        val forms = Moment.entries.map { "moment $it" } + First.entries.map { "first $it" } + listOf("unreadable", "never listed", "refused")
        assertEquals(emptyList<String>(), forms.filter { (injected[it] ?: 0) == 0 })
    }

    /**
     * An alert whose count-only copy the system has not shown yet is posted again from the list (it covers a dropped
     * copy) and counted once: the emulator showed 3 for 2 alerts.
     */
    @Test fun anAlertPostedTwiceByThePassIsCountedOnce() = runBlocking {
        val system = FakeNotificationSystem<String>()
        var locked = false
        val titles = LockedAlertTitles(
            system.notifications, { locked }, ::hiddenCopyOf, RecentAlerts(), CoroutineScope(Dispatchers.Unconfined),
            pauseMillis = 0, attempts = attempts, listPauses = List(attempts) { 0L },
        )
        val content = "titled: new"
        titles.posted(1, system.notifications.post(1, content), content)
        locked = true
        system.answers += Answer.LATE // the copy from the record is applied a little later
        val done = titles.hideAll()
        system.applyLate()
        assertEquals(2, system.count(Answer.SHOW)) // the first post, and the copy again from the list
        assertEquals(AlertTitlesHidden(reposted = 1, removed = 0, listUnreadable = false), done)
        assertEquals("count only", system.shown[1])
    }

    /** The alerts kept for the lock's pass are bounded: the oldest is forgotten, and a later post of an id is kept. */
    @Test fun theRecentAlertsAreBounded() {
        val recent = RecentAlerts<String>(keep = 2)
        val system = FakeNotificationSystem<String>()
        val posts = (1..3).map { system.notifications.post(it, "a$it") as NotificationPost.Accepted }
        posts.forEachIndexed { i, post -> recent.add(i + 1, post, "a${i + 1}") }
        assertEquals(listOf(2, 3), recent.all().map { it.first })
        recent.forget(2, posts[0]) // another post of id 2 is not forgotten by id alone
        assertEquals(listOf(2, 3), recent.all().map { it.first })
        recent.forget(2, posts[1])
        assertEquals(listOf(3), recent.all().map { it.first })
    }
}
