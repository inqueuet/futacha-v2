package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Every step runs whichever of them fail, in order, and the first failure is thrown with the others kept. */
class CloseEachTest {
    @Test fun everyCombinationOfFailingStepsRunsEveryStep() {
        for (failing in 0 until (1 shl 4)) {
            val ran = mutableListOf<Int>()
            val steps = (0 until 4).map { i -> { ran += i; if (failing and (1 shl i) != 0) error("step $i") } }.toTypedArray()
            val failures = (0 until 4).filter { failing and (1 shl it) != 0 }
            if (failures.isEmpty()) closeEach(*steps) else {
                val thrown = assertFailsWith<IllegalStateException> { closeEach(*steps) }
                assertEquals("step ${failures.first()}", thrown.message, "failing $failing")
                assertEquals(failures.drop(1).map { "step $it" }, thrown.suppressed.map { it.message }, "failing $failing")
            }
            assertEquals(listOf(0, 1, 2, 3), ran, "failing $failing")
        }
    }
}
