package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiCustomFontRevision
import com.valoser.futacha.shared.ui.toshiaki.toshiakiTypography
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.assertNotEquals

/** ふたばー風 B6：メディアのみ保存とカスタムフォントの拡張（どちらも既定ON、F-B1）、共通フォントの書き込み。 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutaberCustomFontTest {
    @Test
    fun bothExtensionsAreOnByDefaultAndReadTheirOwnKeys() {
        val defaults = FutaberDisplaySettings.from(emptyMap())
        assertTrue(defaults.extMediaOnlySave) // F-B1: on from the start
        assertTrue(defaults.extCustomFont)
        val off = FutaberDisplaySettings.from(mapOf("compat.futaber.ext.mediaOnlySave" to "OFF", "compat.futaber.ext.customFont" to "OFF"))
        assertFalse(off.extMediaOnlySave || off.extCustomFont)
        val on = FutaberDisplaySettings.from(mapOf(
            "compat.futaber.ext.mediaOnlySave" to "ON", "compat.futaber.ext.customFont" to "ON"
        ))
        assertTrue(on.extMediaOnlySave)
        assertTrue(on.extCustomFont)
        assertEquals("compat.futaber.ext.mediaOnlySave", FutaberSettingKeys.EXT_MEDIA_ONLY_SAVE)
        assertEquals("compat.futaber.ext.customFont", FutaberSettingKeys.EXT_CUSTOM_FONT)
    }

    @Test
    fun withoutAFontTheTypographyIsTheSameObjectAndWithOneEveryRoleTakesIt() {
        val base = Typography()
        assertSame(base, toshiakiTypography(null, base))
        val font = FontFamily.Serif
        val themed = toshiakiTypography(font, base)
        assertEquals(font, themed.bodyLarge.fontFamily)
        assertEquals(font, themed.labelSmall.fontFamily)
        assertEquals(base.bodyLarge.fontSize, themed.bodyLarge.fontSize)
        assertEquals(base.bodyLarge.lineHeight, themed.bodyLarge.lineHeight)
    }

    @Test
    fun theSharedFontNameIsReadFromTheSharedKey() {
        assertEquals("compat.design.dummyCustomFont", FUTABER_CUSTOM_FONT_PREFERENCE_KEY)
        assertNull(futaberCustomFontName(emptyMap()))
        assertNull(futaberCustomFontName(mapOf(FUTABER_CUSTOM_FONT_PREFERENCE_KEY to "デフォルト")))
        assertEquals("a.ttf", futaberCustomFontName(mapOf(FUTABER_CUSTOM_FONT_PREFERENCE_KEY to "a.ttf")))
    }

    @Test
    fun aPickedFontReplacesTheSharedFileAndResetRemovesIt() = runBlocking {
        val directory = Files.createTempDirectory("futaber-font").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            store.initialize()
            assertTrue(futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(1, 2), "One.OTF"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            assertTrue(File(directory, "private/compat_font/font.otf").isFile)
            assertTrue(futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(3), "two.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            // Only the last choice is kept, so the start of the app cannot pick a stale file.
            assertEquals(listOf("font.ttf"), File(directory, "private/compat_font").list()?.toList())
            assertEquals("two.ttf", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY))
            assertTrue(futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(4), "notes.txt"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isFailure)
            assertEquals("two.ttf", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY))
            assertTrue(futaberResetCustomFont(store, fileSystem, com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            assertFalse(File(directory, "private/compat_font").exists())
            assertEquals("デフォルト", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY))
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    /**
     * A font asked for first and made last (still being read when リセット or another font was chosen) is dropped: what
     * was asked for last stays. Before, the earlier font finished after the reset and came back.
     */
    @Test
    fun onlyTheNewestFontChangeAskedForIsMade() = runBlocking {
        val directory = Files.createTempDirectory("futaber-font-order").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            store.initialize()
            val earlier = com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()
            val reset = com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()
            assertEquals(true, futaberResetCustomFont(store, fileSystem, reset).getOrThrow())
            assertEquals(false, futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(1), "late.ttf"), earlier).getOrThrow())
            assertFalse(File(directory, "private/compat_font").exists(), "the reset stays")
            assertEquals("デフォルト", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY))
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    /**
     * A change waiting behind a slow one (a slow disk) is dropped as soon as a newer change is asked for, without waiting
     * for the slow one to end; the newest is made once it ends. Before, the waiting change waited for the slow one
     * only to find it was no longer wanted, and nothing could end that wait.
     */
    @Test
    fun aChangeWaitingBehindASlowOneEndsWhenANewerIsAsked() = runBlocking {
        val directory = Files.createTempDirectory("futaber-font-wait").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        val slowWrite = kotlinx.coroutines.CompletableDeferred<Unit>()
        val writing = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : FileSystem by fileSystem {
            override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> {
                writing.complete(Unit)
                slowWrite.await()
                return fileSystem.writeBytes(path, bytes)
            }
        }
        try {
            store.initialize()
            val first = launch(kotlinx.coroutines.Dispatchers.Default) {
                futaberSaveCustomFont(store, slow, ImageData(byteArrayOf(1), "first.ttf"),
                    com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).getOrThrow()
            }
            writing.await()
            val waiting = async(kotlinx.coroutines.Dispatchers.Default) {
                futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(2), "waiting.ttf"),
                    com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).getOrThrow()
            }
            kotlinx.coroutines.delay(100)
            val newest = com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()
            val dropped = kotlinx.coroutines.withTimeoutOrNull(5_000) { waiting.await() }
            assertEquals(false, dropped, "the waiting change ends before the slow one does")
            slowWrite.complete(Unit)
            first.join()
            assertEquals(true, futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(3), "newest.ttf"), newest).getOrThrow())
            assertEquals("newest.ttf", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY))
        } finally {
            slowWrite.complete(Unit)
            store.close()
            directory.deleteRecursively()
        }
    }

    /**
     * A change whose files to put back are still being read (a slow disk, large fonts) is dropped as soon as a newer change
     * is asked for, with nothing changed: that read ran to the end where nothing could stop it, and the change was then
     * made although it was no longer the newest.
     */
    @Test
    fun aChangeStillReadingWhatToPutBackEndsWhenANewerIsAsked() = runBlocking {
        val directory = Files.createTempDirectory("futaber-font-read").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        val slowRead = kotlinx.coroutines.CompletableDeferred<Unit>()
        val reading = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : FileSystem by fileSystem {
            override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> {
                reading.complete(Unit)
                slowRead.await()
                return fileSystem.readByteStream(path, block)
            }
        }
        try {
            store.initialize()
            assertTrue(futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(1), "kept.ttf"),
                com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            val older = async(kotlinx.coroutines.Dispatchers.Default) {
                futaberSaveCustomFont(store, slow, ImageData(byteArrayOf(2), "older.ttf"),
                    com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).getOrThrow()
            }
            reading.await()
            val newest = com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()
            val dropped = kotlinx.coroutines.withTimeoutOrNull(5_000) { older.await() }
            assertEquals(false, dropped, "the older change ends while its read is still held")
            assertEquals("kept.ttf", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY), "nothing was changed")
            assertEquals(true, futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(3), "newest.ttf"), newest).getOrThrow())
            assertEquals("newest.ttf", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY))
        } finally {
            slowRead.complete(Unit)
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun aFailedCopyKeepsTheFontInUse() = runBlocking {
        val directory = Files.createTempDirectory("futaber-font-fail").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            store.initialize()
            assertTrue(futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(1, 2), "old.otf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            // The copy of the next font fails (a full disk, say): the old file was deleted before it was written.
            val failingWrite = object : FileSystem by fileSystem {
                override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
                    if (path.startsWith("private/compat_font/")) Result.failure(java.io.IOException("disk full"))
                    else fileSystem.writeBytes(path, bytes)
            }
            assertTrue(futaberSaveCustomFont(store, failingWrite, ImageData(byteArrayOf(9), "new.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isFailure)
            assertTrue(futaberSaveCustomFont(store, failingWrite, ImageData(byteArrayOf(9), "new.otf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isFailure)
            assertEquals(listOf("font.otf"), File(directory, "private/compat_font").list()?.toList())
            assertEquals(listOf<Byte>(1, 2), File(directory, "private/compat_font/font.otf").readBytes().toList())
            assertEquals("old.otf", store.loadPreference(FUTABER_CUSTOM_FONT_PREFERENCE_KEY))
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun replacingTheFontWithOneOfTheSameExtensionTellsTheLoadersToReadItAgain() = runBlocking {
        val directory = Files.createTempDirectory("futaber-font-revision").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            store.initialize()
            assertTrue(futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(1), "a.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            val first = ToshiakiCustomFontRevision.value.value
            // The same path ("font.ttf") holds another font now; a loader keyed on the path alone kept the old one.
            assertTrue(futaberSaveCustomFont(store, fileSystem, ImageData(byteArrayOf(2, 3), "b.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            assertNotEquals(first, ToshiakiCustomFontRevision.value.value)
            assertEquals(listOf<Byte>(2, 3), File(directory, "private/compat_font/font.ttf").readBytes().toList())
            val beforeReset = ToshiakiCustomFontRevision.value.value
            assertTrue(futaberResetCustomFont(store, fileSystem, com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isSuccess)
            assertNotEquals(beforeReset, ToshiakiCustomFontRevision.value.value)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }
}
