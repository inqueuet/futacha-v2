package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the viewer opens is about the picture it was asked on, and shows no words of a post the thread hides. */
@RunWith(RobolectricTestRunner::class)
class FtutterViewerTargetsTest {
    @get:Rule val compose = createComposeRule()
    private val url = "https://may.2chan.net/b/"
    private fun post(id: String) = Post(id, author = null, subject = null, timestamp = "", messageHtml = "ことば$id", imageUrl = "${url}src/$id.png", thumbnailUrl = null)
    private val posts = listOf(post("100"), post("101"), post("102"))
    private val answers = posts.associate { it.id to CompletableDeferred<List<Pair<String, Int>>>() }
    private val searched = mutableListOf<String>()
    private var media by mutableStateOf(ftutterMediaPosts(posts, excludeDeleted = false))
    private var hidden by mutableStateOf(FtutterHiddenIds(emptySet(), emptySet()))

    private val loader by lazy { ScreenFixtures.imageLoader() }

    private fun show() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
            FtutterViewerScreen(
                media = media, initialIndex = 0, settings = FtutterMediaSettings(), privacyAlpha = 1f,
                tools = FtutterMediaSaveTools("既定の保存先", {}, {}, { _, _, _ -> FtutterBatchSaveResult(0, emptyList()) }, false),
                posts = posts, hiddenPosts = hidden, design = FtutterDesignSettings(),
                conversationOf = { answers.getValue(it).await() }, onToggleStrip = {}, onSearch = { searched += it },
                onOpenBrowser = { searched += it }, onBackToPost = {}, onClose = {}, onSaveNotice = {}
            )
        }}}
        compose.waitForIdle()
    }

    private fun turnToTheNext() {
        compose.onNodeWithTag("ftutter-viewer").performTouchInput { swipeLeft(startX = right * 0.9f, endX = right * 0.1f, durationMillis = 200) }
        compose.waitForIdle()
    }

    private fun conversations() = compose.onAllNodesWithTag("ftutter-viewer-conversation").fetchSemanticsNodes().size
    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    @Test fun aHiddenPostIsACoveredRowUntilItIsPressed() {
        hidden = FtutterHiddenIds(deleted = emptySet(), ng = setOf("100"))
        show()
        answers.getValue("100").complete(listOf("100" to 0, "101" to 1, "102" to 1))
        compose.onNodeWithTag("ftutter-viewer-res").performClick()
        compose.waitForIdle()
        assertEquals(1, conversations())
        assertEquals(0, shown("ことば100"), "the words of a hidden post are not on the screen")
        assertEquals(1, shown("ことば101"))
        compose.onNodeWithTag("ftutter-hidden-post").performClick()
        compose.waitForIdle()
        assertEquals(1, shown("ことば100"))
    }

    @Test fun aConversationWorkedOutForThePictureBeforeIsNotShown() {
        show()
        compose.onNodeWithTag("ftutter-viewer-res").performClick()
        turnToTheNext()
        answers.getValue("100").complete(listOf("100" to 0, "101" to 1))
        compose.waitForIdle()
        assertEquals(0, conversations(), "turned away before it was worked out")
        // Asked on the two, the first one's comes last.
        compose.onNodeWithTag("ftutter-viewer-res").performClick()
        answers.getValue("101").complete(listOf("101" to 0, "102" to 1))
        compose.waitForIdle()
        assertEquals(1, conversations())
        assertEquals(1, shown("ことば102"))
    }

    /** NG that comes late takes the picture out while its search dialog is open: the next picture must not be sent. */
    @Test fun theSearchIsOfThePictureItWasOpenedOnOrOfNone() {
        show()
        compose.onNodeWithTag("ftutter-viewer-search").performClick()
        compose.waitForIdle()
        assertEquals(1, shown("google画像検索"))
        media = ftutterVisibleMedia(media, setOf("100"))
        compose.waitForIdle()
        assertEquals(0, shown("google画像検索"), "it closes with its picture")
        assertEquals(emptyList(), searched)
    }
}
