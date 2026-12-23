package com.valoser.futacha.shared.ui.image

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.media.source.bindOriginalMediaSource
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class AndroidImageClipboardTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10, 0)

    @Test fun keepsOnlyTheLastCopiedImage() {
        val cache = Files.createTempDirectory("clip").toFile()
        val first = AndroidImageClipboard.writeClipboardFile(cache, png)
        val second = AndroidImageClipboard.writeClipboardFile(cache, png)
        assertEquals(listOf(second), File(cache, "clipboard_images").listFiles()!!.toList())
        assertTrue(!first.exists() && second.name.endsWith(".png"))
        assertEquals("image/png", AndroidImageClipboard.mimeTypeFor(second))
    }

    /** Audit 61: a failed write (e.g. a full disk) keeps the image the clipboard already points at. */
    @Test fun aFailedWriteKeepsTheEarlierImage() {
        val cache = Files.createTempDirectory("clip").toFile()
        val first = AndroidImageClipboard.writeClipboardFile(cache, png)
        assertFails { AndroidImageClipboard.writeClipboardFile(cache, png) { _, _ -> throw java.io.IOException("disk full") } }
        assertEquals(listOf(first), File(cache, "clipboard_images").listFiles()!!.toList())
    }

    @Test fun rejectsEmptyOversizedAndNonImages() {
        val cache = Files.createTempDirectory("clip").toFile()
        assertFails { AndroidImageClipboard.writeClipboardFile(cache, byteArrayOf()) }
        assertFails { AndroidImageClipboard.writeClipboardFile(cache, ByteArray(32 * 1024 * 1024 + 1)) }
        assertFails { AndroidImageClipboard.writeClipboardFile(cache, "not an image".encodeToByteArray()) }
    }

    /** GIF is copied as-is with image/gif, so the animation survives the paste. */
    @Test fun copiesGifAsTheFile() {
        val cache = Files.createTempDirectory("clip").toFile()
        val gif = "GIF89a\u0001\u0000".encodeToByteArray()
        val file = AndroidImageClipboard.writeClipboardFile(cache, gif)
        assertTrue(file.name.endsWith(".gif") && file.readBytes().contentEquals(gif))
        assertEquals("image/gif", AndroidImageClipboard.mimeTypeFor(file))
    }

    /** The FileProvider exposes exactly these roots; clipboard_images is the only one 9-7 added. */
    @Test fun fileProviderPathsArePinned() {
        val xml = File("../app-android/src/main/res/xml/compat_file_paths.xml").readText()
        val roots = Regex("""<([a-z-]+)\s+name="([^"]+)"\s+path="([^"]+)"""").findAll(xml)
            .map { it.groupValues.drop(1).joinToString(" ") }.toList()
        assertEquals(
            listOf(
                "files-path private_saved_media futacha/",
                "cache-path compat_post_preview compat_post_preview/",
                "cache-path clipboard_images clipboard_images/",
                "external-files-path external_documents_saved_media Documents/futacha/",
                "external-files-path external_downloads_saved_media Download/futacha/"
            ),
            roots
        )
    }
}

class ImageCopyTargetTest {
    @Test fun imagesButNotVideos() {
        listOf("https://may.2chan.net/b/src/1.jpg", "http://h/a.PNG", "HTTPS://h/b.webp?x=1", "https://h/c.jpeg#f",
            "https://h/a.gif", "https://h/a.GIF?x=1").forEach { assertTrue(isImageCopyTarget(it), it) }
        listOf("https://h/a.webm", "https://h/a.mp4", null).forEach { kotlin.test.assertFalse(isImageCopyTarget(it), it.toString()) }
        // Audit 1: only web images are fetched; a saved local file would have gone to http://localhost/...
        listOf("a.PNG", "/data/user/0/x/files/1.jpg", "file:///sdcard/1.png", "content://p/1.webp")
            .forEach { kotlin.test.assertFalse(isImageCopyTarget(it), it) }
        // Audit 2: no extension (news preview images, CDN URLs): allowed; the bytes are checked on copy.
        listOf("https://h/noext", "https://publisher.example/og?id=1", "https://h", "https://h.example/a.b/img")
            .forEach { assertTrue(isImageCopyTarget(it), it) }
    }

    /** Audit 2: a timeout becomes a normal failure with a message, not a silent cancellation. */
    @Test fun aTimeoutIsReportedAsAFailure() = kotlinx.coroutines.runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { _ ->
            kotlinx.coroutines.delay(5_000)
            respond(byteArrayOf(1))
        }
        val error = kotlin.runCatching {
            copyImageUrlToClipboard(client.http, "https://h/a.png", writeImage = {}, timeoutMillis = 50)
        }.exceptionOrNull()
        kotlin.test.assertIs<IllegalStateException>(error); Unit
        assertEquals(IMAGE_COPY_FAILED_MESSAGE, error.message)
    }

    /** Audit 3: an uncached original is not downloaded through the shared cache (up to 512 MB) for a copy. */
    @Test fun anUncachedOriginalIsFetchedWithTheCopyBound() = kotlinx.coroutines.runBlocking {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
        val requests = mutableListOf<com.valoser.futacha.shared.media.source.OriginalMediaRequest>()
        val client = FakeHttp(HttpStack.OkHttp) { _ -> respond(png) }
        client.http.bindOriginalMediaSource(object : com.valoser.futacha.shared.media.source.OriginalMediaSource {
            override val cacheIdentity = "test"
            override suspend fun acquire(request: com.valoser.futacha.shared.media.source.OriginalMediaRequest): com.valoser.futacha.shared.media.source.OriginalMediaStore.Lease {
                requests += request
                throw com.valoser.futacha.shared.media.source.OriginalMediaNotCached()
            }
            override suspend fun clear() = Unit
            override suspend fun sizeBytes() = 0L
        })
        var written: ByteArray? = null
        copyImageUrlToClipboard(client.http, "https://h/a.png", writeImage = { written = it })
        assertEquals(listOf(false), requests.map { it.allowNetwork })
        assertTrue(written.contentEquals(png))
    }

    /** A cached original is copied whole at every size the copy takes, also past what one positional read takes (2 MiB). */
    @Test fun aCachedOriginalOverOneReadsLimitIsCopiedWhole() = kotlinx.coroutines.runBlocking {
        val url = "https://may.2chan.net/b/src/1.png"
        val directory = Files.createTempDirectory("copy-original").toFile()
        val bytes = ByteArray(2 * 1024 * 1024 + 1) { it.toByte() }
        val session = com.valoser.futacha.shared.media.source.OriginalMediaSession("copy", { _, sink ->
            sink.write(bytes)
            com.valoser.futacha.shared.media.source.OriginalMediaInfo("image/png", bytes.size.toLong(), resolvedUrl = url)
        })
        val client = FakeHttp(HttpStack.OkHttp) { _ -> error("a cached original is not fetched again") }
        try {
            session.configure(com.valoser.futacha.shared.media.source.OriginalMediaCacheConfiguration(
                okio.Path.Companion.run { directory.path.toPath() }, 64L * 1024 * 1024))
            session.acquire(com.valoser.futacha.shared.media.source.OriginalMediaRequest(url)).close()
            client.http.bindOriginalMediaSource(session)
            var written: ByteArray? = null
            copyImageUrlToClipboard(client.http, url, writeImage = { written = it })
            assertTrue(written.contentEquals(bytes))
        } finally {
            kotlinx.coroutines.withTimeout(5_000) { session.closeAndAwait() }
            client.close()
            val _ = directory.deleteRecursively()
        }
    }
}
