package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.compat.AimogeAvailability
import com.valoser.futacha.shared.compat.compatTabKey
import com.valoser.futacha.shared.model.BoardSummary
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * NAV-02（owner decision 2026-12-06）：ふたったー風であいもげのスレのリンクが、ディープリンクでは
 * 「スレッドURLを解釈できませんでした」、アプリ内ではカタログ、ブラウザでは404の `futaba.php?mode=cat` になった。
 * ふたばの答えは変えない。
 */
class FtutterAimogeThreadLinkTest {
    @BeforeTest fun on() { AimogeAvailability.sitesEnabled = true }
    @AfterTest fun off() { AimogeAvailability.sitesEnabled = false }

    private val uuid = "01a1cd5d-1f35-7211-95fd-169bc7e91c39"
    private val aimogeThread = "https://nijiurachan.net/b/aimg/thread/$uuid"
    private val boards = listOf(
        BoardSummary(id = "img", name = "img", category = "", url = "https://img.2chan.net/b/futaba.php", description = ""),
        BoardSummary(id = "aimoge-aimg", name = "aimg", category = "", url = "https://nijiurachan.net/b/aimg/", description = ""),
    )

    @Test fun anAimogeDeepLinkOpensItsThread() {
        val link = assertIs<FtutterThreadLink.Open>(ftutterResolveThreadLink(aimogeThread, boards))
        assertEquals("aimoge-aimg", link.board.id)
        assertEquals(uuid, link.threadId)
        // A `#post-` fragment and an upper-case UUID still name the same thread.
        val withPost = ftutterResolveThreadLink("https://nijiurachan.net/b/aimg/thread/${uuid.uppercase()}#post-$uuid", boards)
        assertEquals(FtutterThreadLink.Open(boards[1], uuid), withPost)
    }

    @Test fun anAimogeDeepLinkToAnUnregisteredBoardSaysSo() {
        assertEquals(FtutterThreadLink.UnknownBoard, ftutterResolveThreadLink("https://nijiurachan.net/b/other/thread/$uuid", boards))
    }

    @Test fun futabaDeepLinksKeepTheirAnswers() {
        assertEquals(FtutterThreadLink.Open(boards[0], "123"), ftutterResolveThreadLink("https://img.2chan.net/b/res/123.htm", boards))
        assertEquals(FtutterThreadLink.Open(boards[0], "123"), ftutterResolveThreadLink("http://img.2chan.net/b/res/123.htm", boards))
        assertEquals(FtutterThreadLink.UnknownBoard, ftutterResolveThreadLink("https://may.2chan.net/b/res/123.htm", boards))
        assertEquals(FtutterThreadLink.Unparsed, ftutterResolveThreadLink("https://example.com/b/res/123.htm", boards))
        assertEquals(FtutterThreadLink.Unparsed, ftutterResolveThreadLink("https://img.2chan.net/b/futaba.php", boards))
    }

    @Test fun anAimogeDeepLinkWhileAimogeIsOffStaysUnparsed() {
        AimogeAvailability.sitesEnabled = false
        assertEquals(FtutterThreadLink.Unparsed, ftutterResolveThreadLink(aimogeThread, boards))
    }

    @Test fun anInAppAimogeThreadLinkOpensTheThreadNotTheCatalog() {
        assertFalse(ftutterUrlOpensCatalog(aimogeThread))
        assertTrue(ftutterUrlOpensCatalog("https://nijiurachan.net/b/aimg/"))
        // Futaba: unchanged (`/res/` decides).
        assertFalse(ftutterUrlOpensCatalog("https://img.2chan.net/b/res/123.htm"))
        assertTrue(ftutterUrlOpensCatalog("https://img.2chan.net/b/futaba.php"))
        assertTrue(ftutterUrlOpensCatalog("https://img.2chan.net/b/futaba.php?mode=cat"))
    }

    @Test fun theAimogeCatalogBrowserUrlIsTheBoardPage() {
        assertEquals("https://nijiurachan.net/b/aimg/", ftutterCatalogWebUrl("https://nijiurachan.net/b/aimg/"))
        assertEquals("https://nijiurachan.net/b/aimg/", ftutterCatalogWebUrl("https://nijiurachan.net/b/aimg/futaba.php"))
        // Futaba: unchanged.
        assertEquals("https://img.2chan.net/b/futaba.php?mode=cat", ftutterCatalogWebUrl("https://img.2chan.net/b/futaba.php"))
        assertEquals("https://img.2chan.net/b/futaba.php?mode=cat", ftutterCatalogWebUrl("https://img.2chan.net/b/"))
    }

    @Test fun theOpenAimogeTabIsHeldFromTheSharedTrim() {
        assertEquals(compatTabKey(aimogeThread), ftutterHeldTabKey(aimogeThread))
        assertEquals(compatTabKey("https://img.2chan.net/b/res/123.htm"), ftutterHeldTabKey("https://img.2chan.net/b/res/123.htm"))
        assertNull(ftutterHeldTabKey(""))
    }
}
