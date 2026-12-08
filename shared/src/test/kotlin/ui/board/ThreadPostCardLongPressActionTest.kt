package com.valoser.futacha.shared.ui.board

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import com.valoser.futacha.shared.model.Post
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
        compose.setContent {
            ThreadPostCard(
                post = post, isOp = false, modifier = Modifier.testTag("card"), posterIdLabel = null, posterIdValue = null,
                saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}, onLongPress = { opened++ }
            )
        }
        val action = compose.onNodeWithTag("card").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)
        assertEquals(THREAD_POST_MENU_ACTION_LABEL, action?.label)
        compose.onNodeWithTag("card").performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(1, opened)
    }

    @Test fun aPostWithoutAMenuOffersNoAction() {
        compose.setContent {
            ThreadPostCard(
                post = post, isOp = false, modifier = Modifier.testTag("card"), posterIdLabel = null, posterIdValue = null,
                saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}
            )
        }
        assertNull(compose.onNodeWithTag("card").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick))
    }
}
