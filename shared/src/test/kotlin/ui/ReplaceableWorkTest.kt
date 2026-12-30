package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.ui.board.HistoryViewSettings
import com.valoser.futacha.shared.ui.board.applyHistoryViewSettings
import com.valoser.futacha.shared.ui.board.boards.buildHistoryDrawerView
import com.valoser.futacha.shared.ui.board.buildHistoryBoardFilterOptions
import com.valoser.futacha.shared.ui.board.countHistoryViewSettingsMatches
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryByUrl
import com.valoser.futacha.shared.ui.ftutter.ftutterHistoryIndex
import com.valoser.futacha.shared.ui.futaber.futaberManageHistoryRows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Work over the whole history stops soon after its inputs were replaced, whatever it was making of the rows. */
class ReplaceableWorkTest {
    private val may = BoardSummary("may", "may", "", "https://may.2chan.net/b/futaba.php", "")
    private val rows = List(20_000) { i ->
        ThreadHistoryEntry(threadId = "${1_400_000_000L + i}", boardId = "may", title = "title $i", titleImageUrl = "", boardName = "may",
            boardUrl = may.url, lastVisitedEpochMillis = i.toLong(), replyCount = 1)
    }
    private val forms: Map<String, (List<ThreadHistoryEntry>, () -> Unit) -> Any?> = mapOf(
        "ftutter's rows by address" to { h, check -> ftutterHistoryByUrl(h, listOf(may), check) },
        "ftutter's rows of a board" to { h, check -> ftutterHistoryIndex(h, may, check) },
        "futaber's history" to { h, check -> futaberManageHistoryRows(h, HistoryViewSettings.Default, true, check) },
        "the history drawer" to { h, check -> buildHistoryDrawerView(h, HistoryViewSettings.Default, null, check) },
        "the filter" to { h, check -> applyHistoryViewSettings(h, HistoryViewSettings.Default, check) },
        "the filter's count" to { h, check -> countHistoryViewSettingsMatches(h, HistoryViewSettings(titleQuery = "1"), check) },
        "the board choices" to { h, check -> buildHistoryBoardFilterOptions(h, check) },
    )

    /** Tells once [STOP_AT] rows were read and waits there for [goOn], so the cancel always lands in the middle. */
    private class WatchedRows(private val rows: List<ThreadHistoryEntry>) : AbstractList<ThreadHistoryEntry>() {
        val read = AtomicInteger()
        val reached = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        override val size get() = rows.size
        override fun get(index: Int): ThreadHistoryEntry {
            if (read.incrementAndGet() == STOP_AT) { reached.countDown(); check(goOn.await(20, TimeUnit.SECONDS)) }
            return rows[index]
        }
    }

    @Test fun everyFormStopsSoonAfterItIsReplaced() = runBlocking {
        forms.forEach { (name, form) ->
            val watched = WatchedRows(rows)
            val work = async(Dispatchers.Default) { replaceableWork { check -> form(watched, check) } }
            assertTrue(watched.reached.await(20, TimeUnit.SECONDS), "$name was never in the middle")
            work.cancel()
            watched.goOn.countDown()
            work.join()
            assertTrue(watched.read.get() <= STOP_AT + ROWS_BETWEEN_CHECKS, "$name read ${watched.read.get()} rows after it was replaced")
        }
    }

    @Test fun aReplacedWorkNeverRunsBesideTheNewOneToItsEnd() = runBlocking {
        val ended = AtomicInteger()
        var last: kotlinx.coroutines.Job? = null
        repeat(20) {
            last?.cancel()
            last = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                replaceableWork { check -> rows.checkedRows(check).forEach { Thread.onSpinWait() } }
                ended.incrementAndGet()
            }
        }
        last?.join()
        assertTrue(ended.get() >= 1, "the newest one gives its answer")
    }

    @Test fun rowsAreAllPassedOnInOrderAndCheckedEveryStep() {
        listOf(0, 1, 255, 256, 257, 512, 513).forEach { size ->
            val checks = AtomicInteger()
            assertEquals((0 until size).toList(), (0 until size).toList().checkedRows { checks.incrementAndGet() }.toList())
            assertEquals((size + ROWS_BETWEEN_CHECKS - 1) / ROWS_BETWEEN_CHECKS, checks.get(), "checks over $size rows")
        }
    }

    private companion object { const val STOP_AT = 1_000 }
}
