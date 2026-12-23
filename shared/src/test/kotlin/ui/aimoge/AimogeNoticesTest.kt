package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.network.aimoge.AimogeNotices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Messages after あいもげ actions wait their turn, each under its own number: a second answer never replaces the first
 * before it is seen, and closing one closes only it (one text slot let a dialog's close clear a newer answer). The same
 * text twice is two messages; closes in reverse order and a close as a message arrives keep the others.
 */
@RunWith(RobolectricTestRunner::class)
class AimogeNoticesTest {
    @get:Rule val compose = createComposeRule()

    @BeforeTest fun start() = AimogeNotices.closeAll()
    @AfterTest fun end() = AimogeNotices.closeAll()

    private fun texts() = AimogeNotices.queue.value.map { it.text }

    @Test fun theSameTextTwiceIsTwoMessagesAndClosingOneLeavesTheOther() {
        AimogeNotices.show("答えました")
        AimogeNotices.show("答えました")
        val (first, second) = AimogeNotices.queue.value
        AimogeNotices.close(first.number)
        assertEquals(listOf(second.number), AimogeNotices.queue.value.map { it.number })
        AimogeNotices.close(first.number)
        assertEquals(1, AimogeNotices.queue.value.size, "a second close of the same number closes nothing else")
    }

    @Test fun closesInEitherOrderCloseOnlyTheirOwn() {
        for (reverse in listOf(false, true)) {
            AimogeNotices.closeAll()
            listOf("a", "b", "c").forEach(AimogeNotices::show)
            val numbers = AimogeNotices.queue.value.map { it.number }
            val order = if (reverse) numbers.reversed() else numbers
            AimogeNotices.close(order[0])
            assertEquals(listOf("a", "b", "c").filterIndexed { i, _ -> numbers[i] != order[0] }, texts(), "reverse $reverse")
            AimogeNotices.close(order[1]); AimogeNotices.close(order[2])
            assertEquals(emptyList(), texts())
        }
    }

    @Test fun aCloseAsAMessageArrivesKeepsTheNewOne() {
        AimogeNotices.show("前")
        val shown = AimogeNotices.queue.value.single().number
        AimogeNotices.show("後")
        AimogeNotices.close(shown)
        assertEquals(listOf("後"), texts())
    }

    @Test fun manyActionsAtOnceLoseNoMessageUnderTheLimit() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        (1..AimogeNotices.MAX_WAITING).map { i -> scope.launch { AimogeNotices.show("答え$i") } }.joinAll()
        assertEquals((1..AimogeNotices.MAX_WAITING).map { "答え$it" }.toSet(), texts().toSet())
        assertEquals(AimogeNotices.queue.value.map { it.number }.distinct().size, AimogeNotices.MAX_WAITING)
        AimogeNotices.show("もう 1 つ")
        assertEquals(AimogeNotices.MAX_WAITING, texts().size, "the oldest goes past the limit")
        assertEquals("もう 1 つ", texts().last())
    }

    /** The dialog: OK on the first shows the second, and the first dialog's close never takes the second with it. */
    @Test fun theDialogClosesOnlyTheMessageItShows() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme {
                val notices by AimogeNotices.queue.collectAsState()
                AimogeNoticeDialog(notices.firstOrNull())
            }
        }}
        compose.runOnIdle { AimogeNotices.show("1 つ目"); AimogeNotices.show("2 つ目") }
        compose.onNodeWithTag("aimoge-notice").assertTextEquals("1 つ目")
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithTag("aimoge-notice").assertTextEquals("2 つ目")
        // The same text again while the second shows: closing the second leaves it.
        compose.runOnIdle { AimogeNotices.show("2 つ目") }
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithTag("aimoge-notice").assertTextEquals("2 つ目")
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithTag("aimoge-notice").assertDoesNotExist()
        assertEquals(emptyList(), texts())
    }
}
