package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ふたちゃ's "元に戻す" of closed tabs (2026-10-13 全体検証 3.1): one closed batch is restored once, whichever of the tab
 * list's button and the host's snackbar is pressed second, so a tab closed again in between stays closed.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutachaClosedTabsUndoTest {
    private val boardUrl = "https://may.2chan.net/b/"

    private fun tab(no: String): ClassicTab {
        val url = "${boardUrl}res/$no.htm"
        return ClassicTab(key = compatTabKey(url), canonicalUrl = url, originalUrl = url, boardKey = compatBoardKey(boardUrl),
            boardName = "may", threadNo = no, title = "タブ$no", insertedAtEpochMillis = no.toLong(),
            contentUpdatedAtEpochMillis = 1_000L)
    }

    @Test
    fun theSameBatchIsRestoredOnlyOnce() = runBlocking {
        val directory = Files.createTempDirectory("futacha-closed-tabs-undo").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory), nowMillis = { 20_000L })
        try {
            store.initialize()
            store.upsertBoard(ClassicBoard(compatBoardKey(boardUrl), "may", boardUrl, boardUrl, 0))
            listOf(tab("1"), tab("2")).forEach { store.openTab(it, null) }
            val undo = FutachaClosedTabsUndo()

            val first = assertNotNull(store.closeTabs(setOf(tab("2").key), 10_000L))
            undo.restore(store, first)
            assertEquals(setOf("1", "2"), store.tabs.first().map { it.threadNo }.toSet())

            // Closed again; the other "元に戻す" still holding the first batch is pressed.
            val second = assertNotNull(store.closeTabs(setOf(tab("2").key), 20_000L))
            undo.restore(store, first)
            assertEquals(setOf("1"), store.tabs.first().map { it.threadNo }.toSet())
            assertTrue(undo.isRestored(first))
            assertFalse(undo.restore(store, first))
            // The newer batch is still restorable.
            assertFalse(undo.isRestored(second))
            assertTrue(undo.restore(store, second))
            assertEquals(setOf("1", "2"), store.tabs.first().map { it.threadNo }.toSet())
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    /** Audit 2026-12-08 S04-02: after a close the store's expiry job woke every second for the record's 24 hours. */
    @Test
    fun theExpiryJobEndsWhenTheNoticeEnds() = runBlocking {
        val directory = Files.createTempDirectory("futacha-closed-tabs-expiry").toFile()
        var now = 10_000L
        val store = androidCompatibilityStore(JvmFileSystem(directory), nowMillis = { now })
        try {
            store.initialize()
            store.upsertBoard(ClassicBoard(compatBoardKey(boardUrl), "may", boardUrl, boardUrl, 0))
            listOf(tab("1"), tab("2")).forEach { store.openTab(it, null) }
            val batch = assertNotNull(store.closeTabs(setOf(tab("2").key), now))
            val job = kotlinx.coroutines.withTimeout(5_000) {
                var found: kotlinx.coroutines.Job? = null
                while (found == null) { found = store.closedBatchExpiryJobForTest; if (found == null) kotlinx.coroutines.delay(10) }
                found
            }
            // Past the notice, long before the record's 24 hours.
            now = batch.noticeUntilEpochMillis.coerceAtLeast(now) + 1_000L
            kotlinx.coroutines.withTimeout(5_000) { job.join() }
            assertTrue(job.isCompleted)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    /**
     * In a store whose statements are recorded the expiry job never runs: it took the record away before or after the test's
     * next read, so the log changed from run to run. Elsewhere it does run, and takes a record past its day away.
     */
    @Test
    fun theStatementLogsStoreNeverRunsTheExpiryJob() = runBlocking {
        for (recorded in listOf(true, false)) {
            val directory = Files.createTempDirectory("futacha-closed-tabs-log").toFile()
            val now = 10_000L
            // The record's day is already past for the job, so it runs at once after the close.
            val store = androidCompatibilityStore(JvmFileSystem(directory), nowMillis = { 10L * 24 * 60 * 60 * 1000 })
            try {
                // The parent of the job: reads asked until the record is gone were as many as the machine was slow.
                val expiry = kotlinx.coroutines.Job()
                if (recorded) com.valoser.futacha.shared.classic.CompatSqlLogForTest.withoutTheExpiryJob(store)
                else store.closedBatchExpiryContextForTest = expiry
                store.initialize()
                store.upsertBoard(ClassicBoard(compatBoardKey(boardUrl), "may", boardUrl, boardUrl, 0))
                listOf(tab("1"), tab("2")).forEach { store.openTab(it, null) }
                assertNotNull(store.closeTabs(setOf(tab("2").key), now))
                kotlinx.coroutines.withTimeout(5_000) {
                    if (recorded) {
                        while (store.closedBatchExpiryJobForTest == null) kotlinx.coroutines.delay(10)
                        store.closedBatchExpiryJobForTest?.join()
                    } else {
                        // The close started it before it answered: once every child ended, the job has run.
                        assertTrue(expiry.complete())
                        expiry.join()
                        assertNull(store.loadPendingClosedTabs(now))
                    }
                }
                assertEquals(recorded, store.loadPendingClosedTabs(now) != null, "recorded=$recorded")
            } finally {
                store.close()
                directory.deleteRecursively()
            }
        }
    }
}
