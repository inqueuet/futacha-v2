package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.board.enqueueViewedThreadArchiveReport
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "閲覧スレ通知" of ふたちゃ and ふたばー風 (W07): a viewed thread is put in the shared outbox (nothing is sent here), only
 * with the shared switch on as the store has it, and only for the boards the outbox takes.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutaberArchiveReportTest {
    private val may = BoardSummary("may-b", "may/b", "", "https://may.2chan.net/b/futaba.php", "")
    private val tutorial = BoardSummary("t", "チュートリアル", "", "https://www.example.com/t/futaba.php", "")

    private fun <T> withStore(block: suspend (AndroidCompatibilityStore) -> T): T = runBlocking {
        val directory = Files.createTempDirectory("futaber-archive-report").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            block(store)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun aLiveReadOfAnOfficialThreadIsNotedOnceAfterOptIn() = withStore { store ->
        val sent = mutableListOf<Int>()
        // Never set: off.
        assertFalse(futaberNoteViewedThread(store, may, "1001", null, nowEpochMillis = 900L))
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON")
        assertTrue(futaberNoteViewedThread(store, may, "1001", { sent += it }, nowEpochMillis = 1_000L))
        assertEquals(1, store.archiveReportOutboxStats().pendingOrRetry)
        // The host is told; the number is what an urgent run could send now (audit 56): the row is in its first delay.
        assertEquals(listOf(0), sent)
        // The same thread again is not a second row (the host is still told what waits, as としあき(仮) does).
        assertFalse(futaberNoteViewedThread(store, may, "1001", { sent += it }, nowEpochMillis = 2_000L))
        assertEquals(1, store.archiveReportOutboxStats().pendingOrRetry)
    }

    @Test
    fun theSwitchOffTheDesktopAndABoardOutsideTheServiceNoteNothing() = withStore { store ->
        val sent = mutableListOf<Int>()
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "OFF")
        assertFalse(futaberNoteViewedThread(store, may, "1001", { sent += it }, nowEpochMillis = 1_000L))
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON")
        assertFalse(futaberNoteViewedThread(store, tutorial, "1003", { sent += it }, nowEpochMillis = 1_000L))
        assertFalse(futaberNoteViewedThread(null, may, "1004", { sent += it }, nowEpochMillis = 1_000L))
        assertEquals(0, store.archiveReportOutboxStats().total)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun ふたちゃNotesThePageOnlyWhenItWasReadFromTheBoardNow() = withStore { store ->
        val url = "https://img.2chan.net/b/res/77.htm"
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON")
        assertFalse(enqueueViewedThreadArchiveReport(store, url, liveFetch = false, nowEpochMillis = 1L, onEnqueued = null))
        assertEquals(0, store.archiveReportOutboxStats().total)
        assertTrue(enqueueViewedThreadArchiveReport(store, url, liveFetch = true, nowEpochMillis = 1L, onEnqueued = null))
        assertEquals(1, store.archiveReportOutboxStats().pendingOrRetry)
    }
}
