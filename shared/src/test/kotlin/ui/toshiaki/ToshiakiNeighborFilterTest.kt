package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The next tab shown during a swipe: when its hide conditions change, no frame draws the list made with the older
 * conditions (it showed posts now hidden until the new list was ready); the new list follows.
 */
@RunWith(RobolectricTestRunner::class)
class ToshiakiNeighborFilterTest {
    @get:Rule val compose = createComposeRule()

    private val url = "https://may.2chan.net/b/res/100.htm"
    private val tab = ClassicTab("tab-100", url, url, "board-may", "may", "100", "title", insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
    private val snapshot = ClassicThreadSnapshot(
        tabKey = tab.key, revision = 3, fetchedAtEpochMillis = 1,
        posts = listOf(
            ClassicPostSnapshot(position = 0, postNo = "100", timestamp = "26/12/17(木)07:00:00", messageHtml = "最初の本文"),
            ClassicPostSnapshot(position = 1, postNo = "101", timestamp = "26/12/17(木)07:00:01", messageHtml = "隠される本文"),
        ),
    )

    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun aStricterConditionNeverDrawsTheOlderList() {
        var hidden by mutableStateOf(emptySet<String>())
        // What the last composition was given: a frame counts once the change has been composed.
        var composedHidden: Set<String>? = null
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            androidx.compose.runtime.SideEffect { composedHidden = hidden }
            ToshiakiThreadPagerNeighborPreview(
                tab = tab, snapshot = snapshot, fontSize = 14, thumbnailSize = 64, upsThumbnailSize = 64,
                upsThumbnailMethod = "", wifiConnected = true, privacyAlpha = 1f, hideDefaultNameAndSubject = false,
                simpleQuoteCount = false, saidaneDisplayMode = "", saidaneThreshold = 0, ngEnabled = true, aiHiddenPostNos = hidden,
            )
        }}
        compose.waitUntil(5_000) { shown("隠される本文") }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { hidden = setOf("101") }
        var framesWithTheOlderList = 0
        var framesComposed = 0
        repeat(10) {
            compose.mainClock.advanceTimeByFrame()
            // Reading the screen runs the frame's pending work first; what was composed is read after it.
            val olderListDrawn = shown("隠される本文")
            if (composedHidden == setOf("101")) {
                framesComposed++
                if (olderListDrawn) framesWithTheOlderList++
            }
        }
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5_000) { shown("最初の本文") }
        assertEquals(true, framesComposed >= 5, "frames composed with the change: $framesComposed")
        assertEquals(0, framesWithTheOlderList)
        assertEquals(false, shown("隠される本文"))
    }

    @Test fun aListIsGivenOnlyForTheConditionsItWasMadeWith() {
        val made = ToshiakiNeighborFilter(tab.key, 3, true, false, false, emptyList(), emptyMap(), emptySet(), 10)
        val list = ToshiakiNeighborVisiblePosts(made, snapshot.posts)
        assertEquals(snapshot.posts, list.postsFor(made))
        assertNull(list.postsFor(made.copy(aiHiddenPostNos = setOf("101"))))
        assertNull(list.postsFor(made.copy(ngEnabled = true)))
        assertNull(list.postsFor(made.copy(ngChain = true)))
        assertNull(list.postsFor(made.copy(showDeletedPosts = false)))
        assertNull(list.postsFor(made.copy(revision = 4)))
        assertNull(list.postsFor(made.copy(imageNgPhashThreshold = 11)))
        assertNull(list.postsFor(made.copy(imagePhashes = null)))
    }
}
