package com.valoser.futacha.shared.util

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A chosen folder's provider is asked through queries whose failure throws: a provider that throws, or answers with no
 * cursor, is never a document that is not there, an empty folder or a size of 0 (DocumentFile caught every failure and
 * answered false, null or 0, so a whole new hidden file of a replace was taken for gone and the earlier content read in
 * its place). Only an answer that lists nothing is "not there". Each kind of query is failed on its own, in each way.
 */
@RunWith(RobolectricTestRunner::class)
class ChosenFolderProviderFailureTest {
    private lateinit var top: File
    private lateinit var fileSystem: AndroidFileSystem
    private val folder = SaveLocation.TreeUri(DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT).toString())

    @Before fun setUp() {
        top = Files.createTempDirectory("futacha-chosen-folder").toFile()
        File(top, "$ROOT/d").mkdirs()
        File(top, "$ROOT/d/x").writeText("old")
        install(top)
        fileSystem = AndroidFileSystem(ApplicationProvider.getApplicationContext())
    }

    @After fun tearDown() {
        top.deleteRecursively()
    }

    @Test fun aListingThatFailsIsNeverAnEmptyFolder() = runBlocking<Unit> {
        assertTrue(fileSystem.exists(folder, "d/x"))
        assertEquals(false, fileSystem.exists(folder, "d/missing"))
        for (way in listOf(Answer.Throws, Answer.NoCursor)) {
            FolderProvider.answer = { uri -> if (uri.isChildrenOf("$ROOT/d")) way else Answer.Rows }
            assertUnknown("exists, $way") { fileSystem.exists(folder, "d/x") }
            assertUnknown("exists of a missing one, $way") { fileSystem.exists(folder, "d/missing") }
            assertUnknown("size, $way") { fileSystem.getFileSize(folder, "d/x") }
            assertUnknown("list, $way") { fileSystem.listFiles(folder, "d") }
            assertTrue(fileSystem.presence(folder, "d/x") is FilePresence.Unknown, "presence, $way")
            assertTrue(fileSystem.readBytes(folder, "d/x").isFailure, "read, $way")
        }
        // An answer with no rows is the provider saying the folder holds nothing.
        FolderProvider.answer = { uri -> if (uri.isChildrenOf("$ROOT/d")) Answer.NoRows else Answer.Rows }
        assertEquals(false, fileSystem.exists(folder, "d/x"))
        assertEquals(emptyList(), fileSystem.listFiles(folder, "d"))
    }

    @Test fun aDocumentWhoseOwnQueryFailsIsNeitherGoneNorEmpty() = runBlocking<Unit> {
        for (way in listOf(Answer.Throws, Answer.NoCursor)) {
            FolderProvider.answer = { uri -> if (uri.isDocument("$ROOT/d/x")) way else Answer.Rows }
            // It is listed: it is there, whatever its own query says.
            assertTrue(fileSystem.exists(folder, "d/x"), "exists, $way")
            assertUnknown("size, $way") { fileSystem.getFileSize(folder, "d/x") }
            FolderProvider.answer = { uri -> if (uri.isDocument(ROOT)) way else Answer.Rows }
            assertUnknown("the folder itself, $way") { fileSystem.exists(folder, "") }
        }
        FolderProvider.answer = { uri -> if (uri.isDocument(ROOT)) Answer.NoRows else Answer.Rows }
        assertEquals(false, fileSystem.exists(folder, ""))
        FolderProvider.answer = { Answer.Rows }
        assertEquals(3L, fileSystem.getFileSize(folder, "d/x"))
        assertTrue(fileSystem.exists(folder, ""))
    }

    /** A folder on the way that cannot be asked about is not a missing folder (a missing one holds nothing). */
    @Test fun aFolderOnTheWayThatCannotBeAskedAboutIsNotMissing() = runBlocking<Unit> {
        for (way in listOf(Answer.Throws, Answer.NoCursor)) {
            FolderProvider.answer = { uri -> if (uri.isChildrenOf(ROOT) || uri.isDocument("$ROOT/d")) way else Answer.Rows }
            assertUnknown("exists, $way") { fileSystem.exists(folder, "d/x") }
            assertUnknown("list, $way") { fileSystem.listFiles(folder, "d") }
            // Listed, but its own query fails: whether it is a folder is not known, so it is not a missing folder.
            FolderProvider.answer = { uri -> if (uri.isDocument("$ROOT/d")) way else Answer.Rows }
            assertUnknown("list when only the folder's own query fails, $way") { fileSystem.listFiles(folder, "d") }
            assertUnknown("exists when only the folder's own query fails, $way") { fileSystem.exists(folder, "d/x") }
        }
    }

    /**
     * The finding itself: a replace killed with its new hidden file whole. Its own query failing (the listing answers)
     * read it as gone, and the next start closed the record: the newer save was then under a hidden name nobody reads.
     * Whatever the queries do at a start, the new content stays where a read finds it once the provider answers, and
     * the earlier content stays under the name when the save had not yet removed it.
     */
    @Test fun aWholeNewFileWhoseQueryFailsAtAStartIsNeverLost() = runBlocking<Unit> {
        val own = "d/.x.partial-t1"
        val fired = mutableMapOf<String, Int>()
        for (earlierRemoved in listOf(false, true)) for (way in listOf(Answer.Throws, Answer.NoCursor)) {
            for (failing in listOf("own", "listing")) {
                File(top, "$ROOT/d").deleteRecursively()
                File(top, "$ROOT/d").mkdirs()
                if (!earlierRemoved) File(top, "$ROOT/d/x").writeText("old")
                File(top, "$ROOT/$own").writeText("new")
                val record = kotlinx.serialization.json.Json.encodeToString(
                    WriteJournalEntry.serializer(),
                    WriteJournalEntry(folder, "d/x", own, WriteState.Whole, bytes = 3, earlierRemoved = earlierRemoved),
                )
                fileSystem.writeString("$WRITE_JOURNAL_DIRECTORY/kept.json", record).getOrThrow()
                val where = "earlierRemoved=$earlierRemoved, the $failing query $way"
                FolderProvider.asked.clear()
                FolderProvider.answer = { uri ->
                    val hit = if (failing == "own") uri.isDocument("$ROOT/$own") else uri.isChildrenOf("$ROOT/d")
                    if (hit) way else Answer.Rows
                }
                fileSystem.finishInterruptedWrites()
                // The listing is asked at every start; the hidden file's own query only by code that asks it (the code
                // before did, and read its failure as gone): a form whose fault never fired is counted apart.
                if (FolderProvider.failed > 0) fired.merge(failing, 1, Int::plus)
                else check(failing == "own" && FolderProvider.asked.none { it.isDocument("$ROOT/$own") }) { "$where: nothing failed" }
                FolderProvider.answer = { Answer.Rows }
                fileSystem.finishInterruptedWrites()
                val shown = File(top, "$ROOT/d").listFiles().orEmpty().filter { !it.name.startsWith(".") }
                    .associate { it.name to it.readText() }
                assertTrue("new" in shown.values || read().getOrNull() == "new", "$where: the new content is lost: $shown")
                if (!earlierRemoved) assertEquals("old", shown["x"], "$where: $shown")
                fileSystem.delete("$WRITE_JOURNAL_DIRECTORY/kept.json")
                FolderProvider.failed = 0
            }
        }
        assertEquals(4, fired["listing"], "listing faults that fired: $fired")
    }

    private suspend fun read(): Result<String> = fileSystem.readBytesWithin(folder, "d/x", 1024).map { it.decodeToString() }

    private suspend fun assertUnknown(what: String, call: suspend () -> Any?) {
        val answer = runCatching { call() }
        assertTrue(answer.isFailure, "$what answered ${answer.getOrNull()}")
    }

    enum class Answer { Rows, NoRows, Throws, NoCursor }

    /** A provider over a folder of real files, whose every query can be made to answer, fail or list nothing. */
    class FolderProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
            asked += uri
            when (answer(uri)) {
                Answer.Throws -> { failed++; throw IllegalStateException("the provider failed for $uri") }
                Answer.NoCursor -> { failed++; return null }
                Answer.NoRows -> return MatrixCursor(projection ?: COLUMNS)
                Answer.Rows -> Unit
            }
            val cursor = MatrixCursor(projection ?: COLUMNS)
            val id = DocumentsContract.getDocumentId(uri)
            val file = File(top, id)
            if (uri.lastPathSegment == "children") {
                file.listFiles()?.sortedBy { it.name }?.forEach { row(cursor, "$id/${it.name}", it) }
            } else if (file.exists()) {
                row(cursor, id, file)
            }
            return cursor
        }

        private fun row(cursor: MatrixCursor, id: String, file: File) {
            cursor.addRow(cursor.columnNames.map { column ->
                when (column) {
                    Document.COLUMN_DOCUMENT_ID -> id
                    Document.COLUMN_DISPLAY_NAME -> file.name
                    Document.COLUMN_MIME_TYPE -> if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
                    Document.COLUMN_SIZE -> file.length()
                    Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                    Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or
                        Document.FLAG_SUPPORTS_RENAME or Document.FLAG_DIR_SUPPORTS_CREATE
                    else -> null
                }
            })
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            asked += uri
            return ParcelFileDescriptor.open(File(top, DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode))
        }

        /** Rename, delete and make, as DocumentsContract asks them of a provider. */
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            val uri = requireNotNull(extras?.getParcelable<Uri>(EXTRA_URI))
            val id = DocumentsContract.getDocumentId(uri)
            val file = File(top, id)
            val out = android.os.Bundle()
            when (method) {
                METHOD_RENAME -> {
                    val name = requireNotNull(extras.getString(Document.COLUMN_DISPLAY_NAME))
                    val to = File(file.parentFile, name)
                    if (to.exists() || !file.renameTo(to)) throw IllegalStateException("cannot rename $id")
                    out.putParcelable(EXTRA_URI, DocumentsContract.buildDocumentUriUsingTree(uri, "${id.substringBeforeLast('/')}/$name"))
                }
                METHOD_DELETE -> if (!file.deleteRecursively()) throw IllegalStateException("cannot delete $id")
                METHOD_CREATE -> {
                    val name = requireNotNull(extras.getString(Document.COLUMN_DISPLAY_NAME))
                    // As the system's own providers: a taken name gets the first free one beside it ("a (1)").
                    val made = generateSequence(0) { it + 1 }.map { n ->
                        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                        File(file, if (n == 0) name else "${name.substring(0, dot)} ($n)${name.substring(dot)}")
                    }.first { !it.exists() }
                    val dir = extras.getString(Document.COLUMN_MIME_TYPE) == Document.MIME_TYPE_DIR
                    if (!(if (dir) made.mkdir() else made.createNewFile())) throw IllegalStateException("cannot make $name")
                    out.putParcelable(EXTRA_URI, DocumentsContract.buildDocumentUriUsingTree(uri, "$id/${made.name}"))
                }
                else -> throw UnsupportedOperationException(method)
            }
            return out
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0

        companion object {
            lateinit var top: File
            @Volatile var answer: (Uri) -> Answer = { Answer.Rows }
            val asked: MutableList<Uri> = java.util.Collections.synchronizedList(mutableListOf())
            @Volatile var failed = 0
            // DocumentsContract's own method names (hidden from the SDK's stubs).
            private const val METHOD_CREATE = "android:createDocument"
            private const val METHOD_RENAME = "android:renameDocument"
            private const val METHOD_DELETE = "android:deleteDocument"
            private const val EXTRA_URI = "uri"
            private val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        }
    }

    companion object {
        private const val AUTHORITY = "com.valoser.futacha.test.folder"
        private const val ROOT = "root"

        /** The chosen folder over the folder `root` of [top], every query answered: its address. */
        fun install(top: File): SaveLocation.TreeUri {
            FolderProvider.top = top
            FolderProvider.answer = { Answer.Rows }
            FolderProvider.asked.clear()
            FolderProvider.failed = 0
            Robolectric.setupContentProvider(FolderProvider::class.java, AUTHORITY)
            // Registered as a documents provider, as a real one is: DocumentFile.fromTreeUri takes a child's address for
            // the folder's own otherwise.
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val component = android.content.ComponentName(context, FolderProvider::class.java)
            val packages = org.robolectric.Shadows.shadowOf(context.packageManager)
            packages.addOrUpdateProvider(android.content.pm.ProviderInfo().apply {
                authority = AUTHORITY
                name = component.className
                packageName = component.packageName
                exported = true
            })
            packages.addIntentFilterForProvider(component, android.content.IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
            val folder = SaveLocation.TreeUri(DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT).toString())
            check(DocumentsContract.isDocumentUri(context, DocumentsContract.buildDocumentUriUsingTree(
                Uri.parse(folder.uri), "$ROOT/d"))) { "the fake is a documents provider" }
            return folder
        }

        private fun Uri.isChildrenOf(id: String): Boolean = lastPathSegment == "children" && DocumentsContract.getDocumentId(this) == id
        private fun Uri.isDocument(id: String): Boolean = lastPathSegment != "children" && DocumentsContract.getDocumentId(this) == id
    }
}
