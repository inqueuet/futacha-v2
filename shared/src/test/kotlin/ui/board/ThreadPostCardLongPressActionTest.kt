package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import com.valoser.futacha.shared.model.Post
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.valoser.futacha.shared.ui.board.thread.THREAD_POST_MENU_ACTION_LABEL
import com.valoser.futacha.shared.ui.board.thread.ThreadPostCard

/**
 * External review 12-07: futacha's post card opened its menu by a raw long press only, which TalkBack does not offer as
 * an action. The card now carries the long press as an accessibility action that opens the same menu.
 */
@RunWith(RobolectricTestRunner::class)
class ThreadPostCardLongPressActionTest {
    @get:Rule val compose = createComposeRule()

    private val post = Post(
        id = "123", author = "としあき", subject = null, timestamp = "25/12/07(日)10:00:00", messageHtml = "本文だけのレス",
        imageUrl = null, thumbnailUrl = null
    )

    @Test fun aPostWithoutAPictureOffersTheMenuAsAnAction() {
        var opened = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            ThreadPostCard(
                post = post, isOp = false, modifier = Modifier.testTag("card"), posterIdLabel = null, posterIdValue = null,
                saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}, onLongPress = { opened++ }
            )
        }}
        val action = compose.onNodeWithTag("card").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)
        assertEquals(THREAD_POST_MENU_ACTION_LABEL, action?.label)
        compose.onNodeWithTag("card").performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(1, opened)
    }

    /** Owner 2026-12-09 (standard parts): the card is a combinedClickable; a long press anywhere on it opens the menu once. */
    @Test fun aLongPressOnTheCardOrItsBodyOpensTheMenuOnce() {
        var opened = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            ThreadPostCard(
                post = post, isOp = false, modifier = Modifier.testTag("card"), posterIdLabel = null, posterIdValue = null,
                saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}, onLongPress = { opened++ }
            )
        }}
        compose.onNodeWithTag("card").performTouchInput { longClick(Offset(10f, 10f)) }
        compose.waitForIdle()
        assertEquals(1, opened)
        compose.onNodeWithText("本文だけのレス", useUnmergedTree = true).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(2, opened)
    }

    @Test fun aTapOnTheBodyIsThePostsTap() {
        var tapped = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaPostTap provides { tapped++ }) {
                ThreadPostCard(
                    post = post, isOp = false, modifier = Modifier.testTag("card"), posterIdLabel = null, posterIdValue = null,
                    saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}, onLongPress = {}
                )
            }
        }}
        compose.onNodeWithText("本文だけのレス", useUnmergedTree = true).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(1, tapped)
    }

    /** A scroll that starts on a post must not show it pressed (the old Initial-pass press flashed the ripple). */
    @Test fun aScrollStartingOnAPostShowsNoPressedState() {
        val interactions = mutableListOf<Interaction>()
        val source = MutableInteractionSource()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            LaunchedEffect(source) { source.interactions.collect { interactions += it } }
            LazyColumn(Modifier.testTag("list").height(300.dp)) {
                items(30) { index ->
                    ThreadPostCard(
                        post = post.copy(id = "$index"), isOp = false, posterIdLabel = null, posterIdValue = null,
                        saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}, onLongPress = {},
                        pressInteractionSource = source
                    )
                }
            }
        }}
        compose.onNodeWithTag("list").performTouchInput { swipeUp(startY = height - 20f, endY = 20f, durationMillis = 300) }
        compose.waitForIdle()
        assertTrue(interactions.none { it is PressInteraction.Press }, interactions.toString())
        // A card does show a press for a tap, so the check above can see one.
        compose.onNodeWithTag("list").performTouchInput { click(Offset(20f, 20f)) }
        compose.waitForIdle()
        assertTrue(interactions.any { it is PressInteraction.Press }, interactions.toString())
    }

    @Test fun aPostWithoutAMenuOffersNoAction() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            ThreadPostCard(
                post = post, isOp = false, modifier = Modifier.testTag("card"), posterIdLabel = null, posterIdValue = null,
                saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}
            )
        }}
        assertNull(compose.onNodeWithTag("card").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick))
    }
}
