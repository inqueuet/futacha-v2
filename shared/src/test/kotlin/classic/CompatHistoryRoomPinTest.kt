package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 14 stage 1, design 3-8: としあき(仮)'s history as the store keeps it today, for 11-D2 (stage 8) to compare a DAO
 * read path against: the values read back after a save, the order the list is shown in (ties included), what a reopen
 * gives, and the state after a write that fails. Only values are compared, never the SQL that ran.
 */
@RunWith(RobolectricTestRunner::class)
class CompatHistoryRoomPinTest {
    private val root = Files.createTempDirectory("compat-history-pin").toFile()
    private var opened: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore? = null

    /**
     * Made inside the test method, not when the class is made: the statement log (compatSqlLogFramework/Room) names each
     * store's log after the test method in the stack that made it, and fails without one.
     */
    private val store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
        get() = opened ?: androidCompatibilityStore(JvmFileSystem(root)).also { opened = it }

    @After fun cleanup() {
        runCatching { opened?.close() }
        root.deleteRecursively()
    }

    private fun entry(no: String, visited: Long, updated: Long = visited, title: String = "見本のスレ$no") = ClassicHistoryEntry(
        canonicalUrl = "https://may.2chan.net/b/res/$no.htm", originalUrl = "https://may.2chan.net/b/res/$no.htm#r1",
        boardKey = "may_b", boardName = "二次元裏", threadNo = no, title = title,
        thumbnailUrl = "https://may.2chan.net/b/thumb/${no}s.jpg", replyCount = no.length * 7,
        contentUpdatedAtEpochMillis = updated, scrollAnchor = ScrollAnchor("${no}5", 12, 3, 9), lastVisitedEpochMillis = visited
    )

    private fun reopen() {
        store.close()
        opened = androidCompatibilityStore(JvmFileSystem(root))
    }

    private fun history() = runBlocking { store.history.first() }

    /** History rows belong to a board (a foreign key), so the board is saved first. */
    private suspend fun open() {
        store.initialize()
        store.upsertBoard(ClassicBoard("may_b", "二次元裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0))
    }

    @Test fun savedEntriesReadBackWithEveryValue() = runBlocking {
        open()
        val saved = entry("100", visited = 1_000, updated = 900)
        store.upsertHistory(saved)
        assertEquals(listOf(saved), history())
        reopen()
        store.initialize()
        assertEquals(listOf(saved), history())
    }

    @Test fun theListIsShownNewestVisitFirst() = runBlocking {
        open()
        store.upsertHistory(entry("100", visited = 1_000))
        store.upsertHistory(entry("300", visited = 3_000))
        store.upsertHistory(entry("200", visited = 2_000))
        assertEquals(listOf("300", "200", "100"), history().map { it.threadNo })
        reopen()
        store.initialize()
        assertEquals(listOf("300", "200", "100"), history().map { it.threadNo })
    }

    /** Ties are shown in the order they were first saved (oldest first). */
    @Test fun tiesKeepTheirOrder() = runBlocking {
        open()
        store.upsertHistory(entry("100", visited = 5_000))
        store.upsertHistory(entry("200", visited = 5_000))
        store.upsertHistory(entry("300", visited = 5_000))
        val shown = history().map { it.threadNo }
        reopen()
        store.initialize()
        assertEquals(shown, history().map { it.threadNo }, "a reopen shows ties in the same order")
        assertEquals(TIE_ORDER, shown)
    }

    @Test fun aVisitMovesTheEntryToTheTop() = runBlocking {
        open()
        store.upsertHistory(entry("100", visited = 1_000))
        store.upsertHistory(entry("200", visited = 2_000))
        store.recordHistoryVisit(entry("100", visited = 3_000))
        assertEquals(listOf("100", "200"), history().map { it.threadNo })
    }

    @Test fun anUpdateReplacesTheEntryInPlace() = runBlocking {
        open()
        store.upsertHistory(entry("100", visited = 1_000))
        store.upsertHistory(entry("200", visited = 2_000))
        store.upsertHistory(entry("100", visited = 3_000, title = "題名が変わった"))
        // An update is not a visit: the entry keeps its place (only recordHistoryVisit moves it up).
        val list = history()
        assertEquals(listOf("200", "100"), list.map { it.threadNo })
        val updated = list.single { it.threadNo == "100" }
        assertEquals("題名が変わった", updated.title)
        assertEquals(UPDATED_VISIT_TIME, updated.lastVisitedEpochMillis)
    }

    @Test fun deletingAndClearingAreKeptAcrossAReopen() = runBlocking {
        open()
        store.upsertHistory(entry("100", visited = 1_000))
        store.upsertHistory(entry("200", visited = 2_000))
        store.deleteHistory("https://may.2chan.net/b/res/100.htm")
        reopen()
        store.initialize()
        assertEquals(listOf("200"), history().map { it.threadNo })
        store.clearHistory()
        reopen()
        store.initialize()
        assertEquals(emptyList(), history())
    }

    @Test fun aWriteThatFailsLeavesTheSavedHistoryAsItWas() = runBlocking {
        open()
        store.upsertHistory(entry("100", visited = 1_000))
        store.close()
        val failed = runCatching { store.upsertHistory(entry("200", visited = 2_000)) }
        assertTrue(failed.isFailure, "a write to a closed store fails")
        opened = androidCompatibilityStore(JvmFileSystem(root))
        store.initialize()
        assertEquals(listOf("100"), history().map { it.threadNo })
    }

    private companion object {
        /** Filled from today's answer (2026-12-09). */
        val TIE_ORDER = listOf("100", "200", "300")
        /** The update gave 3 000; the saved visit time is what stays. */
        const val UPDATED_VISIT_TIME = 1_000L
    }
}
