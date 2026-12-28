package com.valoser.futacha.shared.parser

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.classic.CLASSIC_UNTITLED_TAB_TITLE
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryAfterLoad
import com.valoser.futacha.shared.ui.ftutter.ftutterTabSeedFromPage
import com.valoser.futacha.shared.ui.ftutter.ftutterTitlesOfReplies
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A name kept from a search of the replies gives way to the thread's own; no other name does. */
class TitleOfAReplyTest {
    private val opening = listOf("今日のごはん\n何にする？", "無念")
    private val long = "とても長いレス。".repeat(30)
    private val replies = listOf("カレー\nがいいな", ">何にする？\nうどん", long, "今日")

    private fun wrong(title: String, first: List<String?> = opening) = isTitleOfAReply(title, first, replies.asSequence())

    @Test fun theNamesTheSearchesGaveAreFound() {
        assertTrue(wrong("カレー\nがいいな"), "the whole reply")
        assertTrue(wrong("カレー がいいな"), "with its line break shown as a space")
        assertTrue(wrong("カレー"), "its first line")
        assertTrue(wrong("No.4：カレー"), "as あいもげ's search named it")
        assertTrue(wrong(long.take(100)), "cut")
    }

    @Test fun everyOtherNameStays() {
        assertFalse(wrong("今日のごはん"), "the thread's first line")
        assertFalse(wrong("今日のごはん何にする？"), "its lines put together")
        assertFalse(wrong("今日"), "a reply says it too, but the opening post begins so")
        assertFalse(wrong("無念"), "its subject")
        assertFalse(wrong("カレーが"), "the start of a reply that was not cut there")
        assertFalse(wrong("自分で付けた名前"))
        assertFalse(wrong(""))
        assertFalse(wrong("カレー", listOf("", null)), "nothing of the opening post is left to compare with")
    }

    private fun post(id: String, body: String, deleted: Boolean = false) =
        Post(id = id, author = null, subject = "無念", timestamp = "", messageHtml = body, imageUrl = null, thumbnailUrl = null, isDeleted = deleted)

    @Test fun ftuttersHistoryAndTabTakeTheThreadsOwnName() = runBlocking {
        val posts = listOf(post("1", "今日のごはん<br>何にする？"), post("2", "カレー<br>がいいな"))
        val titles = ftutterTitlesOfReplies(setOf("カレー\nがいいな", "カタログの題名"), posts)
        assertEquals(setOf("カレー\nがいいな"), titles)
        fun row(title: String) = ThreadHistoryEntry("1", "may", title, "", "may", "https://may.2chan.net/b/", 0L, 0)
        assertEquals("今日のごはん何にする？", ftutterHistoryAfterLoad(listOf(row("カレー\nがいいな")), "may", "1", posts, titles).single().title)
        assertEquals("カタログの題名", ftutterHistoryAfterLoad(listOf(row("カタログの題名")), "may", "1", posts, titles).single().title)
        val seed = checkNotNull(ftutterTabSeedFromPage("カレー\nがいいな", posts, titles))
        assertEquals("今日のごはん何にする？", seed.title)
        assertTrue(CLASSIC_UNTITLED_TAB_TITLE !in seed.wrongTitles && "カレー\nがいいな" in seed.wrongTitles)
        // The opening post was deleted: the kept name may be all that is left of it.
        assertEquals(emptySet(), ftutterTitlesOfReplies(setOf("カレー\nがいいな"), listOf(post("1", "削除されました", deleted = true)) + posts.drop(1)))
    }
}
