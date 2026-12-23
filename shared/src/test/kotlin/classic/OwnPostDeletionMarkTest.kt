package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deleting one's own post marks the body stored, never a screen's older copy: the screen saved its copy with the clock's
 * time as the revision, so after 「リロード前に戻す」 (or a screen left behind) the newer posts stored were replaced.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class OwnPostDeletionMarkTest {
    private val url = "https://may.2chan.net/b/res/100.htm"
    private val tab = ClassicTab(compatTabKey(url), url, url, compatBoardKey("https://may.2chan.net/b/"), "may", "100", "title",
        insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 2)

    private fun body(revision: Long, posts: Int) = ClassicThreadSnapshot(
        tabKey = tab.key, revision = revision, fetchedAtEpochMillis = revision,
        posts = (0 until posts).map { ClassicPostSnapshot(position = it, postNo = "${100 + it}", timestamp = "t", messageHtml = "本文$it") },
    )

    private fun withStore(block: suspend (ClassicStore) -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-own-delete").toFile()
        try {
            val store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            store.importModernBoards(listOf(BoardSummary("b", "may", "", "https://may.2chan.net/b/", "")))
            store.openTab(tab)
            block(store)
        } finally { root.deleteRecursively() }
    }

    @Test fun theMarkGoesOnTheStoredBodyAndKeepsItsNewerPosts() = withStore { store ->
        assertIs<ThreadSnapshotSave.Saved>(store.saveThreadSnapshot(body(revision = 20, posts = 5), TabReplyCount.Kept))
        // The screen shows an older copy of 3 posts; the delete of post 101 marks the stored 5.
        val marked = assertNotNull(store.markOwnPostDeleted(tab.key, "101", imageOnly = false))
        val stored = assertNotNull(store.loadThreadSnapshot(tab.key))
        assertEquals(5, stored.posts.size, "the newer posts stay")
        assertTrue(stored.posts.single { it.postNo == "101" }.isDeleted)
        assertEquals(21, stored.revision)
        assertEquals(marked.posts, stored.posts)
    }

    @Test fun aNewerBodyStillReplacesTheMarkedOne() = withStore { store ->
        val _ = store.saveThreadSnapshot(body(revision = 20, posts = 5), TabReplyCount.Kept)
        val _ = store.markOwnPostDeleted(tab.key, "101", imageOnly = true)
        assertIs<ThreadSnapshotSave.Saved>(store.saveThreadSnapshot(body(revision = 30, posts = 6), TabReplyCount.Kept))
        assertEquals(6, store.loadThreadSnapshot(tab.key)?.posts?.size)
    }

    @Test fun noStoredBodyOrNoSuchPostMarksNothing() = withStore { store ->
        assertNull(store.markOwnPostDeleted(tab.key, "101", imageOnly = false))
        val _ = store.saveThreadSnapshot(body(revision = 20, posts = 2), TabReplyCount.Kept)
        assertNull(store.markOwnPostDeleted(tab.key, "999", imageOnly = false))
        assertEquals(20, store.loadThreadSnapshot(tab.key)?.revision)
    }
}
