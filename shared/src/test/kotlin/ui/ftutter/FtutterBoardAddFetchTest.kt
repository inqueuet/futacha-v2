package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.futaber.futaberDefaultBoardName
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** H10: like the original, a board whose page cannot be read is not added. */
class FtutterBoardAddFetchTest {
    private fun clientAnswering(status: Int, body: String = "") =
        FakeHttp(HttpStack.OkHttp) { _ -> respond(body, status) }

    @Test
    fun aBoardThatAnswers404GivesNoName() = runBlocking {
        val client = clientAnswering(404, "<html>404</html>")
        try {
            assertNull(fetchFtutterBoardName(client.http, "https://may.2chan.net/zz/futaba.php"))
        } finally {
            client.close()
        }
    }

    @Test
    fun aFailedConnectionGivesNoName() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { _ -> throw IllegalStateException("offline") }
        try {
            assertNull(fetchFtutterBoardName(client.http, "https://may.2chan.net/27/futaba.php"))
        } finally {
            client.close()
        }
    }

    @Test
    fun aReadablePageGivesItsTitle() = runBlocking {
        val client = clientAnswering(200, """<span id="tit">ねこ＠ふたば</span>""")
        try {
            assertEquals("ねこ", fetchFtutterBoardName(client.http, "https://may.2chan.net/27/futaba.php"))
        } finally {
            client.close()
        }
    }

    @Test
    fun anOversizedPageIsRefused() = runBlocking {
        val big = """<span id="tit">ねこ＠ふたば</span>""" + "x".repeat(3 * 1024 * 1024)
        val client = clientAnswering(200, big)
        try {
            assertNull(fetchFtutterBoardName(client.http, "https://may.2chan.net/27/futaba.php"))
        } finally {
            client.close()
        }
    }

    @Test
    fun withoutAClientTheNameComesFromTheUrl() = runBlocking {
        assertEquals(
            futaberDefaultBoardName("https://may.2chan.net/27/futaba.php"),
            fetchFtutterBoardName(null, "https://may.2chan.net/27/futaba.php")
        )
    }
}
