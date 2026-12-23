package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterCanonicalThreadUrl
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList

class FtutterCatalogSupportTest {
    // An address of あいもげ is one of its boards only while its sites are on.
    private val sites = com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled
    @kotlin.test.BeforeTest fun on() { com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true }
    @kotlin.test.AfterTest fun restore() { com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = sites }

    private fun item(id: String, title: String?, replies: Int = 0, board: String = "https://may.2chan.net/27/") =
        CatalogItem(id = id, threadUrl = "${board}res/$id.htm", title = title, thumbnailUrl = null, fullImageUrl = null, replyCount = replies)

    private fun board(id: String, url: String, pinned: Boolean = false) =
        BoardSummary(id = id, name = id, category = "", url = url, description = "", pinned = pinned)

    @Test
    fun theSevenOrdersAreServerSortsWithTheOriginalNumbers() {
        assertEquals(listOf("カタ", "新順", "古順", "多順", "少順", "勢順", "そ順"), FtutterOrder.entries.map { it.label })
        // M53：設定のダイアログでは原作どおり「カタログ」。
        assertEquals(listOf("カタログ", "新順", "古順", "多順", "少順", "勢順", "そ順"), FtutterOrder.entries.map { it.dialogLabel })
        assertEquals((0..6).toList(), FtutterOrder.entries.map { it.stored })
        assertEquals(
            listOf(CatalogMode.Catalog, CatalogMode.New, CatalogMode.Old, CatalogMode.Many, CatalogMode.Few, CatalogMode.Momentum, CatalogMode.So),
            FtutterOrder.entries.map { it.mode }
        )
        assertEquals(listOf(null, "1", "2", "3", "4", "6", "8"), FtutterOrder.entries.map { it.mode.sortParam })
    }

    @Test
    fun theStartOrderFollowsTheDefaultOrderSetting() {
        assertEquals(FtutterOrder.CATALOG, parseFtutterCatalogSettings(emptyMap()).startOrder)
        assertEquals(FtutterOrder.SOUDANE, parseFtutterCatalogSettings(mapOf(FtutterKeys.PREVIOUS_ORDER_MODE to "6")).startOrder)
        assertEquals(
            FtutterOrder.NEW,
            parseFtutterCatalogSettings(mapOf(FtutterKeys.DEFAULT_ORDER_MODE to "1", FtutterKeys.PREVIOUS_ORDER_MODE to "6")).startOrder
        )
    }

    @Test
    fun catalogSettingsUseTheOriginalDefaultsAndRanges() {
        val d = parseFtutterCatalogSettings(emptyMap())
        assertEquals(5, d.columnsPortrait)
        assertEquals(8, d.columnsLandscape)
        assertEquals(500, d.maxThreadCount)
        assertTrue(d.sameHeight)
        assertEquals(1.2, d.maxThumbHeight)
        assertEquals(0.8, d.minThumbHeight)
        assertEquals(FtutterNumberPosition.OVERLAY, d.numberPosition)
        assertEquals(2, d.titleLines)
        assertEquals(4, d.maxTitleLetters)
        assertTrue(d.pullTop && d.pullBottom && d.kitaShorten && d.useZoom)
        val broken = parseFtutterCatalogSettings(
            mapOf(FtutterKeys.CATALOG_ROW to "0", FtutterKeys.MAX_CATALOG_THREAD_COUNT to "9999", FtutterKeys.NUMBER_ON_THUMB to "7")
        )
        assertEquals(5, broken.columnsPortrait)
        assertEquals(500, broken.maxThreadCount)
        assertEquals(FtutterNumberPosition.OVERLAY, broken.numberPosition)
    }

    @Test
    fun theKitaTitleIsShortenedOnlyWhenItIsTheBoardsDefaultTitle() {
        val settings = FtutterCatalogSettings()
        assertEquals("ｷﾀ━(ﾟ∀ﾟ)━!", ftutterCatalogTitle("ｷﾀ━━━(ﾟ∀ﾟ)━━━!!", "https://may.2chan.net/27/", settings))
        assertEquals("ｷﾀ━(ﾟ∀ﾟ)━!", ftutterCatalogTitle("ｷﾀ━━━━━━(ﾟ∀ﾟ)━━━━━━ !!!!!", "https://img.2chan.net/b/futaba.php", settings))
        // img/b's own default title is not the may one, and a title that only starts with it stays.
        assertEquals("ｷﾀ━━━(ﾟ∀ﾟ)━━━!!", ftutterCatalogTitle("ｷﾀ━━━(ﾟ∀ﾟ)━━━!!", "https://img.2chan.net/b/", settings))
        assertEquals("ｷﾀ━━━(ﾟ∀ﾟ)━━━!!です", ftutterCatalogTitle("ｷﾀ━━━(ﾟ∀ﾟ)━━━!!です", "https://may.2chan.net/27/", settings))
        assertEquals("ｷﾀ━━━(ﾟ∀ﾟ)━━━!!", ftutterCatalogTitle("ｷﾀ━━━(ﾟ∀ﾟ)━━━!!", "https://may.2chan.net/27/", settings.copy(kitaShorten = false)))
        assertEquals("骨三10", ftutterCatalogTitle("骨三10歳", "https://may.2chan.net/27/", settings.copy(limitTitleLetters = true)))
        assertEquals("", ftutterCatalogTitle("No.325098", "https://may.2chan.net/27/", settings))
    }

    @Test
    fun theMasonryAspectIsClampedToTheHeightRatios() {
        val settings = FtutterCatalogSettings()
        assertEquals(1f, ftutterThumbAspectRatio(null, 100, settings))
        assertEquals(1f, ftutterThumbAspectRatio(100, 100, settings))
        // Very tall picture: height / width capped at 1.2.
        assertEquals((1 / 1.2).toFloat(), ftutterThumbAspectRatio(100, 400, settings))
        // Very wide picture: height / width at least 0.8.
        assertEquals((1 / 0.8).toFloat(), ftutterThumbAspectRatio(400, 100, settings))
    }

    private val catalogBoard = "https://may.2chan.net/27/futaba.php"
    private fun page(vararg ids: String, truncated: Boolean = false, skipped: Int = 0) =
        com.valoser.futacha.shared.model.CatalogPageContent(
            items = ids.map { item(it, "t") },
            parseWarning = com.valoser.futacha.shared.model.PageParseWarning(isTruncated = truncated, skippedItemCount = skipped)
        )

    /** What the server answers per address; anything not listed is still there. */
    private fun gone(candidates: List<String>, answers: Map<String, com.valoser.futacha.shared.model.ThreadPresence>) =
        kotlinx.coroutines.runBlocking {
            com.valoser.futacha.shared.classic.ConfirmedGoneThreads.probe(candidates, FTUTTER_HIDDEN_PROBE_MAX, FTUTTER_HIDDEN_PROBE_TIMEOUT_MILLIS, { it }) {
                answers[it] ?: com.valoser.futacha.shared.model.ThreadPresence.ALIVE
            }
        }

    @Test
    fun hiddenThreadsAreHttpsAndOnlyThoseTheServerSaysAreGoneAreDropped() {
        val hidden = parseFtutterHiddenThreads("http://may.2chan.net/27/res/1.htm\nhttps://may.2chan.net/27/res/2.htm\nhttps://may.2chan.net/27/res/3.htm\nhttps://img.2chan.net/b/res/9.htm\n")
        assertEquals(listOf("https://may.2chan.net/27/res/1.htm", "https://may.2chan.net/27/res/2.htm", "https://may.2chan.net/27/res/3.htm", "https://img.2chan.net/b/res/9.htm"), hidden)
        // Asked about: this board's hidden threads the whole catalog does not list (not 2, listed; not 9, another board).
        val candidates = ftutterHiddenGoneCandidates(hidden, catalogBoard, page("2"), CatalogMode.Catalog, 500, listOf(item("2", "a")))
        assertEquals(listOf("https://may.2chan.net/27/res/1.htm", "https://may.2chan.net/27/res/3.htm"), candidates)
        // 1 is gone; 3 answered nothing sure (a failure, a busy server) and stays.
        val confirmed = gone(candidates, mapOf(
            "https://may.2chan.net/27/res/1.htm" to com.valoser.futacha.shared.model.ThreadPresence.GONE,
            "https://may.2chan.net/27/res/3.htm" to com.valoser.futacha.shared.model.ThreadPresence.UNKNOWN
        ))
        assertEquals(listOf("https://may.2chan.net/27/res/2.htm", "https://may.2chan.net/27/res/3.htm", "https://img.2chan.net/b/res/9.htm"),
            ftutterPruneHiddenThreads(hidden, confirmed))
    }

    /** 監査M4：カタログの取得中に「非表示」にしたスレは、取得後の整理（落ちたスレを除く）で消えない。 */
    @Test
    fun aThreadHiddenDuringTheFetchSurvivesTheLaterPrune() {
        val atStart = listOf("https://may.2chan.net/27/res/1.htm") // 取得を始めた時の一覧（1は落ちる）
        val confirmed = gone(ftutterHiddenGoneCandidates(atStart, catalogBoard, page("2"), CatalogMode.Catalog, 500, emptyList()),
            mapOf("https://may.2chan.net/27/res/1.htm" to com.valoser.futacha.shared.model.ThreadPresence.GONE))
        // 取得中に2を非表示にした保存値から、落ちたと答えのあった1だけを除く。
        val stored = encodeFtutterList(atStart + "https://may.2chan.net/27/res/2.htm")
        assertEquals(listOf("https://may.2chan.net/27/res/2.htm"), parseFtutterHiddenThreads(ftutterPrunedHiddenValue(stored, confirmed)?.value))
        // 落ちたスレが無ければ書かない。
        assertNull(ftutterPrunedHiddenValue(encodeFtutterList(listOf("https://may.2chan.net/27/res/2.htm")), confirmed))
    }

    /**
     * A catalog that could not have listed every thread asks about none, so nothing is dropped: one read in part (a cut, a
     * skipped cell), one as long as the count asked for (the rest may be alive past it: 500 lowered to 50 dropped every
     * hidden thread past the 50th), and a sort not known to list the whole board. The whole catalog of a smaller board does.
     */
    @Test
    fun aCatalogThatCannotListEveryThreadAsksAboutNone() {
        val hidden = listOf("https://may.2chan.net/27/res/1.htm", "https://may.2chan.net/27/res/2.htm")
        val fifty = (100..149).map { it.toString() }.toTypedArray()
        val none = listOf(
            "cut short" to ftutterHiddenGoneCandidates(hidden, catalogBoard, page("2", truncated = true), CatalogMode.Catalog, 500, emptyList()),
            "a skipped cell" to ftutterHiddenGoneCandidates(hidden, catalogBoard, page("2", skipped = 1), CatalogMode.Catalog, 500, emptyList()),
            "as many as asked for" to ftutterHiddenGoneCandidates(hidden, catalogBoard, page(*fifty), CatalogMode.Catalog, 50, emptyList()),
            "an empty table" to ftutterHiddenGoneCandidates(hidden, catalogBoard, page(truncated = true), CatalogMode.Catalog, 500, emptyList()),
            "momentum" to ftutterHiddenGoneCandidates(hidden, catalogBoard, page("2"), CatalogMode.Momentum, 500, emptyList()),
            "そうだね" to ftutterHiddenGoneCandidates(hidden, catalogBoard, page("2"), CatalogMode.So, 500, emptyList()),
        )
        none.forEach { (case, candidates) -> assertEquals(emptyList(), candidates, case) }
        for (mode in listOf(CatalogMode.Catalog, CatalogMode.New, CatalogMode.Old, CatalogMode.Many, CatalogMode.Few)) {
            assertEquals(listOf("https://may.2chan.net/27/res/1.htm"),
                ftutterHiddenGoneCandidates(hidden, catalogBoard, page(*fifty.drop(1).toTypedArray(), "2"), mode, 500, emptyList()), mode.name)
        }
    }

    @Test
    fun theVisibleCatalogSearchesHidesAndCuts() {
        val items = listOf(item("1", "ねこ写真"), item("2", "ネコ写真"), item("3", "犬"), item("4", "ABC"))
        assertEquals(listOf("1", "2"), ftutterVisibleCatalog(items, "ねこ", emptySet(), 500).map { it.id })
        assertEquals(listOf("4"), ftutterVisibleCatalog(items, "abc", emptySet(), 500).map { it.id })
        assertEquals(listOf("2", "3", "4"), ftutterVisibleCatalog(items, "", setOf("https://may.2chan.net/27/res/1.htm"), 500).map { it.id })
        assertEquals(listOf("1", "2"), ftutterVisibleCatalog(items, "", emptySet(), 2).map { it.id })
    }

    @Test
    fun numbersFollowTheOriginalRules() {
        val catalog = item("7", "t", replies = 10)
        assertEquals(FtutterCatalogNumbers(10, null), ftutterCatalogNumbers(catalog, null, 3))
        val history = ThreadHistoryEntry(threadId = "7", boardId = "b", title = "t", titleImageUrl = "", boardName = "", boardUrl = "", lastVisitedEpochMillis = 0, replyCount = 15)
        // The history counts the OP: 15 posts = 14 replies, more than the catalog's 10.
        assertEquals(FtutterCatalogNumbers(14, 9), ftutterCatalogNumbers(catalog, history, 5))
        assertEquals(FtutterCatalogNumbers(14, null), ftutterCatalogNumbers(catalog, history, 14))
        assertEquals(FtutterCatalogNumbers(14, null), ftutterCatalogNumbers(catalog, history, null))
        val counts = parseFtutterReadCounts(encodeFtutterReadCounts(mapOf("https://may.2chan.net/27/res/7.htm" to 5)) + "\nbroken\n")
        assertEquals(mapOf("https://may.2chan.net/27/res/7.htm" to 5), counts)
    }

    @Test
    fun boardInputIsClassifiedLikeTheOriginal() {
        val existing = listOf(board("may27", "https://may.2chan.net/27/futaba.php"))
        assertIs<FtutterBoardInput.AllBoards>(classifyFtutterBoardInput("https://www.2chan.net/", existing))
        assertIs<FtutterBoardInput.AllBoards>(classifyFtutterBoardInput("http://www.2chan.net/bbsmenu.html", existing))
        assertIs<FtutterBoardInput.Invalid>(classifyFtutterBoardInput("may.2chan.net/b/", existing))
        assertIs<FtutterBoardInput.Invalid>(classifyFtutterBoardInput("https://example.com/b/", existing))
        // Duplicates are found after normalising (the original compared the raw text).
        assertIs<FtutterBoardInput.Invalid>(classifyFtutterBoardInput("https://may.2chan.net/27/futaba.htm", existing))
        val one = classifyFtutterBoardInput("http://img.2chan.net/b/", existing)
        assertIs<FtutterBoardInput.OneBoard>(one)
        assertTrue(one.url.startsWith("https://img.2chan.net/b/"), one.url)
    }

    @Test
    fun theBoardNameComesFromThePageTitle() {
        assertEquals("ねこ", ftutterBoardNameFromPage("""<span id="tit">ねこ＠ふたば</span>""", "https://may.2chan.net/27/"))
        assertEquals("二次元裏（img）", ftutterBoardNameFromPage("""<span id='tit'>二次元裏＠ふたば</span>""", "https://img.2chan.net/b/"))
        assertNull(ftutterBoardNameFromPage("<html></html>", "https://may.2chan.net/27/"))
    }

    /** Every order of up to five boards of the three sections: a press changes the list as shown, or the board is at that end. */
    @Test
    fun everyBoardMoveIsSeenInItsSection() {
        fun shown(boards: List<BoardSummary>) = boards.groupBy(::ftutterListSection).mapValues { (_, rows) -> rows.map { it.id } }
        val kinds = listOf(true to "https://may.2chan.net/b/", false to "https://may.2chan.net/b/", false to "https://nijiurachan.net/b/ai2/")
        assertEquals(3, kinds.map { (pinned, url) -> ftutterListSection(board("x", url, pinned)) }.distinct().size)
        var moves = 0
        fun orders(size: Int): List<List<Pair<Boolean, String>>> =
            if (size == 0) listOf(emptyList()) else orders(size - 1).flatMap { rest -> kinds.map { rest + it } }
        for (boards in (1..5).flatMap(::orders).map { order -> order.mapIndexed { i, (pinned, url) -> board("b$i", url, pinned) } }) {
            for (moved in boards) for (up in listOf(true, false)) {
                val section = ftutterListSection(moved)
                val before = shown(boards).getValue(section)
                val at = before.indexOf(moved.id)
                val to = if (up) at - 1 else at + 1
                val expected = if (to !in before.indices) before else before.toMutableList().apply { add(to, removeAt(at)) }
                val after = shown(ftutterMoveBoard(boards, moved.id, up))
                assertEquals(shown(boards) + (section to expected), after, "$moved up=$up in $boards")
                val end = shown(ftutterMoveBoardToEnd(boards, moved.id, toTop = up))
                val atEnd = (before - moved.id).let { if (up) listOf(moved.id) + it else it + moved.id }
                assertEquals(shown(boards) + (section to atEnd), end, "$moved to the end, up=$up in $boards")
                moves++
            }
        }
        assertTrue(moves > 1_000)
    }

    @Test
    fun boardsMoveWithinTheirGroup() {
        val boards = listOf(board("a", "u", pinned = true), board("b", "u"), board("c", "u", pinned = true), board("d", "u"))
        // "c" is a favourite: one step up skips the non-favourite "b".
        assertEquals(listOf("c", "a", "b", "d"), ftutterMoveBoard(boards, "c", up = true).map { it.id })
        // "b" is not: one step down skips the favourite "c" and lands after "d".
        assertEquals(listOf("a", "c", "d", "b"), ftutterMoveBoard(boards, "b", up = false).map { it.id })
        assertEquals(boards, ftutterMoveBoard(boards, "a", up = true))
        assertEquals(listOf("a", "c", "d", "b"), ftutterMoveBoardToEnd(boards, "b", toTop = false).map { it.id })
        assertEquals(listOf("c", "a", "b", "d"), ftutterMoveBoardToEnd(boards, "c", toTop = true).map { it.id })
    }

    @Test
    fun theToolbarIsRestoredRepairedAndSized() {
        assertEquals(FTUTTER_CATALOG_TOOLBAR_DEFAULT, parseFtutterCatalogToolbar(emptyMap()))
        // Names and switches of different lengths: the original falls back to the defaults.
        assertEquals(
            FTUTTER_CATALOG_TOOLBAR_DEFAULT,
            parseFtutterCatalogToolbar(mapOf(FtutterKeys.CATALOG_TOOLBAR_ORDER to "search", FtutterKeys.CATALOG_TOOLBAR_ENABLED to "true\nfalse"))
        )
        val parsed = parseFtutterCatalogToolbar(
            mapOf(
                FtutterKeys.CATALOG_TOOLBAR_ORDER to "search\nunknown\nsearch\ndrawer",
                FtutterKeys.CATALOG_TOOLBAR_ENABLED to "true\ntrue\nfalse\nfalse"
            )
        )
        assertEquals(FtutterCatalogTool.SEARCH, parsed[0].tool)
        assertEquals(FtutterToolbarEntry(FtutterCatalogTool.DRAWER, false), parsed[1])
        assertEquals(FtutterCatalogTool.entries.size, parsed.size)
        assertEquals(FtutterCatalogTool.entries.size, parsed.map { it.tool }.toSet().size)
        val (names, switches) = encodeFtutterToolbar(parsed) { it.stored }
        assertEquals(parsed, parseFtutterToolbar(decodeFtutterList(names), decodeFtutterList(switches), FTUTTER_CATALOG_TOOLBAR_DEFAULT) { it.stored })
        // Preserve the original size when it fits; keep 40dp and scroll when it does not.
        assertEquals(45f, ftutterToolbarButtonWidth(411f, FtutterToolbarMetrics(), 6, hasSpace = true, hasOrder = true))
        assertEquals(30f, // M20: shrinks below 40dp in a narrow pane
            ftutterToolbarButtonWidth(274f, FtutterToolbarMetrics(), 6, hasSpace = true, hasOrder = true))
    }

    /** 監査M10：カタログごとに1回作る表で絞っても、以前（毎回、重複を除き題名とURLを正規化）と同じ結果になる。 */
    @Test
    fun theSearchIndexGivesTheSameCatalogAsBefore() {
        val titles = listOf("ねこ写真", "ネコ写真", "ｎｅｋｏ", "犬", "ABC", "abc def", "", null)
        val items = (0 until 300).map { i -> item("${i % 280}", titles[i % titles.size]) }
        val hidden = setOf("https://may.2chan.net/27/res/3.htm", "https://may.2chan.net/27/res/17.htm")
        val index = FtutterCatalogSearchIndex.of(items)
        for (query in listOf("", " ", "ねこ", "NEKO", "abc", "写真", "zzz")) {
            for (max in listOf(5, 500)) {
                val distinct = items.distinctBy { it.threadUrl }
                val searched = if (query.isBlank()) distinct else com.valoser.futacha.shared.ui.futaber.filterFutaberCatalogByKeys(
                    distinct, com.valoser.futacha.shared.ui.futaber.futaberCatalogTitleKeys(distinct), query
                )
                val before = searched.filter { ftutterCanonicalThreadUrl(it.threadUrl) !in hidden }.take(max)
                assertEquals(before, ftutterVisibleCatalog(index, query, hidden, max), "query=$query max=$max")
            }
        }
    }
}
