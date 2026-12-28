package com.valoser.futacha.shared.repo.futaboard

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.boardSiteOf
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.futaboardBoardNameOf
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf
import com.valoser.futacha.shared.site.upgradeOfficialFutabaHttpUrl
import com.valoser.futacha.shared.ui.InAppThreadLinks
import com.valoser.futacha.shared.ui.aimoge.AimogeAgeRating
import com.valoser.futacha.shared.ui.aimoge.AimogeBoardUrlInput
import com.valoser.futacha.shared.ui.aimoge.classifyAimogeBoardUrlInput
import com.valoser.futacha.shared.ui.aimoge.lookupAimogeBoard
import com.valoser.futacha.shared.ui.ftutter.FtutterBoardInput
import com.valoser.futacha.shared.ui.ftutter.classifyFtutterBoardInput
import com.valoser.futacha.shared.ui.ftutter.fetchFtutterBoardName
import com.valoser.futacha.shared.ui.ftutter.ftutterBoardSection
import com.valoser.futacha.shared.ui.ftutter.ftutterIsThreadUrl
import com.valoser.futacha.shared.ui.ftutter.ftutterNetworkUrl
import com.valoser.futacha.shared.ui.futaber.futaberAddBoardAlertReason
import com.valoser.futacha.shared.ui.isAiThreadUrlAllowed
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiAimogeBoardInput
import com.valoser.futacha.shared.ui.toshiaki.toshiakiAimogeBoardInput
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ふたボード's addresses in every reader and every way to add a board; an address that only looks like one is never taken for it. */
class FutaboardAddressTest {
    @get:org.junit.Rule val never = com.valoser.futacha.shared.testing.NeverCalled()
    private val thread = "${FUTABOARD_MAY}res/11435.htm"
    private val lookAlikes = listOf(
        "https://evil-board.futakuro.com/may/", "https://board.futakuro.com.evil.example/may/", "https://x.board.futakuro.com/may/",
        "https://futakuro.com/may/", "https://board.futakuro.com@evil.example/may/", "https://board.futakuro.com:8443/may/",
    )

    @Test fun itsAddressesAreReadAndOnlyIts() {
        for (url in listOf(FUTABOARD_MAY, thread, "http://BOARD.futakuro.com/may/futaba.htm")) {
            assertTrue(isFutaboardUrl(url), url)
            assertEquals(BoardSite.FUTABOARD, boardSiteOf(url), url)
        }
        assertEquals(FUTABOARD_MAY, siteCanonicalBoardUrlOf("http://board.futakuro.com/may/futaba.htm"))
        val read = assertNotNull(canonicalizeSiteThreadUrl("http://board.futakuro.com/may/res/11435.htm#q"))
        assertEquals(Triple(BoardSite.FUTABOARD, thread, "11435"), Triple(read.site, read.canonicalUrl, read.threadId))
        assertEquals("https://board.futakuro.com/may/src/1.png", upgradeOfficialFutabaHttpUrl("http://board.futakuro.com/may/src/1.png"))
        for (url in lookAlikes) {
            assertFalse(isFutaboardUrl(url), url)
            assertNull(canonicalizeThreadUrl(url + "res/1.htm"), url)
        }
        assertEquals(listOf("may＠ふたボード", "img＠ふたボード", "new＠ふたボード", null, null),
            listOf(FUTABOARD_MAY, FUTABOARD_IMG, "https://board.futakuro.com/new/", "https://board.futakuro.com/", "https://may.2chan.net/b/").map(::futaboardBoardNameOf))
    }

    @Test fun itsLinksOpenInTheApp() {
        assertEquals(thread, InAppThreadLinks.normalized(thread))
        assertEquals(thread, InAppThreadLinks.normalized("${FUTABOARD_MAY}futaba.php?res=11435"))
        assertEquals(thread, InAppThreadLinks.firstIn("見て「$thread」"))
        assertTrue(ftutterIsThreadUrl(thread))
        assertTrue(isAiThreadUrlAllowed(thread, emptyList()))
        assertEquals(thread, ftutterNetworkUrl("http://board.futakuro.com/may/res/11435.htm"))
        for (url in lookAlikes) {
            assertFalse(ftutterIsThreadUrl(url + "res/1.htm"), url)
            assertNull(InAppThreadLinks.normalized(url + "res/1.htm"), url)
            assertFalse(isAiThreadUrlAllowed(url + "res/1.htm", emptyList()), url)
        }
    }

    /** The top page opens the list of boards, a board or a thread of it adds the board under its own name; in every mode. */
    @Test fun everyModeAddsItsBoards() {
        for (top in listOf("https://board.futakuro.com/", "https://board.futakuro.com", "http://board.futakuro.com/?x=1")) {
            assertEquals<Any?>(AimogeBoardUrlInput.SelectBoards(BoardSite.FUTABOARD), classifyAimogeBoardUrlInput(top), top)
            assertEquals<Any?>(ToshiakiAimogeBoardInput.SelectBoards(BoardSite.FUTABOARD), toshiakiAimogeBoardInput(top, emptyList()), top)
            assertEquals<Any?>(FtutterBoardInput.SiteBoards(BoardSite.FUTABOARD), classifyFtutterBoardInput(top, emptyList()), top)
            assertNull(futaberAddBoardAlertReason(top, emptyList()), top)
        }
        val registered = listOf(BoardSummary("m", "m", "", "${FUTABOARD_MAY}futaba.php", ""))
        for (input in listOf(FUTABOARD_MAY, thread, "${FUTABOARD_MAY}futaba.htm")) {
            assertEquals<Any?>(AimogeBoardUrlInput.Board(FUTABOARD_MAY, "may"), classifyAimogeBoardUrlInput(input), input)
            assertEquals<Any?>(ToshiakiAimogeBoardInput.Add(FUTABOARD_MAY), toshiakiAimogeBoardInput(input, emptyList()), input)
            assertEquals<Any?>(FtutterBoardInput.OneBoard(FUTABOARD_MAY), classifyFtutterBoardInput(input, emptyList()), input)
            assertNull(futaberAddBoardAlertReason(input, emptyList()), input)
            assertTrue(classifyFtutterBoardInput(input, registered) is FtutterBoardInput.Invalid, input)
            assertNotNull(futaberAddBoardAlertReason(input, registered), input)
        }
        for (url in lookAlikes) assertEquals<Any?>(AimogeBoardUrlInput.NotAimoge, classifyAimogeBoardUrlInput(url), url)
        runBlocking {
            val named = lookupAimogeBoard(FUTABOARD_IMG, loadBoards = { never("the boards are read for the name") })
            assertEquals("img＠ふたボード" to AimogeAgeRating.AllAges, named.name to named.rating)
            assertEquals("img＠ふたボード", fetchFtutterBoardName(null, FUTABOARD_IMG))
        }
        assertEquals("board.futakuro.com", ftutterBoardSection(registered.single()))
    }
}
