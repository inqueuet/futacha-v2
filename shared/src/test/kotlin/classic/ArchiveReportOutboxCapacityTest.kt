package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 2026-12-01 audit 55: at the 5,000-row cap, enqueueing a thread already in the outbox made room first (deleting
 * the oldest unsent row) and then inserted nothing, because the thread id was already there.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ArchiveReportOutboxCapacityTest {
    @Test
    fun reEnqueueingAQueuedThreadAtTheCapDeletesNothing() = runBlocking {
        val root = Files.createTempDirectory("futacha-outbox-cap").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            val now = 1_000_000L
            (1..ARCHIVE_REPORT_MAX_ROWS).forEach { number ->
                assertTrue(store.noteViewed("https://may.2chan.net/b/res/$number.htm", now + number).inserted)
            }
            assertEquals(ARCHIVE_REPORT_MAX_ROWS, store.archiveReportOutboxStats().total)

            val again = store.noteViewed("https://may.2chan.net/b/res/2500.htm", now + 10_000)
            assertFalse(again.inserted)
            assertFalse(again.droppedForCapacity)
            assertEquals(ARCHIVE_REPORT_MAX_ROWS, store.archiveReportOutboxStats().total)

            // A new thread still makes room by dropping the oldest unsent row.
            assertTrue(store.noteViewed("https://may.2chan.net/b/res/9999.htm", now + 10_001).inserted)
            assertEquals(ARCHIVE_REPORT_MAX_ROWS, store.archiveReportOutboxStats().total)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    // Audit 56: every unsent row counted toward the urgent 20, also rows a run could not send yet (in their first
    // delay or backing off), so the urgent run started and took nothing.
    @Test
    fun onlyDueRowsCountTowardTheUrgentSend() = runBlocking {
        val root = Files.createTempDirectory("futacha-outbox-due").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            val now = 1_000_000L
            (1..19).forEach { store.noteViewed("https://may.2chan.net/b/res/$it.htm", now) }
            // Still in their first delay: none can be sent yet, though all twenty wait.
            val fresh = store.noteViewed("https://may.2chan.net/b/res/20.htm", now)
            assertEquals(0, fresh.dueCount)
            assertEquals(20, fresh.sendableCount)
            // Once the delay has passed, they count (the row added now is still in its own delay).
            val later = now + ARCHIVE_REPORT_SEND_DELAY_MILLIS
            assertEquals(20, store.noteViewed("https://may.2chan.net/b/res/21.htm", later).dueCount)
            // A batch sent and deferred by the server waits for its time again and stops counting.
            val batch = requireNotNull(store.claimArchiveReportBatch(later, "12345678-due"))
            store.markArchiveReportRetry(batch.payload.requestId, later + 3_600_000L, "http_503")
            val afterRetry = store.noteViewed("https://may.2chan.net/b/res/22.htm", later + ARCHIVE_REPORT_SEND_DELAY_MILLIS)
            assertEquals(1, afterRetry.dueCount)
            assertEquals(22, afterRetry.sendableCount)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    // Audit 59: the expired finalized rows were deleted, then this thread's own expired row was deleted again. One
    // delete still clears both this thread's row (so it can be queued again) and the others.
    @Test
    fun oneDeleteOfExpiredRowsStillLetsTheThreadBeQueuedAgain() = runBlocking {
        val root = Files.createTempDirectory("futacha-outbox-expired").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            val now = 1_000_000L
            store.noteViewed("https://may.2chan.net/b/res/1.htm", now)
            store.noteViewed("https://may.2chan.net/b/res/2.htm", now)
            val sentAt = now + ARCHIVE_REPORT_SEND_DELAY_MILLIS
            val batch = requireNotNull(store.claimArchiveReportBatch(sentAt, "12345678-sent"))
            store.markArchiveReportAccepted(batch.payload.requestId, sentAt)
            assertFalse(store.noteViewed("https://may.2chan.net/b/res/1.htm", sentAt + 1).inserted)

            val expired = sentAt + ARCHIVE_REPORT_RETENTION_MILLIS
            assertTrue(store.noteViewed("https://may.2chan.net/b/res/1.htm", expired).inserted)
            assertEquals(1, store.archiveReportOutboxStats().total)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aBatchStillBeingSentIsNotTakenBackBeforeItsTime() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-outbox-sending").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            val now = 1_000_000L
            store.noteViewed("https://may.2chan.net/b/res/1.htm", now)
            val sentAt = now + ARCHIVE_REPORT_SEND_DELAY_MILLIS
            requireNotNull(store.claimArchiveReportBatch(sentAt, "12345678-sending"))
            val stale = generateSequence(sentAt) { it + 1_000L }
                .first { com.valoser.futacha.shared.classic.archiveReportStaleCutoffEpochMillis(it) >= sentAt }
            assertEquals(0, store.recoverStaleArchiveReports(sentAt))
            assertEquals(0, store.recoverStaleArchiveReports(stale - 1_000L))
            assertEquals(1, store.recoverStaleArchiveReports(stale))
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    // Audit 60: a sending row without a start time was never taken back by the stale recovery.
    @Test
    fun aSendingRowWithoutAStartTimeIsTakenBack() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-outbox-nostart").toFile()
        val fileSystem = JvmFileSystem(root)
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "compat-" + fileSystem.resolveAbsolutePath("").hashCode().toUInt().toString(16) + ".db"
        var store = androidCompatibilityStore(fileSystem)
        try {
            store.initialize()
            val now = 1_000_000L
            store.noteViewed("https://may.2chan.net/b/res/1.htm", now)
            val sentAt = now + ARCHIVE_REPORT_SEND_DELAY_MILLIS
            requireNotNull(store.claimArchiveReportBatch(sentAt, "12345678-lost"))
            store.close()
            android.database.sqlite.SQLiteDatabase.openDatabase(
                context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
            ).use { it.execSQL("UPDATE archive_report_outbox SET sending_started_at=NULL") }
            store = androidCompatibilityStore(fileSystem)
            store.initialize()

            val later = sentAt + 24L * 60L * 60L * 1_000L
            assertEquals(1, store.recoverStaleArchiveReports(later))
            assertEquals(1, store.archiveReportOutboxStats().pendingOrRetry)
            kotlin.test.assertNotNull(store.claimArchiveReportBatch(later, "12345678-again"))
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }
}

/** Notes [url] as a view with the archive reports' switch on: the switch is turned on (when not yet) and its ticket taken. */
private suspend fun com.valoser.futacha.shared.classic.ClassicStore.noteViewed(
    url: String,
    nowEpochMillis: Long,
): com.valoser.futacha.shared.classic.ArchiveReportEnqueueResult {
    val key = com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
    if (loadPreference(key) != "ON") savePreference(key, "ON")
    return enqueueArchiveReport(url, nowEpochMillis, checkNotNull(archiveReportTicket()))
}
