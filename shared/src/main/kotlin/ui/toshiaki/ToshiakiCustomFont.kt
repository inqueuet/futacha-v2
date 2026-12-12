package com.valoser.futacha.shared.ui.toshiaki


import kotlinx.coroutines.sync.withLock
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
internal suspend fun replaceCompatCustomFontFile(fileSystem: FileSystem, extension: String, bytes: ByteArray) {
    val target = "$TOSHIAKI_CUSTOM_FONT_DIRECTORY/font.$extension"
    require(target in TOSHIAKI_CUSTOM_FONT_CANDIDATES) { "フォントファイルではありません" }
    fileSystem.createDirectory(TOSHIAKI_CUSTOM_FONT_DIRECTORY).getOrThrow()
    val existedBefore = fileSystem.exists(target)
    fileSystem.writeBytes(target, bytes).getOrThrow()
    try {
        // Removed without asking first (a missing file is removed as well): a lookup that wrongly answered "not there"
        // used to leave both fonts, and the start of the app read the older one.
        TOSHIAKI_CUSTOM_FONT_CANDIDATES.filter { it != target }.forEach { other -> fileSystem.delete(other).getOrThrow() }
    } catch (failure: Throwable) {
        // Two candidates would make the start of the app read the older one; take the new file back out instead,
        // which leaves the previous font (and its name in the preference) as they were.
        // Also when the failure is a cancellation: a cancelled delete would throw at once and leave both files.
        if (!existedBefore) withContext(NonCancellable) { fileSystem.delete(target) }
        ToshiakiCustomFontRevision.bump()
        throw failure
    }
    ToshiakiCustomFontRevision.bump()
}

/** One change of the shared font at a time, in every mode (a save and a reset could interleave their files). */
private val compatCustomFontLock = kotlinx.coroutines.sync.Mutex()

/**
 * Runs [change] (the shared font's files and the preference that names the font) as one, to the end even when the
 * screen goes meanwhile. When it fails, the font files are put back as they were: the files used to stay changed when
 * only the preference could not be saved, so a reset lost the font and a save drew the new font under the old name.
 * The files are kept in memory meanwhile; when they would not fit, nothing is changed.
 */
internal suspend fun <T> changeCompatCustomFont(fileSystem: FileSystem?, change: suspend () -> T): T =
    withContext(kotlinx.coroutines.NonCancellable) {
        compatCustomFontLock.withLock {
            val before = fileSystem?.let { fs -> readCompatCustomFontFiles(fs) }.orEmpty()
            try {
                change()
            } catch (failure: Throwable) {
                if (fileSystem != null) putCompatCustomFontFilesBack(fileSystem, before)
                throw failure
            }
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
        TOSHIAKI_CUSTOM_FONT_CANDIDATES.sumOf { fs.getFileSize(it).coerceAtLeast(0L) }
    )
    return buildMap {
        for ((candidate, listed) in present) {
            val read = fs.readBytes(candidate)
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
