package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import com.valoser.futacha.shared.repository.buildThreadStorageId

class SingleMediaSaveServiceTest {
    @Test
    fun saveMedia_rejectsUnsupportedSchemes() = runBlocking {
        val service = SingleMediaSaveService(
            httpClient = (createClient { error("network should not be used") }),
            fileSystem = InMemoryFileSystem()
        )

        val result = service.saveMedia(
            mediaUrl = "javascript:alert(1)",
            boardId = "b",
            threadId = "777",
            baseDirectory = "manual", whenWritten = {}
        )

        val error = assertFailsWith<IllegalArgumentException> { result.getOrThrow() }
        assertTrue(error.message!!.contains("保存に対応"))
    }

    @Test
    fun saveMedia_savesImageUnderPreviewMediaDirectory_forPathStorage() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val payload = "jpeg-binary".encodeToByteArray()
        val service = SingleMediaSaveService(
            httpClient = (createClient {
                htmlBinaryResponse(
                    body = payload,
                    contentType = "image/jpeg",
                    contentLength = payload.size.toLong()
                )
            }),
            fileSystem = fileSystem
        )

        val result = service.saveMedia(
            mediaUrl = "https://img.2chan.net/src/cat photo.jpg?foo=1",
            boardId = "img",
            threadId = "777",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        val storageId = buildThreadStorageId("img", "777")
        assertEquals(SavedMediaType.IMAGE, result.mediaType)
        assertEquals(payload.size.toLong(), result.byteSize)
        assertTrue(result.relativePath.startsWith("$storageId/preview_media/images/cat_photo_"))
        assertTrue(result.relativePath.endsWith(".jpg"))
        assertTrue(fileSystem.exists("manual/${result.relativePath}"))
    }

    @Test
    fun saveMedia_usesContentTypeFallbackAndTreeUriStorage_forVideos() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val payload = "video-bytes".encodeToByteArray()
        val base = SaveLocation.TreeUri("content://tree/root")
        val service = SingleMediaSaveService(
            httpClient = (createClient {
                htmlBinaryResponse(
                    body = payload,
                    contentType = "video/webm",
                    contentLength = payload.size.toLong()
                )
            }),
            fileSystem = fileSystem
        )

        val result = service.saveMedia(
            mediaUrl = "https://img.2chan.net/bin/download",
            boardId = "img",
            threadId = "888",
            baseSaveLocation = base,
            baseDirectory = "ignored", whenWritten = {}
        ).getOrThrow()

        val storageId = buildThreadStorageId("img", "888")
        assertEquals(SavedMediaType.VIDEO, result.mediaType)
        assertTrue(result.relativePath.startsWith("$storageId/preview_media/videos/download_"))
        assertTrue(result.relativePath.endsWith(".webm"))
        assertTrue(fileSystem.exists(base, result.relativePath))
    }

    @Test
    fun compatibilityManualSaveCanTargetRootOrReadableBatchFolder() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val payload = "image".encodeToByteArray()
        val service = SingleMediaSaveService(
            httpClient = (createClient {
                htmlBinaryResponse(payload, "image/jpeg", payload.size.toLong())
            }),
            fileSystem = fileSystem
        )

        val root = service.saveMedia(
            mediaUrl = "https://may.2chan.net/b/src/123.jpg",
            boardId = "b",
            threadId = "777",
            baseDirectory = "manual",
            storageDirectoryOverride = "",
            useTypeSubdirectory = false, whenWritten = {}
        ).getOrThrow()
        assertTrue('/' !in root.relativePath)
        assertTrue(fileSystem.exists("manual/${root.relativePath}"))

        val folder = buildCompatManualImageFolderName("二次元裏", "長いスレ文", "777")
        val byteProgress = mutableListOf<Pair<Long, Long>>()
        val batched = service.saveMedia(
            mediaUrl = "https://may.2chan.net/b/src/124.jpg",
            boardId = "b",
            threadId = "777",
            baseDirectory = "manual",
            storageDirectoryOverride = folder,
            useTypeSubdirectory = false,
            outputFileNameOverride = "124(1).jpg",
            onProgress = { current, total -> byteProgress += current to total }, whenWritten = {}
        ).getOrThrow()
        assertEquals("二次元裏 長いスレ 777", folder)
        assertEquals("$folder/124(1).jpg", batched.relativePath)
        assertEquals(listOf(payload.size.toLong() to payload.size.toLong()), byteProgress)
        assertTrue(fileSystem.exists("manual/${batched.relativePath}"))
    }

    @Test
    fun saveMedia_ignoresPathSeparatorsInApparentUrlExtension() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val payload = "jpeg-binary".encodeToByteArray()
        val service = SingleMediaSaveService(
            httpClient = (createClient {
                htmlBinaryResponse(
                    body = payload,
                    contentType = "image/jpeg",
                    contentLength = payload.size.toLong()
                )
            }),
            fileSystem = fileSystem
        )

        val result = service.saveMedia(
            mediaUrl = "https://img.2chan.net/src/photo.x/y",
            boardId = "img",
            threadId = "889",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        assertTrue(result.fileName.endsWith(".jpg"))
        assertTrue('/' !in result.fileName)
        assertTrue(fileSystem.exists("manual/${result.relativePath}"))
    }

    @Test
    fun saveMedia_failsWhenContentLengthExceedsLimit() {
        runBlocking {
        val service = SingleMediaSaveService(
            httpClient = (createClient {
                htmlBinaryResponse(
                    body = ByteArray(8),
                    contentType = "image/png",
                    contentLength = 8_192_001L
                )
            }),
            fileSystem = InMemoryFileSystem()
        )

        val result = service.saveMedia(
            mediaUrl = "https://img.2chan.net/src/huge.png",
            boardId = "img",
            threadId = "999",
            baseDirectory = "manual", whenWritten = {}
        )

        assertTrue(result.isFailure)
        assertFailsWith<IllegalStateException> { result.getOrThrow() }
        }
    }

    private val fakes = mutableListOf<FakeHttp>()

    @kotlin.test.AfterTest
    fun closeFakes() { fakes.forEach { it.close() } }

    private fun createClient(
        handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse
    ): FutachaHttp = FakeHttp(HttpStack.OkHttp, handler = handler).also { fakes += it }.http

    private fun FakeHttpScope.htmlBinaryResponse(
        body: ByteArray,
        contentType: String,
        contentLength: Long
    ): FakeResponse = respond(
        body = body,
        status = 200,
        headers = mapOf(
            "Content-Type" to contentType,
            "Content-Length" to contentLength.toString()
        )
    )

    /** A part of the picture (206, Content-Range) to a request for all of it is not saved as the picture. */
    @Test
    fun aPartOfThePictureIsNotSaved() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) {
            val bytes = ByteArray(4096) { 42 }.also { it[0] = (-1).toByte(); it[1] = (-40).toByte(); it[2] = (-1).toByte() }
            respond(bytes, 206, mapOf("Content-Range" to "bytes 0-4095/65536", "Content-Type" to "image/jpeg"))
        }
        try {
            val fs = InMemoryFileSystem()
            val result = SingleMediaSaveService(fake.http, fs, null).saveMedia("https://may.2chan.net/27/src/1.jpg", "may27", "324989", whenWritten = {})
            assertTrue(fake.requests.isNotEmpty())
            assertTrue(result.isFailure, "a part was saved: $result")
        } finally {
            fake.close()
        }
    }
}
