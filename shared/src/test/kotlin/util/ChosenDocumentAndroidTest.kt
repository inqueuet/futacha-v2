package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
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
}
