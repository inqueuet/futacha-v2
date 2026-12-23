package com.valoser.futacha.shared.util

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.saveable.listSaver

/**
 * A Saver whose saved form has a size limit. Everything put into `rememberSaveable` that can grow (text, lists, a value
 * made of them) goes through one (the Lint check UnboundedSavedState): the saved state is written into a Bundle, and
 * the Activity's whole state crosses Binder, whose buffer is 1 MB for the process. A text pasted into a search box was
 * saved whole, twice, and could fail the save (TransactionTooLargeException).
 *
 * A text has one of two roles, decided where it is saved (the Lint check CuttableSavedText keeps the cuttable one to
 * search and filter words):
 * - **Never cut** ([BoundedSavedText], [boundedSavedText]): a body, a name, an id, a URL. Up to [SAVED_TEXT_MAX_CHARS]
 *   characters it is saved as itself. A longer one is kept whole in this process ([OversizedSavedValues]) and in an
 *   app-private file ([SavedTextFiles]); the saved state holds the file's key, the length and the text's start. After
 *   the process was killed the file gives it back whole; when it cannot, the text's start comes back with a line saying
 *   how much was lost ([SAVED_TEXT_LOST_NOTE]), so a body is never cut without a word (a reply cut at 2,000 characters
 *   came back as if whole).
 * - **May be cut** ([CuttableSavedText], [cuttableSavedText]): a search or filter word, which is typed again at no loss.
 *   After a kill its first [SAVED_TEXT_MAX_CHARS] characters come back, never half of a surrogate pair.
 * - **Secret** ([SecretSavedText], [secretSavedText]): a password or a delete key. Never written to a file. Up to
 *   [SAVED_TEXT_MAX_CHARS] characters it is saved as itself (as before); a longer one is kept in this process only and
 *   comes back empty after a kill, never cut (a cut key looks whole and deletes nothing). SecretSavedTextArchitectureTest
 *   finds a secret saved through any other role.
 *
 * Lists: [SAVED_LIST_MAX_CHARS] of a list's texts together; a longer list is kept in this process only and is made anew
 * after a kill (part of one is never restored).
 */
interface BoundedSaver<T> : Saver<T, Any>

/** At most this many characters of one text go into the saved state. */
const val SAVED_TEXT_MAX_CHARS = 2_000

/** At most this many characters of a list's texts together go into the saved state. */
const val SAVED_LIST_MAX_CHARS = 8_000

/** At most this many oversized values are kept in the process at once; the oldest goes first. */
internal const val OVERSIZED_SAVED_VALUES_MAX = 8

/**
 * The whole of a value too long for the saved state, kept in this process under a key the saved state holds. Each is
 * taken once, when the state is restored; the oldest goes when more than [OVERSIZED_SAVED_VALUES_MAX] wait.
 *
 * A key names this process ([processToken], new in each one): a state saved before the process was killed comes back
 * with a key no value of the new process has, so it gets its saved prefix, never another value put under the same count.
 */
internal object OversizedSavedValues : OversizedSavedValueStore()

/** One process's store of [OversizedSavedValues]; a test makes one per process it plays. */
internal open class OversizedSavedValueStore {
    private val lock = Any()
    private val values = LinkedHashMap<String, Any>()
    private var next = 0L
    private val processToken: String = java.util.UUID.randomUUID().toString()

    fun put(value: Any): String = synchronized(lock) {
        val key = "$processToken:${next++}"
        values[key] = value
        while (values.size > OVERSIZED_SAVED_VALUES_MAX) values.remove(values.keys.first())
        key
    }

    fun take(key: String): Any? = synchronized(lock) { values.remove(key) }

    internal fun size(): Int = synchronized(lock) { values.size }
}

/** The line put after the start of a never-cut text that could not be given back whole; [lost] characters are missing. */
fun savedTextLostNote(lost: Int): String = "\n$SAVED_TEXT_LOST_NOTE（$lost 文字）"

/** Said in a never-cut text that could not be given back whole after the app was closed. */
const val SAVED_TEXT_LOST_NOTE = "［アプリが閉じられたため、この続きを戻せませんでした］"

/** The start of a restored text that says its rest was lost ([savedTextLostNote]), or null when it says nothing lost. */
fun startOfTextWithLostRest(text: String): String? {
    val at = text.lastIndexOf("\n$SAVED_TEXT_LOST_NOTE（")
    return if (at >= 0 && text.endsWith(" 文字）")) text.substring(0, at) else null
}

/** How many characters [text] says it lost ([savedTextLostNote]); 0 when it says nothing lost. */
fun charactersLostFrom(text: String): Int =
    if (startOfTextWithLostRest(text) == null) 0 else text.substringAfterLast('（').removeSuffix(" 文字）").toIntOrNull() ?: 0

/** The mark of a never-cut text saved by key: [mark, process key, file key, length, start]. */
private const val KEPT_MARK = "futacha.kept-text.1"

/**
 * The saved form of a never-cut [text]: itself when short enough, else its key in this process, the key of its file, its
 * length and its start (for the note when the rest cannot be given back).
 */
fun boundedSavedText(text: String?): Any? = when {
    text == null -> null
    text.length <= SAVED_TEXT_MAX_CHARS -> text
    else -> {
        // Null: too long for a file, or no file folder (a test, a worker); the process keeps it still.
        val fileKey = SavedTextFiles.keep(text)
        arrayListOf(KEPT_MARK, OversizedSavedValues.put(text), fileKey, text.length, text.cutText(SAVED_TEXT_MAX_CHARS))
    }
}

/** The mark of a secret too long for the saved state: [mark, process key]. Nothing of the secret itself is in it. */
private const val SECRET_MARK = "futacha.secret-text.1"

/** The saved form of a secret: itself when short enough, else only its key in this process (never a file). */
fun secretSavedText(text: String?): Any? = when {
    text == null -> null
    text.length <= SAVED_TEXT_MAX_CHARS -> text
    else -> arrayListOf(SECRET_MARK, OversizedSavedValues.put(text))
}

/** The secret [saved] by [secretSavedText]: whole while this process kept it, else empty. */
fun restoredSecretText(saved: Any?): String? = when (saved) {
    is String -> saved
    is List<*> -> if (saved.getOrNull(0) == SECRET_MARK) (saved.getOrNull(1) as? String)?.let(OversizedSavedValues::take) as? String ?: "" else null
    else -> null
}

/**
 * The never-cut text [saved] by [boundedSavedText]: whole from this process or from its file; when neither has it, its
 * start and a line saying how many characters were lost. A form saved by an earlier version ([start, key]) gives what
 * it gave then.
 */
fun restoredText(saved: Any?): String? = when (saved) {
    is String -> saved
    is List<*> -> if (saved.getOrNull(0) == KEPT_MARK) restoredKeptText(saved) else restoredCuttableText(saved)
    else -> null
}

private fun restoredKeptText(saved: List<*>): String? {
    val processKey = saved.getOrNull(1) as? String
    val fileKey = saved.getOrNull(2) as? String
    val length = saved.getOrNull(3) as? Int ?: return null
    val start = saved.getOrNull(4) as? String ?: return null
    (processKey?.let(OversizedSavedValues::take) as? String)?.let { return it }
    fileKey?.let { SavedTextFiles.read(it, length) }?.let { return it }
    return start + savedTextLostNote(length - start.length)
}

/** The saved form of a search or filter word: itself when short enough, else its start and a key in this process. */
fun cuttableSavedText(text: String?): Any? = when {
    text == null -> null
    text.length <= SAVED_TEXT_MAX_CHARS -> text
    else -> arrayListOf(text.cutText(SAVED_TEXT_MAX_CHARS), OversizedSavedValues.put(text))
}

/** The search or filter word [saved] by [cuttableSavedText]: whole while this process kept it, else its saved start. */
fun restoredCuttableText(saved: Any?): String? = when (saved) {
    is String -> saved
    is List<*> -> {
        val prefix = saved.getOrNull(0) as? String
        val key = saved.getOrNull(1) as? String
        (key?.let(OversizedSavedValues::take) as? String) ?: prefix
    }
    else -> null
}

/** A text that is never cut (a body, a name, an id, a URL). */
object BoundedSavedText : BoundedSaver<String> {
    override fun SaverScope.save(value: String): Any? = boundedSavedText(value)
    override fun restore(value: Any): String? = restoredText(value)
}

/** A never-cut text or none. */
object BoundedSavedNullableText : BoundedSaver<String?> {
    override fun SaverScope.save(value: String?): Any? = boundedSavedText(value)
    override fun restore(value: Any): String? = restoredText(value)
}

/** A password or a delete key: never in a file; past [SAVED_TEXT_MAX_CHARS], empty after a kill. */
object SecretSavedText : BoundedSaver<String> {
    override fun SaverScope.save(value: String): Any? = secretSavedText(value)
    override fun restore(value: Any): String? = restoredSecretText(value)
}

/** A search or filter word: cut after a kill when longer than [SAVED_TEXT_MAX_CHARS] (only there: Lint CuttableSavedText). */
object CuttableSavedText : BoundedSaver<String> {
    override fun SaverScope.save(value: String): Any? = cuttableSavedText(value)
    override fun restore(value: Any): String? = restoredCuttableText(value)
}

/** A list of texts: saved whole when its texts together are short enough, else kept in this process only. */
object BoundedSavedTextList : BoundedSaver<List<String>> {
    override fun SaverScope.save(value: List<String>): Any? =
        if (value.sumOf { it.length } <= SAVED_LIST_MAX_CHARS) ArrayList(value) else OversizedSavedValues.put(value.toList())

    @Suppress("UNCHECKED_CAST") // only this saver writes the saved form it reads
    override fun restore(value: Any): List<String>? = when (value) {
        is List<*> -> value.filterIsInstance<String>()
        is String -> OversizedSavedValues.take(value) as? List<String>
        else -> null
    }
}

/**
 * A value saved as a list of its fields, each text through [boundedSavedText] in [save] and [restoredText] in [restore]
 * (a search or filter word through [cuttableSavedText] and [restoredCuttableText]).
 * BoundedSavedStateTest saves every such saver with each text at a million characters and checks the size.
 */
fun <T> boundedListSaver(save: SaverScope.(T) -> List<Any?>, restore: (List<Any?>) -> T?): BoundedSaver<T> =
    object : BoundedSaver<T> {
        private val inner = listSaver(save, restore)
        override fun SaverScope.save(value: T): Any? = with(inner) { save(value) }
        override fun restore(value: Any): T? = inner.restore(value)
    }
