package com.valoser.futacha.shared.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertSame

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeptWhileEqualTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anEqualListMadeAgainKeepsTheOneGivenBeforeAndAChangedOneIsTaken() {
        val first = listOf("a", "b")
        // Every new object reaches the composable, as a list remembered with keys does (a plain state would drop an equal one).
        val given = mutableStateOf(first, neverEqualPolicy())
        val seen = mutableListOf<List<String>>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { seen += keptWhileEqual(given.value) }}
        compose.waitForIdle()
        val composed = seen.size

        given.value = listOf("a", "b")
        compose.waitForIdle()
        assertEquals(composed + 1, seen.size, "the equal list reached the composable")
        assertSame(first, seen.last(), "an equal list is not passed on as a new object")

        val changed = listOf("a", "c")
        given.value = changed
        compose.waitForIdle()
        assertSame(changed, seen.last())

        given.value = listOf("a", "b")
        compose.waitForIdle()
        assertEquals(listOf("a", "b"), seen.last())
    }
}
