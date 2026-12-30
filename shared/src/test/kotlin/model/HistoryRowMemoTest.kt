package com.valoser.futacha.shared.model

import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.network.RowsOfBoard
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.state.appStateHistoryThreadUrls
import com.valoser.futacha.shared.state.compatHistoryThreadUrls
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryByUrl
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryIndex
import java.lang.management.ManagementFactory
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/** A history row's address is read once, whoever asks and however often the history is published again. */
class HistoryRowMemoTest {
    private val may = BoardSummary("may", "may", "", "https://may.2chan.net/b/futaba.php", "")
    private val img = BoardSummary("img", "img", "", "https://img.2chan.net/b/futaba.php", "")
    private var aimogeWas = false

    @BeforeTest fun keep() { aimogeWas = AimogeAvailability.sitesEnabled }
    @AfterTest fun putBack() { AimogeAvailability.sitesEnabled = aimogeWas }

    private fun row(no: Long, url: String = may.url) = ThreadHistoryEntry(
        threadId = "$no", boardId = "may", title = "title $no", titleImageUrl = "", boardName = "may", boardUrl = url,
        lastVisitedEpochMillis = no, replyCount = 1
    )

    @Test fun aHistoryPublishedAgainIsReadWithoutWorkingItsRowsOutAgain() {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val self = Thread.currentThread().threadId()
        val boards = listOf(may, img)
        val index = RowsOfBoard(may)
        for (form in listOf<(Long) -> String>({ may.url }, { "https://may.2chan.net/b/res/$it.htm" })) {
            val rows = List(ROWS) { i -> (1_400_000_000L + i).let { row(it, form(it)) } }
            val classic = rows.mapNotNull { it.toCompatHistoryEntry() }
            assertEquals(ROWS, classic.size)
            val readers: Map<String, () -> Any?> = mapOf(
                "the threads' addresses" to { rows.forEach { it.historyThreadUrl() } },
                "which threads the history holds" to { appStateHistoryThreadUrls(rows) },
                "which threads としあき(仮)'s history holds" to { compatHistoryThreadUrls(classic) },
                "the rows as としあき(仮) keeps them" to { rows.map { it.toCompatHistoryEntry() } },
                "the rows of a board" to { rows.count(index::has) },
                "ふたったー風's rows by address" to { ftutterHistoryByUrl(rows, boards) {} },
                "ふたったー風's rows of a board" to { ftutterHistoryIndex(rows, may) {} },
            )
            readers.forEach { (name, read) ->
                read()
                val before = threads.getThreadAllocatedBytes(self)
                read()
                val each = (threads.getThreadAllocatedBytes(self) - before) / ROWS
                assertTrue(each < MOST_BYTES_A_ROW, "$name took $each bytes a row the second time (${form(1)})")
            }
        }
    }

    @Test fun aChangedRowIsWorkedOutByItself() {
        val first = row(100)
        assertEquals("https://may.2chan.net/b/res/100.htm", first.historyThreadUrl())
        assertEquals("https://img.2chan.net/b/res/100.htm", first.copy(boardUrl = img.url).historyThreadUrl())
        assertEquals("https://may.2chan.net/b/res/200.htm", first.copy(threadId = "200").historyThreadUrl())
        assertEquals("https://may.2chan.net/b/res/100.htm", first.historyThreadUrl())
        assertEquals("200", first.copy(threadId = "200").toCompatHistoryEntry()?.threadNo)
    }

    @Test fun anAnswerIsNotUsedAfterAimogeIsTurnedOnOrOff() {
        val aimoge = row(1, "https://nijiurachan.net/b/img/").copy(threadId = "01234567-89ab-cdef-0123-456789abcdef")
        repeat(2) {
            AimogeAvailability.sitesEnabled = false
            assertNull(aimoge.historyThreadUrl())
            assertNull(aimoge.toCompatHistoryEntry())
            AimogeAvailability.sitesEnabled = true
            assertEquals("https://nijiurachan.net/b/img/thread/01234567-89ab-cdef-0123-456789abcdef", aimoge.historyThreadUrl())
            assertTrue(aimoge.toCompatHistoryEntry() != null)
        }
    }

    @Test fun theAddressOnARegisteredBoardFollowsTheBoards() {
        val rows = listOf(row(100))
        repeat(2) {
            assertEquals(setOf("https://may.2chan.net/b/res/100.htm"), ftutterHistoryByUrl(rows, listOf(may)) {}.keys)
            assertEquals(emptySet(), ftutterHistoryByUrl(rows, listOf(img)) {}.keys)
        }
    }

    @Test fun whatWasWorkedOutIsNoPartOfTheRow() {
        val asked = row(100).also { it.historyThreadUrl(); it.toCompatHistoryEntry() }
        assertEquals(row(100), asked)
        assertEquals(row(100).hashCode(), asked.hashCode())
        assertEquals(row(100).toString(), asked.toString())
        assertNotEquals(row(101), asked)
        val json = Json.encodeToString(ThreadHistoryEntry.serializer(), asked)
        assertEquals(Json.encodeToString(ThreadHistoryEntry.serializer(), row(100)), json)
        assertEquals("https://may.2chan.net/b/res/100.htm", Json.decodeFromString(ThreadHistoryEntry.serializer(), json).historyThreadUrl())
    }

    @Test fun manyAskingAtOnceAllGetTheRightAnswer() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(50) { round ->
                val rows = List(200) { row(1_000L * round + it + 1) }
                val answers = pool.invokeAll(List(8) { Callable { rows.map { row -> row.historyThreadUrl() } } }).map { it.get() }
                assertEquals(setOf(rows.map { "https://may.2chan.net/b/res/${it.threadId}.htm" }), answers.toSet())
            }
        } finally { pool.shutdownNow() }
    }

    private companion object {
        const val ROWS = 19_900
        /** A map's node, a string built from two and the like; reading one address again took 3,700 to 9,900. */
        const val MOST_BYTES_A_ROW = 400L
    }
}
