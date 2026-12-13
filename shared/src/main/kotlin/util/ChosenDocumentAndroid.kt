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
internal class AndroidChosenDocument(private val call: OutsideCall, private val context: Context, private val uri: Uri) : ChosenDocument {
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
internal class FileChosenDocumentKeep(private val context: Context, private val directory: File) : ChosenDocumentKeep {
    override fun keep(id: String, part: String, from: InputStream): Long {
        directory.mkdirs()
        return FileOutputStream(File(directory, "$id.$part.keep")).use { out ->
            val n = from.copyTo(out, 64 * 1024)
            out.fd.sync()
            n
        }
    }

    override fun openKept(id: String, part: String): InputStream = File(directory, "$id.$part.keep").inputStream()

    override fun record(id: String, documentKey: String, displayName: String) {
        val part = File(directory, "$id.record.part")
        FileOutputStream(part).use { it.write("$documentKey\n$displayName".encodeToByteArray()); it.fd.sync() }
        check(part.renameTo(File(directory, "$id.record"))) { "the record could not be named" }
    }

    override fun records(): List<ChosenDocumentRecord> = directory.listFiles().orEmpty()
        .filter { it.name.endsWith(".record") }
        .map { file ->
            val (key, name) = readRecord(file).split('\n', limit = 2).let { it[0] to it.getOrElse(1) { "file" } }
            ChosenDocumentRecord(file.name.removeSuffix(".record"), key, name, System.currentTimeMillis() - file.lastModified())
        }

    /** A record is one address and one name: read up to [MAX_RECORD_BYTES], never whole whatever its size. */
    private fun readRecord(file: File): String = file.inputStream().use { input ->
        val buffer = ByteArray(MAX_RECORD_BYTES)
        var size = 0
        while (size < buffer.size) {
            val n = input.read(buffer, size, buffer.size - size)
            if (n < 0) break
            size += n
        }
        buffer.decodeToString(0, size)
    }

    override fun rescue(id: String) {
        val name = "futacha-前の内容-" + (records().firstOrNull { it.id == id }?.displayName ?: "file")
        openKept(id, EARLIER).use { kept ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val row = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Downloads refused the copy")
                try {
                    (resolver.openOutputStream(row) ?: error("the copy cannot be written")).use { kept.copyTo(it, 64 * 1024) }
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
                val target = File(folder, "$name-${System.currentTimeMillis()}")
                FileOutputStream(target).use { out -> kept.copyTo(out, 64 * 1024); out.fd.sync() }
            }
        }
    }

    override fun drop(id: String) {
        val record = File(directory, "$id.record")
        check(!record.exists() || record.delete()) { "the record could not be removed" }
        directory.listFiles().orEmpty().filter { it.name.startsWith("$id.") && it.name.endsWith(".keep") }.forEach { it.delete() }
    }

    override fun dropUnrecorded(writing: Set<String>) {
        val files = directory.listFiles().orEmpty()
        val recorded = files.filter { it.name.endsWith(".record") }.map { it.name.removeSuffix(".record") }.toSet()
        files.filter {
            val id = it.name.substringBefore('.')
            id !in writing && ((it.name.endsWith(".keep") && id !in recorded) || it.name.endsWith(".part"))
        }.forEach { it.delete() }
    }

    private companion object {
        const val MAX_RECORD_BYTES = 4 * 1024
    }
}

internal fun chosenDocumentKeep(context: Context) = FileChosenDocumentKeep(context, File(context.filesDir, "chosen-document-keep"))

private const val WRITE_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/**
 * Writes the file at [sourcePath] to the document [uri] the person chose, as [ChosenDocument] describes, on a worker of
 * its own (a cancel closes what is open and does not wait for the other app). Holds the document's grant over a restart
 * while a record names it, so the next start can still read it.
 */
suspend fun writeChosenDocument(context: Context, uri: Uri, sourcePath: String): Result<Unit> {
    val resolver = context.contentResolver
    val held = runCatching { resolver.takePersistableUriPermission(uri, WRITE_GRANT) }.isSuccess
    try {
        return outsideWork {
            val document = AndroidChosenDocument(this, context, uri)
            replaceChosenDocument(document, uri.toString(), document.displayName(), chosenDocumentKeep(context),
                source = { File(sourcePath).inputStream() })
        }
    } finally {
        // Kept only while a record still names it (a killed process never gets here, and the grant stays for the next start).
        if (held && runCatching { chosenDocumentKeep(context).records().none { it.documentKey == uri.toString() } }.getOrDefault(false)) {
            val _ = runCatching { resolver.releasePersistableUriPermission(uri, WRITE_GRANT) }
        }
    }
}

/** At start, off the main thread: settles what a killed write left (the document is never written then). */
suspend fun recoverChosenDocuments(context: Context): Result<Unit> {
    val keep = chosenDocumentKeep(context)
    // Copies with no record are swept with no records too (a write killed while copying leaves only copies).
    sweepUnrecordedChosenCopies(keep)
    if (runCatching { keep.records().isEmpty() }.getOrDefault(true)) return Result.success(Unit)
    return outsideWork {
        recoverChosenDocuments(keep, reopen = { key -> AndroidChosenDocument(this, context, Uri.parse(key)) }) { key ->
            val _ = runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(key), WRITE_GRANT) }
        }
    }
}
