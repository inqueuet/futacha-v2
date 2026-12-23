package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A drawer row swiped away comes back when its item was not removed (refused, failed, or a row that cannot be named):
 * it stayed collapsed to nothing while the list still had the item.
 */
@RunWith(RobolectricTestRunner::class)
class ToshiakiDrawerSwipeRowTest {
    @get:Rule val compose = createComposeRule()

    private fun swipeAway(removed: Boolean): Int {
        var asked = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            Column {
                Box(Modifier.testTag("row")) {
                    ToshiakiDismissibleDrawerRow(
                        itemKey = "a",
                        onDismissed = ToshiakiRowRemoval {
                            asked++
                            CompletableDeferred(removed)
                        },
                        allowRightSwipeOnly = true
                    ) { Box(Modifier.fillMaxWidth().height(40.dp)) }
                }
            }
        }}
        compose.onNodeWithTag("row").performTouchInput { swipeRight(durationMillis = 200) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        return asked
    }

    /** A removal whose work fails or is cancelled before it answers says "not removed" (the row would hide forever). */
    @Test
    fun aLaunchedRemovalThatEndsWithoutAnAnswerIsNotRemoved() = kotlinx.coroutines.runBlocking {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val failing = ToshiakiRowRemoval.launched({ work ->
            scope.launch(kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }) { work() }
        }) { throw java.io.IOException("database is locked") }
        assertEquals(false, failing.start().await())
        // Cancelled before it starts (a lazy start, so no thread of the scope can begin it before the cancel).
        val cancelled = ToshiakiRowRemoval.launched({ work ->
            scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { work() }.also { it.cancel() }
        }) { true }
        assertEquals(false, cancelled.start().await())
        val done = ToshiakiRowRemoval.launched({ work -> scope.launch { work() } }) { true }
        assertEquals(true, done.start().await())
        var told = 0
        assertEquals(false, ToshiakiRowRemoval.refused { told++ }.start().await())
        assertEquals(1, told)
    }

    @Test
    fun aRowNotRemovedComesBack() {
        assertEquals(1, swipeAway(removed = false))
        compose.onNodeWithTag("row").assertHeightIsEqualTo(40.dp)
    }

    @Test
    fun aRowRemovedStaysCollapsedUntilTheListDropsIt() {
        assertEquals(1, swipeAway(removed = true))
        compose.onNodeWithTag("row").assertHeightIsEqualTo(1.dp)
    }
}
