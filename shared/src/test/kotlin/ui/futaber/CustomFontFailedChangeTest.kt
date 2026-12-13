package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.ui.futaber.mht.MhtTestFileSystem
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared font's file and the setting that names it change together: when the setting cannot be saved, the files
 * are put back as they were (the new file used to stay under the old name, and a reset lost the font).
 */
class CustomFontFailedChangeTest {
    private val failingStore = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, _ ->
        if (method.name == "savePreference") error("simulated settings failure")
        error(method.name)
    } as ClassicStore

    private val ttf = "private/compat_font/font.ttf"
    private val otf = "private/compat_font/font.otf"

    @Test
    fun aSaveThatFailsKeepsTheOldFile() = runBlocking<Unit> {
        val fs = MhtTestFileSystem()
        fs.writeBytes(ttf, byteArrayOf(1)).getOrThrow()
        assertTrue(futaberSaveCustomFont(failingStore, fs, ImageData(byteArrayOf(2), "new.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isFailure)
        assertContentEquals(byteArrayOf(1), fs.readBytes(ttf).getOrThrow())

        // Another extension: the new file goes and the old one is back.
        assertTrue(futaberSaveCustomFont(failingStore, fs, ImageData(byteArrayOf(3), "new.otf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isFailure)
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
        assertTrue(futaberSaveCustomFont(failingStore, fs, ImageData(byteArrayOf(2), "new.ttf"), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).isFailure)
        assertFalse(fs.exists(ttf))
    }
}
