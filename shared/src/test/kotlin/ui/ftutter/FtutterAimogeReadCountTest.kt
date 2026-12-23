package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.Post
import kotlin.test.Test
import kotlin.test.assertEquals

/** あいもげは消えたレスを posts に入れないが件数（seq）には数える。全部読んだら未読を残さない（スレ01a1e1d7）。 */
class FtutterAimogeReadCountTest {
    private fun post(i: Int, seq: Int?) = Post(id = "p$i", author = null, subject = null, timestamp = "", messageHtml = "", imageUrl = null, thumbnailUrl = null, displayNumber = seq)

    // seq 0..113、15と107は消えた：112件、件数（返信）は113
    private val aimoge = (0..113).filter { it != 15 && it != 107 }.mapIndexed { i, seq -> post(i, seq) }

    @Test fun readingToTheEndStoresTheSitesReplyCount() {
        val read = ftutterSitePostsRead(aimoge, aimoge.size)
        assertEquals(114, read)
        assertEquals(113, ftutterStoredFromPostsRead(read))
    }

    @Test fun theStoredCountComesBackAsTheLocalIndex() {
        assertEquals(aimoge.size, ftutterPostsReadFromSite(aimoge, ftutterSitePostsRead(aimoge, aimoge.size)))
        // 途中（seq 20まで＝手元の20件目まで）も往復で同じ位置
        val partial = aimoge.indexOfFirst { it.displayNumber == 20 } + 1
        assertEquals(partial, ftutterPostsReadFromSite(aimoge, ftutterSitePostsRead(aimoge, partial)))
    }

    @Test fun futabaIsUnchanged() {
        val futaba = (0 until 50).map { post(it, null) }
        assertEquals(50, ftutterSitePostsRead(futaba, 50))
        assertEquals(30, ftutterPostsReadFromSite(futaba, 30))
    }

    /** The number read is kept as the site counts: posts deleted later change the position, never which posts were read. */
    @Test fun postsDeletedLaterDoNotMoveWhatWasRead() {
        val through = ftutterSitePostsRead(aimoge, 60)
        val lastRead = aimoge[59].displayNumber!!
        for (gone in listOf(setOf(3, 4, 5), setOf(lastRead), setOf(lastRead + 1), (0..200).toSet())) {
            val now = (aimoge + (114..120).mapIndexed { i, seq -> post(500 + i, seq) }).filter { it.displayNumber !in gone }
            val read = ftutterPostsReadFromSite(now, through)
            assertEquals(now.filter { it.displayNumber!! <= lastRead }, now.take(read), "$gone")
            // The opening notice, which knows the number only.
            assertEquals(now.drop(read), com.valoser.futacha.shared.ui.board.thread.threadPostsAfterBaseline(now, through, null), "$gone")
        }
    }
}
