package com.valoser.futacha

import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * A tell every watch must take (the titles hidden under the app lock): a failed lookup is not "no watch" and is tried
 * again until it reaches them; every reachable watch is told, nearby or not.
 */
class TellEveryWatchTest {
    @get:Rule val never = NeverCalled()

    private data class Watch(val id: String, val nearby: Boolean)

    @Test fun aFailedLookupIsNotTakenAndIsTriedAgainUntilTheWatchesTakeIt() = runBlocking {
        val answers = ArrayDeque(listOf<Collection<Watch>?>(null, null, listOf(Watch("w", nearby = true))))
        val told = mutableListOf<String>()
        val taken = tellUntilTaken(stillHidden = { true }, pauses = listOf(0L, 0L, 0L)) {
            tellEveryWatch(watchNodesFrom(answers.removeFirst()), { true }) { told += it.id; true }
        }
        assertEquals(true, taken)
        assertEquals(listOf("w"), told)
    }

    @Test fun everyReachableWatchIsToldNearbyOrNot() = runBlocking {
        for (mix in 0 until 8) {
            val watches = List(3) { Watch("w$it", nearby = mix and (1 shl it) != 0) }
            val told = mutableListOf<String>()
            val taken = tellEveryWatch(watchNodesFrom(watches), { true }) { told += it.id; true }
            assertEquals("mix $mix", watches.map { it.id }, told)
            assertEquals(true, taken)
        }
    }

    @Test fun anyWatchThatDidNotTakeItMakesTheTellUntaken() = runBlocking {
        for (refusing in 0 until 3) {
            val watches = List(3) { Watch("w$it", nearby = true) }
            assertEquals(false, tellEveryWatch(watchNodesFrom(watches), { true }) { it.id != "w$refusing" })
        }
        assertEquals(true, tellEveryWatch(watchNodesFrom(emptyList<Watch>()), { true }) { never("no watch to tell") })
        assertEquals(false, tellEveryWatch(WatchNodes.Unknown, { true }) { never("no watch to tell") })
        assertEquals(true, tellEveryWatch(watchNodesFrom(listOf(Watch("w", true))), { false }) { never("no longer wanted") })
    }

    @Test fun anAlertOrAReplyGoesToTheNearbyWatchesWhenThereAreAny() {
        val watches = listOf(Watch("far", nearby = false), Watch("near", nearby = true))
        assertEquals(listOf("near"), watches.nearbyOrAll(Watch::nearby).map { it.id })
        assertEquals(listOf("far"), listOf(Watch("far", nearby = false)).nearbyOrAll(Watch::nearby).map { it.id })
    }
}
