package com.valoser.futacha.shared.util

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Writing to a document the person chose in another app's picker (ACTION_CREATE_DOCUMENT). The picker may hand back a
 * file that is already there (the person picked it to replace), and another app's document cannot be renamed into
 * place: it is written where it is. So what was there is kept first.
 *
 * Nothing here is decided by a guess (ChosenDocumentReplaceTest checks each, at every operation, by failure, cancellation
 * and process death, with writes cut off half way, and with the document changed in every way by someone else while
 * the process was dead):
 * - **Order**: the source is opened before the document is touched; a source that cannot be read changes nothing.
 * - **Ownership**: no document is ever deleted (a size of 0 and a recent change time are true of the person's own files
 *   too).
 * - **Earlier content**: what the document holds and what will be written are both copied into the app, then a record
 *   names the document, before the document is emptied. A copy that cannot be made refuses the write, untouched.
 * - **After a failure, never written**: who wrote the document since this write began cannot be known (another app
 *   may have, in this run or while the process was dead; the start of what was written proves nothing). One rule for
 *   every way a write ends badly (a failure, a cancel, a kill and the next start, [recoverChosenDocuments]): the
 *   document is never written again. If it holds exactly the earlier content or exactly the new one, the record just
 *   ends. Anything else (the start of either, an edit, an empty file) is left as it is, and the earlier content is
 *   rescued as a file of its own where the person can find it (Downloads). A document that cannot be read now waits
 *   (a week at most), then is rescued the same way.
 * - **Again and again**: every step can be cut off and run again; the record ends only after the rescue is whole.
 * - **Nothing left behind**: copies of a write that fails before its record are removed at once; those a kill leaves
 *   are removed at the next start ([sweepUnrecordedChosenCopies]), records or none.
 * - **One at a time per document**: a write and a next-start check of the same document never overlap (each claims the
 *   document first; no lock is held across disk work), and the next start never removes the copies of a write in
 *   progress. A write first settles a record still owed to its document.
 * - **Whole**: a document that could not be emptied first ("w" instead of "wt") could not be shrunk back either; it is
 *   written only when it was empty.
 * - **Told only when true**: removing the record is part of the write; a write whose record stays is told as failed.
 * - **Memory**: 64 KiB buffers; the copies are on disk, never in memory.
 * - **Thread**: blocking; the caller runs it off the main thread (the Android form runs inside [outsideWork]).
 */
interface ChosenDocument {
    /** Its bytes. */
    fun openRead(): InputStream

    /** Opened for writing from the start. */
    fun openWrite(): ChosenDocumentOutput
}

/** [truncated] is false when the document could only be opened without being emptied first. */
class ChosenDocumentOutput(val stream: OutputStream, val truncated: Boolean)

/** Where the copies wait until the write is done (the app's own files). */
interface ChosenDocumentKeep {
    /** Copies [from] whole as [part] of [id]; the number of bytes. */
    fun keep(id: String, part: String, from: InputStream): Long

    fun openKept(id: String, part: String): InputStream

    /** Names the document whose copies [id] holds; written only once both copies are whole. */
    fun record(id: String, documentKey: String, displayName: String)

    /** Every record with its age in milliseconds. */
    fun records(): List<ChosenDocumentRecord>

    /** Copies the earlier content of [id] whole to a file of its own the person can find; throws when it could not. */
    fun rescue(id: String)

    /** Removes the record first, then the copies. */
    fun drop(id: String)

    /** Copies with no record (a process killed while copying), except those of [writing] (copies being made now). */
    fun dropUnrecorded(writing: Set<String>)
}

class ChosenDocumentRecord(val id: String, val documentKey: String, val displayName: String, val ageMillis: Long)

/** The steps, in order, for the tests' hooks. */
enum class ChosenDocumentStep { SOURCE_OPENED, KEPT, RECORDED, OPENED, WRITTEN, CLOSED, DONE }

/** A document that cannot be read is waited for this long, then its earlier content is rescued. */
internal const val CHOSEN_DOCUMENT_RECORD_KEEP_MILLIS = 7L * 24 * 60 * 60 * 1000

internal const val EARLIER = "earlier"
internal const val NEW = "new"
private const val PIECE = 64 * 1024

/** Documents a write or a next-start check is working on now, in this process. */
private val claimed = ConcurrentHashMap.newKeySet<String>()

/** Records whose copies a write of this process is making now. */
private val writing = ConcurrentHashMap.newKeySet<String>()

/** Another write or check of the same document is under way. */
class ChosenDocumentBusyException : java.io.IOException("同じファイルへの書き込みが続いています。終わってから試してください。")

/**
 * Writes [source] to [document], as [ChosenDocument] describes. Throws when it could not (the earlier content then is
 * in the document whole, or rescued, or its record waits for the next start); cancellation is rethrown after the same.
 */
suspend fun replaceChosenDocument(
    document: ChosenDocument,
    documentKey: String,
    displayName: String,
    keep: ChosenDocumentKeep,
    source: () -> InputStream,
    step: (ChosenDocumentStep) -> Unit = {},
) {
    source().use { input ->
        step(ChosenDocumentStep.SOURCE_OPENED)
        if (!claimed.add(documentKey)) throw ChosenDocumentBusyException()
        try {
            // A record still owed to this document (a write killed earlier) is settled first, by the next-start rules.
            for (owed in keep.records()) if (owed.documentKey == documentKey) check(settle(document, keep, owed)) {
                "an earlier write to this document is not settled yet"
            }
            val id = "kept-${System.currentTimeMillis()}-${(0..Int.MAX_VALUE).random()}"
            writing += id
            try {
                val _ = document.openRead().use { keep.keep(id, EARLIER, it) }
                val _ = keep.keep(id, NEW, input)
                step(ChosenDocumentStep.KEPT)
                keep.record(id, documentKey, displayName)
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                // The document is not touched yet: what was copied (a full disk may stop it half way) goes at once.
                withContext(NonCancellable) { val _ = runCatching { keep.drop(id) } }
                throw failure
            } finally {
                writing -= id
            }
            step(ChosenDocumentStep.RECORDED)
            writeRecorded(document, keep, ChosenDocumentRecord(id, documentKey, displayName, ageMillis = 0), step)
        } finally {
            claimed.remove(documentKey)
        }
    }
}

private suspend fun writeRecorded(document: ChosenDocument, keep: ChosenDocumentKeep, record: ChosenDocumentRecord, step: (ChosenDocumentStep) -> Unit) {
    val id = record.id
    try {
        val output = document.openWrite()
        step(ChosenDocumentStep.OPENED)
        if (!output.truncated && keep.openKept(id, EARLIER).use { it.read() >= 0 }) {
            // Could not be emptied first, so could not be shrunk back either: refused.
            val _ = runCatching { output.stream.close() }
            error("this app cannot replace a file in place")
        }
        output.stream.use { sink ->
            keep.openKept(id, NEW).use { from ->
                val buffer = ByteArray(PIECE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = from.read(buffer)
                    if (n < 0) break
                    sink.write(buffer, 0, n)
                }
            }
            step(ChosenDocumentStep.WRITTEN)
        }
        step(ChosenDocumentStep.CLOSED)
        // Part of the write: a record left behind would have the next start look at this document again.
        keep.drop(id)
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
        if (failure is Error && failure !is OutOfMemoryError) throw failure
        // The same rule as after a restart: never written again; rescued unless it is still there whole.
        withContext(NonCancellable) { val _ = settle(document, keep, record) }
        throw failure
    }
    step(ChosenDocumentStep.DONE)
}

/** Whether [doc] holds exactly the first bytes of [part]; and whether exactly all of it (its length too). */
private class Match(val start: Boolean, val whole: Boolean)

private fun match(doc: InputStream, part: InputStream): Match {
    val d = ByteArray(PIECE)
    val p = ByteArray(PIECE)
    while (true) {
        val a = readFully(doc, d)
        val b = readFully(part, p)
        // Both read in whole pieces until their end, so the counts line up piece by piece.
        for (i in 0 until minOf(a, b)) if (d[i] != p[i]) return Match(start = false, whole = false)
        if (a > b) return Match(start = false, whole = false)
        if (a < PIECE) return Match(start = true, whole = a == b && b < PIECE)
    }
}

private fun readFully(input: InputStream, into: ByteArray): Int {
    var size = 0
    while (size < into.size) {
        val n = input.read(into, size, into.size - size)
        if (n < 0) break
        size += n
    }
    return size
}

private fun matchKept(document: ChosenDocument, keep: ChosenDocumentKeep, id: String, part: String) =
    document.openRead().use { doc -> keep.openKept(id, part).use { match(doc, it) } }

/**
 * The one rule after any failure ([ChosenDocument]): the document is never written. Exactly the earlier content or
 * exactly the new one ends the record; anything else leaves the document as it is and rescues the earlier content
 * first. True once the record is settled; false when it waits (the document cannot be read now, or the rescue failed).
 */
private fun settle(document: ChosenDocument?, keep: ChosenDocumentKeep, record: ChosenDocumentRecord): Boolean = try {
    val readable = document != null && runCatching { document.openRead().close() }.isSuccess
    when {
        readable && (matchKept(document!!, keep, record.id, EARLIER).whole || matchKept(document, keep, record.id, NEW).whole) ->
            keep.drop(record.id)
        !readable && record.ageMillis <= CHOSEN_DOCUMENT_RECORD_KEEP_MILLIS -> return false
        else -> {
            if (keep.openKept(record.id, EARLIER).use { it.read() >= 0 }) {
                Logger.w(CHOSEN_DOCUMENT_TAG, "A document left as it is: its earlier content is rescued as a file of its own")
                keep.rescue(record.id)
            }
            keep.drop(record.id)
        }
    }
    true
} catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
    Logger.w(CHOSEN_DOCUMENT_TAG, "A record could not be settled yet: ${failure.message}")
    false
}

/**
 * At start: settles every record a killed process left, by the next-start rules ([ChosenDocument]). [reopen] gives the
 * document of a key (null when it can no longer be opened). [settled] is told each key that no longer has a record. A
 * document a write of this process is working on is left to that write.
 */
fun recoverChosenDocuments(keep: ChosenDocumentKeep, reopen: (String) -> ChosenDocument?, settled: (String) -> Unit = {}) {
    sweepUnrecordedChosenCopies(keep)
    for (record in runCatching { keep.records() }.getOrDefault(emptyList())) {
        if (!claimed.add(record.documentKey)) continue
        try {
            if (settle(runCatching { reopen(record.documentKey) }.getOrNull(), keep, record)) settled(record.documentKey)
        } finally {
            claimed.remove(record.documentKey)
        }
    }
}

/** Removes copies no record names (a write killed before its record), except those a write is making now. */
fun sweepUnrecordedChosenCopies(keep: ChosenDocumentKeep) {
    // Tried again at every start; copies left meanwhile only take room.
    val _ = runCatching { keep.dropUnrecorded(writing.toSet()) }
}

private const val CHOSEN_DOCUMENT_TAG = "ChosenDocument"
