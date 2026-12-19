package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.CatalogSnapshotSave
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadStatusFlags
import com.valoser.futacha.shared.classic.SharedThreadSnapshotSave
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.classic.ThreadSnapshotSave
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a save of the shared store did is a type the caller handles case by case. Before 2026-12-15 each was a Boolean
 * the callers dropped: ふたちゃ took a body refused as older as written and gave the tab a revision no stored body had; a
 * tab closed between the look at the list and the write was told as written; and a body save wrote the number of posts
 * into the tab's reply count, one more than the replies, which stayed when the caller's own tab write did not come.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SaveOutcomeTest {
    private val url = "https://may.2chan.net/b/res/100.htm"
    private val boardKey = compatBoardKey("https://may.2chan.net/b/")
    private val tab = ClassicTab(compatTabKey(url), url, url, boardKey, "may", "100", "title",
        replyCount = 3, checkedReplyCount = 3, insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 2)

    private fun body(revision: Long, posts: Int) = ClassicThreadSnapshot(
        tabKey = tab.key, revision = revision, fetchedAtEpochMillis = revision,
        posts = (0 until posts).map { ClassicPostSnapshot(position = it, postNo = "${100 + it}", timestamp = "t", messageHtml = "本文$it") },
    )

    private fun write(replies: Int, body: FutachaTabBody) = FutachaThreadTabWrite(
        tabKey = tab.key, sourceUrl = url, boardKey = boardKey, boardName = "may", threadId = "100", title = "title",
        replyCount = replies, thumbnailUrl = null, body = body, confirmedGone = false,
        confirmedStatus = ClassicThreadStatusFlags(), nowEpochMillis = 900,
    )

    private fun withStore(block: suspend (AndroidCompatibilityStore) -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-save-outcome").toFile()
        try {
            val store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            store.importModernBoards(listOf(BoardSummary("b", "may", "", "https://may.2chan.net/b/", "")))
            store.openTab(tab)
            block(store)
        } finally { root.deleteRecursively() }
    }

    private suspend fun ClassicStore.saveShared(snapshot: ClassicThreadSnapshot, replies: Int) =
        saveSharedThreadSnapshot(url, url, "may", "title", null, snapshot, TabReplyCount.Counted(replies))

    @Test fun aPageWhoseBodyIsRefusedAsOlderPointsItsTabToTheStoredBody() = withStore { store ->
        assertEquals(ThreadSnapshotSave.Saved(500), store.saveShared(body(500, posts = 4), replies = 3))
        // The device clock went back: this page's body is older than the stored one, and refused.
        val page = body(400, posts = 6)
        val tabBody = saveFutachaThreadBody(store, url, "may", "title", null, page, stored = store.loadThreadSnapshot(tab.key),
            changed = true, replies = 5)
        assertEquals(FutachaTabBody.Stored(500), tabBody)
        assertEquals(FutachaThreadTabOutcome.WRITTEN, writeFutachaThreadTab(store, write(5, tabBody)))
        val stored = store.tabs.first().single()
        assertEquals(500, stored.snapshotRevision, "the tab points to the body the store keeps")
        assertEquals(stored.snapshotRevision, store.loadThreadSnapshot(stored.key)?.revision, "and that body opens")
    }

    @Test fun aSavedBodyGivesItsTabTheRepliesCountedNotThePostsStored() = withStore { store ->
        // Six posts are five replies; the tab has them even when the caller's own tab write never comes (cancelled).
        assertEquals(ThreadSnapshotSave.Saved(600), store.saveShared(body(600, posts = 6), replies = 5))
        val stored = store.tabs.first().single()
        assertEquals(5, stored.replyCount)
        assertEquals(600, stored.snapshotRevision)
        assertEquals(ThreadSnapshotSave.Saved(700), store.saveThreadSnapshot(body(700, posts = 7), TabReplyCount.Kept))
        assertEquals(5, store.tabs.first().single().replyCount, "kept when the caller keeps it")
    }

    @Test fun eachWayASaveEndsIsToldApart() = withStore { store ->
        assertEquals(SharedThreadSnapshotSave.Unusable, store.saveSharedThreadSnapshot(
            "https://may.2chan.net/b/futaba.htm", url, "may", "title", null, body(1, posts = 1), TabReplyCount.Kept))
        assertEquals(ThreadSnapshotSave.Saved(10), store.saveThreadSnapshot(body(10, posts = 1), TabReplyCount.Kept))
        assertEquals(ThreadSnapshotSave.Stale(10), store.saveThreadSnapshot(body(10, posts = 1), TabReplyCount.Kept))
        assertEquals(ThreadSnapshotSave.Stale(10), store.saveThreadSnapshot(body(9, posts = 1), TabReplyCount.Kept))

        val catalog = ClassicCatalogSnapshot(boardKey, ClassicCatalogSort.entries.first(), 20, 20,
            listOf(CatalogItem("100", url, "title", null, null, replyCount = 1)))
        assertEquals(CatalogSnapshotSave.Saved, store.saveCatalogSnapshot(catalog))
        assertEquals(CatalogSnapshotSave.Stale(20), store.saveCatalogSnapshot(catalog.copy(revision = 19)))

        assertEquals(TabUpdate.Written, store.updateTabIfPresent(tab.key) { it.copy(favorite = true) })
        assertEquals(TabUpdate.Unchanged, store.updateTabIfPresent(tab.key) { null })
        assertEquals(TabUpdate.Unchanged, store.updateTabIfPresent(tab.key) { it.copy(favorite = true) }, "the same tab again")
        store.closeTabs(setOf(tab.key), 30)
        assertEquals(TabUpdate.Gone, store.updateTabIfPresent(tab.key) { it.copy(favorite = false) })
        assertTrue(store.tabs.first().isEmpty(), "a change never opens a tab again")
    }

    @Test fun aTabClosedBetweenTheLookAndTheWriteIsToldClosedAndNotOpenedAgain() = withStore { store ->
        val closing = object : ClassicStore by store {
            override suspend fun updateTabIfPresent(tabKey: String, transform: (ClassicTab) -> ClassicTab?): TabUpdate {
                store.closeTabs(setOf(tabKey), 30)
                return store.updateTabIfPresent(tabKey, transform)
            }
        }
        val memory = FutachaClosedTabMemory()
        assertEquals(FutachaThreadTabOutcome.CLOSED, writeFutachaThreadTab(closing, write(4, FutachaTabBody.None), memory))
        assertTrue(memory.closedWhileShown, "the screen remembers the close")
        assertEquals(FutachaThreadTabOutcome.CLOSED, writeFutachaThreadTab(store, write(5, FutachaTabBody.None), memory))
        assertTrue(store.tabs.first().isEmpty(), "the next page does not open it again")
    }
}
