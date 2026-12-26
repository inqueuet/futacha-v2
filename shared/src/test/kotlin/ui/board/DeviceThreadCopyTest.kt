package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.SharedThreadSnapshotSave
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.ThreadSnapshotSave
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.ui.board.thread.keepDeviceThreadCopy
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

/** What every mode keeps of a thread it read, to open it from once the board has dropped it. */
class DeviceThreadCopyTest {
    @get:Rule val never = NeverCalled()

    private val url = "https://may.2chan.net/b/res/123.htm"

    private fun page(posts: Int, truncated: Boolean = false) = ThreadPage(
        threadId = "123", boardTitle = "may", expiresAtLabel = null, deletedNotice = null, isTruncated = truncated,
        posts = (0 until posts).map { Post(id = "$it", author = null, subject = null, timestamp = "", messageHtml = "r$it", imageUrl = null, thumbnailUrl = null) }
    )

    private inner class Kept(var body: ClassicThreadSnapshot?) {
        val saved = mutableListOf<Pair<ClassicThreadSnapshot, TabReplyCount>>()
        private val rest = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, _ ->
            never("the store's ${method.name}")
        } as ClassicStore
        val store: ClassicStore = object : ClassicStore by rest {
            override suspend fun loadThreadSnapshotByCanonicalUrl(canonicalUrl: String) = body.also { assertEquals(url, canonicalUrl) }
            override suspend fun saveSharedThreadSnapshot(
                canonicalUrl: String, originalUrl: String, boardName: String, title: String, thumbnailUrl: String?,
                snapshot: ClassicThreadSnapshot, replyCount: TabReplyCount
            ): SharedThreadSnapshotSave {
                saved += snapshot to replyCount
                body = snapshot
                return ThreadSnapshotSave.Saved(snapshot.revision)
            }
        }
        fun keep(page: ThreadPage) = runBlocking { keepDeviceThreadCopy(store, url, "may", "題", page) }
    }

    @Test fun aPageReadIsKeptAndTheCountOfItsTabStays() {
        val kept = Kept(null)
        kept.keep(page(3))
        kept.keep(page(5))
        assertEquals(listOf(3, 5), kept.saved.map { it.first.posts.size })
        assertEquals(setOf<TabReplyCount>(TabReplyCount.Kept), kept.saved.map { it.second }.toSet())
    }

    @Test fun nothingIsWrittenForTheSamePageAndAnEmptyOne() {
        val kept = Kept(null)
        kept.keep(page(3))
        kept.keep(page(3))
        kept.keep(page(0))
        assertEquals(1, kept.saved.size)
    }

    @Test fun aPageCutShortNeverTakesThePlaceOfAFullerOne() {
        for ((before, after, written) in listOf(Triple(5, 3, false), Triple(5, 5, false), Triple(3, 5, true))) {
            val kept = Kept(page(before).toCompatThreadSnapshot("k", 1L))
            kept.keep(page(after, truncated = true))
            assertEquals(if (written) 1 else 0, kept.saved.size, "$before, then $after cut short")
        }
        // A whole page with fewer posts is what the board says now.
        val kept = Kept(page(5).toCompatThreadSnapshot("k", 1L))
        kept.keep(page(3))
        assertEquals(1, kept.saved.size)
    }

    @Test fun anAddressThatIsNoThreadIsLeftAlone() {
        val kept = Kept(null)
        runBlocking { keepDeviceThreadCopy(kept.store, "https://example.com/x", "may", "題", page(3)) }
        assertEquals(0, kept.saved.size)
    }
}
