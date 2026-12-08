package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class AndroidFileSystemSavedStreamTest {
    // Audit 25: a file in a save location is streamed in pieces, not handed over as one array.
    @Test
    fun aFileInAFolderLocationIsStreamedInPieces() = runBlocking {
        val root = Files.createTempDirectory("futacha-stream").toFile()
        try {
            val payload = ByteArray(300_000) { (it % 241).toByte() }
            File(root, "one/videos").mkdirs()
            File(root, "one/videos/1.mp4").writeBytes(payload)
            val fileSystem = AndroidFileSystem(ApplicationProvider.getApplicationContext())
            val out = ByteArrayOutputStream()
            var reads = 0
            fileSystem.readByteStream(SaveLocation.Path(root.absolutePath), "one/videos/1.mp4") { source ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val count = source.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    out.write(buffer, 0, count); reads++
                }
            }.getOrThrow()

            assertContentEquals(payload, out.toByteArray())
            assertTrue(reads > 1)
        } finally {
            root.deleteRecursively()
        }
    }
}
