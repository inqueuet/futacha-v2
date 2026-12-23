package com.valoser.futacha

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.valoser.futacha.shared.util.OutsideWait
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A saved page of another app is shown whole, or the window says why it is not: also when the app stops answering part way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SavedHtmlReadTest {
    private val resolver = RuntimeEnvironment.getApplication().contentResolver
    private val uri = Uri.parse("content://${PageProvider.AUTHORITY}/a.html")
    private val page = "<html><body>" + "本文".repeat(20_000) + "</body></html>"

    init {
        Robolectric.setupContentProvider(PageProvider::class.java, PageProvider.AUTHORITY)
    }

    @After fun letGo() = PageProvider.release.countDown()

    private fun read(vararg opens: Any): SavedHtmlDocument? {
        PageProvider.opens = opens.toList()
        PageProvider.opened = 0
        PageProvider.release = CountDownLatch(1)
        // The outer limit only keeps the test from hanging when the inner one is missing.
        return runBlocking { withTimeoutOrNull(5_000) { readSavedHtmlDocument(resolver, uri, OutsideWait.Within(silentMillis = 400)) } }
    }

    @Test fun aWholePageIsShownAndOneCutOffIsNot() {
        val bytes = page.encodeToByteArray()
        val shown = read(bytes, bytes) as SavedHtmlDocument.Page
        assertTrue("本文</body>" in shown.html)
        for (size in listOf(1, bytes.size / 2, bytes.size - 1)) {
            assertEquals("$size bytes of ${bytes.size}", SavedHtmlDocument.Refused.CUT_SHORT, read(bytes, bytes.copyOf(size)))
        }
    }

    @Test fun anAppThatStopsAnsweringIsSaid() {
        for (stuck in listOf(arrayOf<Any>("open"), arrayOf(page.encodeToByteArray(), "open"), arrayOf("pipe", "pipe"))) {
            assertEquals(stuck.joinToString { it.toString().take(8) }, SavedHtmlDocument.Refused.NOT_ANSWERING, read(*stuck))
            PageProvider.release.countDown()
        }
    }
}

/** Gives, one open after another: a file of the bytes, "open" (an open that does not return), or "pipe" (a stream with no byte). */
class PageProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "test.saved.pages"
        @Volatile var opens: List<Any> = emptyList()
        @Volatile var opened = 0
        @Volatile var release = CountDownLatch(0)
    }

    private fun await(latch: CountDownLatch) {
        while (true) {
            try {
                if (latch.await(10, TimeUnit.SECONDS)) return
            } catch (_: InterruptedException) {
                // An app that does not hear the stop.
            }
        }
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val release = release
        return when (val next = opens[opened++]) {
            is ByteArray -> {
                val file = File.createTempFile("page", ".html").apply { deleteOnExit(); writeBytes(next) }
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            "pipe" -> {
                // A pipe of the system: the test runtime's createPipe is an empty file, whose read ends at once.
                val pipe = File(java.nio.file.Files.createTempDirectory("page").toFile(), "pipe")
                check(ProcessBuilder("mkfifo", pipe.path).start().waitFor() == 0)
                Thread { java.io.FileOutputStream(pipe).use { await(release) } }.start()
                ParcelFileDescriptor.open(pipe, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            else -> {
                await(release)
                throw java.io.FileNotFoundException()
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun getType(uri: Uri): String = "text/html"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
