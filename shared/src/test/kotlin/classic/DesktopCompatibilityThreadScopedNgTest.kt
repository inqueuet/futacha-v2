package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey

/**
 * "このスレッドだけ" NG outlives its tab across restarts as on Android, and goes with its board
 * when that board is deleted, like the board's own NG (L86).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class DesktopCompatibilityThreadScopedNgTest {
    private val mayUrl = "https://may.2chan.net/b/"
    private val imgUrl = "https://img.2chan.net/b/"
    private val boards = listOf(
        BoardSummary("may", "may", "", mayUrl, ""),
        BoardSummary("img", "img", "", imgUrl, "")
    )
    private var clock = 1_000L

    @Test
    fun aThreadScopedRuleOutlivesItsClosedTabAcrossRestarts(): Unit = runBlocking {
        val root = Files.createTempDirectory("compat-thread-ng-restart").toFile()
        val fs = JvmFileSystem(root)
        var store = androidCompatibilityStore(fs, nowMillis = { ++clock })
        try {
            store.initialize()
            store.importModernBoards(boards)
            val closed = tab(mayUrl, "100")
            val open = tab(mayUrl, "101")
            store.openTab(closed)
            store.openTab(open)
            assertTrue(store.upsertNgRule(rule("word", ClassicNgKind.THREAD_WORD, closed.key)))
            assertTrue(store.upsertNgRule(rule("id", ClassicNgKind.THREAD_POSTER_ID, closed.key)))
            assertTrue(store.upsertNgRule(rule("image", ClassicNgKind.THREAD_IMAGE_PHASH, closed.key)))
            assertTrue(store.upsertNgRule(rule("open", ClassicNgKind.THREAD_WORD, open.key)))
            assertNotNull(store.closeTabs(setOf(closed.key), nowEpochMillis = ++clock))
            store.close()

            store = androidCompatibilityStore(fs, nowMillis = { clock + 60_000L })
            store.initialize()
            assertEquals(setOf("word", "id", "image", "open"), store.ngRules.first().mapTo(mutableSetOf(), ClassicNgRule::id))
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test
    fun deletingABoardRemovesTheThreadScopesOfItsTabsHistoryAndClosedTabs(): Unit = runBlocking {
        val root = Files.createTempDirectory("compat-thread-ng-board-delete").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root), nowMillis = { ++clock })
        try {
            store.initialize()
            store.importModernBoards(boards)
            val open = tab(mayUrl, "200")
            val inHistory = tab(mayUrl, "201")
            val justClosed = tab(mayUrl, "202")
            val otherBoard = tab(imgUrl, "300")
            store.openTab(open)
            store.openTab(inHistory, history(inHistory))
            store.openTab(justClosed)
            store.openTab(otherBoard)
            assertTrue(store.upsertNgRule(rule("open", ClassicNgKind.THREAD_WORD, open.key)))
            assertTrue(store.upsertNgRule(rule("history", ClassicNgKind.THREAD_POST_NO, inHistory.key)))
            assertTrue(store.upsertNgRule(rule("closed", ClassicNgKind.THREAD_IMAGE, justClosed.key)))
            assertTrue(store.upsertNgRule(rule("other", ClassicNgKind.THREAD_WORD, otherBoard.key)))
            assertTrue(store.upsertNgRule(rule("board", ClassicNgKind.CATALOG_WORD, compatBoardKey(mayUrl))))
            assertTrue(store.upsertNgRule(rule("everywhere", ClassicNgKind.THREAD_WORD, "*")))
            // The history row stays after its tab closes; the second close replaces the pending batch. Times of their
            // own: the store's closed-batch job reads `clock` once or not before here, which moved the batch ids (and the
            // statement log compared between runs).
            assertNotNull(store.closeTabs(setOf(inHistory.key), nowEpochMillis = CLOSED_AT))
            assertNotNull(store.closeTabs(setOf(justClosed.key), nowEpochMillis = CLOSED_AT + 1))

            store.deleteBoard(compatBoardKey(mayUrl))
            assertEquals(setOf("other", "everywhere"), store.ngRules.first().mapTo(mutableSetOf(), ClassicNgRule::id))
        } finally { store.close(); root.deleteRecursively() }
    }

    private fun tab(boardUrl: String, threadNo: String): ClassicTab {
        val url = "${boardUrl}res/$threadNo.htm"
        return ClassicTab(
            key = compatTabKey(url),
            canonicalUrl = url,
            originalUrl = url,
            boardKey = compatBoardKey(boardUrl),
            boardName = "板",
            threadNo = threadNo,
            title = "スレ$threadNo",
            insertedAtEpochMillis = ++clock,
            contentUpdatedAtEpochMillis = clock
        )
    }

    private fun history(tab: ClassicTab) = ClassicHistoryEntry(
        canonicalUrl = tab.canonicalUrl,
        originalUrl = tab.originalUrl,
        boardKey = tab.boardKey,
        boardName = tab.boardName,
        threadNo = tab.threadNo,
        title = tab.title,
        contentUpdatedAtEpochMillis = tab.contentUpdatedAtEpochMillis
    )

    private fun rule(id: String, kind: ClassicNgKind, scopeKey: String) = ClassicNgRule(
        id = id,
        kind = kind,
        scopeKey = scopeKey,
        normalizedValue = if (kind == ClassicNgKind.THREAD_POST_NO) "5" else "荒らし",
        createdAtEpochMillis = ++clock,
        imageUrl = if (kind == ClassicNgKind.THREAD_IMAGE_PHASH) "0123456789abcdef" else null
    )

    private companion object {
        /** Past any time the store reads from `clock` in this test. */
        const val CLOSED_AT = 50_000L
    }
}
