package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.ThreadInitialScrollRestoreEffect
import com.valoser.futacha.shared.ui.board.thread.ThreadInitialScrollRestoreState
import com.valoser.futacha.shared.ui.board.thread.ThreadDisplayedPostsLayout

/**
 * Audit 2026-12-08 S08-01: a local copy shown ahead of the network lacks the saved post; when the network page
 * comes, the restore must run on that page's layout (reported a frame later), not end on the old one.
 */
@RunWith(RobolectricTestRunner::class)
class ThreadProvisionalRestoreNetworkPageTest {
    @get:Rule val compose = createComposeRule()

    private fun post(n: Int) = Post(id = "$n", author = null, subject = null, timestamp = "t",
        messageHtml = "m$n", imageUrl = null, thumbnailUrl = null)

    private fun page(count: Int) = ThreadPage("1", null, null, null, (1..count).map(::post))

    @Test
    fun theRestoreRunsOnTheNetworkPagesLayout() {
        val local = page(5)
        var shownPage by mutableStateOf(local)
        var provisional by mutableStateOf(true)
        var completed by mutableStateOf(false)
        var completions = 0
        var layout by mutableStateOf(ThreadDisplayedPostsLayout())
        lateinit var listState: LazyListState
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            listState = rememberLazyListState()
            val restoreState = ThreadInitialScrollRestoreState(
                shouldRestore = !completed, savedIndex = 7, savedOffset = 0, savedPostId = "8", totalItems = 10
            )
            ThreadInitialScrollRestoreEffect(
                threadId = "1",
                restoreState = restoreState,
                lazyListState = listState,
                displayedPostsLayout = layout,
                onRestoreCompleted = { completed = true; completions += 1 },
                onRestoreFailed = { _, _ -> },
                isProvisionalContent = provisional,
                currentPage = shownPage
            )
            Box(Modifier.height(200.dp)) {
                LazyColumn(state = listState) {
                    items(shownPage.posts, key = { it.id }) { Text(it.id, Modifier.fillMaxWidth().height(100.dp)) }
                }
            }
            // Like ThreadContentLayout: the layout of the page is reported by a child effect, after the page.
            val posts = shownPage.posts
            LaunchedEffect(posts) { layout = ThreadDisplayedPostsLayout(posts, 0) }
        }}
        compose.waitForIdle()
        assertEquals(0, completions, "the local copy lacks the saved post, so the restore is not complete yet")

        // The network answers: the copy is no longer shown and the page changes in the same frame.
        Snapshot.withMutableSnapshot {
            provisional = false
            shownPage = page(10)
        }
        compose.waitForIdle()

        assertEquals(1, completions)
        assertTrue(completed)
        assertEquals(7, listState.firstVisibleItemIndex, "the list is at the saved post on the network page")
    }

    @Test
    fun aLoadThatBringsTheSamePageEndsTheRestoreOnIt() {
        val local = page(5)
        var shownPage by mutableStateOf(local)
        var provisional by mutableStateOf(true)
        var completions = 0
        var layout by mutableStateOf(ThreadDisplayedPostsLayout())
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val listState = rememberLazyListState()
            ThreadInitialScrollRestoreEffect(
                threadId = "1",
                restoreState = ThreadInitialScrollRestoreState(shouldRestore = completions == 0, savedIndex = 7,
                    savedPostId = "8", totalItems = 5),
                lazyListState = listState,
                displayedPostsLayout = layout,
                onRestoreCompleted = { completions += 1 },
                onRestoreFailed = { _, _ -> },
                isProvisionalContent = provisional,
                currentPage = shownPage
            )
            Box(Modifier.height(200.dp)) {
                LazyColumn(state = listState) {
                    items(shownPage.posts, key = { it.id }) { Text(it.id, Modifier.fillMaxWidth().height(100.dp)) }
                }
            }
            val posts = shownPage.posts
            LaunchedEffect(posts) { layout = ThreadDisplayedPostsLayout(posts, 0) }
        }}
        compose.waitForIdle()
        Snapshot.withMutableSnapshot {
            provisional = false
            shownPage = page(5)
        }
        compose.waitForIdle()
        assertEquals(1, completions)
    }
}
