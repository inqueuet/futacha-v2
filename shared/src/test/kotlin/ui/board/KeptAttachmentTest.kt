package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.util.SanitizedAttachment
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import java.util.Base64
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * A post form's attachment comes back with the form after the process ends (the saved state restored, the remembered
 * attachment gone), through the location check again; a cleared attachment leaves nothing kept.
 */
@RunWith(RobolectricTestRunner::class)
class KeptAttachmentTest {
    @get:Rule val compose = createComposeRule()

    /** A whole 1×1 PNG, so the location check on the way back has a real picture to read. */
    private val png: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    )

    /**
     * Waits until the screen's saved state names the kept session. The files are there before that (written on the IO
     * threads, which the compose clock does not wait for), and a state saved in between names none.
     */
    private fun waitForNamedSession(registry: () -> androidx.compose.runtime.saveable.SaveableStateRegistry?) {
        val id = Regex("\\d+-[0-9a-f]{8}-[0-9a-f-]{27}")
        val deadline = System.nanoTime() + 10_000_000_000L
        while (true) {
            val saved = compose.runOnIdle { registry()!!.performSave().values.flatten().joinToString() }
            if (id.containsMatchIn(saved)) return
            check(System.nanoTime() < deadline) { "no session is named: $saved" }
            Thread.sleep(20)
        }
    }

    @Test fun anAttachmentComesBackAfterTheProcessEndsAndGoesWhenCleared() {
        val directory = Files.createTempDirectory("kept-attachment").toFile()
        val fileSystem = JvmFileSystem(directory)
        val keptRoot = directory.resolve(KEPT_ATTACHMENTS_DIRECTORY)
        fun keptSessions() = keptRoot.walkTopDown().filter { it.isFile && it.name == "source" }.count()
        // The files change on the IO threads, which the compose clock does not wait for: polled in real time.
        fun waitForKept(count: Int, what: String) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (keptSessions() != count) {
                check(System.nanoTime() < deadline) { "$what: ${keptRoot.walkTopDown().toList()}" }
                compose.waitForIdle()
                Thread.sleep(20)
            }
        }
        var shown: SanitizedAttachment? = null
        var set: ((SanitizedAttachment?) -> Unit)? = null
        var registry: androidx.compose.runtime.saveable.SaveableStateRegistry? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            registry = androidx.compose.runtime.saveable.LocalSaveableStateRegistry.current
            var attachment by remember { mutableStateOf<SanitizedAttachment?>(null) }
            shown = attachment
            set = { attachment = it }
            KeptAttachment(fileSystem, "thread:b/1001", "form-1001", attachment, onRestored = { attachment = it }, onComingBack = {}, onNotRead = {}, onNotKept = {})
        }}
        compose.waitForIdle()
        set!!.invoke(SanitizedAttachment.forTest(ImageData(png, "a.png")))
        waitForKept(1, "the attachment is kept")
        waitForNamedSession { registry }

        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil("the attachment comes back", 5_000) { shown != null }
        assertContentEquals(png, shown!!.bytes)
        assertEquals("a.png", shown!!.fileName)
        compose.waitForIdle()
        assertEquals(1, keptSessions(), "the restored attachment is not written again as a new one")

        set!!.invoke(null)
        waitForKept(0, "the cleared attachment goes")
    }

    /** Reading fails while [closed]: however often, the kept file stays, the person is told, and the next opening has it. */
    @Test fun aPictureThatCannotBeReadStaysKeptAndComesBackTheNextTime() {
        val directory = Files.createTempDirectory("kept-attachment").toFile()
        val real = JvmFileSystem(directory)
        var closed = false
        val fileSystem = object : com.valoser.futacha.shared.util.FileSystem by real {
            override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
                if (closed) Result.failure(java.io.IOException("not now")) else real.readByteStream(path, block)
        }
        val keptRoot = directory.resolve(KEPT_ATTACHMENTS_DIRECTORY)
        fun kept() = keptRoot.walkTopDown().count { it.isFile && it.name == "source" }
        var shown: SanitizedAttachment? = null
        var set: ((SanitizedAttachment?) -> Unit)? = null
        var told = 0
        val coming = mutableListOf<Boolean>()
        var registry: androidx.compose.runtime.saveable.SaveableStateRegistry? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            registry = androidx.compose.runtime.saveable.LocalSaveableStateRegistry.current
            var attachment by remember { mutableStateOf<SanitizedAttachment?>(null) }
            shown = attachment
            set = { attachment = it }
            KeptAttachment(fileSystem, "thread:b/1002", "form-1002", attachment, onRestored = { attachment = it },
                onComingBack = { coming += it }, onNotRead = { told++ }, onNotKept = {})
        }}
        compose.waitForIdle()
        set!!.invoke(SanitizedAttachment.forTest(ImageData(png, "a.png")))
        waitForNamedSession { registry }
        waitInRealTime("the picture is kept") { keptRoot.walkTopDown().any { it.name == "name.txt" } }
        assertEquals(1, kept())

        closed = true
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil("the failure is told", 10_000) { told == 1 }
        compose.waitForIdle()
        assertEquals(listOf(true, false), coming, "a send waits only while the picture is on its way")
        assertEquals(null, shown)
        assertEquals(1, kept(), "the picture stays kept")

        closed = false
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil("the picture comes back", 5_000) { shown != null }
        assertContentEquals(png, shown!!.bytes)
    }

    /** A form over [fileSystem] with one attachment, whose person can pick and clear; the screen can be made again. */
    private inner class Form(fileSystem: com.valoser.futacha.shared.util.FileSystem, key: String) {
        var shown: SanitizedAttachment? = null
        var notRead = 0
        var notKept = 0
        private val work = com.valoser.futacha.shared.ui.picker.PostFormWork(key) { key }
        private var set: ((SanitizedAttachment?) -> Unit)? = null
        private var registry: androidx.compose.runtime.saveable.SaveableStateRegistry? = null
        private val restoration = StateRestorationTester(compose)

        /** Outlives the composition, as the app's does: what the screen before asked to be kept is still written. */
        private val lasting = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main))

        init {
            restoration.setContent { androidx.compose.runtime.CompositionLocalProvider(com.valoser.futacha.shared.ui.LocalLastingWork provides lasting) {
                registry = androidx.compose.runtime.saveable.LocalSaveableStateRegistry.current
                var attachment by remember { mutableStateOf<SanitizedAttachment?>(null) }
                shown = attachment
                set = { attachment = it }
                KeptAttachment(fileSystem, "screen:$key", key, attachment, onRestored = { attachment = it }, onComingBack = {},
                    onNotRead = { notRead++ }, onNotKept = { notKept++ })
            }}
            compose.waitForIdle()
        }

        /** The person picks or clears, as the form does it: through its own request and commit. */
        fun change(attachment: SanitizedAttachment?) = compose.runOnIdle {
            assertEquals(true, work.commitNow(work.ask()) { set!!.invoke(attachment) })
        }
        fun waitForName() = waitForNamedSession { registry }
        fun makeAgain() = restoration.emulateSavedInstanceStateRestore()
    }

    private fun picture(name: String, drawn: Boolean = false) = SanitizedAttachment.forTest(ImageData(png, name, isHandwriting = drawn))

    private fun waitInRealTime(what: String, until: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!until()) {
            check(System.nanoTime() < deadline) { what }
            compose.waitForIdle()
            Thread.sleep(20)
        }
    }

    /** The second picture could not be kept: a screen made again shows no picture and says so before, never the first one. */
    @Test fun aPictureThatWasReplacedNeverComesBackForOneThatCouldNotBeKept() {
        val directory = Files.createTempDirectory("kept-attachment").toFile()
        val real = JvmFileSystem(directory)
        var full = false
        val fileSystem = object : com.valoser.futacha.shared.util.FileSystem by real {
            override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
                if (full) Result.failure(java.io.IOException("no space")) else real.writeBytes(path, bytes)
        }
        val form = Form(fileSystem, "form-replaced")
        form.change(picture("a.png"))
        form.waitForName()
        waitInRealTime("the first picture is kept") { directory.walkTopDown().any { it.name == "name.txt" } }
        full = true
        form.change(picture("b.png"))
        waitInRealTime("the failure is told") { form.notKept == 1 }
        form.makeAgain()
        waitInRealTime("the look at the start ends") { directory.walkTopDown().none { it.isFile } }
        assertEquals(null, form.shown?.fileName)
    }

    /** The person clears the form while its picture is on its way back: it does not appear after that. */
    @Test fun aPictureClearedWhileItComesBackDoesNotAppear() {
        val real = JvmFileSystem(Files.createTempDirectory("kept-attachment").toFile())
        var gate: java.util.concurrent.CountDownLatch? = null
        val reading = java.util.concurrent.CountDownLatch(1)
        val fileSystem = object : com.valoser.futacha.shared.util.FileSystem by real {
            override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> {
                gate?.let { reading.countDown(); it.await() }
                return real.readByteStream(path, block)
            }
        }
        val form = Form(fileSystem, "form-cleared")
        form.change(picture("a.png"))
        form.waitForName()
        val held = java.util.concurrent.CountDownLatch(1)
        gate = held
        form.makeAgain()
        assertEquals(true, reading.await(10, java.util.concurrent.TimeUnit.SECONDS), "the read began")
        form.change(null)
        gate = null
        held.countDown()
        waitInRealTime("the cleared picture's copy goes") { kotlinx.coroutines.runBlocking { real.listFiles(KEPT_ATTACHMENTS_DIRECTORY).all { screen -> real.listFiles("$KEPT_ATTACHMENTS_DIRECTORY/${screen.substringAfterLast('/')}").isEmpty() } } }
        assertEquals(null, form.shown)
    }

    @Test fun aDrawingComesBackADrawing() {
        val form = Form(JvmFileSystem(Files.createTempDirectory("kept-attachment").toFile()), "form-drawn")
        form.change(picture("tegaki.png", drawn = true))
        form.waitForName()
        // Named before it is written: the write ends before a screen made again reads (one queue).
        form.makeAgain()
        compose.waitUntil("the drawing comes back", 10_000) { form.shown != null }
        assertEquals(true, form.shown!!.isHandwriting)
    }
}
