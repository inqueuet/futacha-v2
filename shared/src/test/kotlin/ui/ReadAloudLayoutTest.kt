package com.valoser.futacha.shared.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.ui.board.thread.ReadAloudSegment
import com.valoser.futacha.shared.ui.board.thread.ThreadActionBarCallbacks
import com.valoser.futacha.shared.ui.board.thread.ThreadHistoryDrawerCallbacks
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenScaffoldBindings
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenScaffoldHost
import com.valoser.futacha.shared.ui.board.thread.ThreadTopBarCallbacks
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiThreadSpeechDialog
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What is shown while a thread is read aloud leaves the post being read to be read by eye too. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class ReadAloudLayoutTest {
    @get:Rule val compose = createComposeRule()

    /** The list brings the post being read to its top, where the band of ふたちゃ lay over it. */
    @Test fun futachasBandOfTheReadPostLiesOverNoPost() {
        val reading = mutableStateOf(false)
        val bindings = ThreadScreenScaffoldBindings(
            modifier = Modifier, drawerState = DrawerState(DrawerValue.Closed), snackbarHostState = SnackbarHostState(), history = emptyList(),
            historyDrawerCallbacks = ThreadHistoryDrawerCallbacks({}, {}, {}, {}, {}, onSettingsClick = {}),
            historyDrawerTextSize = ThreadBodyTextSize.entries.first(), boardName = "板", boardUrl = null, resolvedThreadTitle = "題名", resolvedReplyCount = 3,
            statusLabel = null, isSearchActive = false, searchQueryState = mutableStateOf(""), currentSearchResultIndex = 0, totalSearchMatches = 0,
            compactHeader = false, topBarCallbacks = ThreadTopBarCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}), threadMenuEntries = emptyList(),
            actionBarCallbacks = ThreadActionBarCallbacks {}, isDrawerOpen = { false }, onDismissDrawerTap = {}, actionInProgress = false,
            readAloudIndicatorSegment = { if (reading.value) ReadAloudSegment(1, "1455532799", "本文") else null }, appColorScheme = lightColorScheme()
        )
        compose.setContent { MaterialTheme { WithTestLastingWork {
            ThreadScreenScaffoldHost(bindings) { Box(Modifier.fillMaxSize().testTag("posts")) }
        } } }
        val before = compose.onNodeWithTag("posts").getUnclippedBoundsInRoot()
        reading.value = true
        val posts = compose.onNodeWithTag("posts").getUnclippedBoundsInRoot()
        val band = compose.onNodeWithTag("futacha-read-aloud-indicator").getUnclippedBoundsInRoot()
        assertEquals(before.top, posts.top)
        assertTrue(band.top >= posts.bottom, "the band $band, the posts $posts")
        compose.onNodeWithText("読み上げ中: No.1455532799").assertExists()
    }

    private fun snapshot(): ClassicPostSnapshot =
        ThreadPage("100", null, null, null, listOf(Post(id = "101", author = null, subject = null, timestamp = "", messageHtml = "読み上げる本文", imageUrl = null, thumbnailUrl = null))).toCompatThreadSnapshot("t", 1).posts.single()

    @Test fun toshiakisDialogGivesItsRoomToTheBody() {
        var followed = false
        compose.setContent { MaterialTheme { WithTestLastingWork {
            ToshiakiThreadSpeechDialog(snapshot(), null, 16, 1, 9, true, {}, {}, {}, {}, {}, onFollowChange = { followed = it })
        } } }
        val top = compose.onNodeWithTag("compat-thread-speech-dialog").getUnclippedBoundsInRoot().top
        val body = compose.onNodeWithText("読み上げる本文").getUnclippedBoundsInRoot()
        assertTrue(body.top - top < 330.dp, "the body starts ${body.top - top} below the dialog's top")
        // Each check stands beside its words, and is as large to press as before.
        val check = compose.onNodeWithContentDescription("読み上げ中のレスへ追従").getUnclippedBoundsInRoot()
        val words = compose.onNodeWithText("レスへ追従", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(abs(((check.top + check.bottom) / 2 - (words.top + words.bottom) / 2).value) < 1f, "the check $check, its words $words")
        val control = compose.onNodeWithContentDescription("読み上げ中のレスへ追従")
        val pressed = with(compose.density) { control.fetchSemanticsNode().touchBoundsInRoot.height.toDp() }
        assertTrue(pressed >= 47.dp, "the check is $pressed tall to press")
        control.performClick()
        assertTrue(followed)
    }
}
