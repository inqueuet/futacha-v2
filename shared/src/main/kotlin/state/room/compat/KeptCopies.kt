package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.StoredRead
import com.valoser.futacha.shared.util.moveStoredFileOrThrow
import com.valoser.futacha.shared.util.readStoredFile
import com.valoser.futacha.shared.util.replaceStoredFileOrThrow
import java.io.File

/**
 * Which copy of a source's value counts, the same rule for the move aside (under `pre-room/<number>/<source>/`), the
 * restore's return (under the app's data directory) and the import that reads it back (AppBoardsSource, OwnPostSource).
 *
 * - **The candidates** are the file at [relativeCopy] and the ones 276 and before named `<relativeCopy>-<millis>` when
 *   the name was taken. Nothing else is ever taken for the copy: `.new`, `.partial` and `tmp_*.tmp` are unfinished writes (they go),
 *   and a file set aside as unproven (`.unproven-<millis>`) is kept for a person to find, never read.
 * - **A candidate counts** only when it is read whole and [decodes]. One that does not is neither taken nor deleted.
 * - **The choice**: no counting candidate, one value (every counting candidate holds the same text), or several values,
 *   which no rule can choose between (newest first would be a guess: a file's name says when it was moved, not which value
 *   was right) and which the caller leaves as they are.
 */
internal class KeptCopies(
    private val relativeCopy: String,
    private val decodes: (String) -> Boolean,
    private val maxBytes: Long,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    sealed interface Choice {
        data object None : Choice
        data class One(val text: String) : Choice
        data class Several(val names: List<String>) : Choice
        /** A candidate could not be read: whether it counts is not known. */
        data class Unknown(val name: String, val cause: Exception) : Choice
    }

    private val name = File(relativeCopy).name
    private val alternate = Regex("""${Regex.escape(name)}-\p{Nd}+""")

    /** The candidate files under [base] (the canonical one first). */
    fun candidates(base: File): List<File> {
        val folder = File(base, relativeCopy).parentFile ?: return emptyList()
        val all = folder.listFiles().orEmpty().filter { it.isFile && (it.name == name || alternate.matches(it.name)) }
        return all.sortedBy { it.name != name }
    }

    fun choose(base: File): Choice {
        val counting = mutableListOf<Pair<String, String>>()
        candidates(base).forEach { file ->
            when (val stored = readStoredFile(file, maxBytes)) {
                StoredRead.Missing, StoredRead.TooLarge -> Unit
                is StoredRead.Unreadable -> return Choice.Unknown(file.name, stored.cause)
                is StoredRead.Content -> stored.bytes.decodeToString().takeIf(decodes)?.let { counting += file.name to it }
            }
        }
        val values = counting.map { it.second }.distinct()
        return when (values.size) {
            0 -> Choice.None
            1 -> Choice.One(values.single())
            else -> Choice.Several(counting.map { it.first })
        }
    }

    /** Removes the unfinished writes under [root] (provably not a copy: their names are never a final one). */
    fun dropUnfinished(root: File) {
        root.walkTopDown().filter { it.isFile && it.isUnfinishedWrite() }.toList()
            .forEach { check(it.delete() || !it.exists()) { "could not remove the unfinished ${it.name}" } }
    }

    /**
     * Writes [text] as the copy under [root], whole and synced, after setting aside every candidate that holds something
     * else (renamed `.unproven-<millis>`: kept, never read). Read back and compared before it is taken as written.
     */
    fun write(root: File, text: String) {
        candidates(root).forEach { file ->
            val same = (readStoredFile(file, maxBytes) as? StoredRead.Content)?.bytes?.decodeToString() == text
            if (!same) setAside(file)
        }
        val copy = File(root, relativeCopy)
        replaceStoredFileOrThrow(copy, text.encodeToByteArray()) { "could not keep the copy ${copy.name}" }
        val back = (readStoredFile(copy, maxBytes) as? StoredRead.Content)?.bytes?.decodeToString()
        check(back == text) { "the copy ${copy.name} reads back otherwise" }
    }

    /** Moves each candidate under [dataDirectory] (put back by a restore) to the same name under [root]. */
    fun moveBack(dataDirectory: File, root: File) {
        candidates(dataDirectory).forEach { restored ->
            val target = File(root, File(File(relativeCopy).parent.orEmpty(), restored.name).path)
            if (target.exists()) setAside(target)
            moveStoredFileOrThrow(restored, target) { "could not move ${restored.name} aside" }
        }
    }

    private fun setAside(file: File) {
        val aside = File(file.path + ".unproven-" + nowMillis())
        moveStoredFileOrThrow(file, aside) { "could not set ${file.name} aside" }
    }
}

/** `.partial` (15.0 internal builds), `.new` (AtomicFile), `tmp_*.tmp` (StoredFile's hidden file of a killed write). */
private fun File.isUnfinishedWrite() =
    name.endsWith(".partial") || name.endsWith(".new") || (name.startsWith("tmp_") && name.endsWith(".tmp"))

/** The copy cannot be told from what is there: nothing is moved, emptied or marked done (the next start tries again). */
internal class UndecidableCopyException(message: String) : IllegalStateException(message)
