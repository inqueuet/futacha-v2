package com.valoser.futacha.shared.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Audit 2026-12-08 G23: pictures picked several at once wait in cache/picked_pictures before their location strip, and
 * only the next multiple pick swept them. A pick the process ended left them there until then; the start-up and
 * periodic temp cleanup now sweeps that folder too (only files older than an hour, as the pick's own sweep).
 */
@RunWith(RobolectricTestRunner::class)
class AndroidFileSystemPickedPictureSweepTest {
    @Test
    fun theTempCleanupSweepsPicturesAPickLeftBehind() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, PICKED_PICTURES_DIRECTORY).apply { mkdirs() }
        val left = File(directory, "pick1.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val running = File(directory, "pick2.bin").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        assertTrue(left.setLastModified(System.currentTimeMillis() - 2 * PICKED_PICTURE_STALE_MILLIS))
        try {
            val result = AndroidFileSystem(context).cleanupTempFiles(includeExternalStorage = false)

            assertTrue(result.isSuccess)
            assertFalse(left.exists(), "a picture a killed pick left behind stayed in the cache")
            assertTrue(running.exists(), "a picture of a pick still running was swept")
        } finally {
            directory.deleteRecursively()
        }
    }
}
