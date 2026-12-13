package com.valoser.futacha.shared.ui.toshiaki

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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A font replaced from TTF to OTF and cancelled before its name is saved: the new file is taken back out, so the old
 * font stays with its name. The taking out used to be cancelled too. Once named, a cancelled removal of the old file
 * leaves it behind, and the font the name points to is the new one.
 */
class CustomFontCancelledReplaceTest {
    @Test
    fun aReplaceCancelledBeforeItIsNamedLeavesTheOldFont() = runBlocking {
        val base = InMemoryFileSystem()
        val (ttf, otf) = TOSHIAKI_CUSTOM_FONT_CANDIDATES
        base.writeBytes(ttf, byteArrayOf(1)).getOrThrow()
        val naming = CompletableDeferred<Unit>()
        // Like the real one, whose delete switches to the IO threads: a cancelled caller cannot delete anything.
        val fileSystem = object : FileSystem by base {
            override suspend fun delete(path: String): Result<Unit> {
                currentCoroutineContext().ensureActive()
                return base.delete(path)
            }
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            replaceCompatCustomFontFile(fileSystem, "otf", byteArrayOf(2)) {
                naming.complete(Unit)
                awaitCancellation()
            }
        }
        naming.await()
        job.cancel()
        job.join()
        assertTrue(base.exists(ttf), "the font in use stays")
        assertFalse(base.exists(otf), "the new file is taken back out")
        assertEquals(ttf, sharedCustomFontFile(base, "old.ttf"))
    }

    @Test
    fun aRemovalCancelledAfterItIsNamedLoadsTheNewFont() = runBlocking {
        val base = InMemoryFileSystem()
        val (ttf, otf) = TOSHIAKI_CUSTOM_FONT_CANDIDATES
        base.writeBytes(ttf, byteArrayOf(1)).getOrThrow()
        val fileSystem = object : FileSystem by base {
            override suspend fun delete(path: String): Result<Unit> =
                if (path == ttf) Result.failure(java.io.IOException("refused")) else base.delete(path)
        }
        replaceCompatCustomFontFile(fileSystem, "otf", byteArrayOf(2)) {}
        assertTrue(base.exists(ttf), "the old file is left behind")
        assertEquals(otf, sharedCustomFontFile(base, "new.otf"), "the name points to the new font")
    }
}
