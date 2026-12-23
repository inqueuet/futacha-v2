package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okio.IOException
import kotlin.test.*
import org.junit.Rule

/** L131: 「タブを全て更新」 applies its results in batches, shows progress, and keeps what it got when cancelled. */
class FtutterTabRefreshTest {
    @get:Rule val never = NeverCalled()

    private fun entry(id: String) = ThreadHistoryEntry(id, "b", "題$id", "", "板", "https://may.2chan.net/b/res/$id.htm",
        lastVisitedEpochMillis = 1, replyCount = 1)
    private fun post(id: String) = Post(id, author = null, subject = null, timestamp = "", messageHtml = "本文$id", imageUrl = null, thumbnailUrl = null)
    private val answers = FtutterThreadAnswers()
    private val asked = answers.begin()
    private suspend fun refresh(
        targets: List<FtutterTabRefreshTarget>, fetch: suspend (FtutterTabRefreshTarget) -> FtutterTabPage, isGone: (Throwable) -> Boolean,
        apply: suspend (List<FtutterTabRefreshResult>) -> Boolean, onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): FtutterTabRefreshCount {
        var count: FtutterTabRefreshCount? = null
        ftutterRefreshTabs(targets, answers, { target, _ -> fetch(target) }, isGone, apply, onProgress) { check(count == null); count = it }
        return checkNotNull(count)
    }
    private fun target(id: String) = FtutterTabRefreshTarget("https://may.2chan.net/b/res/$id.htm", "b", id)

    @Test fun oneScanAppliesEveryTabAndLeavesOtherRowsAsTheyWere() {
        val history = listOf(entry("1"), entry("2"), entry("3"), entry("4"))
        val result = ftutterHistoryAfterTabRefresh(history, listOf(
            FtutterTabRefreshResult.Loaded("b", "1", asked, listOf(post("1"), post("11"), post("12"))),
            FtutterTabRefreshResult.Fallen("b", "3", asked)
        ), now = 50)
        assertEquals(3, result[0].replyCount)
        assertEquals(50, result[0].lastConfirmedAliveEpochMillis)
        assertSame(history[1], result[1])
        assertTrue(result[2].isAutoRefreshDisabled && result[2].threadStatus?.isDead == true)
        assertSame(history[3], result[3])
    }

    @Test fun resultsAreAppliedInBatchesNotPerTab() = runBlocking {
        val batches = mutableListOf<Int>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val failed = refresh((1..12).map { target("$it") },
            fetch = { if (it.threadId == "5") throw IOException("x") else FtutterTabPage.Live(listOf(post(it.threadId))) },
            isGone = { false }, apply = { batches += it.size; true }, onProgress = { d, t -> progress += d to t })
        assertEquals(FtutterTabRefreshCount(notFetched = 1, notSaved = 0), failed)
        assertEquals(listOf(10, 1), batches)
        assertEquals(0 to 12, progress.first())
        assertEquals(12 to 12, progress.last())
        val small = mutableListOf<Int>()
        val _ = refresh((1..5).map { target("$it") }, fetch = { FtutterTabPage.Live(listOf(post(it.threadId))) }, isGone = { false }, apply = { small += it.size; true })
        assertEquals(listOf(5), small, "Five tabs are one history write")
    }

    @Test fun aGoneThreadIsMarkedFallenAndCancellingKeepsWhatWasFetched() = runBlocking {
        val applied = mutableListOf<FtutterTabRefreshResult>()
        val third = CompletableDeferred<Unit>()
        val run = async(start = CoroutineStart.UNDISPATCHED) {
            val _ = refresh((1..5).map { target("$it") },
                fetch = { if (it.threadId == "3") { third.complete(Unit); awaitCancellation() }
                    else if (it.threadId == "2") throw IOException("404") else FtutterTabPage.Live(listOf(post(it.threadId))) },
                isGone = { true }, apply = { applied += it; true })
        }
        third.await(); yield()
        run.cancel()
        assertFailsWith<CancellationException> { run.await() }
        assertEquals(listOf("1", "2"), applied.map { it.threadId })
        assertTrue(applied[0] is FtutterTabRefreshResult.Loaded && applied[1] is FtutterTabRefreshResult.Fallen)
    }

    /**
     * A thread the site answers as fallen (あいもげ's archived page) is recorded fallen, not alive, and its tab keeps the
     * page as the thread screen takes it. Before, every answer was taken for alive and the raw page was kept.
     */
    @Test fun aThreadTheSiteAnswersAsFallenIsRecordedFallen() = runBlocking {
        val board = com.valoser.futacha.shared.model.BoardSummary(id = "b", name = "板", category = "", url = "https://nijiura.com/b/futaba.php", description = "")
        fun repositoryOf(page: com.valoser.futacha.shared.model.ThreadPage) = com.valoser.futacha.shared.ui.board.FutachaStaticThreadRepository(
            java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(com.valoser.futacha.shared.repo.BoardRepository::class.java)) { _, _, _ ->
                never("only the thread is asked for")
            } as com.valoser.futacha.shared.repo.BoardRepository, page)
        val page = com.valoser.futacha.shared.model.ThreadPage("1", null, null, null, listOf(post("1"), post("2")))
        val kept = mutableMapOf<String, com.valoser.futacha.shared.model.ThreadPage>()
        val target = target("1")
        assertEquals(FtutterTabPage.SiteFallen, ftutterFetchTab(repositoryOf(page.copy(archived = true)), board, target) { url, it -> kept[url] = it })
        assertEquals(2, kept.getValue(target.url).posts.size)
        assertEquals(FtutterTabPage.Live(kept.getValue(target.url).posts),
            ftutterFetchTab(repositoryOf(page), board, target) { url, it -> kept[url] = it })
        val applied = mutableListOf<FtutterTabRefreshResult>()
        val _ = refresh(listOf(target), fetch = { FtutterTabPage.SiteFallen }, isGone = { false }, apply = { applied += it; true })
        assertEquals("1", (applied.single() as FtutterTabRefreshResult.Fallen).threadId)
        val history = ftutterHistoryAfterTabRefresh(listOf(entry("1")), applied, now = 9)
        assertTrue(history.single().threadStatus?.isDead == true)
    }

    /** What was not saved is counted and told, also when the run was stopped: "the tabs fetched were applied" is said only then. */
    @Test fun resultsThatWereNotSavedAreCountedHoweverTheRunEnds() = runBlocking {
        var batch = 0
        assertEquals(FtutterTabRefreshCount(0, 10), refresh((1..12).map { target("$it") }, { FtutterTabPage.Live(listOf(post("1"))) }, { false }, { ++batch != 1 }))
        val third = CompletableDeferred<Unit>()
        var ended: FtutterTabRefreshCount? = null
        val run = async(start = CoroutineStart.UNDISPATCHED) {
            ftutterRefreshTabs((1..5).map { target("$it") }, answers,
                { target, _ -> if (target.threadId == "3") { third.complete(Unit); awaitCancellation() } else FtutterTabPage.Live(listOf(post("1"))) },
                { false }, { false }, onEnd = { ended = it })
        }
        third.await(); yield()
        run.cancel()
        assertFailsWith<CancellationException> { run.await() }
        assertEquals(FtutterTabRefreshCount(0, 2), ended)
        assertTrue("保存できませんでした" in ftutterTabRefreshNotice(completed = false, ended!!)!!)
        assertTrue("反映しました" in ftutterTabRefreshNotice(completed = false, FtutterTabRefreshCount(0, 0))!!)
        assertNull(ftutterTabRefreshNotice(completed = true, FtutterTabRefreshCount(0, 0)))
    }

    /** Every order of two answers about one thread: the one asked for last is what stays, whichever comes first. */
    @Test fun theAnswerAskedForLastStays() {
        val holder = FtutterThreadAnswers()
        for (laterFirst in listOf(false, true)) {
            val earlier = holder.begin()
            val later = holder.begin()
            val order = if (laterFirst) listOf(later, earlier) else listOf(earlier, later)
            assertEquals(order.map { it === later || !laterFirst }, order.map { holder.adopt("b/1", it) })
            assertTrue(holder.overtaken("b/1", earlier))
            assertFalse(holder.overtaken("b/1", later))
            assertTrue(holder.adopt("b/2", earlier), "another thread is not concerned")
        }
        repeat(600) { assertTrue(holder.adopt("c/$it", holder.begin())) }
    }
}
