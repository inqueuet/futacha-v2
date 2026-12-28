package com.valoser.futacha.shared.repo.futaboard

import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.network.NetworkException
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the app makes of ふたボード's JSON: the catalog in each order, a thread, one that is gone, and answers that are neither. */
@RunWith(RobolectricTestRunner::class)
class FutaboardReadTest {
    private fun orders(mode: CatalogMode) = FutaboardUnderTest { respond(FutaboardAnswers.catalog) }.use { site ->
        runBlocking { site.repository.getCatalog(FUTABOARD_MAY, mode) }.map { it.id }.also {
            assertEquals(listOf("https://board.futakuro.com/may/api.php?mode=json"), site.fake.requests.map { r -> r.url })
        }
    }

    @Test fun theCatalogIsReadInEveryOrder() {
        val expected = mapOf(
            CatalogMode.Catalog to listOf("300", "500", "400"), CatalogMode.So to listOf("300", "500", "400"), CatalogMode.WatchWords to listOf("300", "500", "400"),
            CatalogMode.New to listOf("500", "400", "300"), CatalogMode.Old to listOf("300", "400", "500"),
            CatalogMode.Many to listOf("300", "500", "400"), CatalogMode.Few to listOf("400", "500", "300"),
            // Made 1,000 s ago with 40 replies, 44,916 s ago with 971, 40,000 s ago with 5.
            CatalogMode.Momentum to listOf("500", "300", "400"),
        )
        assertEquals(CatalogMode.entries.toSet(), expected.keys)
        for ((mode, order) in expected) assertEquals(order, orders(mode), mode.name)
    }

    @Test fun aRowOfTheCatalogSaysWhatTheSiteSays() = FutaboardUnderTest { respond(FutaboardAnswers.catalog) }.use { site ->
        val (first, second, third) = runBlocking { site.repository.getCatalog(FUTABOARD_MAY, CatalogMode.Catalog) }
        assertEquals("一つ目の&スレ", first.title)
        assertEquals("https://board.futakuro.com/may/res/300.htm", first.threadUrl)
        assertEquals("https://board.futakuro.com/may/thumb/17893550841173037s.jpg", first.thumbnailUrl, "the 250px picture, not the 50px one")
        assertEquals(215 to 250, first.thumbnailWidth to first.thumbnailHeight, "the shown picture's size")
        assertEquals(971, first.replyCount)
        assertNull(first.fullImageUrl)
        assertEquals("題だけ", second.title)
        assertNull(second.thumbnailUrl)
        assertNull(third.thumbnailUrl, "a picture on another host")
    }

    @Test fun aThreadIsReadWithItsPicturesVotesAndRemovals() = FutaboardUnderTest { respond(FutaboardAnswers.thread) }.use { site ->
        val page = runBlocking { site.repository.getThreadByUrl("${FUTABOARD_MAY}res/11435.htm") }
        assertEquals("https://board.futakuro.com/may/api.php?mode=json&res=11435", site.fake.requests.single().url)
        assertEquals("WebView's own", site.fake.requests.single().header("User-Agent"))
        assertEquals("may＠ふたボード", page.boardTitle)
        assertEquals("2028年08月20日02:43頃消えます", page.expiresAtLabel, "as the site's own page writes it")
        val (op, reply, removed) = page.posts
        assertEquals(listOf(0, 1, 3), page.posts.map { it.order })
        assertEquals("https://board.futakuro.com/may/src/178.png", op.imageUrl)
        assertEquals("https://board.futakuro.com/may/thumb/178s.jpg", op.thumbnailUrl)
        assertEquals("ID:4CRKoi/2", op.posterId)
        assertEquals("そうだねx2", op.saidaneLabel)
        assertEquals("id表示", op.mail)
        assertEquals(250 to 187, op.thumbnailWidth to op.thumbnailHeight, "the API says the original's size")
        assertEquals(9530L, op.imageFileSizeBytes)
        assertEquals("+", reply.saidaneLabel)
        assertNull(reply.imageUrl)
        assertTrue("#789922" in reply.messageHtml, reply.messageHtml)
        assertEquals(listOf("11435"), reply.quoteReferences.flatMap { it.targetPostIds })
        assertEquals(listOf(false, false, true), page.posts.map { it.isDeleted })
        assertEquals("11440", removed.id)
    }

    /** Without a whole time that can be read, what the site says of the day is still told; with neither, nothing. */
    @Test fun anExpiryWithoutAReadableWholeTimeFallsBack() {
        fun label(old: String, new: String) = FutaboardUnderTest { respond(FutaboardAnswers.thread.also { check(old in it) }.replace(old, new)) }.use { site ->
            runBlocking { site.repository.getThread(FUTABOARD_MAY, "11435") }.expiresAtLabel
        }
        val whole = "Sat, 19 Aug 2028 17:43:00 GMT"
        assertEquals("20日02:43頃消えます", label(whole, ""))
        assertEquals("20日02:43頃消えます", label(whole, "soon"))
        assertEquals("2027年01月01日00:00頃消えます", label(whole, "Thu, 31 Dec 2026 15:00:00 GMT"))
        assertNull(label("\"die\":\"20日02:43\",\"dielong\":\"$whole\"", "\"die\":\"\",\"dielong\":\"\""))
    }

    @Test fun thePageOfTheCatalogSaysWhenEachThreadWasMade() = FutaboardUnderTest { respond(FutaboardAnswers.catalog) }.use { site ->
        val page = runBlocking { site.repository.getCatalogPage(FUTABOARD_MAY, CatalogMode.New) }
        assertEquals(mapOf("300" to 1_789_355_084_000, "500" to 1_789_399_000_000, "400" to 1_789_360_000_000), page.threadCreatedAtEpochMillis)
        assertEquals(1, site.fake.requests.size)
    }

    @Test fun aGoneThreadIsTold404AndAnythingElseIsNot() {
        fun failure(body: String, status: Int = 200) = FutaboardUnderTest { respond(body, status) }.use { site ->
            assertFailsWith<NetworkException>(body) { runBlocking { site.repository.getThread(FUTABOARD_MAY, "11435") } }
        }
        assertEquals(404, failure(FutaboardAnswers.GONE).statusCode)
        assertEquals(404, failure("""{"res":[],"sd":[],"error":"Thread DAT not found."}""").statusCode)
        // Nothing here says the thread is gone: the app must not mark it fallen.
        for (other in listOf("""{"res":{},"error":"busy"}""", """{"res":{}}""", """{"error":"Thread DAT not found."}""", "<html>maintenance</html>", "", "[]",
            FutaboardAnswers.thread.replace("\"11435\":{", "\"11434\":{"))) {
            assertNull(failure(other).statusCode, other)
        }
        assertEquals(503, failure("", 503).statusCode)
    }

    @Test fun theVotesAreLeftOutWhereTheSiteHidesThem() = FutaboardUnderTest { respond(FutaboardAnswers.thread.replace("\"dispsod\":1", "\"dispsod\":0")) }.use { site ->
        assertEquals(setOf<String?>(null), runBlocking { site.repository.getThread(FUTABOARD_MAY, "11435") }.posts.map { it.saidaneLabel }.toSet())
    }

    @Test fun theProbeAsksThePageItself() {
        for ((status, presence) in mapOf(200 to ThreadPresence.ALIVE, 404 to ThreadPresence.GONE)) FutaboardUnderTest { respond("", status) }.use { site ->
            assertEquals(presence, runBlocking { site.repository.probeThread("${FUTABOARD_MAY}res/11435.htm") })
            assertEquals(listOf("HEAD" to "https://board.futakuro.com/may/res/11435.htm"), site.fake.requests.map { it.method to it.url })
        }
    }

    @Test fun anotherSitesAddressIsNeverAsked() = FutaboardUnderTest { respond(FutaboardAnswers.catalog) }.use { site ->
        for (board in listOf("https://may.2chan.net/b/", "https://board.futakuro.com/", "https://board.futakuro.com.evil.example/may/", "https://nijiurachan.net/b/aimg/")) {
            assertFailsWith<NetworkException>(board) { runBlocking { site.repository.getCatalog(board, CatalogMode.Catalog) } }
        }
        assertFailsWith<NetworkException> { runBlocking { site.repository.getThread(FUTABOARD_MAY, "1&mode=x") } }
        assertTrue(site.fake.requests.isEmpty())
    }
}
