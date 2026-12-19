package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The searches of one screen and the result they show: only the newest search's answer is shown or told, a search
 * ends when a newer one starts, a result is shown at once or what is shown is closed, and closing the result keeps
 * every older search from opening later. Before, each search was a job of its own that set the shown result when it
 * ended: a slow search of image A answered after the search of image B and replaced it, or opened after B was closed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ToshiakiImageSearchesTest {
    private fun found(name: String) = ToshiakiImageSearchResult.RemoteUrl(name, "https://example.test/$name")

    private class Run(val test: TestScope, val searches: ToshiakiImageSearches = ToshiakiImageSearches()) {
        val told = mutableListOf<String>()
        val answers = mutableMapOf<String, CompletableDeferred<Result<ToshiakiImageSearchResult>>>()

        fun search(name: String, scope: CoroutineScope = test) {
            val answer = CompletableDeferred<Result<ToshiakiImageSearchResult>>()
            answers[name] = answer
            searches.start(scope, { answer.await() }) { ended -> told += ended.fold({ "shown ${it.title}" }, { "failed ${it.message}" }) }
            test.runCurrent()
        }

        fun answer(name: String, result: Result<ToshiakiImageSearchResult>) {
            answers.getValue(name).complete(result)
            test.runCurrent()
        }
    }

    private fun run(block: Run.() -> Unit) {
        val test = TestScope(StandardTestDispatcher())
        Run(test).block()
    }

    @Test fun aNewerSearchAnsweredFirstIsNotReplacedByTheOlderOne() = run {
        search("A")
        search("B")
        answer("B", Result.success(found("B")))
        answer("A", Result.success(found("A")))
        assertEquals("B", searches.shown?.title)
        assertEquals(listOf("shown B"), told)
    }

    @Test fun anOlderSearchNeverOpensAfterTheNewerResultWasClosed() = run {
        search("A")
        search("B")
        answer("B", Result.success(found("B")))
        searches.close()
        answer("A", Result.success(found("A")))
        assertNull(searches.shown)
        assertEquals(listOf("shown B"), told)
    }

    @Test fun aSearchClosedBeforeItAnsweredNeverOpens() = run {
        search("A")
        searches.close()
        answer("A", Result.success(found("A")))
        assertNull(searches.shown)
        assertEquals(emptyList(), told)
    }

    @Test fun anOlderSearchsFailureIsNotToldOverTheNewerOne() = run {
        search("A")
        search("B")
        answer("A", Result.failure(IOException("A broke")))
        answer("B", Result.success(found("B")))
        assertEquals(listOf("shown B"), told)
        assertEquals("B", searches.shown?.title)
    }

    @Test fun aResultShownAtOnceEndsTheSearchUnderWay() = run {
        search("A")
        searches.show(Result.success(found("built")))
        answer("A", Result.success(found("A")))
        assertEquals("built", searches.shown?.title)
        assertEquals(emptyList(), told)
    }

    @Test fun aSearchThatCannotStartEndsTheOneUnderWayAndKeepsWhatIsShown() = run {
        search("A")
        answer("A", Result.success(found("A")))
        search("B")
        searches.stop()
        answer("B", Result.success(found("B")))
        assertEquals("A", searches.shown?.title)
        assertEquals(listOf("shown A"), told)
    }

    /** A search that does not stop when it is ended (its call keeps on to the end): its answer is still not shown. */
    @Test fun aSearchThatIgnoresBeingEndedIsStillNotShown() = run {
        val late = CompletableDeferred<Result<ToshiakiImageSearchResult>>()
        searches.start(test, { withContext(NonCancellable) { late.await() } }) { told += it.fold({ "shown ${it.title}" }, { "failed" }) }
        test.runCurrent()
        search("B")
        answer("B", Result.success(found("B")))
        searches.close()
        late.complete(Result.success(found("A")))
        test.runCurrent()
        assertNull(searches.shown)
        assertEquals(listOf("shown B"), told)
    }

    @Test fun aSearchThatThrowsIsToldAsAFailure() = run {
        val searches = searches
        searches.start(test, { throw IllegalStateException("broke") }) { told += it.fold({ "shown" }, { "failed ${it.message}" }) }
        test.runCurrent()
        assertEquals(listOf("failed broke"), told)
        assertNull(searches.shown)
    }

    @Test fun aSearchEndedWithItsScreenTellsNothing() = run {
        val screen = CoroutineScope(test.coroutineContext + kotlinx.coroutines.Job())
        search("A", screen)
        screen.cancel()
        answer("A", Result.success(found("A")))
        assertNull(searches.shown)
        assertEquals(emptyList(), told)
    }

    /**
     * Every order: three searches asked one after another, their answers (shown or failed) in every order, and a close
     * put at every point. What is shown, and what is told, is only the newest search's, and nothing after a close.
     */
    @Test fun everyOrderOfAnswersAndACloseShowsOnlyTheNewest() {
        val names = listOf("A", "B", "C")
        var cases = 0
        for (order in permutations(names)) for (failing in names.indices.map { names[it] } + listOf<String?>(null)) {
            for (closeAt in -1..names.size) {
                cases++
                val test = TestScope(StandardTestDispatcher())
                val run = Run(test)
                names.forEach { run.search(it) }
                order.forEachIndexed { i, name ->
                    if (i == closeAt) run.searches.close()
                    run.answer(name, if (name == failing) Result.failure(IOException("$name broke")) else Result.success(found(name)))
                }
                if (closeAt == names.size) run.searches.close()
                val newestAnswered = order.indexOf("C") < closeAt || closeAt == -1
                val expected = when {
                    !newestAnswered -> emptyList()
                    failing == "C" -> listOf("failed C broke")
                    else -> listOf("shown C")
                }
                val case = "order=$order failing=$failing closeAt=$closeAt"
                assertEquals(expected, run.told, case)
                // A close clears what is shown whenever it comes; an answer after it shows nothing.
                val shown = if (closeAt == -1 && failing != "C") "C" else null
                assertEquals(shown, run.searches.shown?.title, case)
            }
        }
        assertEquals(6 * 4 * 5, cases)
    }

    private fun <T> permutations(items: List<T>): List<List<T>> =
        if (items.size <= 1) listOf(items) else items.flatMap { first -> permutations(items - first).map { listOf(first) + it } }
}
