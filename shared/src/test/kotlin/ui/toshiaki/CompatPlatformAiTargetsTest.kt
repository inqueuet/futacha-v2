package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.site.compatBoardKey
import kotlin.test.*

class CompatPlatformAiTargetsTest {
    private val img = ClassicBoard("img", "二次元裏", "https://img.2chan.net/b/", "https://img.2chan.net/b/futaba.htm", 0)
    private val may = ClassicBoard("may", "may二次元", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 1)
    private val boards = listOf(img, may)

    private fun command(vararg parameters: Pair<String, String>) =
        FutachaAiCommand(FutachaAiAction.OpenBoard, parameters.toMap())

    private fun tab(boardKey: String) = ClassicTab(
        key = "tab-$boardKey", canonicalUrl = "", originalUrl = "", boardKey = boardKey, boardName = "",
        threadNo = "1", title = "", insertedAtEpochMillis = 0L, contentUpdatedAtEpochMillis = 0L
    )

    /**
     * The board on screen: a catalog shown is that board also while a thread tab of another board stays active behind
     * it (the tab came first, and a command on "this board" went to the tab's board); a thread screen is its tab's.
     */
    @Test fun boardWithoutSelectorIsTheOneOnScreen() {
        val withTab = ClassicWorkspaceState(host = ClassicHost.Catalog("img"), activeTabKey = "tab-may", tabs = listOf(tab("may")))
        assertEquals(img, resolvePlatformAiBoard(command(), withTab, boards))
        val form = ClassicWorkspaceState(host = ClassicHost.PostBuild("img"), activeTabKey = "tab-may", tabs = listOf(tab("may")))
        assertEquals(img, resolvePlatformAiBoard(command(), form, boards))
        val thread = ClassicWorkspaceState(host = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG), activeTabKey = "tab-may", tabs = listOf(tab("may")))
        assertEquals(may, resolvePlatformAiBoard(command(), thread, boards))
        assertEquals(img, resolvePlatformAiBoard(command(), ClassicWorkspaceState(host = ClassicHost.Catalog("img")), boards))
        assertNull(resolvePlatformAiBoard(command(), ClassicWorkspaceState(), boards))
    }

    @Test fun boardSelectorMatchesExactFieldsBeforePartialNames() {
        val state = ClassicWorkspaceState()
        assertEquals(may, resolvePlatformAiBoard(command("board" to "MAY"), state, boards))
        assertEquals(img, resolvePlatformAiBoard(command("name" to "二次元裏"), state, boards))
        assertEquals(img, resolvePlatformAiBoard(command("url" to "https://img.2chan.net/b/futaba.htm"), state, boards))
        assertEquals(may, resolvePlatformAiBoard(command("url" to "https://may.2chan.net/b/futaba.php"), state, boards))
        assertEquals(img, resolvePlatformAiBoard(command("q" to "裏"), state, boards))
        assertNull(resolvePlatformAiBoard(command("board" to "none"), state, boards))
    }

    /**
     * Any action that is not about a board takes the board on screen whatever its name, query or link holds, and a board
     * key names its board exactly. Before, "query=裏" on a catalog search picked 二次元裏 (img) with may on screen.
     */
    @Test fun otherActionsNeverTakeANameAQueryOrALinkForTheirBoard() {
        val shown = ClassicWorkspaceState(activeTabKey = "tab-may", tabs = listOf(tab("may")))
        for (action in FutachaAiAction.entries.filterNot { it in com.valoser.futacha.shared.ai.FUTACHA_AI_BOARD_ACTIONS }) {
            for (alias in listOf("name", "query", "q", "url", "link")) for (value in listOf("二次元裏", "裏", "https://img.2chan.net/b/futaba.htm")) {
                assertEquals(may, resolvePlatformAiBoard(FutachaAiCommand(action, mapOf(alias to value)), shown, boards), "$action $alias=$value")
            }
            assertEquals(img, resolvePlatformAiBoard(FutachaAiCommand(action, mapOf("board" to "二次元裏")), shown, boards), "$action board")
            assertNull(resolvePlatformAiBoard(FutachaAiCommand(action, mapOf("board" to "裏")), shown, boards), "$action board part")
        }
    }

    @Test fun threadResolvesUrlOrBoardAndNumberAndCreatesUnknownBoards() {
        val state = ClassicWorkspaceState()
        val (byNumber, board) = assertNotNull(resolvePlatformAiThread(command("board" to "may", "threadId" to "123"), state, boards))
        assertEquals("https://may.2chan.net/b/res/123.htm", byNumber.canonicalUrl)
        assertEquals(may, board)
        assertNull(resolvePlatformAiThread(command("board" to "may", "threadId" to "12a"), state, boards))
        assertNull(resolvePlatformAiThread(command("board" to "none", "threadId" to "123"), state, boards))

        val (byUrl, unknown) = assertNotNull(resolvePlatformAiThread(command("threadUrl" to "https://dec.2chan.net/up2/res/9.htm"), state, boards))
        assertEquals("https://dec.2chan.net/up2/res/9.htm", byUrl.canonicalUrl)
        assertEquals(ClassicBoard(compatBoardKey("https://dec.2chan.net/up2/"), "up2", "https://dec.2chan.net/up2/", "https://dec.2chan.net/up2/", 2), unknown)
        assertNull(resolvePlatformAiThread(command("threadUrl" to "https://example.com/b/res/9.htm"), state, boards))
    }

    @Test fun catalogSortAcceptsNamesLabelsAndAliases() {
        assertEquals(ClassicCatalogSort.MANY, resolvePlatformAiCatalogSort(command("mode" to "MANY")))
        assertEquals(ClassicCatalogSort.NEW, resolvePlatformAiCatalogSort(command("sort" to "新しい順")))
        assertEquals(ClassicCatalogSort.LIVELY, resolvePlatformAiCatalogSort(command("order" to "momentum")))
        assertEquals(ClassicCatalogSort.CATALOG, resolvePlatformAiCatalogSort(command("mode" to " cat ")))
        assertNull(resolvePlatformAiCatalogSort(command("mode" to "random")))
        assertNull(resolvePlatformAiCatalogSort(command()))
    }
}

class CompatPlatformAiThreadRouteTest {
    private val may = ClassicBoard("may", "may二次元", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)
    private val activeUrl = "https://may.2chan.net/b/res/123.htm"
    private val active = ClassicTab(
        key = com.valoser.futacha.shared.site.compatTabKey(activeUrl), canonicalUrl = activeUrl, originalUrl = activeUrl,
        boardKey = "may", boardName = "may二次元", threadNo = "123", title = "", insertedAtEpochMillis = 0L,
        contentUpdatedAtEpochMillis = 0L
    )
    private val workspace = ClassicWorkspaceState(
        host = ClassicHost.ThreadWorkspace(com.valoser.futacha.shared.classic.ClassicThreadOrigin.MAIN),
        activeTabKey = active.key,
        tabs = listOf(active)
    )

    private fun command(vararg parameters: Pair<String, String>) =
        FutachaAiCommand(FutachaAiAction.ScrollThreadToTop, parameters.toMap())

    /**
     * A confirmed command carries what it acts on: another active tab, or another board, is another target (the run after
     * OK then refuses), and the same screen is the same target.
     */
    @Test fun aConfirmedCommandsTargetFollowsTheScreenItActsOn() {
        val otherUrl = "https://may.2chan.net/b/res/456.htm"
        val other = active.copy(key = com.valoser.futacha.shared.site.compatTabKey(otherUrl), canonicalUrl = otherUrl, originalUrl = otherUrl, threadNo = "456")
        val moved = workspace.copy(activeTabKey = other.key, tabs = listOf(active, other))
        for (action in listOf(FutachaAiAction.DraftReply, FutachaAiAction.SaveCurrentThread)) {
            val draft = FutachaAiCommand(action, mapOf("comment" to "本文"))
            assertEquals(toshiakiPlatformAiConfirmTarget(draft, workspace, listOf(may)), toshiakiPlatformAiConfirmTarget(draft, workspace, listOf(may)))
            assertNotEquals(toshiakiPlatformAiConfirmTarget(draft, workspace, listOf(may)), toshiakiPlatformAiConfirmTarget(draft, moved, listOf(may)), "$action")
        }
        val img = ClassicBoard("img", "二次元裏", "https://img.2chan.net/b/", "https://img.2chan.net/b/futaba.htm", 1)
        val imgTab = active.copy(key = "img-tab", boardKey = "img")
        val build = FutachaAiCommand(FutachaAiAction.DraftThread, mapOf("comment" to "本文"))
        assertNotEquals(
            toshiakiPlatformAiConfirmTarget(build, workspace, listOf(may, img)),
            toshiakiPlatformAiConfirmTarget(build, workspace.copy(activeTabKey = imgTab.key, tabs = listOf(active, imgTab)), listOf(may, img))
        )
    }

    @Test fun commandWithoutThreadTargetsTheActiveTab() {
        assertEquals(ToshiakiPlatformAiThreadRoute.Active(active), resolvePlatformAiThreadRoute(command(), workspace, listOf(may)))
        assertNull(resolvePlatformAiThreadRoute(command(), ClassicWorkspaceState(), listOf(may)))
    }

    @Test fun namedActiveThreadIsDeliveredInPlaceAndOthersAreOpened() {
        assertEquals(
            ToshiakiPlatformAiThreadRoute.Active(active),
            resolvePlatformAiThreadRoute(command("threadId" to "123"), workspace, listOf(may))
        )
        assertEquals(
            ToshiakiPlatformAiThreadRoute.Active(active),
            resolvePlatformAiThreadRoute(command("url" to activeUrl), workspace, listOf(may))
        )
        val other = assertIs<ToshiakiPlatformAiThreadRoute.Open>(
            resolvePlatformAiThreadRoute(command("threadId" to "456"), workspace, listOf(may))
        )
        assertEquals("https://may.2chan.net/b/res/456.htm", other.thread.canonicalUrl)
        assertEquals(may, other.board)
    }

    @Test fun unresolvableNamedThreadDoesNotFallBackToTheActiveTab() {
        assertNull(resolvePlatformAiThreadRoute(command("threadId" to "12a"), workspace, listOf(may)))
        assertTrue(platformAiCommandNamesThread(command("threadId" to "12a")))
        assertFalse(platformAiCommandNamesThread(command("query" to "x")))
    }

    @Test fun deliveryGuardRunsEachDeliveryOnce() {
        val guard = ToshiakiPlatformAiDeliveryGuard()
        val next = FutachaAiCommand(FutachaAiAction.NextSearchResult)
        assertTrue(guard.claim(next))
        assertFalse(guard.claim(next), "an effect restart must not advance the search twice")
        // An equal but separate delivery (a second tap) still runs.
        assertTrue(guard.claim(FutachaAiCommand(FutachaAiAction.NextSearchResult)))
    }

    // C4-6: draft_reply leaves its values in the target thread's stored draft.
    @Test fun replyDraftMergesCommandValuesIntoTheStoredDraft() {
        val stored = com.valoser.futacha.shared.classic.ClassicReplyDraft(
            tabKey = "t", name = "old", comment = "old body", attachmentUri = "file:a", deleteKey = "k", updatedAtEpochMillis = 1L
        )
        val draft = FutachaAiCommand(
            FutachaAiAction.DraftReply,
            mapOf("comment" to "こんにちは", "email" to "sage", "threadId" to "123")
        )
        val merged = assertNotNull(toshiakiPlatformAiReplyDraft(draft, "t", stored, 9L))
        assertEquals("こんにちは", merged.comment)
        assertEquals("sage", merged.email)
        assertEquals("old", merged.name)
        assertEquals("file:a", merged.attachmentUri)
        assertEquals("k", merged.deleteKey)
        assertEquals(9L, merged.updatedAtEpochMillis)
        val fresh = assertNotNull(toshiakiPlatformAiReplyDraft(draft, "t", null, 9L))
        assertEquals("t", fresh.tabKey)
        assertEquals("こんにちは", fresh.comment)
        // Without draft values the stored draft is left alone.
        assertNull(toshiakiPlatformAiReplyDraft(FutachaAiCommand(FutachaAiAction.DraftReply, mapOf("threadId" to "1")), "t", stored, 9L))
    }

    // C4-6: a draft_reply naming another thread opens that thread (not the active tab).
    @Test fun draftReplyNamingAnotherThreadRoutesToThatThread() {
        val route = resolvePlatformAiThreadRoute(
            FutachaAiCommand(FutachaAiAction.DraftReply, mapOf("url" to "https://may.2chan.net/b/res/77.htm")),
            workspace,
            listOf(may)
        )
        val open = assertIs<ToshiakiPlatformAiThreadRoute.Open>(route)
        assertEquals("77", open.thread.threadNo)
        assertEquals(may, open.board)
    }

    /** An あいもげ thread opens by its link and by its id; a link no thread can be read from, or against the id, opens none. */
    @Test fun anAimogeThreadOpensByItsLinkOrItsId() {
        val before = com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true
        try {
            val uuid = "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"
            val aimoge = ClassicBoard("aimoge", "あいもげ", "https://nijiurachan.net/b/aimoge/", "https://nijiurachan.net/b/aimoge/", 2)
            val link = "https://nijiurachan.net/b/aimoge/thread/$uuid"
            val onScreen = ClassicTab(key = "tab-may", canonicalUrl = "", originalUrl = "", boardKey = "may", boardName = "",
                threadNo = "1", title = "", insertedAtEpochMillis = 0L, contentUpdatedAtEpochMillis = 0L)
            val shown = ClassicWorkspaceState(activeTabKey = "tab-may", tabs = listOf(onScreen))
            fun opened(vararg p: Pair<String, String>) = resolvePlatformAiThread(
                FutachaAiCommand(FutachaAiAction.OpenThreadFromUrl, p.toMap()), shown, listOf(may, aimoge)
            )?.let { (thread, board) -> board.key to thread.canonicalUrl }
            assertNull(toshiakiPlatformAiThreadUrlRejection(FutachaAiCommand(FutachaAiAction.OpenThreadFromUrl, mapOf("url" to link))))
            assertEquals("aimoge" to link, opened("url" to link))
            assertEquals("aimoge" to link, opened("boardId" to "aimoge", "threadId" to uuid))
            assertEquals("aimoge" to link, opened("board_url" to "https://nijiurachan.net/b/aimoge", "threadId" to uuid))
            assertNull(opened("boardId" to "may", "threadId" to uuid))
            assertNull(opened("url" to "https://nijiurachan.net/b/aimoge/"))
            assertNull(opened("url" to link, "threadId" to "1"))
        } finally { com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = before }
    }

    /** The own posts kept for all the modes are found on an あいもげ board as on a Futaba one. */
    @Test fun theOwnPostsOfAnAimogeThreadAreShared() {
        val thread = "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"
        val aimoge = com.valoser.futacha.shared.model.BoardSummary("aimoge", "あいもげ", "", "https://nijiurachan.net/b/aimoge/", "")
        assertEquals(setOf("12"), toshiakiSharedSelfPostNos(listOf(aimoge), mapOf("aimoge::$thread" to listOf("12")), "https://nijiurachan.net/b/aimoge", thread))
    }
}
