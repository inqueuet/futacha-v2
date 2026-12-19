package com.valoser.futacha.shared.util

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.picker.AndroidPhotoLibrary
import com.valoser.futacha.shared.ui.picker.photoLibrarySaveAvailable

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPhotoLibraryTest {
    @AfterTest fun reset() { AndroidPhotoLibrary.appContext = null }

    @Test fun offeredOnlyFromApi29WithAnInstalledContext() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertFalse(AndroidPhotoLibrary.isAvailable(28, context)) // decision H: API 26-28 save as a file
        assertFalse(AndroidPhotoLibrary.isAvailable(34, null))
        assertTrue(AndroidPhotoLibrary.isAvailable(29, context))
        assertFalse(photoLibrarySaveAvailable())
        AndroidPhotoLibrary.install(context)
        assertTrue(photoLibrarySaveAvailable())
    }

    @Test fun pendingRowGoesToPicturesOrMovies() {
        val image = AndroidPhotoLibrary.pendingValues("a.png", video = false)
        assertEquals("Pictures/futacha", image.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("image/png", image.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        assertEquals(1, image.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        val video = AndroidPhotoLibrary.pendingValues("b.webm", video = true)
        assertEquals("Movies/futacha", video.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("video/webm", video.getAsString(MediaStore.MediaColumns.MIME_TYPE))
    }

    @Test fun writesThenClearsPendingAndRemovesTheRowOnFailure() {
        val provider = Robolectric.setupContentProvider(FakeMediaProvider::class.java, MediaStore.AUTHORITY)
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        AndroidPhotoLibrary.insert(resolver, "a.jpg", false) { AndroidPhotoLibrary.Source(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3L) }
        assertEquals(listOf(1, 0), provider.pendingHistory)
        assertEquals(listOf<Byte>(1, 2, 3), provider.file.readBytes().toList())
        assertEquals(0, provider.deleted)

        assertFailsWith<IllegalStateException> {
            AndroidPhotoLibrary.insert(resolver, "b.jpg", false) { error("read failed") }
        }
        assertEquals(1, provider.deleted)
    }

    /**
     * A source that was empty, or ended with a normal end of stream before the size it told, is not published: the
     * pending row is removed. Before, the copy's count was not looked at and an empty or cut picture was published.
     */
    @Test fun anEmptyOrShortSourceIsNotPublished() {
        val provider = Robolectric.setupContentProvider(FakeMediaProvider::class.java, MediaStore.AUTHORITY)
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        for ((bytes, told) in listOf(byteArrayOf() to null, byteArrayOf() to 0L, byteArrayOf(1, 2) to 3L, byteArrayOf(1, 2, 3, 4) to 3L)) {
            val before = provider.deleted
            val refused = assertFailsWith<ShortCopyException>("${bytes.size} of $told") {
                AndroidPhotoLibrary.insert(resolver, "a.jpg", false) { AndroidPhotoLibrary.Source(ByteArrayInputStream(bytes), told) }
            }
            assertEquals("写真に保存できませんでした（ファイルが空か、途中で切れています）", refused.message, "the message the person sees")
            assertEquals(before + 1, provider.deleted, "the row of ${bytes.size} of $told is removed")
            assertEquals(1, provider.pendingHistory.last(), "never published")
        }
        // A source that told no size is whole at any size but empty.
        AndroidPhotoLibrary.insert(resolver, "b.jpg", false) { AndroidPhotoLibrary.Source(ByteArrayInputStream(byteArrayOf(5)), null) }
        assertEquals(0, provider.pendingHistory.last())
    }

    // Audit 74: a publish that changed no row was reported as saved, with the picture left pending.
    @Test fun aPublishThatChangesNoRowIsAFailureAndRemovesTheRow() {
        val provider = Robolectric.setupContentProvider(FakeMediaProvider::class.java, MediaStore.AUTHORITY)
        provider.updatedRows = 0
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        assertFailsWith<IllegalStateException> {
            AndroidPhotoLibrary.insert(resolver, "a.jpg", false) { AndroidPhotoLibrary.Source(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3L) }
        }
        assertEquals(1, provider.deleted)
    }

    /** Audit 1: a content:// source names no extension; the provider's type supplies it. */
    @Test fun aContentSourceTakesItsExtensionFromTheProviderType() {
        assertEquals("1234.png", AndroidPhotoLibrary.contentDisplayName("1234", "image/png", video = false))
        assertEquals("image/png", AndroidPhotoLibrary.mimeTypeFor(AndroidPhotoLibrary.contentDisplayName("1234", "image/png", false), false))
        assertEquals("a.jpg", AndroidPhotoLibrary.contentDisplayName("a.jpg", "image/png", video = false))
        assertEquals("clip.mp4", AndroidPhotoLibrary.contentDisplayName("clip", "video/mp4", video = true))
        // Unknown or missing type: a default extension the gallery accepts.
        assertEquals("futacha.jpg", AndroidPhotoLibrary.contentDisplayName(null, null, video = false))
        assertEquals("v.mp4", AndroidPhotoLibrary.contentDisplayName("v", "application/octet-stream", video = true))
    }

    /** Audit 2: a local file without an extension gets one too, from its bytes. */
    @Test fun aFileSourceGetsAnExtension() {
        val dir = java.nio.file.Files.createTempDirectory("photo").toFile()
        val png = File(dir, "1234").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10, 0)) }
        assertEquals("1234.png", AndroidPhotoLibrary.fileDisplayName(png, video = false))
        val named = File(dir, "a.webp").apply { writeBytes(byteArrayOf(1)) }
        assertEquals("a.webp", AndroidPhotoLibrary.fileDisplayName(named, video = false))
        assertEquals("clip.mp4", AndroidPhotoLibrary.fileDisplayName(File(dir, "clip"), video = true))
        assertEquals("x.jpg", AndroidPhotoLibrary.fileDisplayName(File(dir, "x"), video = false))
    }
}

class FakeMediaProvider : ContentProvider() {
    val pendingHistory = mutableListOf<Int>()
    var deleted = 0
    /** Rows the publish (IS_PENDING 0) changes. */
    var updatedRows = 1
    val file: File by lazy { File.createTempFile("media", ".bin") }
    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        pendingHistory += values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
        return Uri.withAppendedPath(uri, "1")
    }
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int {
        pendingHistory += values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING); return updatedRows
    }
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int { deleted++; return 1 }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null

}
