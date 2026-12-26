package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.ui.graphics.Color
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.QuoteReference
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.ftutterThreadIdFromUrl

class FtutterThreadSupportTest {
    private fun post(
        id: String,
        body: String = "本文$id",
        quotes: List<String> = emptyList(),
        deleted: Boolean = false,
        soudane: String? = null,
        posterId: String? = null,
        thumb: String? = null
    ) = Post(
        id = id, author = "としあき", subject = "無題", timestamp = "26/10/13(月)12:00:00", posterId = posterId,
        messageHtml = (quotes.map { "&gt;No.$it" } + body).joinToString("<br>"),
        imageUrl = thumb?.replace("thumb", "src"), thumbnailUrl = thumb, saidaneLabel = soudane, isDeleted = deleted,
        quoteReferences = quotes.map { QuoteReference(">No.$it", listOf(it)) }
    )

    @Test
    fun theDefaultsFollowTheOriginal() {
        val s = parseFtutterThreadSettings(emptyMap())
        assertEquals(FtutterImagePosition.BOTTOM, s.imagePosition)
        assertEquals(3, s.popularReplies)
        assertEquals(10, s.popularSoudane)
        assertEquals(false, s.pullTop)
        assertEquals(true, s.pullBottom)
        assertEquals(false, s.showNewCount)
        assertEquals(true, s.showReplyCount)
        assertEquals(500.0, s.opImageMaxHeight)
        assertEquals(300.0, s.imageMaxHeight)
        // 範囲外の値は既定へ戻す
        assertEquals(3, parseFtutterThreadSettings(mapOf(FtutterKeys.POPULAR_REPLIES to "99")).popularReplies)
        assertEquals(FtutterImagePosition.LEFT, parseFtutterThreadSettings(mapOf(FtutterKeys.RES_IMAGE_POSITION to "1")).imagePosition)
    }

    @Test
    fun theHeaderColoursStepWithTheCounts() {
        assertNull(ftutterReplyCountColor(0))
        assertEquals(Color(0xFF448AFF), ftutterReplyCountColor(2))
        assertEquals(Color(0xFFE040FB), ftutterReplyCountColor(3))
        assertEquals(Color(0xFFFF4081), ftutterReplyCountColor(6))
        assertEquals(Color(0xFFFF5252), ftutterReplyCountColor(7))
        assertNull(ftutterIdCountColor(1))
        assertEquals(Color(0xFF448AFF), ftutterIdCountColor(3))
        assertEquals(Color(0xFFE040FB), ftutterIdCountColor(4))
        assertEquals(Color(0xFFFF4081), ftutterIdCountColor(7))
        assertEquals(Color(0xFFFF5252), ftutterIdCountColor(8))
        assertEquals(Color(0xFFF44336), ftutterSoudaneColor(30, Color.Black))
        assertEquals(Color(0xFFFF0000), ftutterSoudaneColor(81, Color.Black))
    }

    @Test
    fun theTreeIndentGrowsSlowerPastFourLevels() {
        assertEquals(0, ftutterIndentDp(0))
        assertEquals(60, ftutterIndentDp(4))
        assertEquals(67, ftutterIndentDp(5))
        assertEquals(74, ftutterIndentDp(6))
    }

    // A thread opened for the first time ran to its bottom by itself (a report on iPhone): the list followed the band's key
    // when saving the read count moved it. The band is keyed by its place, so a move is a new key the list does not follow.
    @Test
    fun theReadMarksListKeyChangesWithItsPlaceWhilePostsKeepTheirs() = runBlocking {
        val posts = listOf(post("1"), post("2"), post("3"))
        fun keys(read: Int) = runBlocking {
            ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(), readCount = read)
                .mapIndexed { index, row -> ftutterRowListKey(index, row) }
        }
        assertEquals(listOf("kokomade@0", "p0", "p1", "p2"), keys(0))
        assertEquals(listOf("p0", "p1", "p2", "kokomade@3"), keys(3))
        assertTrue(keys(0).first() !in keys(3), "the band's key on a new thread must not survive its move")
        assertEquals(keys(0).filter { it.startsWith("p") }, keys(3).filter { it.startsWith("p") })
        assertEquals(keys(2).size, keys(2).toSet().size)
    }

    @Test
    fun theReadMarkSitsAfterTheLastReadPostOrBeforeTheFirst() = runBlocking {
        val posts = listOf(post("1"), post("2"), post("3"))
        val unread = ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(), readCount = 0)
        assertEquals(FtutterRow.ReadMark, unread.first())
        val half = ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(), readCount = 2)
        assertEquals(listOf("p0", "p1", "kokomade", "p2"), half.map { it.key })
        val all = ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(), readCount = 3)
        assertEquals("kokomade", all.last().key)
    }

    @Test
    fun inTheTreeNewRepliesStayAfterTheReadMarkAsTheirOwnBranch() = runBlocking {
        // 0 ← 1 は既読、2 は既読の 0 への新しい返信、3 は 2 への返信。
        val posts = listOf(post("1"), post("2", quotes = listOf("1")), post("3", quotes = listOf("1")), post("4", quotes = listOf("3")))
        val rows = ftutterBuildRows(posts, FtutterThreadSettings(isTree = true), FtutterThreadFilter(), readCount = 2)
        assertEquals(listOf("p0", "p1", "kokomade", "p2", "p3"), rows.map { it.key })
        val depths = rows.filterIsInstance<FtutterRow.PostRow>().associate { it.index to it.depth }
        assertEquals(1, depths[1])
        assertEquals(0, depths[2]) // 枝の先頭を深さ0に付け直す
        assertEquals(1, depths[3])
    }

    @Test
    fun deletedPostsVanishInTheFlatViewButStayAsAReplacementRowAboveTheirRepliesInTheTree() = runBlocking {
        val posts = listOf(post("1"), post("2", deleted = true), post("3", quotes = listOf("2")), post("4", quotes = listOf("3")), post("5", deleted = true))
        // 通常表示：削除のレス本人だけを行ごと消し、返信は残す（原作）。
        val flat = ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(), readCount = 5)
        assertTrue(flat.none { it is FtutterRow.HiddenRow })
        assertEquals(listOf(0, 2, 3), flat.filterIsInstance<FtutterRow.PostRow>().map { it.index })
        // ツリー表示：見えている返信を持つ削除のレスは置換行で残り、返信の無い削除のレス（5）は消える。
        val tree = ftutterBuildRows(posts, FtutterThreadSettings(isTree = true), FtutterThreadFilter(), readCount = 5)
        assertEquals(listOf(1), tree.filterIsInstance<FtutterRow.HiddenRow>().map { it.index })
        // 連鎖：それを引用した返信も段ごとに消える。
        val chained = ftutterBuildRows(posts, FtutterThreadSettings(deletedChain = true, isTree = true), FtutterThreadFilter(), readCount = 5)
        assertTrue(chained.none { (it as? FtutterRow.PostRow)?.index in setOf(2, 3) })
        assertTrue(chained.none { it is FtutterRow.HiddenRow })
        val shown = ftutterBuildRows(posts, FtutterThreadSettings(showDeleted = true), FtutterThreadFilter(), readCount = 5)
        assertTrue(shown.any { it is FtutterRow.PostRow && it.index == 1 })
    }

    @Test
    fun ngPostsAreHiddenLikeDeletedOnesAndTheChainFollowsReplies() = runBlocking {
        val posts = listOf(post("1"), post("2", body = "うんこ"), post("3", quotes = listOf("2")), post("4", quotes = listOf("3")))
        val matcher = FtutterNgMatcher(listOf(FtutterNgRule("ウンコ", FtutterNgType.WORD.stored)), "https://may.2chan.net/b/futaba.php")
        val ng = ftutterNgHiddenPosts(posts, matcher, chain = false)
        assertEquals(setOf(1), ng)
        val tree = ftutterBuildRows(posts, FtutterThreadSettings(isTree = true), FtutterThreadFilter(), 4, ftutterHidden(posts, FtutterThreadSettings(), ng, ngChain = false))
        assertEquals(listOf(FtutterRow.HiddenRow(1, 0, isNg = true)), tree.filterIsInstance<FtutterRow.HiddenRow>())
        val chained = ftutterHidden(posts, FtutterThreadSettings(), ng, ngChain = true)
        assertEquals(setOf(2, 3), chained.removed)
    }

    @Test
    fun popularPostsAreTheMainOnesPlusTheirConversations() = runBlocking {
        // 0 に3件の返信（本体）、5 はそうだね10（本体）、6←7←8 は3件の木（本体なしでも関連）、9 は孤立。
        val posts = listOf(
            post("1"), post("2", quotes = listOf("1")), post("3", quotes = listOf("1")), post("4", quotes = listOf("1")),
            post("5", quotes = listOf("2")), post("6", soudane = "そうだねx10"),
            post("7"), post("8", quotes = listOf("7")), post("9", quotes = listOf("8")), post("10")
        )
        val popular = ftutterPopular(posts, replyThreshold = 3, soudaneThreshold = 10)
        assertEquals(setOf(0, 5), popular.main)
        assertEquals(setOf(1, 2, 3, 4, 6, 7, 8), popular.related)
        val flat = ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(popular = true), readCount = 10)
        assertEquals(setOf(0, 5), flat.filterIsInstance<FtutterRow.PostRow>().map { it.index }.toSet())
        val tree = ftutterBuildRows(posts, FtutterThreadSettings(isTree = true), FtutterThreadFilter(popular = true), readCount = 10)
        assertEquals((0..8).toSet(), tree.filterIsInstance<FtutterRow.PostRow>().map { it.index }.toSet())
    }

    @Test
    fun imagesOnlyAndSearchNarrowTheRows() = runBlocking {
        val posts = listOf(post("1", thumb = "https://x/b/thumb/1s.jpg"), post("2", body = "ネコ"), post("3", body = "いぬ"))
        val images = ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(imagesOnly = true), 3)
        assertEquals(listOf(0), images.filterIsInstance<FtutterRow.PostRow>().map { it.index })
        // 全角半角・かなの種類は同一視（カタログの検索と同じ、原作との意図した違い）
        val search = ftutterBuildRows(posts, FtutterThreadSettings(), FtutterThreadFilter(query = "ねこ"), 3)
        assertEquals(listOf(1), search.filterIsInstance<FtutterRow.PostRow>().map { it.index })
    }

    @Test
    fun theConversationPopupNeedsAtLeastTwoPosts() = runBlocking {
        val posts = listOf(post("1"), post("2", quotes = listOf("1")), post("3"))
        assertEquals(listOf(0 to 0, 1 to 1), ftutterConversationOf(posts, 1))
        assertTrue(ftutterConversationOf(posts, 2).isEmpty())
    }

    /** The viewer asks by number: a page that leaves an earlier post out answers with the same conversation. */
    @Test
    fun aConversationAskedByNumberIsThatPostsWhateverIsLeftOut() = runBlocking {
        val posts = listOf(post("1"), post("2"), post("3"), post("4", quotes = listOf("3")), post("5", quotes = listOf("2")))
        for (left in listOf(emptySet(), setOf("1"), setOf("2"), setOf("1", "5"))) {
            val shown = posts.filterNot { it.id in left }
            assertEquals(listOf("3" to 0, "4" to 1), ftutterConversationOfPost(shown, "4"), "left out: $left")
        }
        assertTrue(ftutterConversationOfPost(posts, "9").isEmpty())
    }

    @Test
    fun repliesIdsAndQuoteTargetsAreCounted() {
        val posts = listOf(
            post("1", posterId = "ID:abc"), post("2", quotes = listOf("1"), posterId = "ID:abc"),
            post("3", quotes = listOf("1"), posterId = "ID:xyz")
        )
        assertEquals(listOf(1, 2), ftutterReplyIndex(posts)["1"])
        val ids = ftutterIdCounts(posts)
        assertEquals(FtutterIdCount("abc", 2, 2), ids["2"])
        assertEquals(1, ids["3"]?.total)
        assertEquals(listOf(0), ftutterQuoteTargets(posts, 1))
        assertEquals(listOf(0), ftutterQuoteLineTargets(posts, 2, ">No.1"))
    }

    @Test
    fun theLeftLineMarksSelfRepliesAndChildren() {
        val mine = post("1")
        val reply = post("2", quotes = listOf("1"))
        assertEquals(FtutterPostMark.SELF, ftutterPostMark(mine, setOf("1"), 0))
        assertEquals(FtutterPostMark.REPLY_TO_SELF, ftutterPostMark(reply, setOf("1"), 1))
        assertEquals(FtutterPostMark.CHILD, ftutterPostMark(reply, emptySet(), 1))
        assertEquals(FtutterPostMark.NONE, ftutterPostMark(reply, emptySet(), 0))
    }

    @Test
    fun aSimpleQuoteIsShortenedOnlyWhenAsked() {
        val reply = post("2", body = "それな", quotes = listOf("1"))
        assertEquals(listOf(">No.1", "それな"), ftutterBodyLines(reply, shorten = false))
        assertEquals(listOf(">....", "それな"), ftutterBodyLines(reply, shorten = true))
    }

    @Test
    fun theRefreshNoticeCountsNewPostsAndRepliesToMe() {
        val before = listOf(post("1"), post("2"))
        val after = before + listOf(post("3", quotes = listOf("2")), post("4"))
        assertEquals("返信 1 件", ftutterRefreshNotice(before, after, setOf("2"), FtutterThreadSettings()))
        assertNull(ftutterRefreshNotice(before, after, emptySet(), FtutterThreadSettings()))
        assertEquals("新着 2 件\n返信 1 件", ftutterRefreshNotice(before, after, setOf("2"), FtutterThreadSettings(showNewCount = true)))
        assertNull(ftutterRefreshNotice(before, before, setOf("2"), FtutterThreadSettings(showNewCount = true)))
    }

    @Test
    fun theStoredReadCountIsTheRepliesReadLikeTheCatalogCountsThem() {
        // OPだけ読んだ＝返信0件読んだ。カタログの未読数（返信の数−既読）と同じ数え方。
        assertEquals(0, ftutterStoredFromPostsRead(1))
        assertEquals(1, ftutterPostsReadFromStored(0))
        assertEquals(0, ftutterStoredFromPostsRead(0))
        assertEquals(21, ftutterPostsReadFromStored(ftutterStoredFromPostsRead(21)))
    }

    @Test
    fun theReadCountNeverMovesBack() {
        assertEquals(5, ftutterReadCountAfter(5, 3))
        assertEquals(7, ftutterReadCountAfter(5, 7))
        assertEquals(2, ftutterReadCountAfter(null, 2))
    }

    @Test
    fun theEndBandSaysFallenArchivedOrTheExpiry() {
        assertEquals(FtutterEndBand("19:54頃消えます", FtutterEndState.NORMAL), ftutterEndBand("19:54頃消えます", false, false))
        assertEquals(FtutterEndState.DANGER, ftutterEndBand("もうすぐ消えます", false, false).state)
        // M23：原作の落ちた帯は「ここまで読んだ」と同じ地に赤い字。
        assertEquals(FtutterEndBand("スレッドは落ちています", FtutterEndState.FALLEN), ftutterEndBand("x", true, false))
        assertTrue(ftutterFallenBandsOnly(pageLoaded = false, fallen = true))
        assertFalse(ftutterFallenBandsOnly(pageLoaded = true, fallen = true))
        assertEquals(FtutterEndState.ARCHIVED, ftutterEndBand("x", true, true).state)
        // 自動の過去ログ取得が空振りした時は帯で伝える。取れた後は「取得済み」。
        assertEquals(FTUTTER_ARCHIVE_MISSING_BAND, ftutterEndBand("x", true, false, archiveMissing = true).text)
        assertEquals("過去ログ取得済み", ftutterEndBand("x", true, true, archiveMissing = true).text)
        assertEquals("19:54頃消えます", ftutterEndBand("19:54頃消えます", false, false, archiveMissing = true).text)
        // 過去ログが答えなかった時は「無い」と言わない。取れた後と、落ちていないスレッドでは出さない。
        assertEquals(FtutterEndBand(FTUTTER_ARCHIVE_SILENT_BAND, FtutterEndState.FALLEN), ftutterEndBand("x", true, false, archiveSilent = true))
        assertEquals("過去ログ取得済み", ftutterEndBand("x", true, true, archiveSilent = true).text)
        assertEquals("19:54頃消えます", ftutterEndBand("19:54頃消えます", false, false, archiveSilent = true).text)
    }

    @Test
    fun urlsMailsAndThreadIdsAreReadAsTheOriginalDoes() {
        assertEquals("123", ftutterThreadIdFromUrl("https://may.2chan.net/b/res/123.htm"))
        assertNull(ftutterThreadIdFromUrl("https://may.2chan.net/b/futaba.htm"))
        assertTrue(ftutterIsThreadUrl("https://may.2chan.net/b/res/123.htm"))
        assertTrue(!ftutterIsThreadUrl("https://example.com/res/1.htm"))
        assertEquals("https://dec.2chan.net/up2/src/fu1234567.jpg", ftutterMailTarget("fu1234567.jpg"))
        assertEquals("https://dec.2chan.net/up/src/f123456.png", ftutterMailTarget("f123456.png"))
        assertEquals("http://x", ftutterMailTarget("http://x"))
        assertNull(ftutterMailTarget("sage"))
    }

    @Test
    fun theImageBoxCapsTheHeightAndOnlyFixesTheWidthWhenAsked() {
        val p = post("2", thumb = "t").copy(thumbnailWidth = 250, thumbnailHeight = 125)
        val op = ftutterImageBox(p, isOp = true, settings = FtutterThreadSettings())
        assertEquals(125f, op.maxHeight)
        assertNull(op.maxWidth)
        assertEquals(2f, op.aspect)
        val fixed = ftutterImageBox(p, isOp = false, settings = FtutterThreadSettings(imageFixedWidth = true))
        assertEquals(200f, fixed.maxWidth)
    }

    /** 大きさの設定に触れていない人の画像は、置ける幅がいくつでも前と同じ大きさ（サムネイルの元の大きさまで）。 */
    @Test
    fun anUntouchedSizeKeepsThePictureAsItWas() {
        for ((w, h) in listOf(250 to 125, 125 to 250, 250 to 250, 60 to 40, null to null)) for (isOp in listOf(true, false))
            for (fixed in listOf(false, true)) for (stored in listOf(emptyMap(), FTUTTER_SIZE_KEYS.associateWith { "" })) {
                val p = post("2", thumb = "t").copy(thumbnailWidth = w, thumbnailHeight = h)
                val settings = parseFtutterThreadSettings(stored + (FtutterKeys.RES_IMAGE_FIXED_WIDTH to fixed.toString()))
                val box = ftutterImageBox(p, isOp, settings)
                assertFalse(box.grows)
                val height = minOf(if (isOp) 500f else 300f, (h ?: 125).toFloat())
                val natural = height * box.aspect to height
                val widest = minOf(200f, (w ?: 125).toFloat())
                val expected = if (!isOp && fixed && natural.first > widest) widest to widest / box.aspect else natural
                for (available in listOf(null, 50f, 1000f)) assertEquals(expected, box.size(available), "$w×$h op=$isOp fixed=$fixed")
                assertEquals(500, ftutterImageTargetPx(box, 9000f, 9000f, usual = 500))
            }
    }

    /** 自分で変えた大きさは、サムネイル（最大250）より大きくても効く。縦横の比は変えず、置ける幅と設定した枠を超えない。 */
    @Test
    fun aSizeThePersonSetIsReachedAndNeverPassed() {
        val shapes = listOf(250 to 125, 125 to 250, 250 to 250, 60 to 40, 40 to 250)
        for ((w, h) in shapes) for (height in listOf("100", "400", "1000")) for (width in listOf(null, "120", "900"))
            for (fixed in listOf(false, true)) for (available in listOf(90f, 360f, 1200f)) for (isOp in listOf(true, false)) {
                val stored = buildMap {
                    put(if (isOp) FtutterKeys.OP_IMAGE_MAX_HEIGHT else FtutterKeys.RES_IMAGE_MAX_HEIGHT, height)
                    width?.let { put(FtutterKeys.RES_IMAGE_MAX_WIDTH, it) }
                    put(FtutterKeys.RES_IMAGE_FIXED_WIDTH, fixed.toString())
                }
                val p = post("2", thumb = "t").copy(thumbnailWidth = w, thumbnailHeight = h)
                val box = ftutterImageBox(p, isOp, parseFtutterThreadSettings(stored))
                assertTrue(box.grows)
                val (shownWidth, shownHeight) = box.size(available)
                val widest = listOfNotNull(available, width?.toFloat()?.takeUnless { isOp }, 200f.takeIf { !isOp && fixed && width == null }).min()
                val label = "$w×$h height=$height width=$width fixed=$fixed available=$available op=$isOp: $shownWidth×$shownHeight"
                assertEquals(box.aspect, shownWidth / shownHeight, 0.001f, label)
                assertTrue(shownWidth <= widest + 0.01f && shownHeight <= height.toFloat() + 0.01f, label)
                assertTrue(shownWidth >= widest - 0.01f || shownHeight >= height.toFloat() - 0.01f, "stops short: $label")
            }
        val wide = parseFtutterThreadSettings(mapOf(FtutterKeys.RES_IMAGE_MAX_WIDTH to "260"))
        assertTrue(ftutterImageBox(post("2", thumb = "t"), isOp = false, settings = wide).grows, "the width alone counts too")
        assertFalse(ftutterImageBox(post("1", thumb = "t"), isOp = true, settings = wide).grows, "a reply's width is not the first post's")
        val grown = ftutterImageBox(post("2", thumb = "t"), isOp = false, settings = wide)
        assertEquals(listOf(500, 800, 2048), listOf(300f, 800f, 9000f).map { ftutterImageTargetPx(grown, it, 100f, usual = 500) })
    }

    /** 監査M3：長押ししたレスは位置でなくNo.で引く。更新でレスが減った・途中に入った時も、選んだレスを指す。 */
    @Test
    fun aLongPressedPostIsFoundByNumberAfterTheListChanges() {
        val before = listOf(post("1"), post("2"), post("3"))
        val chosen = before[2].id
        // 以前は位置2のまま：レスが減ると範囲外で落ち、途中に入ると別のレスを指していた。
        val shrunk = listOf(post("1"), post("3"))
        assertEquals(1, ftutterIndexOfPost(shrunk, chosen))
        val inserted = listOf(post("1"), post("2"), post("2a"), post("3"))
        assertEquals("3", inserted[ftutterIndexOfPost(inserted, chosen)].id)
        assertEquals(-1, ftutterIndexOfPost(listOf(post("1")), chosen))
        assertEquals(-1, ftutterIndexOfPost(before, null))
    }

    @Test
    fun aSaidaneAnsweredZeroDidNotCountLikeTheOriginal() {
        assertTrue(ftutterSaidaneCounted("1"))
        assertTrue(ftutterSaidaneCounted("12"))
        assertTrue(ftutterSaidaneCounted(""))
        assertEquals(false, ftutterSaidaneCounted("0"))
        assertEquals(false, ftutterSaidaneCounted(" 0\n"))
    }

    // あいもげ seq 8：末尾のレスが消されて（NGの非表示）出ないと、カタログの未読の数が残り続けた。
    @Test fun reachingTheLastShownPostCountsThePostsTakenOutAfterItAsSeen() {
        val rows = listOf(FtutterRow.PostRow(0, 0), FtutterRow.PostRow(1, 0), FtutterRow.PostRow(2, 0))
        assertEquals(9, ftutterLastSeenPostIndex(rows, listOf(1, 2), 10))
        assertEquals(1, ftutterLastSeenPostIndex(rows, listOf(0, 1), 10))
        assertEquals(2, ftutterLastSeenPostIndex(rows, listOf(1, 2), 0))
        assertEquals(null, ftutterLastSeenPostIndex(rows, emptyList(), 10))
    }
}

private val FTUTTER_SIZE_KEYS =
    listOf(FtutterKeys.OP_IMAGE_MAX_HEIGHT, FtutterKeys.RES_IMAGE_MAX_HEIGHT, FtutterKeys.RES_IMAGE_MAX_WIDTH)
