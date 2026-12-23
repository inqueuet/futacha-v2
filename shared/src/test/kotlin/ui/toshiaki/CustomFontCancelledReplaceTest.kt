package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared font's name is its one commit point: a change failed, cancelled or refused on either side of it leaves the
 * old font under the old name or the new under the new, and the files the name no longer points to go at once or at the
 * next change.
 */
class CustomFontCancelledReplaceTest {
    /** Every other member of the store: none is used by a font change. */
    private object Unused {
        val store = java.lang.reflect.Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, _ ->
            error(method.name)
        } as ClassicStore
    }

    /** The font's name; [onSave] runs before a save is taken (to fail it, or hold it). */
    private class Names(var name: String?, val onSave: suspend (String) -> Unit = {}) : ClassicStore by Unused.store {
        override suspend fun loadPreference(key: String): String? = name.takeIf { key == COMPAT_CUSTOM_FONT_PREFERENCE_KEY }
        override suspend fun savePreference(key: String, value: String) {
            check(key == COMPAT_CUSTOM_FONT_PREFERENCE_KEY)
            onSave(value)
            name = value
        }
    }

    private suspend fun loaded(fs: FileSystem, names: Names): ByteArray? =
        names.name?.let { sharedCustomFontFile(fs, it) }?.let { fs.readBytes(it).getOrNull() }

    private val legacyTtf = TOSHIAKI_CUSTOM_FONT_CANDIDATES.first()

    /** A damaged file took the place of the font in use and was told as set, also under the same name. */
    @Test
    fun aFileThatIsNoWholeFontChangesNothing() = runBlocking {
        assertTrue(isReadableFont(testFont()))
        assertTrue(isReadableFont(testFont(signature = 0x4F54544F)), "OTTO")
        val whole = testFont()
        val damaged = (0 until whole.size).map { whole.copyOf(it) } + listOf(
            testFont(tables = listOf("cmap", "head")), "<html>not found</html>".encodeToByteArray(), ByteArray(4096), byteArrayOf(0x50, 0x4B, 3, 4) + ByteArray(64),
        )
        for (name in listOf("old.ttf", "new.otf")) for (bytes in damaged) {
            val fs = InMemoryFileSystem()
            val names = Names(null)
            setCompatCustomFont(names, fs, "old.ttf", whole)
            assertFailsWith<IllegalArgumentException>("${bytes.size} bytes") { setCompatCustomFont(names, fs, name, bytes) }
            assertEquals("old.ttf", names.name)
            assertTrue(whole.contentEquals(loaded(fs, names)))
        }
    }

    @Test
    fun aChangeCancelledBeforeItIsNamedLeavesTheOldFont() = runBlocking {
        val base = InMemoryFileSystem()
        base.writeBytes(legacyTtf, byteArrayOf(1)).getOrThrow()
        val naming = CompletableDeferred<Unit>()
        // Like the real one, whose delete switches to the IO threads: a cancelled caller cannot delete anything.
        val fileSystem = object : FileSystem by base {
            override suspend fun delete(path: String): Result<Unit> {
                currentCoroutineContext().ensureActive()
                return base.delete(path)
            }
        }
        val names = Names("old.ttf") { naming.complete(Unit); awaitCancellation() }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { setCompatCustomFont(names, fileSystem, "new.otf", byteArrayOf(2), readable = { true }) }
        naming.await()
        job.cancel()
        job.join()
        assertEquals("old.ttf", names.name)
        assertEquals(listOf<Byte>(1), loaded(base, names)?.toList(), "the font in use stays")
        assertFalse(base.exists(customFontFileFor("new.otf")!!), "the new file is taken back out")
    }

    /** The audit's case: old.ttf to new.ttf, the same extension. Before, both were font.ttf and the new file replaced the old. */
    @Test
    fun aFailedNameOfTheSameExtensionKeepsTheOldFontUnderTheOldName() = runBlocking {
        val fs = InMemoryFileSystem()
        fs.writeBytes(legacyTtf, byteArrayOf(1)).getOrThrow()
        val names = Names("old.ttf") { throw java.io.IOException("refused") }
        assertFailsWith<java.io.IOException> { setCompatCustomFont(names, fs, "new.ttf", byteArrayOf(2), readable = { true }) }
        assertEquals("old.ttf", names.name)
        assertEquals(listOf<Byte>(1), loaded(fs, names)?.toList())
        assertFalse(fs.exists(customFontFileFor("new.ttf")!!))
    }

    @Test
    fun aRemovalRefusedAfterItIsNamedLoadsTheNewFontAndTheNextChangeRemovesIt() = runBlocking {
        val base = InMemoryFileSystem()
        base.writeBytes(legacyTtf, byteArrayOf(1)).getOrThrow()
        var refuse = true
        val fileSystem = object : FileSystem by base {
            override suspend fun delete(path: String): Result<Unit> =
                if (refuse && path == legacyTtf) Result.failure(java.io.IOException("refused")) else base.delete(path)
        }
        val names = Names("old.ttf")
        setCompatCustomFont(names, fileSystem, "new.otf", byteArrayOf(2), readable = { true })
        assertTrue(base.exists(legacyTtf), "the old file is left behind")
        assertEquals(listOf<Byte>(2), loaded(base, names)?.toList(), "the name points to the new font")
        refuse = false
        setCompatCustomFont(names, fileSystem, "third.ttf", byteArrayOf(3), readable = { true })
        assertEquals(listOf(customFontFileFor("third.ttf")!!.substringAfterLast('/')), base.listFiles(TOSHIAKI_CUSTOM_FONT_DIRECTORY).map { it.substringAfterLast('/') })
        assertEquals(listOf<Byte>(3), loaded(base, names)?.toList())
    }

    /** The same name chosen again: its file is replaced in one step, and the name stays. */
    @Test
    fun theSameNameChosenAgainReplacesItsFile() = runBlocking {
        val fs = InMemoryFileSystem()
        val names = Names(COMPAT_CUSTOM_FONT_NONE)
        setCompatCustomFont(names, fs, "a.ttf", byteArrayOf(1), readable = { true })
        setCompatCustomFont(names, fs, "a.ttf", byteArrayOf(9), readable = { true })
        assertEquals("a.ttf", names.name)
        assertEquals(listOf<Byte>(9), loaded(fs, names)?.toList())
        assertEquals(1, fs.listFiles(TOSHIAKI_CUSTOM_FONT_DIRECTORY).size)
    }

    /** A reset whose name cannot be saved keeps the font (before, the files went first and the name pointed at nothing). */
    @Test
    fun aResetWhoseNameFailsKeepsTheFont() = runBlocking {
        val fs = InMemoryFileSystem()
        val names = Names(COMPAT_CUSTOM_FONT_NONE)
        setCompatCustomFont(names, fs, "a.ttf", byteArrayOf(1), readable = { true })
        val refusing = Names("a.ttf") { throw java.io.IOException("refused") }
        assertFailsWith<java.io.IOException> { resetCompatCustomFont(refusing, fs) }
        assertEquals("a.ttf", refusing.name)
        assertEquals(listOf<Byte>(1), loaded(fs, refusing)?.toList())
    }

    @Test
    fun aResetSavesTheNameThenRemovesTheFiles() = runBlocking {
        val fs = InMemoryFileSystem()
        val names = Names(COMPAT_CUSTOM_FONT_NONE)
        setCompatCustomFont(names, fs, "a.ttf", byteArrayOf(1), readable = { true })
        resetCompatCustomFont(names, fs)
        assertEquals(COMPAT_CUSTOM_FONT_NONE, names.name)
        assertEquals(emptyList(), fs.listFiles(TOSHIAKI_CUSTOM_FONT_DIRECTORY))
    }
}
