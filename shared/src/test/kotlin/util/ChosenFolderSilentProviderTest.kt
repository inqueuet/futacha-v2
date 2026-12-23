package com.valoser.futacha.shared.util

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.Continuation
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A chosen folder's provider that never answers: every operation on the folder ends with a failure within its limit,
 * whichever of the operation's calls is the silent one. Reads, listings, sizes and deletes had no limit, so a screen or a
 * save waited for ever. Every operation of [FileSystem] that takes a folder is in [operations] (checked by its methods),
 * and each is run with each of its provider calls silent in turn.
 */
@RunWith(RobolectricTestRunner::class)
class ChosenFolderSilentProviderTest {
    private lateinit var top: File
    private lateinit var fileSystem: AndroidFileSystem
    private val folder = SaveLocation.TreeUri(DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT).toString())

    private val operations = mapOf<String, suspend () -> Any?>(
        "resolveSavedFile" to { fileSystem.resolveSavedFile(folder, "d/x").getOrThrow() },
        "readByteStream" to { fileSystem.readByteStream(folder, "d/x") { it.read(ByteArray(8), 0, 8) }.getOrThrow() },
        "createDirectory" to { fileSystem.createDirectory(folder, "d/new").getOrThrow() },
        "writeBytes" to { fileSystem.writeBytes(folder, "d/new", byteArrayOf(1)).getOrThrow() },
        "appendBytes" to { fileSystem.appendBytes(folder, "d/x", byteArrayOf(1)).getOrThrow() },
        "writeByteStream" to { fileSystem.writeByteStream(folder, "d/new") { it.write(byteArrayOf(1), 0, 1) }.getOrThrow() },
        "writeString" to { fileSystem.writeString(folder, "d/new", "1").getOrThrow() },
        "readBytes" to { fileSystem.readBytes(folder, "d/x").getOrThrow() },
        "readString" to { fileSystem.readString(folder, "d/x").getOrThrow() },
        "exists" to { fileSystem.exists(folder, "d/x") },
        "getFileSize" to { fileSystem.getFileSize(folder, "d/x") },
        "listFiles" to { fileSystem.listFiles(folder, "d") },
        "listFilesOrThrow" to { fileSystem.listFilesOrThrow(folder, "d") },
        "delete" to { fileSystem.delete(folder, "d").getOrThrow() },
        "renameIfAbsent" to { fileSystem.renameIfAbsent(folder, "d/x", "d/y").getOrThrow() },
        "writeIntoNewFile" to { fileSystem.writeIntoNewFile(folder, "d/new") { it.write(byteArrayOf(1), 0, 1) }.getOrThrow() },
        "fileIdentity" to { fileSystem.fileIdentity(folder, "d/x") },
    )

    /** Takes a folder but asks no provider: a chosen folder cannot do it. */
    private val asksNothing = setOf("replaceAtomically")

    @Before fun setUp() {
        SilentProvider.release = CountDownLatch(1)
        Robolectric.setupContentProvider(SilentProvider::class.java, AUTHORITY)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component = android.content.ComponentName(context, SilentProvider::class.java)
        val packages = org.robolectric.Shadows.shadowOf(context.packageManager)
        packages.addOrUpdateProvider(android.content.pm.ProviderInfo().apply {
            authority = AUTHORITY
            name = component.className
            packageName = component.packageName
            exported = true
        })
        packages.addIntentFilterForProvider(component, android.content.IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
        context.grantUriPermission(context.packageName, Uri.parse(folder.uri), android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        fileSystem = AndroidFileSystem(context, providerLimitMillis = LIMIT_MILLIS)
        fresh()
    }

    @After fun tearDown() {
        SilentProvider.release.countDown()
        top.deleteRecursively()
    }

    private fun fresh() {
        top = Files.createTempDirectory("futacha-silent-folder").toFile()
        File(top, "$ROOT/d").mkdirs()
        File(top, "$ROOT/d/x").writeText("old")
        SilentProvider.top = top
        SilentProvider.calls.set(0)
        SilentProvider.silentAt = Int.MAX_VALUE
    }

    @Test fun everyOperationThatTakesAFolderIsInTheTable() {
        val takesAFolder = FileSystem::class.java.methods
            .filter { method -> method.parameterTypes.firstOrNull() == SaveLocation::class.java && method.parameterTypes.last() == Continuation::class.java }
            .map { it.name.substringBefore('-').substringBefore("\$") }.toSet()
        assertEquals(takesAFolder, operations.keys + asksNothing)
    }

    @Test fun noCallOfAnyOperationIsWaitedForWithoutALimit() = runBlocking<Unit> {
        for ((name, run) in operations) {
            fresh()
            run()
            val calls = SilentProvider.calls.get()
            assertTrue(calls > 0, "$name asked the provider nothing")
            for (at in 1..calls) {
                fresh()
                SilentProvider.release = CountDownLatch(1)
                SilentProvider.silentAt = at
                // The clean-up of a write can meet the limit again; a read or a delete ends at the first.
                val answer = withTimeout(LIMIT_MILLIS * 20) { runCatching { run() } }
                // A question whose failure may be let go (a size asked only for the first buffer) can still answer.
                assertTrue(answer.isFailure || name in MAY_STILL_ANSWER, "$name with call $at of $calls silent answered ${answer.getOrNull()}")
                assertTrue(answer.exceptionOrNull() !is kotlinx.coroutines.CancellationException, "$name with call $at silent ended as a cancel")
                SilentProvider.release.countDown()
            }
        }
    }

    /** A document that opens but gives no bytes: the read ends, and the stream is closed. */
    @Test fun aDocumentThatGivesNoBytesIsNotReadForEver() = runBlocking<Unit> {
        for (name in listOf("readBytes", "readString", "readByteStream")) {
            fresh()
            // The pipe of the test environment ends at once instead of waiting, so the stream itself is made to wait.
            val until = CountDownLatch(1)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val document = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(folder.uri), "$ROOT/d/x")
            var waited = 0
            org.robolectric.Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(document) {
                object : java.io.InputStream() {
                    override fun read(): Int {
                        waited++
                        while (until.count > 0) try { until.await() } catch (_: InterruptedException) { }
                        return -1
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                }
            }
            try {
                val answer = withTimeout(LIMIT_MILLIS * 20) { runCatching { operations.getValue(name)() } }
                assertTrue(waited > 0, "$name never met the silent stream")
                assertTrue(answer.isFailure, "$name answered ${answer.getOrNull()}")
            } finally {
                until.countDown()
            }
        }
    }

    /** [ChosenFolderProviderFailureTest.FolderProvider] over a folder of real files, one of whose calls never answers. */
    class SilentProvider : android.content.ContentProvider() {
        private val real = ChosenFolderProviderFailureTest.FolderProvider()

        private fun counted() {
            ChosenFolderProviderFailureTest.FolderProvider.top = top
            ChosenFolderProviderFailureTest.FolderProvider.answer = { ChosenFolderProviderFailureTest.Answer.Rows }
            if (calls.incrementAndGet() != silentAt) return
            val until = release
            // A Binder call does not end with its caller's interrupt.
            while (until.count > 0) try { until.await() } catch (_: InterruptedException) { }
        }

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): android.database.Cursor? {
            counted()
            return real.query(uri, projection, selection, args, sort)
        }
        override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor? {
            counted()
            return real.openFile(uri, mode)
        }
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            counted()
            return real.call(method, arg, extras)
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, args: Array<out String>?) = 0

        companion object {
            lateinit var top: File
            val calls = java.util.concurrent.atomic.AtomicInteger()
            @Volatile var silentAt = Int.MAX_VALUE
            @Volatile var release = CountDownLatch(1)
        }
    }

    private companion object {
        const val AUTHORITY = "com.valoser.futacha.test.silent"
        const val ROOT = "root"
        const val LIMIT_MILLIS = 200L
        // The size is a hint for the first buffer; the renamed name and the made document's own name are asked after the
        // change went through, so a failure of those is logged and the answer given.
        val MAY_STILL_ANSWER = setOf("readBytes", "readString", "renameIfAbsent", "writeBytes", "writeString", "writeByteStream")
    }
}
