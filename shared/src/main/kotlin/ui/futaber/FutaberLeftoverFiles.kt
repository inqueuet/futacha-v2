package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.listFilesOrNothing
import java.util.concurrent.ConcurrentHashMap

/**
 * The files of one of this mode's folders made in this run of the app (the wallpapers, the pasteboard's pictures, the
 * favourites' pictures). A file is noted before it is written, so it is never taken for a leftover while its name is on
 * its way to the stored list: the sweep leaves every file of this run alone, and a file this run made and did not list is
 * a leftover only for the next run's sweep.
 *
 * Only what this run made is known this way: a size, a time or a name is no proof that a file was made by an unfinished
 * save (CLAUDE.md, failures 6), so nothing else decides it.
 */
internal class FutaberMadeThisRun {
    private val names = ConcurrentHashMap.newKeySet<String>()

    /** Notes [name] (a file's name, or the start of the names one save may give its file) before anything is written. */
    fun note(name: String) {
        names += name
    }

    /** Whether [file] was made in this run: its name, or one starting with a noted start and a separator. */
    fun made(file: String): Boolean = names.any { file == it || file.startsWith("$it.") || file.startsWith("$it-") }
}

/** The wallpapers this run wrote (each save notes its name's start, `<slot>-<time>`, before it writes). */
internal val futaberWallpapersMadeThisRun = FutaberMadeThisRun()

/** The pasteboard's pictures this run wrote (each noted by its file name before it is written). */
internal val futaberPasteboardPicturesMadeThisRun = FutaberMadeThisRun()

/** The favourites' picture folders this run saved into (each noted by its folder name before the save starts). */
internal val futaberFavoriteFoldersMadeThisRun = FutaberMadeThisRun()

/** What one folder's sweep is told: where, what the stored list names, and how one leftover goes. */
internal class FutaberLeftovers(
    val directory: String,
    /** The names the stored list holds, read whole; null when it did not read whole (then nothing is swept). */
    val listed: Set<String>?,
    val madeThisRun: FutaberMadeThisRun,
    /** Whether a name in the folder is one this mode makes (anything else is never touched). */
    val owns: (String) -> Boolean,
    val remove: suspend (String) -> Result<Unit>,
)

/**
 * Removes the files of [leftovers]' folder that no stored entry names: only names this mode makes, only when the stored
 * list read whole, never one made in this run. A file left by a save the app was killed in, a list written while the
 * file's removal failed, or a removal cut short, stayed for good before (the drafts' sweep already did this for their
 * folders). A failed removal is logged and the next goes on. Returns how many went.
 */
internal suspend fun futaberSweepLeftovers(fileSystem: FileSystem, leftovers: FutaberLeftovers): Int {
    val listed = leftovers.listed ?: return 0
    var removed = 0
    for (name in fileSystem.listFilesOrNothing(leftovers.directory)) {
        if (!leftovers.owns(name) || name in listed || leftovers.madeThisRun.made(name)) continue
        // A removal answers with a Result and throws nothing but a cancellation (CLAUDE.md, async 4).
        leftovers.remove(name)
            .onSuccess { removed++ }
            .onFailure { Logger.w(FUTABER_LEFTOVERS_TAG, "A leftover of ${leftovers.directory} stays: ${it.message}") }
    }
    return removed
}

private const val FUTABER_LEFTOVERS_TAG = "FutaberLeftovers"

/**
 * The wallpapers no slot names, each slot read from the store itself ([load]; a read that fails stops the sweep). A
 * wallpaper whose name is on its way to its slot was noted before it was written; the one a stored change replaced is
 * removed by that change.
 */
internal suspend fun futaberSweepWallpapers(fileSystem: FileSystem, load: suspend (String) -> String?): Int = futaberSweepLeftovers(
    fileSystem,
    FutaberLeftovers(
        directory = FUTABER_WALLPAPER_DIRECTORY,
        listed = FutaberWallpaperSlot.entries.mapNotNullTo(HashSet()) { load(it.fileKey) },
        madeThisRun = futaberWallpapersMadeThisRun,
        owns = ::futaberWallpaperFileNameIsValid,
        remove = { name ->
            futaberWallpaperBytesCache.remove(name)
            fileSystem.delete("$FUTABER_WALLPAPER_DIRECTORY/$name")
        },
    ),
)

/**
 * The pasteboard's pictures no row names, only while the stored rows read whole and none are kept aside unread (a row
 * that could not be read may name a picture). Run on the pasteboard files' queue, after the writes asked before it.
 */
internal suspend fun futaberSweepPasteboardPictures(fileSystem: FileSystem, stored: String?, load: suspend (String) -> String?): Int {
    val read = readFutaberPasteboard(stored)
    val whole = read is com.valoser.futacha.shared.classic.StoredListRead.Whole &&
        !com.valoser.futacha.shared.classic.classicHasUnreadableAside(com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys.PASTEBOARD, load)
    return futaberSweepLeftovers(
        fileSystem,
        FutaberLeftovers(
            directory = FUTABER_PASTEBOARD_DIRECTORY,
            listed = if (!whole) null else read.items.mapNotNullTo(HashSet()) { item -> item.imageLocator?.substringAfterLast('/') },
            madeThisRun = futaberPasteboardPicturesMadeThisRun,
            owns = { name -> futaberOwnsPasteboardFile("$FUTABER_PASTEBOARD_DIRECTORY/$name") },
            remove = { name -> fileSystem.delete("$FUTABER_PASTEBOARD_DIRECTORY/$name") },
        ),
    )
}

/**
 * The favourites' picture folders no stored favourite names, only while the favourites read whole and none are kept aside
 * unread. A favourite's folder is named both by the board id it is stored under and by the board's id now. Each goes
 * under its folder's lock, as a favourite's own removal does, so it never runs beside a save of that folder.
 */
internal suspend fun futaberSweepFavoriteFolders(
    fileSystem: FileSystem,
    stored: String?,
    boards: List<com.valoser.futacha.shared.model.BoardSummary>,
    load: suspend (String) -> String?,
): Int {
    val read = readFutaberFavorites(stored)
    val whole = read is com.valoser.futacha.shared.classic.StoredListRead.Whole &&
        !com.valoser.futacha.shared.classic.classicHasUnreadableAside(com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys.FAVORITES, load)
    val listed = if (!whole) null else (read.items + futaberFavoritesFromStore(stored, boards))
        .mapTo(HashSet()) { com.valoser.futacha.shared.repository.buildThreadStorageId(it.boardId, it.threadId) }
    return futaberSweepLeftovers(
        fileSystem,
        FutaberLeftovers(
            directory = FUTABER_FAVORITE_IMAGES_DIRECTORY,
            listed = listed,
            madeThisRun = futaberFavoriteFoldersMadeThisRun,
            // The folder holds nothing but the favourites' folders (it is this feature's own, under private/).
            owns = { true },
            remove = { name ->
                val folder = "$FUTABER_FAVORITE_IMAGES_DIRECTORY/$name"
                futaberFavoriteImageWork.withLock(folder) { fileSystem.deleteRecursively(folder) }
            },
        ),
    )
}
