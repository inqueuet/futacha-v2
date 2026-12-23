package com.valoser.futacha.shared.service

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The app follows its lock setting for the process's life ([TitlesOutsideTheApp.followLockSetting]): reads that fail
 * at the start, or later, are tried again, and the lock set afterwards still reaches every place outside the app. The
 * app collected the setting once before: a start whose reads failed ended it for good, and the continue-reading shortcut
 * then showed its title under a lock set later.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TitlesOutsideTheAppFollowTest {
    /**
     * A pause that ends the test after [MAX_PAUSES]: a following that reads again in a loop fails here instead of
     * spinning (a pause that does not suspend leaves no point where a timeout could stop it).
     */
    private fun capped(): suspend (Long) -> Unit {
        var pauses = 0
        return { check(++pauses <= MAX_PAUSES) { "read again in a loop" } }
    }

    private companion object {
        const val MAX_PAUSES = 100
    }

    @BeforeTest fun start() = TitlesOutsideTheApp.resetForTest()
    @AfterTest fun end() = TitlesOutsideTheApp.resetForTest()

    @Test fun readsThatFailFirstAreTriedAgainAndTheLockSetThenIsTold() = runTest(UnconfinedTestDispatcher(), timeout = 20.seconds) {
        for (failures in listOf(1, 6, 20)) {
            TitlesOutsideTheApp.resetForTest()
            var reads = 0
            val pauses = mutableListOf<Long>()
            val told = mutableListOf<Boolean>()
            val setting = flow {
                reads++
                if (reads <= failures) throw IOException("storage busy")
                emit(true)
                kotlinx.coroutines.awaitCancellation()
            }
            val following = launch {
                TitlesOutsideTheApp.followLockSetting(setting, pause = { pauses += it; check(pauses.size <= MAX_PAUSES) { "read again in a loop" } }) { told += it }
            }
            assertEquals(listOf(true), told, "$failures failures")
            assertTrue(TitlesOutsideTheApp.lockKnownSet, "$failures failures: the lock is known set")
            assertTrue(TitlesOutsideTheApp.hidden.value)
            assertEquals(failures, pauses.size)
            assertTrue(pauses.all { it in 1_000L..60_000L }, "pauses $pauses")
            following.cancelAndJoin()
        }
    }

    @Test fun aReadThatFailsLaterIsFollowedAgainAndTheLockTakenOffIsTold() = runTest(UnconfinedTestDispatcher(), timeout = 20.seconds) {
        val values = MutableSharedFlow<Boolean>()
        var reads = 0
        val setting = flow {
            reads++
            if (reads == 1) { emit(false); throw IOException("cut off") }
            values.collect { emit(it) }
        }
        val told = mutableListOf<Boolean>()
        val following = launch { TitlesOutsideTheApp.followLockSetting(setting, pause = capped()) { told += it } }
        assertEquals(false, TitlesOutsideTheApp.hidden.value)
        values.emit(true)
        assertEquals(true, TitlesOutsideTheApp.hidden.value)
        values.emit(false)
        assertEquals(listOf(false, true, false), told)
        following.cancelAndJoin()
    }

    /** A part told of a value that fails (a child it launched) ends neither the others nor the following. */
    @Test fun aPartThatFailsEndsNothing() = runTest(UnconfinedTestDispatcher(), timeout = 20.seconds) {
        val values = MutableSharedFlow<Boolean>()
        val failures = mutableListOf<Throwable>()
        val told = mutableListOf<Boolean>()
        val following = launch(CoroutineExceptionHandler { _, failure -> failures += failure }) {
            TitlesOutsideTheApp.followLockSetting(values, pause = capped()) { set ->
                launch { error("a part failed") }
                told += set
            }
        }
        values.emit(true)
        values.emit(false)
        assertEquals(listOf(true, false), told)
        assertEquals(2, failures.size)
        assertEquals(false, TitlesOutsideTheApp.hidden.value)
        following.cancelAndJoin()
    }

    /** A flow that ends ends the following: it is never read again in a loop (only a failure is tried again). */
    @Test fun aFlowThatEndsEndsTheFollowing() = runTest(UnconfinedTestDispatcher(), timeout = 20.seconds) {
        var reads = 0
        val following = launch {
            TitlesOutsideTheApp.followLockSetting(flow { reads++; emit(true) }, pause = capped()) {}
        }
        assertTrue(following.isCompleted)
        assertEquals(1, reads)
        assertTrue(TitlesOutsideTheApp.lockKnownSet)
    }
}
