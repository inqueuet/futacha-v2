package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Android start-up step for chosen documents, on the app's real folder of copies. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChosenDocumentAndroidTest {
    /**
     * A write killed while copying leaves copies and no record. The start-up step returned early when no record was
     * left, so such copies were never swept and took room for good.
     */
    @Test fun copiesWithNoRecordAreSweptAtStartEvenWithNoRecordsAtAll() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val folder = File(context.filesDir, "chosen-document-keep").apply { mkdirs() }
        val earlier = File(folder, "kept-1-2.$EARLIER.keep").apply { writeBytes(ByteArray(1_000)) }
        val half = File(folder, "kept-1-2.record.part").apply { writeBytes(ByteArray(10)) }
        assertTrue(recoverChosenDocuments(context).isSuccess)
        assertFalse(earlier.exists(), "a copy with no record was left")
        assertFalse(half.exists(), "a half-written record was left")
    }

    /**
     * A write killed after its record, settled at the next start: only the grant bits that write said it added go back,
     * and a record of the version before (which did not say) gives back none. Before, both bits went back, also those
     * held before the write (another mode's read of the same document).
     */
    @Test fun theNextStartGivesBackOnlyTheBitsTheWriteAdded() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val resolver = context.contentResolver
        val folder = File(context.filesDir, "chosen-document-keep")
        val both = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        for (added in listOf(0, 1, 2, 3, null)) {
            folder.deleteRecursively()
            folder.mkdirs()
            val uri = android.net.Uri.parse("content://com.example.documents/document/$added")
            resolver.takePersistableUriPermission(uri, both)
            // No earlier content, and a document that cannot be opened, waited for past the week: the record is settled.
            File(folder, "w.$EARLIER.keep").writeBytes(ByteArray(0))
            File(folder, "w.$NEW.keep").writeBytes(byteArrayOf(1))
            val record = File(folder, "w.record")
            if (added == null) {
                record.writeText("$uri\nfile.txt")
            } else {
                FileChosenDocumentKeep(context, folder).record("w", uri.toString(), "file.txt", added)
            }
            check(record.setLastModified(System.currentTimeMillis() - CHOSEN_DOCUMENT_RECORD_KEEP_MILLIS - 60_000))
            assertTrue(recoverChosenDocuments(context).isSuccess)
            assertFalse(record.exists(), "added=$added: the record was settled")
            val left = AndroidGrantSystem(resolver).heldFlags(uri.toString())
            assertEquals(both and (added ?: 0).inv(), left, "added=$added: what was held before the write stays")
            resolver.releasePersistableUriPermission(uri, both)
        }
    }
}
