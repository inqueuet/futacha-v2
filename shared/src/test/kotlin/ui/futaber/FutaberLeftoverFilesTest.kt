package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ふたばー風's own folders lose the files nothing names, and only those: a file this mode does not make, one a stored
 * entry names, and one made in this run (its name may be on its way to the list) all stay, and with a stored list that did
 * not read whole nothing goes. Before, a file left by a save the app was killed in, or by a removal that failed, stayed for
 * good (only the drafts' folders were swept).
 */
class FutaberLeftoverFilesTest {
    private fun withFiles(block: suspend (File, JvmFileSystem) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("futaber-leftovers").toFile()
        try {
            block(root, JvmFileSystem(root))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun File.put(path: String) = resolve(path).also { it.parentFile.mkdirs(); it.writeText("x") }
    private fun File.names(directory: String) = resolve(directory).list().orEmpty().sorted()

    @Test fun onlyAnOwnUnlistedFileOfAnEarlierRunGoes() = withFiles { root, files ->
        listOf("listed", "unlisted", "made", "made-2.png", "other").forEach { root.put("dir/$it") }
        val run = FutaberMadeThisRun().apply { note("made") }
        val leftovers = { listed: Set<String>? ->
            FutaberLeftovers("dir", listed, run, owns = { it != "other" }, remove = { files.delete("dir/$it") })
        }
        assertEquals(0, futaberSweepLeftovers(files, leftovers(null)))
        assertEquals(listOf("listed", "made", "made-2.png", "other", "unlisted"), root.names("dir"))
        assertEquals(1, futaberSweepLeftovers(files, leftovers(setOf("listed"))))
        assertEquals(listOf("listed", "made", "made-2.png", "other"), root.names("dir"))
    }

    @Test fun aRemovalThatFailsLeavesTheRestToGo() = withFiles { root, files ->
        listOf("a", "b", "c").forEach { root.put("dir/$it") }
        val removed = futaberSweepLeftovers(files, FutaberLeftovers("dir", emptySet(), FutaberMadeThisRun(), { true }) { name ->
            if (name == "b") Result.failure(java.io.IOException("refused")) else files.delete("dir/$name")
        })
        assertEquals(2, removed)
        assertEquals(listOf("b"), root.names("dir"))
    }

    @Test fun wallpapersGoWhenNoSlotNamesThem() = withFiles { root, files ->
        listOf("catalog-1.png", "thread-2.jpg", "post-3.webp", "notes.txt").forEach { root.put("$FUTABER_WALLPAPER_DIRECTORY/$it") }
        futaberWallpapersMadeThisRun.note("post-3")
        val stored = mapOf(FutaberWallpaperSlot.Catalog.fileKey to "catalog-1.png")
        assertEquals(1, futaberSweepWallpapers(files) { stored[it] })
        assertEquals(listOf("catalog-1.png", "notes.txt", "post-3.webp"), root.names(FUTABER_WALLPAPER_DIRECTORY))
    }

    @Test fun pasteboardPicturesGoOnlyWhileTheRowsReadWhole() = withFiles { root, files ->
        listOf("1.png", "2.png").forEach { root.put("$FUTABER_PASTEBOARD_DIRECTORY/$it") }
        val whole = encodeFutaberPasteboard(listOf(FutaberPasteItem("1", imageLocator = "$FUTABER_PASTEBOARD_DIRECTORY/1.png", imageName = "1.png")))
        val cut = whole.dropLast(3)
        assertEquals(0, futaberSweepPasteboardPictures(files, cut) { null })
        assertEquals(0, futaberSweepPasteboardPictures(files, whole) { key -> if (key.endsWith(".unreadable")) "kept" else null })
        assertEquals(listOf("1.png", "2.png"), root.names(FUTABER_PASTEBOARD_DIRECTORY))
        assertEquals(1, futaberSweepPasteboardPictures(files, whole) { null })
        assertEquals(listOf("1.png"), root.names(FUTABER_PASTEBOARD_DIRECTORY))
    }

    @Test fun aFavouritesFolderGoesWhenNoFavouriteNamesIt() = withFiles { root, files ->
        val may = BoardSummary("may-b", "二次元裏", "", "https://may.2chan.net/b/futaba.php", "")
        val kept = buildThreadStorageId("may-b", "1")
        val gone = buildThreadStorageId("may-b", "2")
        root.put("$FUTABER_FAVORITE_IMAGES_DIRECTORY/$kept/a.jpg")
        root.put("$FUTABER_FAVORITE_IMAGES_DIRECTORY/$gone/b.jpg")
        val stored = encodeFutaberFavorites(listOf(FutaberFavorite("may-b", "1", "題", "", "二次元裏", 0, 1L)))
        assertEquals(0, futaberSweepFavoriteFolders(files, stored.dropLast(3), listOf(may)) { null })
        assertEquals(1, futaberSweepFavoriteFolders(files, stored, listOf(may)) { null })
        assertEquals(listOf(kept), root.names(FUTABER_FAVORITE_IMAGES_DIRECTORY))
    }
}
