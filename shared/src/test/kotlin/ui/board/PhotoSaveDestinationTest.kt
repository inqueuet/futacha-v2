package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.*
import kotlin.test.*
import org.junit.Rule

class PhotoSaveDestinationTest {
    @get:Rule val never = NeverCalled()

    private fun fileSystem(): FileSystem = object : FileSystem by InMemoryFileSystem() {
        // This fake stores relative writes at its root, without a platform Documents prefix.
        override suspend fun resolveSavedFile(base: SaveLocation, relativePath: String): Result<String> =
            Result.success((base as SaveLocation.Path).path.trimEnd('/') + "/" + relativePath)
    }

    @Test fun permissionRefusalDoesNotReadMediaOrCreateAnExport() = runBlocking {
        val fs=fileSystem()
        FakeHttp(HttpStack.OkHttp) { never("must not download") }.use { client ->
            assertFailsWith<IllegalStateException> {
                saveMediaToPhotos("https://may.2chan.net/b/src/test.png",client.http,fs,
                    requestPermission={error("denied")}, saveFile={_,_->never("must not save")})
            }
            assertFalse(fs.exists("photo_export"))
        }
    }
    @Test fun photosReceivesOriginalBytesAndCompletionAlwaysCleansOnlyTemporaryCopy() = runBlocking {
        for(fail in listOf(false,true)) {
            val fs=fileSystem()
            val original=byteArrayOf(1,2,3,4)
            fs.writeBytes("/source/original.png",original).getOrThrow()
            var exported:String?=null
            FakeHttp(HttpStack.OkHttp) { error("local media must not download") }.use { client ->
                val result=runCatching {
                    saveMediaToPhotos("/source/original.png",client.http,fs,requestPermission={},saveFile={path,video->
                        exported=path
                        assertFalse(video)
                        assertContentEquals(original,fs.readBytes(path).getOrThrow())
                        if(fail) error("unsupported format")
                    })
                }
                assertEquals(fail,result.isFailure, result.exceptionOrNull()?.stackTraceToString())
                assertNotNull(exported)
                assertFalse(fs.exists(exported!!))
                assertContentEquals(original,fs.readBytes("/source/original.png").getOrThrow())
            }
        }
    }

    /**
     * A process killed during an export never ran its `finally`: the first export of the next process removes what it
     * left, and nothing else (another file of the folder, or a session of this process still in use).
     */
    @Test fun theFirstExportOfAProcessRemovesWhatAKilledOneLeftButNoSessionInUse() = runBlocking {
        val fs = fileSystem()
        val left = "photo_export/0f0e0d0c-0b0a-4909-8807-060504030201"
        fs.writeBytes("$left/export.png", byteArrayOf(9)).getOrThrow()
        fs.writeBytes("photo_export/notes.txt", byteArrayOf(7)).getOrThrow()
        fs.writeBytes("/source/a.png", byteArrayOf(1)).getOrThrow()
        fs.writeBytes("/source/b.png", byteArrayOf(2)).getOrThrow()
        val nextProcess = com.valoser.futacha.shared.util.AbandonedSessions.photoExportSessions()
        FakeHttp(HttpStack.OkHttp) { error("local media must not download") }.use { client ->
            var inner: String? = null
            saveMediaToPhotos("/source/a.png", client.http, fs, requestPermission = {}, sessions = nextProcess, saveFile = { outer, _ ->
                assertFalse(fs.exists(left), "the killed export's folder is gone before this one is made")
                // A second export while this one is in use: it never sweeps again, so this one's file stays.
                saveMediaToPhotos("/source/b.png", client.http, fs, requestPermission = {}, sessions = nextProcess, saveFile = { path, _ ->
                    inner = path
                    assertContentEquals(byteArrayOf(1), fs.readBytes(outer).getOrThrow())
                })
                assertContentEquals(byteArrayOf(1), fs.readBytes(outer).getOrThrow(), "the export in use keeps its file")
            })
            assertNotNull(inner)
            assertContentEquals(byteArrayOf(7), fs.readBytes("photo_export/notes.txt").getOrThrow(), "not a session: kept")
            assertEquals(listOf("notes.txt"), fs.listFiles("photo_export").map { it.substringAfterLast('/') })
        }
    }
}
