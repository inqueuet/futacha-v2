package com.valoser.futacha.shared.notification

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The part's answers: a post says what the system did and never throws, and a taken post is not a shown one; a post again
 * happens only for an id still shown by a current run, checked before and after its content is built.
 */
class AppNotificationsTest {
    private class Fake(var refusals: Int = 0, var shownFails: Boolean = false, var cannotTell: Boolean = false) {
        val shown = mutableMapOf<Int, String>()
        val notifications = AppNotifications<String>(
            notify = { id, content -> if (refusals > 0) { refusals--; throw SecurityException("refused") }; shown[id] = content },
            cancelId = { id -> if (refusals > 0) { refusals--; throw IllegalStateException("refused") }; shown.remove(id) },
            shown = { if (shownFails) throw SecurityException("no access") else if (cannotTell) null else shown.mapValues { ShownNotification(null, it.value) } },
            mark = { content, _ -> content },
        )
    }

    @Test fun aPostSaysWhetherTheSystemTookIt() {
        val fake = Fake(refusals = 1)
        assertEquals(NotificationPost.Refused("SecurityException"), fake.notifications.post(1, "a"))
        assertEquals(emptyMap(), fake.shown)
        assertIs<NotificationPost.Accepted>(fake.notifications.post(1, "a"))
        assertEquals(mapOf(1 to "a"), fake.shown)
    }

    @Test fun everyPostCarriesAMarkOfItsOwn() {
        val fake = FakeNotificationSystem<String>()
        val marks = List(3) { (fake.notifications.post(1, "a") as NotificationPost.Accepted).mark }
        assertEquals(3, marks.toSet().size)
    }

    /** A dropped or late post is taken without an error and not seen; only the post the system shows is. */
    @Test fun aTakenPostIsSeenOnlyWhenTheSystemShowsIt() {
        for (answer in FakeNotificationSystem.Answer.entries - FakeNotificationSystem.Answer.REFUSE) {
            val fake = FakeNotificationSystem<String>(mutableListOf(answer))
            val post = fake.notifications.post(1, "a") as NotificationPost.Accepted
            val expected = if (answer == FakeNotificationSystem.Answer.SHOW) NotificationSeen.SHOWN else NotificationSeen.GONE
            assertEquals(expected, fake.notifications.seen(1, post), "$answer")
        }
    }

    @Test fun aRemovalSaysWhetherTheSystemTookIt() {
        val fake = Fake()
        fake.shown[1] = "a"
        fake.refusals = 1
        assertEquals(NotificationRemoval.Refused("IllegalStateException"), fake.notifications.cancel(1))
        assertEquals(NotificationRemoval.Removed, fake.notifications.cancel(1))
        assertEquals(emptyMap(), fake.shown)
    }

    @Test fun aPostAgainNeedsTheIdShownAndTheRunCurrentAndBuildsAfterBoth() {
        for (shown in listOf(true, false)) for (current in listOf(true, false)) for (tell in listOf("yes", "null", "throws")) {
            val fake = Fake(shownFails = tell == "throws", cannotTell = tell == "null")
            if (shown) fake.shown[1] = "old"
            var built = 0
            val answer = fake.notifications.postAgainWhileShown(1, { current }) { built++; "new" }
            val posts = shown && current && tell == "yes"
            val label = "shown=$shown current=$current system tells=$tell"
            if (posts) assertIs<NotificationPost.Accepted>(answer, label) else assertEquals(NotificationPost.Skipped, answer, label)
            assertEquals(if (posts) 1 else 0, built, label)
            assertEquals(if (posts) "new" else if (shown) "old" else null, fake.shown[1], label)
        }
    }

    /**
     * A change for what is shown already reaches every shown notification it gives content for, and only those; none
     * while the run is not current, and none when the system cannot tell what it shows.
     */
    @Test fun aPostAgainOfEachShownReachesOnlyTheChangedOnes() {
        val fake = Fake()
        fake.shown[1] = "alert: 板 スレ"
        fake.shown[2] = "other"
        fake.shown[3] = "alert: hidden"
        val answers = fake.notifications.postAgainEachShown({ true }) { _, shown ->
            if (shown.startsWith("alert:") && shown != "alert: hidden") "alert: hidden" else null
        }.listed()
        assertEquals(setOf(1), answers.keys)
        assertIs<NotificationPost.Accepted>(answers.getValue(1))
        assertEquals(mapOf(1 to "alert: hidden", 2 to "other", 3 to "alert: hidden"), fake.shown.toMap())
        // Not current: nothing; cannot tell: nothing; a refusal is told, not swallowed.
        fake.shown[1] = "alert: 板 スレ"
        assertEquals(emptyMap(), fake.notifications.postAgainEachShown({ false }) { _, _ -> "x" }.listed())
        // A list the system cannot give is told apart from an empty one (taken for empty, the titles shown stayed).
        assertEquals(EachShown.Unreadable, Fake(cannotTell = true).notifications.postAgainEachShown({ true }) { _, _ -> "x" })
        val refusing = Fake(refusals = 1).also { it.shown[1] = "alert: 板 スレ" }
        assertIs<NotificationPost.Refused>(refusing.notifications.postAgainEachShown({ true }) { _, _ -> "alert: hidden" }.listed().getValue(1))
        assertEquals("alert: 板 スレ", refusing.shown[1])

        // The lock taken off while the new content is made: nothing is posted after it.
        val late = Fake().also { it.shown[1] = "alert: 板 スレ"; it.shown[2] = "alert: 板 別" }
        var current = true
        val answersAfterOff = late.notifications.postAgainEachShown({ current }) { _, _ -> current = false; "alert: hidden" }.listed()
        assertEquals(setOf(NotificationPost.Skipped), answersAfterOff.values.toSet())
        assertEquals(mapOf(1 to "alert: 板 スレ", 2 to "alert: 板 別"), late.shown.toMap())
    }

    @Test fun aPostAgainWithNothingToPostIsSkipped() {
        val fake = Fake()
        fake.shown[1] = "old"
        assertEquals(NotificationPost.Skipped, fake.notifications.postAgainWhileShown(1, { true }) { null })
        assertEquals("old", fake.shown[1])
    }

    /**
     * What changes while the content is built (building reads permissions, channels and the app lock, up to seconds) is
     * seen: a removal or an older run then posts nothing.
     */
    @Test fun aChangeWhileTheContentIsBuiltPostsNothing() {
        for (change in listOf("removed", "old run", "cannot tell", "nothing")) {
            val fake = FakeNotificationSystem<String>()
            fake.notifications.post(1, "old")
            var current = true
            val answer = fake.notifications.postAgainWhileShown(1, { current }) {
                when (change) {
                    "removed" -> fake.remove(1)
                    "old run" -> current = false
                    "cannot tell" -> fake.cannotTell = true
                }
                "new"
            }
            fake.cannotTell = false
            if (change == "nothing") {
                assertIs<NotificationPost.Accepted>(answer, change)
                assertEquals(mapOf(1 to "new"), fake.shown, change)
            } else {
                assertEquals(NotificationPost.Skipped, answer, change)
                assertEquals(if (change == "removed") emptyMap() else mapOf(1 to "old"), fake.shown, change)
            }
            assertEquals(if (change == "nothing") 2 else 1, fake.asked.size, change)
        }
    }

    @Test fun theWaitsGrowToTheirCap() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..6).map(::notificationRetryDelayMillis))
        assertEquals(30_000L, notificationRetryDelayMillis(Int.MAX_VALUE))
    }

    private fun EachShown.listed(): Map<Int, NotificationPost> = (this as EachShown.Listed).answers
}
