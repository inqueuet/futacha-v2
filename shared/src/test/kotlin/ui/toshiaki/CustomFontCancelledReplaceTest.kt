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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A font replaced from TTF to OTF and cancelled while the old file is being removed: the new file is taken back out,
 * so the start of the app does not find two fonts and pick the old one. The taking out used to be cancelled too.
 */
class CustomFontCancelledReplaceTest {
    @Test
    fun aCancelledReplaceDoesNotLeaveTwoFonts() = runBlocking {
        val base = InMemoryFileSystem()
        val (ttf, otf) = TOSHIAKI_CUSTOM_FONT_CANDIDATES
        base.writeBytes(ttf, byteArrayOf(1)).getOrThrow()
        val removingOld = CompletableDeferred<Unit>()
        // Like the real one, whose delete switches to the IO threads: a cancelled caller cannot delete anything.
        val fileSystem = object : FileSystem by base {
            override suspend fun delete(path: String): Result<Unit> {
                currentCoroutineContext().ensureActive()
                if (path == ttf) {
                    removingOld.complete(Unit)
                    awaitCancellation()
                }
                return base.delete(path)
            }
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { replaceCompatCustomFontFile(fileSystem, "otf", byteArrayOf(2)) }
        removingOld.await()
        job.cancel()
        job.join()
        assertTrue(base.exists(ttf), "the font in use stays")
        assertFalse(base.exists(otf), "the new file is taken back out")
    }
}
