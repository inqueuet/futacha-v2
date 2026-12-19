package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.ui.board.enqueueViewedThreadArchiveReport
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "閲覧スレ通知" is the person's permission, and the store is its one owner (CLAUDE.md, owners 1; asynchronous 3): a view
 * or a run takes the switch's ticket when it starts, and a thread is noted, or a batch claimed, only while that ticket is
 * still the current one, checked in the same transaction. Before, the thread screens noted with the switch as their copy of
 * the settings had it before the fetch, so a thread viewed while the switch was being turned off went in all the same,
 * and the next run sent it.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ArchiveReportSwitchTicketTest {
    private val url = "https://may.2chan.net/b/res/1.htm"
    private val key = ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY

    private fun withStore(block: suspend (AndroidCompatibilityStore) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("archive-report-switch").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            block(store)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    @Test fun aSwitchNeverSetOrOffGivesNoTicket() = withStore { store ->
        assertNull(store.archiveReportTicket())
        store.savePreference(key, "OFF")
        assertNull(store.archiveReportTicket())
        store.savePreference(key, "ON")
        assertNotNull(store.archiveReportTicket())
    }

    @Test fun aViewBegunBeforeTheSwitchWentOffNotesNothing() = withStore { store ->
        store.savePreference(key, "ON")
        val ticket = checkNotNull(store.archiveReportTicket())
        store.savePreference(key, "OFF")
        val queued = store.enqueueArchiveReport(url, 1_000L, ticket)
        assertFalse(queued.inserted)
        assertEquals(0, queued.sendableCount)
        assertEquals(0, store.archiveReportOutboxStats().total)
    }

    @Test fun offAndOnAgainInBetweenStillNotesNothingOfTheEarlierView() = withStore { store ->
        store.savePreference(key, "ON")
        val ticket = checkNotNull(store.archiveReportTicket())
        store.savePreference(key, "OFF")
        store.savePreference(key, "ON")
        assertFalse(store.archiveReportTicketCurrent(ticket))
        assertFalse(store.enqueueArchiveReport(url, 1_000L, ticket).inserted)
        assertEquals(0, store.archiveReportOutboxStats().total)
        // A view begun now notes.
        assertTrue(store.enqueueArchiveReport(url, 1_000L, checkNotNull(store.archiveReportTicket())).inserted)
    }

    @Test fun theSwitchWrittenWithOtherSettingsAtOnceMakesTheTicketStaleToo() = withStore { store ->
        store.savePreference(key, "ON")
        val ticket = checkNotNull(store.archiveReportTicket())
        store.savePreferences(mapOf(key to "OFF", "compat.some.other" to "1"))
        store.savePreferences(mapOf(key to "ON"))
        assertFalse(store.enqueueArchiveReport(url, 1_000L, ticket).inserted)
        assertEquals(0, store.archiveReportOutboxStats().total)
    }

    @Test fun anEraseOfTheReportsInBetweenNotesNothingOfTheEarlierView() = withStore { store ->
        store.savePreference(key, "ON")
        val ticket = checkNotNull(store.archiveReportTicket())
        store.clearArchiveReportOutbox()
        assertFalse(store.enqueueArchiveReport(url, 1_000L, ticket).inserted)
        assertEquals(0, store.archiveReportOutboxStats().total)
    }

    /** What counts as the latest is the switch's value: saving it unchanged, or saving other settings, is no new decision. */
    @Test fun savingTheSwitchUnchangedOrOtherSettingsKeepsTheTicket() = withStore { store ->
        store.savePreference(key, "ON")
        val ticket = checkNotNull(store.archiveReportTicket())
        store.savePreference(key, "ON")
        store.savePreference("compat.some.other", "2")
        store.savePreferences(mapOf(key to "ON", "compat.some.other" to "3"))
        assertTrue(store.archiveReportTicketCurrent(ticket))
        assertTrue(store.enqueueArchiveReport(url, 1_000L, ticket).inserted)
    }

    @Test fun nothingIsClaimedWhileTheSwitchIsOff() = withStore { store ->
        store.savePreference(key, "ON")
        assertTrue(store.enqueueArchiveReport(url, 1_000L, checkNotNull(store.archiveReportTicket())).inserted)
        store.savePreference(key, "OFF")
        val due = 1_000L + ARCHIVE_REPORT_SEND_DELAY_MILLIS
        assertNull(store.claimArchiveReportBatch(due, "12345678-off"))
        store.savePreference(key, "ON")
        assertNotNull(store.claimArchiveReportBatch(due, "12345678-on"))
    }

    /** A batch a run found the switch off for goes back unsent, with no attempt counted, and is the first one again. */
    @Test fun aReleasedBatchGoesBackUnsentAndUncounted() = withStore { store ->
        store.savePreference(key, "ON")
        assertTrue(store.enqueueArchiveReport(url, 1_000L, checkNotNull(store.archiveReportTicket())).inserted)
        val due = 1_000L + ARCHIVE_REPORT_SEND_DELAY_MILLIS
        val batch = checkNotNull(store.claimArchiveReportBatch(due, "12345678-first"))
        assertEquals(1, store.releaseArchiveReportBatch(batch.payload.requestId, due))
        assertEquals(1, store.archiveReportOutboxStats().pendingOrRetry)
        val again = checkNotNull(store.claimArchiveReportBatch(due, "12345678-again"))
        assertEquals(batch.attemptCount, again.attemptCount)
        assertEquals(batch.payload.urls, again.payload.urls)
    }

    @Test fun theTicketOutlivesARestartWhileTheSwitchIsUnchanged() = runBlocking<Unit> {
        val root = Files.createTempDirectory("archive-report-switch-restart").toFile()
        try {
            var store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            store.savePreference(key, "ON")
            store.savePreference(key, "OFF")
            store.savePreference(key, "ON")
            val ticket = checkNotNull(store.archiveReportTicket())
            store.close()
            store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            assertTrue(store.archiveReportTicketCurrent(ticket))
            store.savePreference(key, "OFF")
            store.close()
            store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            store.savePreference(key, "ON")
            // A generation goes on counting across a restart: an earlier ticket never becomes current again.
            assertFalse(store.archiveReportTicketCurrent(ticket))
            store.close()
        } finally {
            root.deleteRecursively()
        }
    }

    /** The thread screens' helper: the switch turned off after the view took its ticket, before the note. */
    @Test fun theScreensHelperNotesNothingWhenTheSwitchWentOffDuringTheView() = withStore { store ->
        store.savePreference(key, "ON")
        val offDuringTheView = object : ClassicStore by store {
            override suspend fun archiveReportTicket(): ArchiveReportTicket? =
                store.archiveReportTicket().also { store.savePreference(key, "OFF") }
        }
        val told = mutableListOf<Int>()
        assertFalse(enqueueViewedThreadArchiveReport(offDuringTheView, url, liveFetch = true, nowEpochMillis = 1L) { told += it })
        assertEquals(0, store.archiveReportOutboxStats().total)
        assertTrue(told.isEmpty())
    }
}
