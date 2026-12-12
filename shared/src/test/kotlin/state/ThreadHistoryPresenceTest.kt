package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.shared.SingleMode
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 12-8: the one place that asks the four modes' histories whether a thread is still in one (ThreadHistoryPresence),
 * over the real stores: the AppState history (ふたちゃ・ふたばー風・ふたったー風) on each subclass's store - the
 * split files here, the history tables in ThreadHistoryPresenceRoomTest - and the compatibility store (としあき(仮)).
 */
abstract class ThreadHistoryPresenceCases {
    internal abstract fun historyStore(): AppStateHistoryStore

    /** The compatibility store's statement logs keep the running subclass's name (compatSqlLogCheck). */
    @get:org.junit.Rule val compatSqlLogTestClass: org.junit.rules.TestRule = com.valoser.futacha.shared.classic.CompatSqlLogForTest.testClassRule()

    private val now = 1_700_000_000_000L
    private fun url(threadId: String) = "https://may.2chan.net/b/res/$threadId.htm"

    private fun appEntry(threadId: String) = ThreadHistoryEntry(
        threadId, "b", "スレ$threadId", "", "may", "https://may.2chan.net/b/futaba.php",
        lastVisitedEpochMillis = now, replyCount = 3
    )

    private fun compatEntry(threadId: String) = ClassicHistoryEntry(
        canonicalUrl = url(threadId), originalUrl = url(threadId),
        boardKey = compatBoardKey("https://may.2chan.net/b/"), boardName = "may", threadNo = threadId,
        title = "スレ$threadId", replyCount = 3, contentUpdatedAtEpochMillis = now, lastVisitedEpochMillis = now,
        scrollAnchor = ScrollAnchor()
    )

    private fun withPresence(block: suspend (AndroidCompatibilityStore, AppStateStore, ThreadHistoryPresence) -> Unit) =
        SingleMode.withStores(historyStore = historyStore()) { compat, state ->
            block(compat, state, ThreadHistoryPresence.of(state, compat))
        }

    /** Collects [ThreadHistoryPresence.leftEveryHistory] while [block] runs; [block] starts once the first reading is in. */
    private fun withLeft(block: suspend (AndroidCompatibilityStore, AppStateStore, Channel<Set<String>>) -> Unit) =
        withPresence { compat, state, presence -> coroutineScope {
            val left = Channel<Set<String>>(Channel.UNLIMITED)
            val baseline = CompletableDeferred<Unit>()
            val collector = launch(Dispatchers.Default) {
                presence.leftEveryHistory(onBaseline = { baseline.complete(Unit) }).collect { left.send(it) }
            }
            try {
                withTimeout(10_000) { baseline.await() }
                block(compat, state, left)
            } finally { collector.cancel() }
        } }

    private suspend fun Channel<Set<String>>.next(): Set<String> = withTimeout(10_000) { receive() }
    private suspend fun Channel<Set<String>>.none(): Set<String>? = withTimeoutOrNull(500) { receive() }

    @Test fun aThreadInEitherStoreIsInAHistoryAndOneInNeitherIsNot() = withPresence { compat, state, presence ->
        state.setHistory(listOf(appEntry("100")))
        compat.recordHistoryVisit(compatEntry("200"))
        assertTrue(presence.isInAnyHistory(url("100")), "in the AppState history (its board's futaba.php URL)")
        assertTrue(presence.isInAnyHistory(url("200")), "in the compatibility history")
        assertTrue(presence.isInAnyHistory("http://may.2chan.net/b/res/200.htm"), "the same thread by another spelling")
        assertFalse(presence.isInAnyHistory(url("300")))
        assertFalse(presence.isInAnyHistory("https://example.com/b/res/100.htm"), "not a site thread")
    }

    @Test fun clearingTheAppStateHistoryReportsOnlyTheThreadsInNoOtherHistory() = withLeft { compat, state, left ->
        state.setHistory(listOf(appEntry("100"), appEntry("200")))
        compat.recordHistoryVisit(compatEntry("200"))
        delay(300)
        state.clearHistory()
        assertEquals(setOf(url("100")), left.next())
        assertNull(left.none(), "200 is still in the compatibility history")
    }

    @Test fun aThreadGoesOnlyWhenTheLastHistoryHoldingItLetsGo() = withLeft { compat, state, left ->
        state.setHistory(listOf(appEntry("100")))
        compat.recordHistoryVisit(compatEntry("100"))
        delay(300)
        compat.deleteHistory(url("100"))
        assertNull(left.none(), "still in the AppState history")
        state.removeHistoryEntry(state.readHistory().single())
        assertEquals(setOf(url("100")), left.next())
    }

    @Test fun clearingTheCompatibilityHistoryReportsItsThreads() = withLeft { compat, _, left ->
        compat.recordHistoryVisit(compatEntry("300"))
        delay(300)
        compat.clearHistory()
        assertEquals(setOf(url("300")), left.next())
    }

    @Test fun theFirstReadingAndANewThreadReportNothing() = withLeft { compat, state, left ->
        // What was there before the first reading, and a thread added since, have not left any history.
        state.setHistory(listOf(appEntry("100")))
        compat.recordHistoryVisit(compatEntry("200"))
        assertNull(left.none())
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ThreadHistoryPresenceTest : ThreadHistoryPresenceCases() {
    private val files = InMemoryFileSystem()
    override fun historyStore(): AppStateHistoryStore =
        AppStateHistoryFileStore(files, Json { ignoreUnknownKeys = true }, "ThreadHistoryPresenceTest")

    @Test fun everyModeIsAskedAndTheAppStateModesShareOneHistory() {
        val one = flowOf(setOf("a"))
        assertFailsWith<IllegalArgumentException>("a mode left out") {
            ThreadHistoryPresence(ExperienceProfile.entries.filter { it != ExperienceProfile.FTUTTER }.associateWith { one })
        }
        ThreadHistoryPresence(ExperienceProfile.entries.associateWith { emptyFlow() })
    }

    @Test fun theKeysOfBothHistoriesAreTheCanonicalThreadUrl() {
        val app = ThreadHistoryEntry("123", "b", "t", "", "may", "https://may.2chan.net/b/futaba.php", 0L, 0)
        val compat = ClassicHistoryEntry(
            canonicalUrl = "https://may.2chan.net/b/res/123.htm", originalUrl = "http://may.2chan.net/b/res/123.htm",
            boardKey = "k", boardName = "may", threadNo = "123", title = "t", contentUpdatedAtEpochMillis = 0L
        )
        assertEquals(appStateHistoryThreadUrls(listOf(app)), compatHistoryThreadUrls(listOf(compat)))
        assertEquals(setOf("https://may.2chan.net/b/res/123.htm"), appStateHistoryThreadUrls(listOf(app)))
        assertEquals(emptySet(), appStateHistoryThreadUrls(listOf(app.copy(boardUrl = "https://example.com/b/futaba.php"))))
        assertEquals(emptySet(), appStateHistoryThreadUrls(listOf(app.copy(threadId = ""))))
    }
}
