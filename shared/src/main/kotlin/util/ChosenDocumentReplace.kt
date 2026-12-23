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
 *   document first; no lock is held across disk work). A write first settles a record still owed to its document.
 * - **Copies of a write in progress are never swept**: every id is claimed ([writing]) before its first copy is made, and
 *   the sweep claims each id it would remove, then looks for its record again, so a write that starts while the sweep
 *   lists finds its id taken or keeps it whole (the sweep took the ids to keep before it listed, and removed the copies
 *   of a write that began in between).
 * - **Another app's edit before the write**: just before the document is opened for writing, it is read again and must
 *   still hold exactly the earlier content kept; otherwise it is never written (the same rule as after a failure).
 *   Reading and opening cannot be one step on a provider, so an edit in that last moment is still possible.
 * - **The record is read back whole or not at all**: its address and name round-trip exactly, a record that would not fit
 *   is refused before the document is touched, and a record that cannot be read now is never taken for none (nor a list
 *   of records that cannot be read for an empty one). A record not of this form is settled the safe way: its earlier
 *   content rescued, the document never written.
 * - **Whole**: a document that could not be emptied first ("w" instead of "wt") could not be shrunk back either; it is
 *   written only when it was empty.
 * - **Read back before the earlier content goes**: a provider may answer that a write and its close worked and keep a
 *   part of it, or nothing. The document is read again (a few times, for one that shows a write a little later) and must
 *   hold exactly the new content; until then the earlier content is kept, and else it is a failure as any other.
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

/** [ChosenDocumentKeep.keep] found a copy under that id and part already; it made and changed nothing. */
class KeptNameTakenException(name: String) : java.io.IOException("a kept copy is already at $name")

/** Ids tried before a write gives up (each is the time and 64 random bits, so a second try is already rare). */
private const val KEPT_ID_TRIES = 8

/** Where the copies wait until the write is done (the app's own files). */
interface ChosenDocumentKeep {
    /**
     * Copies [from] whole as [part] of [id]; the number of bytes. The copy's file is made only when none is there:
     * [KeptNameTakenException] when one is (nothing is made or changed then), never a write over it.
     */
    fun keep(id: String, part: String, from: InputStream): Long

    fun openKept(id: String, part: String): InputStream

    /** Whether that copy is there; throws when it cannot be told (never "no" for a directory that did not answer). */
    fun holds(id: String, part: String): Boolean

    /**
     * Names the document whose copies [id] holds, and the grant bits this write added ([addedGrant], given back after a
     * restart, and only those); written only once both copies are whole. Throws [ChosenRecordTooLongException] (nothing
     * written) when it would not be read back whole.
     */
    fun record(id: String, documentKey: String, displayName: String, addedGrant: Int)

    /** Every record with its age in milliseconds, and those that cannot be read; throws when the list cannot be read. */
    fun records(): ChosenDocumentRecords

    /** Copies the earlier content of [id] whole to a file of its own the person can find; throws when it could not. */
    fun rescue(id: String)

    /** Removes the record first, then the copies. */
    fun drop(id: String)

    /**
     * Copies with no record (a process killed while copying). Each id is [claim]ed before its copies go (false: a write
     * has it, it is left) and [release]d after; its record is looked for again once claimed.
     */
    fun dropUnrecorded(claim: (String) -> Boolean, release: (String) -> Unit)
}

/** [addedGrant] is null for a record of an earlier version, which did not say: its grant is then never given back. */
class ChosenDocumentRecord(val id: String, val documentKey: String, val displayName: String, val ageMillis: Long, val addedGrant: Int?)

/** The records read, and the ids of those that could not be. */
class ChosenDocumentRecords(val read: List<ChosenDocumentRecord>, val unreadable: List<UnreadableChosenRecord>)

class UnreadableChosenRecord(val id: String, val why: UnreadableWhy)

enum class UnreadableWhy {
    /** It could not be read now (it may be later): nothing is decided from it. */
    NotReadNow,

    /** Read, but not of this form (cut, damaged, of an unknown version): its earlier content is rescued, the document never written. */
    NotOurForm,
}

/** A record that would not be read back whole; the write is refused before the document is touched. */
class ChosenRecordTooLongException(bytes: Int, max: Int) :
    java.io.IOException("the write's record would be $bytes bytes, past $max: refused before the document was touched")

/** The document changed (another app) after its earlier content was kept: it was not written. */
class ChosenDocumentChangedException : java.io.IOException("ファイルが他のアプリで変更されたため、上書きしませんでした。")

/** Every byte was given to the document and its app reported no failure, yet the document does not hold them all. */
class ChosenDocumentNotKeptException : java.io.IOException("the document does not hold all that was written to it")

/** The steps, in order, for the tests' hooks. */
enum class ChosenDocumentStep { SOURCE_OPENED, KEPT, RECORDED, OPENED, WRITTEN, CLOSED, DONE }

/** A document that cannot be read is waited for this long, then its earlier content is rescued. */
internal const val CHOSEN_DOCUMENT_RECORD_KEEP_MILLIS = 7L * 24 * 60 * 60 * 1000

internal const val EARLIER = "earlier"
internal const val NEW = "new"
private const val PIECE = 64 * 1024

/** Documents a write or a next-start check is working on now, in this process. */
private val claimed = ConcurrentHashMap.newKeySet<String>()

/** Ids claimed now: by a write making its copies, or by the sweep or a settle removing them. One claim per id. */
private val writing = ConcurrentHashMap.newKeySet<String>()

/** Another write or check of the same document is under way. */
class ChosenDocumentBusyException : java.io.IOException("同じファイルへの書き込みが続いています。終わってから試してください。")

/**
 * Writes [source] to [document], as [ChosenDocument] describes. Throws when it could not (the earlier content then is
 * in the document whole, or rescued, or its record waits for the next start); cancellation is rethrown after the same.
 */
suspend fun replaceChosenDocument(
    document: ChosenDocument,
    /**
     * The same document through an opening of its own, for the look after a failure: a cancel has stopped [document] for
     * good by then, and a look through it found "cannot be read" and rescued nothing.
     */
    reopen: () -> ChosenDocument,
    documentKey: String,
    displayName: String,
    keep: ChosenDocumentKeep,
    source: () -> InputStream,
    /** The grant bits this write's holding added ([GrantInHand.addedFlags]); 0 when it took none. Recorded, never guessed. */
    addedGrant: Int,
    step: (ChosenDocumentStep) -> Unit = {},
    /** A new id for the copies (tests give one that is taken); a time and 64 random bits. */
    newId: () -> String = { "kept-${System.currentTimeMillis()}-${kotlin.random.Random.nextLong().toULong().toString(36)}" },
) {
    source().use { input ->
        step(ChosenDocumentStep.SOURCE_OPENED)
        if (!claimed.add(documentKey)) throw ChosenDocumentBusyException()
        try {
            // A record still owed to this document (a write killed earlier) is settled first, by the next-start rules. One
            // that cannot be read now may be this document's: the write waits for it (a list that cannot be read throws).
            val owed = keep.records()
            check(owed.unreadable.none { it.why == UnreadableWhy.NotReadNow }) { "an earlier write's record cannot be read now" }
            for (record in owed.unreadable) settleNotOurForm(keep, record.id)
            for (record in owed.read) if (record.documentKey == documentKey) check(settle(document, keep, record)) {
                "an earlier write to this document is not settled yet"
            }
            // The id is only a hint (a time and random bits): its first copy is made only where none is, and a taken id
            // is left as it is (its copies are another write's, never dropped here) for a new one.
            var tries = 0
            var id: String
            while (true) {
                id = newId()
                // Claimed before its first copy: the sweep never removes copies of a claimed id.
                if (!writing.add(id)) {
                    if (++tries >= KEPT_ID_TRIES) throw KeptNameTakenException(id)
                    continue
                }
                val taken = try {
                    val _ = document.openRead().use { keep.keep(id, EARLIER, it) }
                    false
                } catch (taken: KeptNameTakenException) {
                    writing -= id
                    if (++tries >= KEPT_ID_TRIES) throw taken
                    true
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                    withContext(NonCancellable) { val _ = runCatching { keep.drop(id) } }
                    writing -= id
                    throw failure
                }
                if (!taken) break
            }
            try {
                val _ = keep.keep(id, NEW, input)
                step(ChosenDocumentStep.KEPT)
                keep.record(id, documentKey, displayName, addedGrant)
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                // The document is not touched yet: what was copied (a full disk may stop it half way) goes at once.
                withContext(NonCancellable) { val _ = runCatching { keep.drop(id) } }
                throw failure
            } finally {
                writing -= id
            }
            step(ChosenDocumentStep.RECORDED)
            writeRecorded(document, reopen, keep, ChosenDocumentRecord(id, documentKey, displayName, ageMillis = 0, addedGrant), step)
        } finally {
            claimed.remove(documentKey)
        }
    }
}

private suspend fun writeRecorded(
    document: ChosenDocument,
    reopen: () -> ChosenDocument,
    keep: ChosenDocumentKeep,
    record: ChosenDocumentRecord,
    step: (ChosenDocumentStep) -> Unit
) {
    val id = record.id
    try {
        // Another app's edit since the earlier content was kept: never written over (settled below as any failure).
        if (!matchKept(document, keep, id, EARLIER).whole) throw ChosenDocumentChangedException()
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
        if (!holdsTheNewContent(document, keep, id)) throw ChosenDocumentNotKeptException()
        // Part of the write: a record left behind would have the next start look at this document again.
        keep.drop(id)
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
        if (failure is Error && failure !is OutOfMemoryError) throw failure
        // The same rule as after a restart: never written again; rescued unless it is still there whole.
        withContext(NonCancellable) { val _ = settle(runCatching(reopen).getOrNull(), keep, record) }
        throw failure
    }
    step(ChosenDocumentStep.DONE)
}

/** Whether [document] reads back as the whole new content of [id], asked again a little later when it does not yet. */
private suspend fun holdsTheNewContent(document: ChosenDocument, keep: ChosenDocumentKeep, id: String): Boolean {
    for (wait in READ_BACK_WAITS_MILLIS) {
        if (wait > 0) kotlinx.coroutines.delay(wait)
        if (matchKept(document, keep, id, NEW).whole) return true
    }
    return false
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
 * A record not of this form: the document it named is not known, so it is never written; the earlier content is rescued
 * (when there is one) and the record ends. Claimed by its id like a write's copies; left when a write has the id.
 */
private fun settleNotOurForm(keep: ChosenDocumentKeep, id: String) {
    if (!writing.add(id)) return
    try {
        // An open or a read that fails is not "no earlier content": it throws, and the copy waits for the next start.
        if (keep.holds(id, EARLIER) && keep.openKept(id, EARLIER).use { it.read() >= 0 }) keep.rescue(id)
        keep.drop(id)
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
        Logger.w(CHOSEN_DOCUMENT_TAG, "A record not of this form could not be settled yet: ${failure.message}")
    } finally {
        writing.remove(id)
    }
}

/**
 * At start: settles every record a killed process left, by the next-start rules ([ChosenDocument]). [reopen] gives the
 * document of a key (null when it can no longer be opened). [settled] is told each record that no longer is there. A
 * document a write of this process is working on is left to that write. Each record on its own: one that cannot be read
 * now is left for the next start, and the others are settled. Throws when the list of records cannot be read.
 */
fun recoverChosenDocuments(keep: ChosenDocumentKeep, reopen: (String) -> ChosenDocument?, settled: (ChosenDocumentRecord) -> Unit = {}) {
    sweepUnrecordedChosenCopies(keep)
    val records = keep.records()
    for (record in records.unreadable) if (record.why == UnreadableWhy.NotOurForm) settleNotOurForm(keep, record.id)
    for (record in records.read) {
        if (!claimed.add(record.documentKey)) continue
        try {
            if (settle(runCatching { reopen(record.documentKey) }.getOrNull(), keep, record)) settled(record)
        } finally {
            claimed.remove(record.documentKey)
        }
    }
}

/** Removes copies no record names (a write killed before its record), never those of an id a write has claimed. */
fun sweepUnrecordedChosenCopies(keep: ChosenDocumentKeep) {
    // Tried again at every start; copies left meanwhile only take room.
    val _ = runCatching { keep.dropUnrecorded(claim = { writing.add(it) }, release = { writing.remove(it) }) }
}

private const val CHOSEN_DOCUMENT_TAG = "ChosenDocument"
