@file:MustUseReturnValues

package com.valoser.futacha.shared.media.edit

import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.readBytesWithin
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.WorkQueue

internal const val EDIT_SESSIONS_DIRECTORY = "private/edit_sessions"
private const val SOURCE = "source"
private const val NAME = "name.txt"
/** There when the picture is a drawing made in the app: a board that takes only drawings takes no other. */
private const val DRAWN = "drawn"
private const val DOCUMENT = "document.json"
private const val MAX_SOURCE_BYTES = 32L * 1024 * 1024
private const val MAX_NAME_BYTES = 4L * 1024
private const val MAX_DOCUMENT_BYTES = 4L * 1024 * 1024
private val SESSION_ID = Regex("""[a-z0-9-]{1,64}""")

/**
 * An editing session kept in a private folder of its own, so the person's work survives the process ending while the
 * folder picker (or anything else) has the app in the background: the picture as it was picked and the document after
 * each committed edit. Only the session's id goes into saved state; the bytes never do.
 *
 * - Every field of the picture comes back as it was (its bytes, name and whether it was drawn).
 * - [begin] writes the source first and its name last: a folder without the name is a session cut short, read as none.
 *   A begin whose caller is cancelled removes what it wrote: the caller never gets the id to name or end it.
 * - Each file is written whole or not at all (the app's own replacing write). Every operation runs on one queue for each
 *   file system, one at a time and holding no lock (the disk is not touched under a lock: LockIoArchitectureTest): a
 *   screen made again reads after what the screen before it still had to write.
 * - [end] removes the folder; [removeAllBut] removes every other one (a session left by a process that ended before it
 *   could end it), looked for at each start with no record needed.
 * - A failure is answered, never thrown: the editor goes on as before, only without the safety net.
 *
 * The undo steps are not kept: a session brought back starts its history at the kept document.
 */
internal class EditSessionFiles(private val files: FileSystem, private val directory: String = EDIT_SESSIONS_DIRECTORY) {
    class Kept(val source: ImageData, val document: String?)

    /** Every operation runs on this queue, one at a time: a cleanup never takes a session being begun or written. */
    private val queue = queueOf(files)

    /** The session begun or read back by this holder, which [removeAllBut] always keeps (read and set on the queue). */
    @Volatile private var live: String? = null

    /** [work] on the queue; a caller cancelled waits for it to end, so the next step comes after what it did. */
    private suspend fun <T> inTurn(work: suspend () -> T): T =
        queue.run(WorkQueue.CallerCancel.WaitsForItsWork) { work() }.getOrThrow()

    suspend fun begin(source: ImageData, id: String): Result<String> = runSuspendCatchingPreservingCancellation {
        require(SESSION_ID.matches(id)) { "Not a session id" }
        val folder = folderOf(id)
        try {
            inTurn {
            live = id
            try {
                files.writeBytes("$folder/$SOURCE", source.bytes).getOrThrow()
                if (source.isHandwriting) files.writeBytes("$folder/$DRAWN", ByteArray(0)).getOrThrow()
                files.writeString("$folder/$NAME", source.fileName).getOrThrow()
            } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // whatever failed, then thrown on
                // Started but not whole: nothing of it is left to be taken for a session.
                val _ = files.deleteRecursively(folder) // a folder not removed now goes at the next start's look
                if (live == id) live = null
                throw failure
            }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // The caller was cancelled, before the queue took the work or while it ran (the work goes on to its end, the
            // answer is lost): it never gets the id, so nothing would name this session or end it. What was written goes
            // now, after the work, on the same queue.
            // Its own failure (a full queue) does not replace the cancel: the folder then goes at the next start's look.
            val _ = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runSuspendCatchingPreservingCancellation {
                    inTurn {
                        val _ = files.deleteRecursively(folder)
                        if (live == id) live = null
                    }
                }
            }
            throw cancelled
        }
        id
    }

    suspend fun keepDocument(id: String, text: String): Result<Unit> = runSuspendCatchingPreservingCancellation {
        require(SESSION_ID.matches(id)) { "Not a session id" }
        inTurn { files.writeString("${folderOf(id)}/$DOCUMENT", text).getOrThrow() }
    }

    /** The session [id] keeps; null when there is none (never begun, cut short, or ended). */
    suspend fun read(id: String): Result<Kept?> = runSuspendCatchingPreservingCancellation {
        if (!SESSION_ID.matches(id)) return@runSuspendCatchingPreservingCancellation null
        val folder = folderOf(id)
        inTurn {
        if (!files.exists("$folder/$NAME")) return@inTurn null
        live = id
        val name = files.readStringWithin("$folder/$NAME", MAX_NAME_BYTES).getOrThrow()
        val bytes = files.readBytesWithin("$folder/$SOURCE", MAX_SOURCE_BYTES).getOrThrow()
        val document = if (files.exists("$folder/$DOCUMENT")) {
            files.readStringWithin("$folder/$DOCUMENT", MAX_DOCUMENT_BYTES).getOrThrow()
        } else null
        val drawn = files.exists("$folder/$DRAWN")
        // Opened again: its days start over ([removeSessionsOlderThan]). Not whole-or-nothing work: a failure changes nothing.
        files.writeString("$folder/$NAME", name).onFailure { Logger.w("EditSessionFiles", "An opened session keeps its older time: ${it.message}") }
        Kept(ImageData(bytes, name, isHandwriting = drawn), document)
        }
    }

    suspend fun end(id: String): Result<Unit> = runSuspendCatchingPreservingCancellation {
        if (SESSION_ID.matches(id)) inTurn {
            if (live == id) live = null
            files.deleteRecursively(folderOf(id)).getOrThrow()
        }
    }

    /** Removes every kept session but [keep] and the live one; answers how many went. */
    suspend fun removeAllBut(keep: String?): Result<Int> = runSuspendCatchingPreservingCancellation {
        inTurn {
            if (!files.exists(directory)) return@inTurn 0
            files.listFiles(directory).map { it.substringAfterLast('/') }
                .filter { it != keep && it != live }
                .count { name -> files.deleteRecursively("$directory/$name").isSuccess }
        }
    }

    private fun folderOf(id: String) = "$directory/$id"

    companion object {
        /** One queue for each file system, for as long as that lives. The lock guards only the map. */
        private val queues = java.util.WeakHashMap<FileSystem, WorkQueue>()
        private fun queueOf(files: FileSystem): WorkQueue =
            synchronized(queues) { queues.getOrPut(files) { WorkQueue("edit-sessions", maxRequests = 64) } }

        /**
         * A new session's id: its own (never one an earlier session could hold), starting with when it was made, so a
         * session no screen will name again can be aged out ([removeSessionsOlderThan]) without asking the file system.
         */
        fun newId(nowMillis: Long = kotlin.time.Clock.System.now().toEpochMilliseconds()): String =
            "$nowMillis-${kotlin.uuid.Uuid.random()}"

        private suspend fun lastUsed(files: FileSystem, folder: String, made: Long): Long =
            listOf(NAME, DOCUMENT).mapNotNull { files.lastModifiedMillis("$folder/$it") }.maxOrNull()?.coerceAtLeast(made) ?: made

        private fun madeAt(id: String): Long? = id.substringBefore('-').toLongOrNull()

        /**
         * Removes the sessions under [root] (directly, or one folder down) last kept or opened before [cutoffMillis]:
         * those of screens the process ended under and the person never opened again (their saved state is gone). When
         * it was made does not decide: an edit begun last week and worked on today was removed under the open editor.
         * One whose id says no time is left alone. Answers how many went.
         *
         * [savedStateCameBack]: this start brought screens back from their saved state. One of them may name a session it
         * has not opened yet, however old, and nothing here can tell which: none goes at such a start.
         */
        suspend fun removeSessionsOlderThan(files: FileSystem, root: String, cutoffMillis: Long, savedStateCameBack: Boolean): Result<Int> =
            runSuspendCatchingPreservingCancellation {
                if (savedStateCameBack || !files.exists(root)) return@runSuspendCatchingPreservingCancellation 0
                var removed = 0
                files.listFiles(root).map { it.substringAfterLast('/') }.forEach { name ->
                    val made = madeAt(name)
                    if (made != null) {
                        if (lastUsed(files, "$root/$name", made) < cutoffMillis && files.deleteRecursively("$root/$name").isSuccess) removed++
                    } else if (files.exists("$root/$name")) {
                        // A screen's folder: its sessions are one level down; the folder goes once it is empty.
                        files.listFiles("$root/$name").map { it.substringAfterLast('/') }.forEach { id ->
                            val time = madeAt(id)
                            if (time != null && lastUsed(files, "$root/$name/$id", time) < cutoffMillis && files.deleteRecursively("$root/$name/$id").isSuccess) removed++
                        }
                        if (files.listFiles("$root/$name").isEmpty()) { val _ = files.deleteRecursively("$root/$name") }
                    }
                }
                removed
            }
    }
}
