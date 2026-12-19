package com.valoser.futacha.shared.notification

import com.valoser.futacha.shared.notification.FakeNotificationSystem.Answer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The fake makes each of Android's answers to a post; a fake that failed to would let the sweeps pass having tried nothing. */
class FakeNotificationSystemTest {
    @Test fun eachAnswerDoesWhatItSays() {
        val fake = FakeNotificationSystem<String>(mutableListOf(Answer.SHOW, Answer.REFUSE, Answer.DROP, Answer.LATE))
        val shown = fake.notifications.post(1, "a")
        assertIs<NotificationPost.Accepted>(shown)
        assertEquals(mapOf(1 to "a"), fake.shown)
        assertEquals(NotificationSeen.SHOWN, fake.notifications.seen(1, shown))

        assertEquals(NotificationPost.Refused("SecurityException"), fake.notifications.post(1, "b"))
        assertEquals(mapOf(1 to "a"), fake.shown)

        // Dropped: taken without an error, and the earlier one still shows.
        val dropped = fake.notifications.post(1, "c")
        assertIs<NotificationPost.Accepted>(dropped)
        assertEquals(mapOf(1 to "a"), fake.shown)
        assertEquals(NotificationSeen.OTHER, fake.notifications.seen(1, dropped))

        // Late: taken, shown only once applied.
        val late = fake.notifications.post(1, "d")
        assertIs<NotificationPost.Accepted>(late)
        assertEquals(NotificationSeen.OTHER, fake.notifications.seen(1, late))
        fake.applyLate()
        assertEquals(mapOf(1 to "d"), fake.shown)
        assertEquals(NotificationSeen.SHOWN, fake.notifications.seen(1, late))
        assertEquals(NotificationSeen.OTHER, fake.notifications.seen(1, shown))

        assertEquals(listOf(1, 1, 1, 1), Answer.entries.map(fake::count))
    }

    @Test fun theLooksThatCannotTellAreUsedUpOneByOne() {
        val fake = FakeNotificationSystem<String>(unreadableLooks = 2)
        val post = fake.notifications.post(1, "a") as NotificationPost.Accepted
        assertEquals(
            listOf(NotificationSeen.UNKNOWN, NotificationSeen.UNKNOWN, NotificationSeen.SHOWN),
            List(3) { fake.notifications.seen(1, post) },
        )
    }

    /** Android applies an app's posts and removals in the order asked: a later removal or post reaches one not applied yet. */
    @Test fun aRemovalOrAPostAskedAfterALatePostComesAfterIt() {
        val fake = FakeNotificationSystem<String>(mutableListOf(Answer.LATE, Answer.LATE, Answer.LATE))
        val _ = fake.notifications.post(1, "a")
        val _ = fake.notifications.post(2, "b")
        val _ = fake.notifications.post(3, "c")
        val _ = fake.notifications.cancel(1)
        val _ = fake.notifications.post(3, "d") // shown at once
        fake.applyLate()
        assertEquals(mapOf(2 to "b", 3 to "d"), fake.shown)
    }

    @Test fun aRemovedOneIsGoneAndALookThatCannotTellIsUnknown() {
        val fake = FakeNotificationSystem<String>()
        val post = fake.notifications.post(1, "a") as NotificationPost.Accepted
        fake.remove(1)
        assertEquals(NotificationSeen.GONE, fake.notifications.seen(1, post))
        fake.cannotTell = true
        assertEquals(NotificationSeen.UNKNOWN, fake.notifications.seen(1, post))
        fake.cannotTell = false
        fake.lookFails = true
        assertEquals(NotificationSeen.UNKNOWN, fake.notifications.seen(1, post))
        assertEquals(null, fake.notifications.isShown(1))
    }

    @Test fun anUnmarkedOneIsNeverAPostOfThisRun() {
        val fake = FakeNotificationSystem<String>()
        val post = fake.notifications.post(1, "a") as NotificationPost.Accepted
        fake.showUnmarked(1, "a")
        assertEquals(NotificationSeen.OTHER, fake.notifications.seen(1, post))
    }
}
