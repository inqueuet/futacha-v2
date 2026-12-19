package com.valoser.futacha

import android.net.Uri
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What a saved page may load (SavedHtmlPageGuard): the document itself and inline data, files of the opened file's
 * folder, content of the opened document's provider; nothing else. The device test checks the same on a real WebView.
 */
@RunWith(RobolectricTestRunner::class)
class SavedHtmlPageGuardTest {
    private val guard = SavedHtmlPageGuard(RuntimeEnvironment.getApplication())

    @Test fun eachKindOfRequestIsDecided() {
        val root = Files.createTempDirectory("saved-page").toFile()
        try {
            val page = File(root, "thread/123.htm").apply { parentFile.mkdirs(); writeText("x") }
            val image = File(root, "thread/b/src/1.png").apply { parentFile.mkdirs(); writeText("x") }
            val beside = File(root, "other/a.png").apply { parentFile.mkdirs(); writeText("x") }
            val source = Uri.fromFile(page)
            assertFalse("the document itself", guard.blocks(Uri.parse("data:text/html;base64,PGI+eDwvYj4="), source))
            assertFalse(guard.blocks(Uri.parse("about:blank"), source))
            assertFalse("a file of its folder", guard.blocks(Uri.fromFile(image), source))
            assertTrue("a folder beside it", guard.blocks(Uri.fromFile(beside), source))
            assertTrue("up and out", guard.blocks(Uri.fromFile(File(page.parentFile, "../other/a.png")), source))
            assertTrue("the network", guard.blocks(Uri.parse("https://example.test/a.png"), source))
            assertTrue("a scheme not named", guard.blocks(Uri.parse("ftp://example.test/a.png"), source))
            assertTrue("no request", guard.blocks(null, source))
            assertTrue("a file asked by a content page", guard.blocks(Uri.fromFile(image), Uri.parse("content://docs.example/thread/123.htm")))
            assertFalse("the same provider", guard.blocks(Uri.parse("content://docs.example/thread/b/1.png"), Uri.parse("content://docs.example/thread/123.htm")))
            assertTrue("another provider", guard.blocks(Uri.parse("content://other.example/1.png"), Uri.parse("content://docs.example/thread/123.htm")))
            val private = File(RuntimeEnvironment.getApplication().filesDir, "secret.html").apply { writeText("x") }
            assertTrue("the app's private files", guard.blocks(Uri.fromFile(private), Uri.fromFile(private)))
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * The viewer asks the main process whether the lock is set: the answer follows the titles flag (set or not yet
     * known), and a question nobody answers counts as set, so the window is protected.
     */
    @Test fun theLockAnswerIsTheSafeSideWhenNobodyAnswers() = kotlinx.coroutines.runBlocking {
        val app = RuntimeEnvironment.getApplication()
        // An authority nobody declares: the question gets no answer.
        val unanswered = object : android.content.ContextWrapper(app) {
            override fun getPackageName() = "nobody.example"
        }
        assertTrue("no provider answers", AppLockSetAnswerProvider.lockSetOrUnknown(unanswered))
        val before = com.valoser.futacha.shared.service.TitlesOutsideTheApp.hidden.value
        try {
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(false)
            assertFalse(AppLockSetAnswerProvider.lockSetOrUnknown(app))
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(true)
            assertTrue(AppLockSetAnswerProvider.lockSetOrUnknown(app))
        } finally {
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(before)
        }
    }
}
