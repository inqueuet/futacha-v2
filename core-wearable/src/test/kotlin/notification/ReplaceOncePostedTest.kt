package com.valoser.futacha.shared.notification

import com.valoser.futacha.shared.notification.FakeNotificationSystem.Answer
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [AppNotifications.replaceOncePosted] keeps content off the screen once a setting changed after it was made (the app
 * lock set while an alert with titles was built or posted), whatever the system did with the post: showed it, applies it
 * late (within the waits or after them), dropped it behind an earlier one, cannot say what it shows; whatever the person
 * did (nothing, removed it); whether the safe copy is refused (never, once, every time but the last, every time); and
 * when the setting is undone (never, before the first look, at the last look).
 *
 * What must hold at the end, also once every late post is applied:
 * - while the setting holds, the content made before it is not shown;
 * - one the person removed is not brought back;
 * - one shown is shown made safe, unless the safe copy was refused every time (then it is removed);
 * - the setting undone before the first look: nothing is posted again.
 */
class ReplaceOncePostedTest {
    private enum class First { SHOWN, LATE_AT_FIRST_LOOK, LATE_AT_LAST_LOOK, LATE_AFTER_THE_WAITS, DROPPED }
    private enum class Undone { NEVER, BEFORE_THE_FIRST_LOOK, AT_THE_LAST_LOOK }

    private val waits = 3

    @Test fun everyCombinationKeepsTheContentOffWhileTheSettingHolds() = runBlocking {
        var cases = 0
        for (first in First.entries) for (removed in listOf(false, true)) for (cannotTell in listOf(false, true))
            for (refusals in listOf(0, 1, waits, waits + 1)) for (undone in Undone.entries) {
                // The person can remove only what shows; a dropped post leaves the earlier one, which the person removes.
                if (removed && first in setOf(First.LATE_AT_LAST_LOOK, First.LATE_AFTER_THE_WAITS)) continue
                val system = FakeNotificationSystem<String>()
                if (first == First.DROPPED) system.showUnmarked(1, "older")
                system.answers += when (first) {
                    First.SHOWN -> Answer.SHOW
                    First.DROPPED -> Answer.DROP
                    else -> Answer.LATE
                }
                val post = system.notifications.post(1, "titled") as NotificationPost.Accepted
                if (first == First.LATE_AT_FIRST_LOOK) system.applyLate()
                if (removed) system.remove(1)
                system.cannotTell = cannotTell
                repeat(refusals) { system.answers += Answer.REFUSE }
                var holds = true
                var checks = 0
                var postsWhenUndone = -1
                val answer = system.notifications.replaceOncePosted(1, post, mustChange = {
                    checks++
                    // Calls: 1 before the copy is made, then one before each look (1 + look), then once after the looks.
                    if (undone == Undone.BEFORE_THE_FIRST_LOOK && checks == 1) holds = false
                    if (undone == Undone.AT_THE_LAST_LOOK && checks == 1 + waits + 1) holds = false
                    if (first == First.LATE_AT_LAST_LOOK && checks == 1 + waits + 1) system.applyLate()
                    if (!holds && postsWhenUndone < 0) postsWhenUndone = system.asked.size
                    holds
                }, changed = { "safe" }, waits = waits, pauseMillis = 0)
                system.cannotTell = false
                system.applyLate()
                val label = "first=$first removed=$removed cannot tell=$cannotTell refusals=$refusals undone=$undone -> $answer"
                val end = system.shown[1]
                if (undone == Undone.NEVER) {
                    assertTrue(end != "titled", "titled content still shows: $label")
                }
                if (removed && !cannotTell) assertEquals(null, end, "a removed one came back: $label")
                if (undone == Undone.BEFORE_THE_FIRST_LOOK) {
                    assertEquals(1, system.asked.size, "posted after the setting was undone: $label")
                }
                if (postsWhenUndone >= 0) assertEquals(postsWhenUndone, system.asked.size, "posted after the setting was undone: $label")
                val shownAtFirst = first == First.SHOWN || first == First.LATE_AT_FIRST_LOOK || first == First.LATE_AT_LAST_LOOK
                if (undone == Undone.NEVER && !removed && (shownAtFirst || first == First.DROPPED || cannotTell)) {
                    assertEquals(if (refusals > waits) null else "safe", end, label)
                }
                cases++
            }
        // 5 × 2 × 2 × 4 × 3, less the removals of what does not show yet (2 × 2 × 4 × 3).
        assertEquals(5 * 2 * 2 * 4 * 3 - 2 * 2 * 4 * 3, cases)
    }

    @Test fun nothingToChangeLooksAtNothing() = runBlocking {
        val system = FakeNotificationSystem<String>()
        val post = system.notifications.post(1, "already safe") as NotificationPost.Accepted
        system.lookFails = true // a look would throw: none is made
        assertEquals(NotificationPost.Skipped, system.notifications.replaceOncePosted(1, post, { true }, { null }, waits, 0))
        assertEquals(mapOf(1 to "already safe"), system.shown)
    }
}
