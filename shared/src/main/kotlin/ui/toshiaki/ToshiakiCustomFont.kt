package com.valoser.futacha.shared.ui.toshiaki


import com.valoser.futacha.shared.util.withLockIfHad
import com.valoser.futacha.shared.util.Waited
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.presence
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.font.FontFamily
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.Font
import java.io.File
import kotlinx.coroutines.Dispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.withContext

/** Where every mode keeps the shared custom font (compat.design.dummyCustomFont names it). */
internal const val TOSHIAKI_CUSTOM_FONT_DIRECTORY = "private/compat_font"

/** The files a mode looks for, in this order. Only one of them is kept. */
internal val TOSHIAKI_CUSTOM_FONT_CANDIDATES =
    listOf("$TOSHIAKI_CUSTOM_FONT_DIRECTORY/font.ttf", "$TOSHIAKI_CUSTOM_FONT_DIRECTORY/font.otf")

/**
 * Counts the replacements of the shared font file in this process. A font replaced by one with the same extension
 * keeps the same path, so a loader keyed on the path alone kept drawing the old font until the app restarted.
 */
internal object ToshiakiCustomFontRevision {
    private val state = MutableStateFlow(0)
    val value: StateFlow<Int> = state.asStateFlow()
    fun bump() = state.update { it + 1 }
}

/** The preference every mode reads for the shared font's name (`MyFont.ttf`, or デフォルト for none). */
internal val COMPAT_CUSTOM_FONT_PREFERENCE_KEY: String =
    com.valoser.futacha.shared.classic.classicPreferenceStorageKey("design", "dummyCustomFont")

/** The name saved when no font is chosen. */
internal const val COMPAT_CUSTOM_FONT_NONE = "デフォルト"

/**
 * The file of the font named [name] (the preference, e.g. `MyFont.ttf`): a file of its own for each name, so a font
 * with a new name is written beside the one in use, never over it. Null for a name that is not a TTF or an OTF.
 */
internal fun customFontFileFor(name: String): String? {
    val kind = name.substringAfterLast('.', "").lowercase()
    if (kind !in setOf("ttf", "otf")) return null
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(name.encodeToByteArray())
    return "$TOSHIAKI_CUSTOM_FONT_DIRECTORY/font-${digest.take(8).joinToString("") { "%02x".format(it) }}.$kind"
}

/**
 * Makes [bytes] the shared font named [name], under [changeCompatCustomFont]. The saved name is the one commit point:
 * every mode loads the file the name points to ([sharedCustomFontFile]), so a failure or a killed process at any step
 * leaves the old font under the old name, or the new one under the new name.
 *
 * - The same name chosen again: its file is replaced in one step (writeBytes renames a whole new file over it), so a
 *   failure keeps the old file.
 * - Another name: its file is written beside the one in use, then the name is saved. A failure before the name is saved
 *   removes the new file; a killed process leaves it unnamed, never loaded, and the next change removes it.
 * - Named: every other file of the folder (the earlier font, the files of the earlier format, ones left by a kill) is
 *   removed. A file that cannot be removed now is never loaded, and the next change removes it.
 *
 * Before, a font replaced by one of the same extension went to the same path before its name was saved, and the put-back
 * was kept only in memory: a kill between the two drew the new font under the old name.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun setCompatCustomFont(
    store: com.valoser.futacha.shared.classic.ClassicStore, fileSystem: FileSystem, name: String, bytes: ByteArray,
    readable: (ByteArray) -> Boolean = ::isReadableFont,
) {
    val target = requireNotNull(customFontFileFor(name)) { "フォントファイルではありません" }
    // Before anything is written: a damaged file took the place of the font in use, and was told as set.
    require(withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { readable(bytes) }) { "フォントファイルを読めませんでした（壊れているか、フォントではありません）" }
    fileSystem.createDirectory(TOSHIAKI_CUSTOM_FONT_DIRECTORY).getOrThrow()
    try {
        if (store.loadPreference(COMPAT_CUSTOM_FONT_PREFERENCE_KEY) == name && fileSystem.exists(target)) {
            fileSystem.writeBytes(target, bytes).getOrThrow()
        } else {
            try {
                fileSystem.writeBytes(target, bytes).getOrThrow()
                store.savePreference(COMPAT_CUSTOM_FONT_PREFERENCE_KEY, name)
            } catch (failure: Throwable) {
                // Not named: the new file is no one's (it is not the name in use), and goes. Also on a cancellation.
                withContext(NonCancellable) { fileSystem.delete(target) }
                throw failure
            }
        }
        withContext(NonCancellable) { removeFontFilesExcept(fileSystem, keep = target) }
    } finally {
        ToshiakiCustomFontRevision.bump()
    }
}

/**
 * Takes the shared font away (every mode goes back to its own letters), under [changeCompatCustomFont]: the name is
 * saved first, the commit point, and only then are the files removed. Before, the files went first, and a failed save
 * of the name left it pointing at a font that was gone.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun resetCompatCustomFont(store: com.valoser.futacha.shared.classic.ClassicStore, fileSystem: FileSystem?) {
    try {
        store.savePreference(COMPAT_CUSTOM_FONT_PREFERENCE_KEY, COMPAT_CUSTOM_FONT_NONE)
        if (fileSystem != null) withContext(NonCancellable) { removeFontFilesExcept(fileSystem, keep = null) }
    } finally {
        ToshiakiCustomFontRevision.bump()
    }
}

/**
 * Whether [bytes] is a whole TrueType or OpenType font: its signature, and every table its directory names lies within
 * it, with the ones no font can do without. A cut download, or another file named `.ttf`, is not one.
 */
internal fun isReadableFont(bytes: ByteArray): Boolean {
    fun u32(at: Int): Long? =
        if (at < 0 || at > bytes.size - 4) null else (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[at + i].toLong() and 0xFF) }
    fun tag(at: Int): String? = if (at < 0 || at > bytes.size - 4) null else String(bytes, at, 4, Charsets.ISO_8859_1)
    val start = if (tag(0) == "ttcf") u32(12)?.takeIf { it < bytes.size }?.toInt() ?: return false else 0
    if (u32(start) != 0x00010000L && tag(start) !in setOf("OTTO", "true")) return false
    val tables = (u32(start + 4) ?: return false).ushr(16).toInt()
    val names = (0 until tables).map { index ->
        val entry = start + 12 + index * 16
        val offset = u32(entry + 8) ?: return false
        val length = u32(entry + 12) ?: return false
        if (offset + length > bytes.size) return false
        tag(entry)
    }
    return names.containsAll(listOf("cmap", "head", "hhea", "hmtx", "maxp"))
}

/** Removes every file of the font folder but [keep]; a failure is logged (the file is never loaded, the next change tries again). */
private suspend fun removeFontFilesExcept(fileSystem: FileSystem, keep: String?) {
    val listed = runSuspendCatchingPreservingCancellation { fileSystem.listFiles(TOSHIAKI_CUSTOM_FONT_DIRECTORY) }
        .onFailure { com.valoser.futacha.shared.util.Logger.w("CompatCustomFont", "Could not list the fonts: ${it.message}") }
        .getOrNull().orEmpty()
    val others = (listed.map { "$TOSHIAKI_CUSTOM_FONT_DIRECTORY/${it.substringAfterLast('/')}" } + TOSHIAKI_CUSTOM_FONT_CANDIDATES)
        .distinct().filter { it != keep }
    for (other in others) {
        fileSystem.delete(other)
            .onFailure { com.valoser.futacha.shared.util.Logger.w("CompatCustomFont", "Could not remove $other: ${it.message}") }
    }
}

/**
 * The shared font file the chosen font [selectedName] (the preference, e.g. `MyFont.otf`) points to: its own file
 * ([customFontFileFor]), or, from the format before, the candidate of its kind, or, for a name without one, the first candidate there. Every mode loads the font through this, so a file of
 * the other kind left behind is never loaded in its place. Null when none is there (or the lookup cannot tell).
 */
internal suspend fun sharedCustomFontFile(fileSystem: FileSystem, selectedName: String): String? {
    // Only a font known to be there is loaded; nothing is removed on this answer.
    suspend fun there(path: String) = fileSystem.presence(path) == FilePresence.Exists
    // The name's own file; else the file of the format before (font.ttf / font.otf), until the next change removes it.
    customFontFileFor(selectedName)?.let { own -> if (there(own)) return own }
    val kind = selectedName.substringAfterLast('.', "").lowercase()
    val named = TOSHIAKI_CUSTOM_FONT_CANDIDATES.firstOrNull { it.endsWith(".$kind") }
    if (named != null) return named.takeIf { there(it) }
    return TOSHIAKI_CUSTOM_FONT_CANDIDATES.firstOrNull { there(it) }
}

/**
 * One change of the shared font at a time, in every mode (a save and a reset could interleave their files): the one
 * concurrency control of the font's files and its name. The disk work runs under it because that work is what it keeps
 * apart; it is a coroutine Mutex, so a waiter holds no thread, and a waiter stops waiting as soon as a newer change is
 * asked for ([unlessNewerAsked] around the wait for [compatCustomFontLock]). Only the change being made, which cannot stop half way, is waited for.
 */
private val compatCustomFontLock = kotlinx.coroutines.sync.Mutex()

/** The number of the newest change asked for, watched by the changes waiting for [compatCustomFontLock]. */
private val newestFontChangeAsked = kotlinx.coroutines.flow.MutableStateFlow(0L)

private class NewerFontChangeAsked : Exception()

/**
 * A change of the shared font, numbered when the person asks for it (opens the font picker, presses リセット) in any
 * mode. Only the newest asked for is made: a font still being read when リセット or another font was chosen after it is
 * dropped, so an older change never finishes last and puts back what the person replaced or took away.
 */
internal typealias SharedFontChange = com.valoser.futacha.shared.util.ChangeRequest<Unit>

/** The changes of the shared font, for the app (every mode, every screen): one request kind with the wallpaper's. */
private val sharedFontChanges = com.valoser.futacha.shared.util.LatestChanges<Unit>()

/** Numbers a new change of the shared font; every earlier one that has not been made yet will not be. */
internal fun newSharedFontChange(): SharedFontChange =
    sharedFontChanges.ask(Unit).also { newestFontChangeAsked.value = it.number }

/** [change] as a picker's purpose, and back: only this process's numbers come back. */
internal fun encodeSharedFontChange(change: SharedFontChange): String = sharedFontChanges.encode(change)
internal fun decodeSharedFontChange(text: String?): SharedFontChange? = sharedFontChanges.decode(Unit, text)

/**
 * [block], stopped as soon as a change newer than [asked] is asked for (null then). For what may stop because nothing is
 * changed yet: the wait for the lock.
 */
private suspend fun <T> unlessNewerAsked(asked: SharedFontChange, block: suspend () -> T): T? = try {
    kotlinx.coroutines.coroutineScope {
        val watcher = launch {
            newestFontChangeAsked.first { it != asked.number }
            throw NewerFontChangeAsked()
        }
        block().also { watcher.cancel() }
    }
} catch (_: NewerFontChangeAsked) {
    // A newer change was asked for meanwhile.
    null
}

/**
 * Runs [change] ([setCompatCustomFont] or [resetCompatCustomFont]) as one, to the end even when the screen goes
 * meanwhile, one change at a time in every mode. Each change has its one commit point (the saved name) and needs no
 * put-back: a failure or a kill on either side of it leaves the old font under the old name or the new under the new.
 * Null, with nothing done, when a change newer than [asked] was asked for ([SharedFontChange]).
 */
internal suspend fun <T> changeCompatCustomFont(asked: SharedFontChange, change: suspend () -> T): T? =
    // The screen going does not stop it (a change asked for is made); a newer change asked for ends its wait.
    withContext(kotlinx.coroutines.NonCancellable) {
        if (!sharedFontChanges.isLatest(asked)) return@withContext null
        val waited = compatCustomFontLock.withLockIfHad({ takeIt -> unlessNewerAsked(asked) { takeIt() } }) {
            // Had only once a newer change was asked for, it is dropped; made only while still the newest, checked
            // right before: from here on it runs to the end.
            if (!sharedFontChanges.isLatest(asked)) return@withLockIfHad null
            change()
        }
        (waited as? Waited.Ran)?.value
    }

/**
 * Loads the font selected in the compatibility settings.
 *
 * The old Android application applies the selected font to every compatibility
 * screen, including the drawer and viewer.  The file itself is platform
 * specific, so the actual loader lives beside the platform UI code. It is
 * loaded again whenever the shared file is replaced ([ToshiakiCustomFontRevision]).
 */
@Composable
internal fun rememberCompatCustomFontFamily(path: String?): FontFamily? {
    val revision by ToshiakiCustomFontRevision.value.collectAsStateWithLifecycle()
    return rememberCompatCustomFontFamilyFile(path, revision)
}

private const val MAX_CUSTOM_FONT_BYTES = 16L * 1024L * 1024L

/** The platform loader of [path]; [revision] changes when the file at the same path was replaced. */
@Composable
internal fun rememberCompatCustomFontFamilyFile(path: String?, revision: Int): FontFamily? {
    return produceState<FontFamily?>(initialValue = null, key1 = path, key2 = revision) {
        value = withContext(Dispatchers.IO) {
            path
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { file -> file.isFile && file.length() in 1L..MAX_CUSTOM_FONT_BYTES }
                ?.let { file ->
                    // Loaded here, not when first drawn: a font replaced by one of the other extension removes this
                    // file, and a lazily loaded one fell back to the standard letters for a moment (re-audit L16).
                    runCatching {
                        FontFamily(androidx.compose.ui.text.font.Typeface(android.graphics.Typeface.createFromFile(file)))
                    }.getOrNull()
                }
        }
    }.value
}
