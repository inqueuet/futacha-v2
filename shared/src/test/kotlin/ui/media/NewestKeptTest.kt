package com.valoser.futacha.shared.ui.media

import com.valoser.futacha.shared.ui.LastingWork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The one writer of an edit's kept copy: the newest state is written last, whatever takes long, and an end removes it. */
@OptIn(ExperimentalCoroutinesApi::class)
class NewestKeptTest {
    private val log = mutableListOf<String>()

    private fun TestScope.keeper(begin: suspend () -> Boolean = { true }, write: suspend (Int) -> Unit = { log += "wrote $it" }) =
        NewestKept<Int>(LastingWork.onTheTestsScope(this), begin, write)

    @Test fun anEditMadeBeforeThePictureIsWrittenIsWrittenAfterIt() = runTest {
        val picture = CompletableDeferred<Boolean>()
        val keeper = keeper(begin = { picture.await().also { log += "picture" } })
        keeper.keep(1)
        runCurrent()
        assertEquals(emptyList(), log)
        picture.complete(true)
        runCurrent()
        assertEquals(listOf("picture", "wrote 1"), log)
        keeper.letGo().join()
    }

    /** Every edit while a write is slow: one at a time, only the newest waits, and it is the last written. */
    @Test fun aSlowOlderWriteNeverComesAfterANewerOne() = runTest {
        val gates = List(4) { CompletableDeferred<Unit>() }
        var under = 0
        val keeper = keeper(write = { state ->
            under++
            assertEquals(1, under, "one write at a time")
            gates[state].await()
            log += "wrote $state"
            under--
        })
        keeper.keep(0)
        runCurrent()
        keeper.keep(1); keeper.keep(2); keeper.keep(3)
        gates.reversed().forEach { it.complete(Unit) }
        runCurrent()
        assertEquals(listOf("wrote 0", "wrote 3"), log)
        keeper.letGo().join()
    }

    @Test fun aScreenThatGoesAtOnceStillWritesTheLastEdit() = runTest {
        val keeper = keeper()
        keeper.keep(1)
        keeper.letGo { log += "let go" }.join()
        keeper.keep(2)
        runCurrent()
        assertEquals(listOf("wrote 1", "let go"), log)
    }

    /** The end at each moment (before the picture, during a write, idle): nothing is written after the clean-up. */
    @Test fun anEndRunsItsCleanUpOnceAfterEveryWrite() = runTest {
        for (moment in listOf("before the picture", "during a write", "idle")) {
            log.clear()
            val picture = CompletableDeferred<Boolean>()
            val write = CompletableDeferred<Unit>()
            val keeper = keeper(begin = { picture.await() }, write = { state -> write.await(); log += "wrote $state" })
            keeper.keep(1)
            if (moment != "before the picture") picture.complete(true)
            if (moment == "idle") write.complete(Unit)
            runCurrent()
            val end = keeper.end { log += "removed" }
            keeper.keep(2)
            val _ = keeper.letGo { log += "let go" }
            picture.complete(true); write.complete(Unit)
            end.join()
            assertEquals(if (moment == "before the picture") listOf("removed") else listOf("wrote 1", "removed"), log, moment)
        }
    }

    @Test fun aPlaceThatCouldNotBeMadeIsWrittenNothing() = runTest {
        val keeper = keeper(begin = { false })
        keeper.keep(1)
        val end = keeper.end { log += "removed" }
        end.join()
        assertEquals(listOf("removed"), log)
        assertTrue(end.isCompleted)
    }
}
