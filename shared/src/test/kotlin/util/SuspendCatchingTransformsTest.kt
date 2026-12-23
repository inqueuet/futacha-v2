package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** mapSuspendCatching and recoverSuspendCatching hand a cancel on, where mapCatching and recoverCatching caught it. */
class SuspendCatchingTransformsTest {
    @Test fun aCancelInsideMapGoesOn() = runBlocking<Unit> {
        assertFailsWith<CancellationException> { Result.success(1).mapSuspendCatching { throw CancellationException("stop") } }
        assertEquals(Result.success(2), Result.success(1).mapSuspendCatching { it + 1 })
        assertTrue(Result.success(1).mapSuspendCatching { error("bad") }.isFailure)
    }

    @Test fun aCancelCarriedOrThrownInsideRecoverGoesOn() = runBlocking<Unit> {
        assertFailsWith<CancellationException> { Result.failure<Int>(CancellationException("carried")).recoverSuspendCatching { 0 } }
        assertFailsWith<CancellationException> { Result.failure<Int>(IllegalStateException()).recoverSuspendCatching { throw CancellationException("stop") } }
        assertEquals(Result.success(0), Result.failure<Int>(IllegalStateException()).recoverSuspendCatching { 0 })
    }
}
