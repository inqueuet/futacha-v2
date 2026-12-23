package com.valoser.futacha.shared.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

/**
 * The whole of a text too long for the saved state, kept in an app-private folder (no backup, no other app) under the
 * hash of its content, so a screen made again after the process was killed gets the whole text back
 * ([boundedSavedText], [restoredText]). The saved state holds only the hash, the length and the text's start.
 *
 * What it promises (SavedTextFilesTest checks each):
 * - **Whole or nothing**: a file is written by [replaceStoredFile] (a hidden file, synced, named once whole); a file is
 *   taken only when its length
 *   and its hash are the ones saved, so a cut file (a kill while it was written) or any other content is never taken for
 *   the text. When it cannot be taken, [restoredText] says the loss in the text itself, never silently.
 * - **Threads**: the writes and deletes run one at a time on their own thread, never on the caller's (the save runs on
 *   the main thread). The one read is of one file, bounded by the saved length, only when a screen is restored after the
 *   process was killed with such a text.
 * - **How long a file stays**: at most [FORGOTTEN_AGE_MILLIS] after the text was sent or cleared ([forget]: another form
 *   may hold the same text, and its saved state then names the same file), and at most [MAX_AGE_MILLIS] after it was last saved, at most [MAX_FILES] files (the oldest go first); [install] tidies at each start.
 * - **Size and the caller's thread**: texts of up to [MAX_CHARS] characters (far more than a post takes). The caller's
 *   thread only hashes the text (about 0.3 MB at most); the bytes are made on the files' thread. A longer text is kept in
 *   the process only, and after a kill comes back as its start with the line saying how much was lost.
 */
object SavedTextFiles {
    const val MAX_CHARS = 100_000
    const val MAX_FILES = 32
    const val MAX_AGE_MILLIS = 7L * 24 * 60 * 60 * 1000

    /** How long the file of a sent or cleared text still stays, for another form with the same text (which saves it anew). */
    const val FORGOTTEN_AGE_MILLIS = 24L * 60 * 60 * 1000
    private const val SUFFIX = ".txt"

    @Volatile
    private var folder: File? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Where the files go (the app's no-backup folder); the leftovers of earlier runs are tidied on the files' thread. */
    fun install(directory: File, nowMillis: () -> Long = System::currentTimeMillis) {
        folder = directory
        scope.launch { tidy(directory, nowMillis()) }
    }

    /**
     * The key of [text]: the hash of its content. Only for a text of at most [MAX_CHARS] characters: [keep] and [forget]
     * check the length first, so a longer text (kept in the process only) is never hashed on the caller's thread.
     */
    internal fun keyOf(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    /**
     * Keeps [text] in a file and gives its key; null when it is not kept (longer than [MAX_CHARS], or nowhere to keep it):
     * then only the process has it. The length is checked before the text is hashed.
     */
    fun keep(text: String): String? {
        val directory = folder ?: return null
        if (text.length > MAX_CHARS) return null
        val key = keyOf(text)
        scope.launch { write(directory, key, text) }
        return key
    }

    /** The text kept under [key], when the file holds exactly [length] characters whose hash is [key]; else null. */
    fun read(key: String, length: Int): String? {
        val directory = folder ?: return null
        if (length !in 0..MAX_CHARS || !key.matches(KEY)) return null
        // UTF-8 takes at most 3 bytes for a UTF-16 unit (a pair of units, 4).
        val read = readStoredFile(File(directory, key + SUFFIX), length * 3L + 4) as? StoredRead.Content ?: return null
        return read.bytes.decodeToString().takeIf { it.length == length && keyOf(it) == key }
    }

    /** The files of [texts] go soon (they were sent, or their fields were cleared). */
    fun forget(vararg texts: String) {
        texts.forEach(::forget)
    }

    /** The file of [text] goes soon (it was sent, or the field was cleared): by the tidy of a start after [FORGOTTEN_AGE_MILLIS]. */
    fun forget(text: String) {
        val directory = folder ?: return
        // Never kept in a file: short enough for the saved state, or too long for a file (and then not hashed).
        if (text.length <= SAVED_TEXT_MAX_CHARS || text.length > MAX_CHARS) return
        val key = keyOf(text)
        scope.launch {
            // Not made older (the file is gone, or the time was refused): it goes at its own time.
            val _ = File(directory, key + SUFFIX).setLastModified(System.currentTimeMillis() - MAX_AGE_MILLIS + FORGOTTEN_AGE_MILLIS)
        }
    }

    /** For tests: no folder, as in a process that never installed one. */
    internal fun uninstall() { folder = null }

    /** For tests: waits until the work given so far ended. */
    internal suspend fun idle() = scope.launch { }.join()

    private fun write(directory: File, key: String, text: String) {
        val named = File(directory, key + SUFFIX)
        if (named.exists()) {
            // The same content again: it is newer now.
            val _ = named.setLastModified(System.currentTimeMillis()) // an older time only shortens its stay
            return
        }
        // Not written: the process still has the text, and only a kill loses it then (the restored text says so).
        val _ = directory.mkdirs()
        val written = replaceStoredFile(named, text.encodeToByteArray())
        if (written is StoredWrite.Failed) Logger.w(TAG, "A long text could not be kept: ${written.stage}")
    }

    private fun tidy(directory: File, nowMillis: Long) {
        val files = directory.listFiles().orEmpty()
        // Anything not named as a kept text (a hidden file a kill cut before it was named) is never taken: it goes.
        val (kept, others) = files.partition { it.name.endsWith(SUFFIX) && KEY.matches(it.name.removeSuffix(SUFFIX)) }
        others.forEach { val _ = it.delete() } // not removed: tried again at the next start
        kept.sortedByDescending { it.lastModified() }.forEachIndexed { index, file ->
            if (index >= MAX_FILES || nowMillis - file.lastModified() > MAX_AGE_MILLIS) {
                val _ = deleteStoredFile(file) // not removed: tried again at the next start
            }
        }
    }

    private val KEY = Regex("[0-9a-f]{64}")
    private const val TAG = "SavedTextFiles"
}
