package com.valoser.futacha.shared.ui.toshiaki


import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.readBytesWithin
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

/**
 * Makes [bytes] the shared font. The new file is written first (writeBytes replaces a file atomically on every
 * platform), so a failed write keeps the font that was there; only then is the file of the other extension removed,
 * so the start of the app cannot pick a stale one.
 */
internal suspend fun replaceCompatCustomFontFile(
    fileSystem: FileSystem,
    extension: String,
    bytes: ByteArray,
    nameIt: suspend () -> Unit,
) {
    val target = "$TOSHIAKI_CUSTOM_FONT_DIRECTORY/font.$extension"
    require(target in TOSHIAKI_CUSTOM_FONT_CANDIDATES) { "フォントファイルではありません" }
    fileSystem.createDirectory(TOSHIAKI_CUSTOM_FONT_DIRECTORY).getOrThrow()
    val existedBefore = fileSystem.exists(target)
    fileSystem.writeBytes(target, bytes).getOrThrow()
    try {
        // The name is saved before the other file goes: every mode loads the file the name points to
        // ([sharedCustomFontFile]), so a process killed at any step shows the old font with its name or the new one
        // with its own. Before, the other file went first and a kill before the name was saved drew the new font
        // under the old name (SaveFaultSweepTest).
        nameIt()
    } catch (failure: Throwable) {
        // Not named: the new file goes back out, which leaves the previous font and its name as they were.
        // Also when the failure is a cancellation.
        if (!existedBefore) withContext(NonCancellable) { fileSystem.delete(target) }
        ToshiakiCustomFontRevision.bump()
        throw failure
    }
    // Named: the change is made. A file of the other kind left behind (a failed removal, a killed process) is never
    // loaded, and the next change removes it.
    TOSHIAKI_CUSTOM_FONT_CANDIDATES.filter { it != target }.forEach { other ->
        withContext(NonCancellable) { fileSystem.delete(other) }
            .onFailure { com.valoser.futacha.shared.util.Logger.w("CompatCustomFont", "Could not remove $other: ${it.message}") }
    }
    ToshiakiCustomFontRevision.bump()
}

/**
 * The shared font file the chosen font [selectedName] (the preference, e.g. `MyFont.otf`) points to: the candidate of
 * its kind, or, for a name without one, the first candidate there. Every mode loads the font through this, so a file of
 * the other kind left behind is never loaded in its place. Null when none is there (or the lookup cannot tell).
 */
internal suspend fun sharedCustomFontFile(fileSystem: FileSystem, selectedName: String): String? {
    // Only a font known to be there is loaded; nothing is removed on this answer.
    suspend fun there(path: String) = fileSystem.presence(path) == FilePresence.Exists
    val kind = selectedName.substringAfterLast('.', "").lowercase()
    val named = TOSHIAKI_CUSTOM_FONT_CANDIDATES.firstOrNull { it.endsWith(".$kind") }
    if (named != null) return named.takeIf { there(it) }
    return TOSHIAKI_CUSTOM_FONT_CANDIDATES.firstOrNull { there(it) }
}

/**
 * One change of the shared font at a time, in every mode (a save and a reset could interleave their files): the one
 * concurrency control of the font's files and its name. The disk work runs under it because that work is what it keeps
 * apart; it is a coroutine Mutex, so a waiter holds no thread, and a waiter stops waiting as soon as a newer change is
 * asked for ([lockUnlessNewerAsked]). Only the change being made, which cannot stop half way, is waited for.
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

/**
 * Takes [compatCustomFontLock] for [asked], or gives up, holding nothing, once a newer change is asked for: a change
 * waiting behind a slow one used to wait for it to end only to find it was no longer wanted.
 */
private suspend fun lockUnlessNewerAsked(asked: SharedFontChange): Boolean {
    var locked = false
    val _ = unlessNewerAsked(asked) {
        compatCustomFontLock.lock()
        locked = true
    }
    if (locked && !sharedFontChanges.isLatest(asked)) {
        compatCustomFontLock.unlock()
        return false
    }
    return locked
}

/**
 * [block], stopped as soon as a change newer than [asked] is asked for (null then). For what may stop because nothing is
 * changed yet: the wait for the lock and the read of the files to put back.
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
 * Runs [change] (the shared font's files and the preference that names the font) as one, to the end even when the
 * screen goes meanwhile. When it fails, the font files are put back as they were: the files used to stay changed when
 * only the preference could not be saved, so a reset lost the font and a save drew the new font under the old name.
 * The files are kept in memory meanwhile; when they would not fit, nothing is changed. Null, with nothing done, when a
 * change newer than [asked] was asked for ([SharedFontChange]).
 */
internal suspend fun <T> changeCompatCustomFont(fileSystem: FileSystem?, asked: SharedFontChange, change: suspend () -> T): T? =
    // The screen going does not stop it (a change asked for is made); a newer change asked for ends its wait.
    withContext(kotlinx.coroutines.NonCancellable) {
        if (!sharedFontChanges.isLatest(asked) || !lockUnlessNewerAsked(asked)) return@withContext null
        try {
            // Nothing is changed while the files to put back are read (several fonts of up to 16 MiB), so a newer
            // change asked for meanwhile stops the read; this one is then dropped. It was read to the end, then made.
            val before = unlessNewerAsked(asked) { fileSystem?.let { fs -> readCompatCustomFontFiles(fs) }.orEmpty() }
                ?: return@withContext null
            // Made only while still the newest, checked right before: from here on it runs to the end.
            if (!sharedFontChanges.isLatest(asked)) return@withContext null
            try {
                change()
            } catch (failure: Throwable) {
                if (fileSystem != null) putCompatCustomFontFilesBack(fileSystem, before)
                throw failure
            }
        } finally {
            compatCustomFontLock.unlock()
        }
    }

/**
 * The font files there now, to put back if a change fails. A file the lookup calls absent is still read (a lookup that
 * cannot tell answers "absent", and a font noted as absent was removed when a change was put back); a file the lookup
 * calls present must read, or nothing is changed.
 */
private suspend fun readCompatCustomFontFiles(fs: FileSystem): Map<String, ByteArray> {
    val present = TOSHIAKI_CUSTOM_FONT_CANDIDATES.associateWith { fs.exists(it) }
    com.valoser.futacha.shared.util.HeapHeadroom.require(
        TOSHIAKI_CUSTOM_FONT_CANDIDATES.sumOf { fs.getFileSizeOrUnknown(it).coerceAtLeast(0L) }
    )
    return buildMap {
        for ((candidate, listed) in present) {
            val read = fs.readBytesWithin(candidate, MAX_CUSTOM_FONT_BYTES)
            if (listed) put(candidate, read.getOrThrow()) else read.getOrNull()?.let { put(candidate, it) }
        }
    }
}

@Suppress("TooGenericExceptionCaught") // any failure to put a file back is logged (the change failed already); a cancellation is rethrown
private suspend fun putCompatCustomFontFilesBack(fileSystem: FileSystem, before: Map<String, ByteArray>) {
    try {
        if (before.isNotEmpty()) fileSystem.createDirectory(TOSHIAKI_CUSTOM_FONT_DIRECTORY).getOrThrow()
        for (candidate in TOSHIAKI_CUSTOM_FONT_CANDIDATES) {
            val bytes = before[candidate]
            if (bytes != null) fileSystem.writeBytes(candidate, bytes).getOrThrow()
            else fileSystem.delete(candidate).getOrThrow()
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        com.valoser.futacha.shared.util.Logger.e("CompatCustomFont", "The font files could not be put back", error)
    } finally {
        ToshiakiCustomFontRevision.bump()
    }
}

/** Removes the shared font (every mode goes back to its own letters). */
internal suspend fun removeCompatCustomFontFiles(fileSystem: FileSystem) {
    try {
        fileSystem.deleteRecursively(TOSHIAKI_CUSTOM_FONT_DIRECTORY).getOrThrow()
    } finally {
        ToshiakiCustomFontRevision.bump()
    }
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
