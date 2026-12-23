package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.ui.futaber.mht.MhtTestFileSystem
import com.valoser.futacha.shared.ui.toshiaki.testFont
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared font's file and the setting that names it change together: when the setting cannot be saved, the files
 * are put back as they were (the new file used to stay under the old name, and a reset lost the font).
 */
class CustomFontFailedChangeTest {
    private val failingStore = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, _ ->
        when (method.name) {
            // Without an answer here the change ended before it wrote anything, and these tests passed on that failure.
            "loadPreference" -> "old.ttf"
            "savePreference" -> error("simulated settings failure")
            else -> error(method.name)
        }
    } as ClassicStore

    private val ttf = "private/compat_font/font.ttf"
    private val otf = "private/compat_font/font.otf"

    @Test
    fun aSaveThatFailsKeepsTheOldFile() = runBlocking<Unit> {
        val fs = MhtTestFileSystem()
        fs.writeBytes(ttf, byteArrayOf(1)).getOrThrow()
        assertEquals("simulated settings failure", futaberSaveCustomFont(failingStore, fs, ImageData(testFont(2), "new.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).exceptionOrNull()?.message)
        assertContentEquals(byteArrayOf(1), fs.readBytes(ttf).getOrThrow())

        // Another extension: the new file goes and the old one is back.
        assertEquals("simulated settings failure", futaberSaveCustomFont(failingStore, fs, ImageData(testFont(3), "new.otf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).exceptionOrNull()?.message)
        assertContentEquals(byteArrayOf(1), fs.readBytes(ttf).getOrThrow())
        assertFalse(fs.exists(otf))
    }

    @Test
    fun aResetThatFailsKeepsTheFile() = runBlocking<Unit> {
        val fs = MhtTestFileSystem()
        fs.writeBytes(ttf, byteArrayOf(1)).getOrThrow()
        assertTrue(futaberResetCustomFont(failingStore, fs, com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isFailure)
        assertContentEquals(byteArrayOf(1), fs.readBytes(ttf).getOrThrow())
    }

    @Test
    fun aSaveWithNoFontBeforeLeavesNoneWhenItFails() = runBlocking<Unit> {
        val fs = MhtTestFileSystem()
        assertEquals("simulated settings failure", futaberSaveCustomFont(failingStore, fs, ImageData(testFont(2), "new.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).exceptionOrNull()?.message)
        assertFalse(fs.exists(ttf))
    }
}
