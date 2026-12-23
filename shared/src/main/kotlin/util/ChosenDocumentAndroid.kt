@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/** Another app's document by its content address; every stream is closed when the call is cancelled. */
internal class AndroidChosenDocument(private val call: OutsideCall, context: Context, private val uri: Uri) : ChosenDocument {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    override fun openRead(): InputStream = call.open(context.contentResolver, uri) ?: error("the document gives no bytes")

    override fun openWrite(): ChosenDocumentOutput {
        // "wt" empties it first; a provider that does not know "wt" gets "w", which the caller checks.
        runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()?.let {
            return ChosenDocumentOutput(call.closeOnCancel(it), truncated = true)
        }
        val plain = context.contentResolver.openOutputStream(uri, "w") ?: error("the document cannot be written")
        return ChosenDocumentOutput(call.closeOnCancel(plain), truncated = false)
    }

    /** Its name as its app tells it, for a rescued copy (best effort). */
    fun displayName(): String = runCatching {
        call.query(context.contentResolver, uri, arrayOf(OpenableColumns.DISPLAY_NAME)) { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "file"
}

/**
 * The copies, in the app's own files (no other app reads them; the cache could be cleared under a write). A rescued
 * copy goes to Downloads (Android 10 and later, no permission needed), or to the app's own Download folder before that.
 */
internal class FileChosenDocumentKeep(context: Context, private val directory: File) : ChosenDocumentKeep {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    override fun keep(id: String, part: String, from: InputStream): Long {
        directory.mkdirs()
        val file = File(directory, "$id.$part.keep")
        // Made in the same step as it is opened, only where no file is: a taken name is told, never written over.
        val channel = try {
            java.nio.channels.FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            throw KeptNameTakenException(file.name)
        }
        return channel.use { opened ->
            // A private keep: its size is not told before, and an empty document is kept as empty (the count is returned).
            val n = copyCounted(from, java.nio.channels.Channels.newOutputStream(opened), CopyExpectation(null, emptyIsWhole = true))
            opened.force(true)
            n
        }
    }

    override fun openKept(id: String, part: String): InputStream = File(directory, "$id.$part.keep").inputStream()

    override fun holds(id: String, part: String): Boolean =
        "$id.$part.keep" in (directory.list() ?: throw java.io.IOException("the kept copies cannot be listed"))

    override fun record(id: String, documentKey: String, displayName: String, addedGrant: Int) {
        // The address is one line; the name is the rest, whatever it holds.
        require('\n' !in documentKey && '\r' !in documentKey) { "an address of more than one line" }
        val bytes = "$RECORD_HEADER\n$addedGrant\n$documentKey\n$displayName".encodeToByteArray()
        // Read back whole or refused: a record cut at the reading limit named another document (or none).
        if (bytes.size > MAX_RECORD_BYTES) throw ChosenRecordTooLongException(bytes.size, MAX_RECORD_BYTES)
        val part = File(directory, "$id.record.part")
        FileOutputStream(part).use { it.write(bytes); it.fd.sync() }
        check(part.renameTo(File(directory, "$id.record"))) { "the record could not be named" }
    }

    override fun records(): ChosenDocumentRecords {
        // A folder never made holds none; a folder that cannot be listed is not an empty one.
        if (java.nio.file.Files.notExists(directory.toPath())) return ChosenDocumentRecords(emptyList(), emptyList())
        val files = directory.listFiles() ?: throw java.io.IOException("the records cannot be listed")
        val read = mutableListOf<ChosenDocumentRecord>()
        val unreadable = mutableListOf<UnreadableChosenRecord>()
        for (file in files.filter { it.name.endsWith(".record") }) {
            val id = file.name.removeSuffix(".record")
            // Each on its own: one that cannot be read never stops the others.
            val bytes = try {
                readRecord(file)
            } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
                Logger.w("ChosenDocument", "A record cannot be read now: ${failure.message}")
                unreadable += UnreadableChosenRecord(id, UnreadableWhy.NotReadNow)
                continue
            }
            val record = bytes?.let { parseRecord(id, it, System.currentTimeMillis() - file.lastModified()) }
            if (record == null) unreadable += UnreadableChosenRecord(id, UnreadableWhy.NotOurForm) else read += record
        }
        return ChosenDocumentRecords(read, unreadable)
    }

    /** Its bytes, or null when it is longer than a record is ever written (cut or damaged). */
    private fun readRecord(file: File): ByteArray? = file.inputStream().use { input ->
        val buffer = ByteArray(MAX_RECORD_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val n = input.read(buffer, size, buffer.size - size)
            if (n < 0) break
            size += n
        }
        if (size > MAX_RECORD_BYTES) null else buffer.copyOf(size)
    }

    /** A record of this version, or one of the version before (an address, then a name, no grant said); null otherwise. */
    private fun parseRecord(id: String, bytes: ByteArray, ageMillis: Long): ChosenDocumentRecord? {
        val text = try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return null // cut inside a character, or not text
        }
        if (text.startsWith("$RECORD_HEADER\n")) {
            val fields = text.split('\n', limit = 4)
            if (fields.size < 4) return null
            val added = fields[1].toIntOrNull() ?: return null
            if (fields[2].isEmpty()) return null
            return ChosenDocumentRecord(id, fields[2], fields[3], ageMillis, added)
        }
        if (text.startsWith(RECORD_HEADER_PREFIX)) return null // a later version
        val fields = text.split('\n', limit = 2)
        if (fields[0].isEmpty()) return null
        return ChosenDocumentRecord(id, fields[0], fields.getOrElse(1) { "file" }, ageMillis, addedGrant = null)
    }

    override fun rescue(id: String) {
        val name = "futacha-前の内容-" + (runCatching { records().read.firstOrNull { it.id == id }?.displayName }.getOrNull() ?: "file")
        // The earlier content may be empty; a copy of it is whole only at the kept file's size.
        val expected = CopyExpectation(File(directory, "$id.$EARLIER.keep").length(), emptyIsWhole = true)
        openKept(id, EARLIER).use { kept ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val row = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Downloads refused the copy")
                try {
                    (resolver.openOutputStream(row) ?: error("the copy cannot be written")).use { val _ = copyCounted(kept, it, expected) }
                    check(resolver.update(row, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) > 0) {
                        "the copy could not be published"
                    }
                } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
                    val _ = runCatching { resolver.delete(row, null, null) }
                    throw failure
                }
            } else {
                val folder = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: error("no Download folder")
                folder.mkdirs()
                // A new file, never over an earlier rescue of the same millisecond (or of a clock set back).
                val _ = LocalNewFile.write(folder, "$name-${System.currentTimeMillis()}", "") { out -> val _ = copyCounted(kept, out, expected) }
            }
        }
    }

    override fun drop(id: String) {
        val record = File(directory, "$id.record")
        check(!record.exists() || record.delete()) { "the record could not be removed" }
        directory.listFiles().orEmpty().filter { it.name.startsWith("$id.") && it.name.endsWith(".keep") }.forEach { it.delete() }
    }

    override fun dropUnrecorded(claim: (String) -> Boolean, release: (String) -> Unit) {
        if (java.nio.file.Files.notExists(directory.toPath())) return
        val files = directory.listFiles() ?: throw java.io.IOException("the copies cannot be listed")
        val candidates = files.filter { it.name.endsWith(".keep") || it.name.endsWith(".part") }.map { it.name.substringBefore('.') }.toSet()
        for (id in candidates) {
            if (!claim(id)) continue // a write has it: its copies are being made
            try {
                // Looked for again once claimed: a record made since the list was read keeps its copies.
                if (!java.nio.file.Files.notExists(File(directory, "$id.record").toPath())) continue
                directory.listFiles().orEmpty()
                    .filter { it.name.startsWith("$id.") && (it.name.endsWith(".keep") || it.name.endsWith(".part")) }
                    .forEach { it.delete() }
            } finally {
                release(id)
            }
        }
    }

    internal companion object {
        const val MAX_RECORD_BYTES = 4 * 1024
        const val RECORD_HEADER_PREFIX = "futacha-chosen-record "
        const val RECORD_HEADER = "${RECORD_HEADER_PREFIX}2"
    }
}

internal fun chosenDocumentKeep(context: Context) = FileChosenDocumentKeep(context, File(context.filesDir, "chosen-document-keep"))

private const val WRITE_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/**
 * A file this app saved, as [FileSystem.resolveSavedFile] names it: a path of its own folders, or the address of a
 * document in a folder the person chose. An address read as a path is no file at all, so an export of a picture saved
 * to a chosen folder always failed; only [of] tells the two apart, and [open] opens each its own way.
 */
internal sealed interface SavedFileSource {
    fun open(call: OutsideCall, context: Context): InputStream

    class LocalFile(private val file: File) : SavedFileSource {
        override fun open(call: OutsideCall, context: Context): InputStream = file.inputStream()
    }

    class Document(private val uri: Uri) : SavedFileSource {
        override fun open(call: OutsideCall, context: Context): InputStream =
            call.open(context.applicationContext.contentResolver, uri) ?: error("the saved file gives no bytes")
    }

    companion object {
        fun of(resolved: String): SavedFileSource =
            if (resolved.startsWith("content://")) Document(Uri.parse(resolved)) else LocalFile(File(resolved))
    }
}

/**
 * Writes the saved file [source] to the document [uri] the person chose, as [ChosenDocument] describes, in the
 * caller's own coroutine: a cancel stops what is open, and the caller waits until the earlier content is looked after.
 * Called on work that outlives the screen (Lint checks it): a screen closing must not cut the write short. Holds the document's grant over a restart
 * while a record names it, so the next start can still read it.
 */
@OutlivesTheScreen
internal suspend fun writeChosenDocument(context: Context, uri: Uri, source: SavedFileSource): Result<Unit> {
    val write: suspend (addedGrant: Int) -> Result<Unit> = { addedGrant ->
        outsideWork {
            val document = AndroidChosenDocument(this, context, uri)
            replaceChosenDocument(document, reopen = { AndroidChosenDocument(OutsideCall {}, context, uri) }, uri.toString(), document.displayName(), chosenDocumentKeep(context),
                source = { source.open(this, context) }, addedGrant = addedGrant)
        }
    }
    val hold = appGrants.withGrant(AndroidGrantSystem(context.contentResolver), uri.toString(), WRITE_GRANT) { hand ->
        try {
            write(hand.addedFlags)
        } finally {
            // Kept while a record still names it, or when that cannot be told (a killed process never gets here, and the
            // grant stays for the next start).
            if (grantStillNeeded(chosenDocumentKeep(context), uri.toString())) hand.keep()
        }
    }
    return when (hold) {
        is GrantHold.Ran -> hold.value
        // As before: the write is tried with the grant the pick gave for now; it took none, so none goes back later.
        is GrantHold.NotTaken -> write(0)
    }
}

/** Whether a record may still name [documentKey]: one does, or one cannot be read, or the list cannot be. */
internal fun grantStillNeeded(keep: ChosenDocumentKeep, documentKey: String): Boolean =
    runCatching { keep.records() }.fold({ records ->
        records.unreadable.isNotEmpty() || records.read.any { it.documentKey == documentKey }
    }, { true })

/** At start, off the main thread: settles what a killed write left (the document is never written then). */
suspend fun recoverChosenDocuments(context: Context): Result<Unit> {
    val keep = chosenDocumentKeep(context)
    // Copies with no record are swept with no records too (a write killed while copying leaves only copies).
    sweepUnrecordedChosenCopies(keep)
    // A list that cannot be read is a failure, never "no records" (tried again at the next start).
    val listed = runCatching { keep.records() }.getOrElse { return Result.failure(it) }
    if (listed.read.isEmpty() && listed.unreadable.isEmpty()) return Result.success(Unit)
    val settled = java.util.concurrent.ConcurrentLinkedQueue<ChosenDocumentRecord>()
    val recovered = outsideWork {
        recoverChosenDocuments(keep, reopen = { key -> AndroidChosenDocument(this, context, Uri.parse(key)) }) { record -> settled += record }
    }
    // After the worker: the bits a settled record's write added go back, unless a pick of this process has the grant in
    // hand. A record of the version before did not say which bits: its grant is left (one too many is the safe side).
    settled.forEach { record ->
        val added = record.addedGrant ?: return@forEach
        appGrants.releaseLeftover(AndroidGrantSystem(context.contentResolver), record.documentKey, added and WRITE_GRANT)
    }
    return recovered
}
