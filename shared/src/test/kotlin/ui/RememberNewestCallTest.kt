package com.valoser.futacha.shared.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** The function a remember… composable gives back: the same object in every composition, running the newest one. */
@RunWith(RobolectricTestRunner::class)
class RememberNewestCallTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theSameFunctionRunsTheNewestCompositionsStep() {
        var generation by mutableIntStateOf(0)
        val given0 = mutableListOf<() -> Int>()
        val given1 = mutableListOf<(Int) -> Int>()
        val given2 = mutableListOf<(Int, Int) -> Int>()
        val given3 = mutableListOf<(Int, Int, Int) -> Int>()
        val ran = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val seen = generation
            given0 += rememberNewestCall { -> ran += "0@$seen"; seen }
            given1 += rememberNewestCall { a: Int -> ran += "1@$seen"; a + seen }
            given2 += rememberNewestCall { a: Int, b: Int -> ran += "2@$seen"; a + b + seen }
            given3 += rememberNewestCall { a: Int, b: Int, c: Int -> ran += "3@$seen"; a + b + c + seen }
        }}
        compose.waitForIdle()
        repeat(3) {
            generation++
            compose.waitForIdle()
        }
        for (given in listOf(given0, given1, given2, given3)) {
            assertEquals(4, given.size, "one per composition")
            given.forEach { assertSame(given.first(), it, "the same function in every composition") }
        }
        // The first composition's function, called now, runs the newest composition's step.
        assertEquals(3, given0.first()())
        assertEquals(13, given1.first()(10))
        assertEquals(33, given2.first()(10, 20))
        assertEquals(63, given3.first()(10, 20, 30))
        assertEquals(listOf("0@3", "1@3", "2@3", "3@3"), ran, "only the newest steps ran, once each, and none while composing")
    }
}
