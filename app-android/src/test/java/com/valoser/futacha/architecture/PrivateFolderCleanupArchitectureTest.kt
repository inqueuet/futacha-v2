package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every folder of the app's own files (`private/…`) says how its leftovers go: the clean-up that removes files nothing
 * names any more (each named function must exist and use the folder), or why the files are kept. A path of one file of a
 * fixed name says so, and the rule checks it is one file (its last part has an extension). A folder without one
 * kept every file a killed save or a failed removal left, for good (ふたばー風's wallpapers, pasteboard pictures and
 * favourites' pictures did). A new folder fails here until it says.
 */
class PrivateFolderCleanupArchitectureTest {
    private sealed interface Cleanup
    private data class By(val functions: List<String>) : Cleanup
    private data class Kept(val reason: String) : Cleanup
    /** One file of a fixed name, written over in place (through the write record): it leaves no file of another name. */
    private data object OneFile : Cleanup

    private val table: Map<String, Cleanup> = mapOf(
        "FUTABER_FAVORITE_IMAGES_DIRECTORY" to By(listOf("futaberSweepFavoriteFolders")),
        "FUTABER_WALLPAPER_DIRECTORY" to By(listOf("futaberSweepWallpapers")),
        "FUTABER_PASTEBOARD_DIRECTORY" to By(listOf("futaberSweepPasteboardPictures")),
        "FUTABER_MHT_CACHE_DIRECTORY" to By(listOf("openBytes")), // trimRecent(root, …) keeps the newest, drops the rest
        "FUTABER_MHT_TAB_MEDIA_DIRECTORY" to By(listOf("openBytes")),
        "KEPT_ATTACHMENTS_DIRECTORY" to By(listOf("FutachaAppContent")), // removeSessionsOlderThan after their days
        "AIMOGE_KEPT_EXTRAS_DIRECTORY" to By(listOf("sweep")), // pictures after their days, their manifest later
        "EDIT_SESSIONS_DIRECTORY" to By(listOf("FutachaAppContent")),
        "TOSHIAKI_CUSTOM_FONT_DIRECTORY" to By(listOf("removeFontFilesExcept")),
        "ZIP_RESUME_DIRECTORY" to By(listOf("sweepStaleZipResumeFolders")),
        "ZIP_STAGING_DIRECTORY" to By(listOf("sweepStaleZipStagingFiles")),
        "SAVED_MEDIA_RECORDS_DIRECTORY" to By(listOf("sweepOldSavedMediaRecords")),
        "CLASSIC_POST_ATTACHMENT_DIRECTORY" to Kept(
            "ふたばー風's drafts sweep their own folders (futaberSweepDraftFiles). ふたちゃ's and としあき(仮)'s draft " +
                "attachments are removed with their draft and by the person's 「添付・一時ファイルのクリア」; a sweep of them " +
                "needs every holder of a locator proven first (recorded in docs/whole-code-review-2026-12-21.md)."
        ),
        "TOSHIAKI_POST_ATTACHMENTS_DIRECTORY" to Kept("the same folder as CLASSIC_POST_ATTACHMENT_DIRECTORY, for the person's clear"),
        "HISTORY_RESCUE_DIRECTORY" to Kept("history that could not be read, kept for the person to take back; nothing removes it"),
        "HISTORY_FILE_STORE_DIR" to Kept(
            "the history's entries, one file per thread key (a key that comes back writes over its file): when the manifest " +
                "cannot be read it is rebuilt from these files, so an entry the manifest does not name is no proven leftover " +
                "(CLAUDE.md, failures 6); the entries of keys taken off are removed with the manifest that drops them"
        ),
        "TOSHIAKI_DRAWING_RECOVERY_PATH" to OneFile,
        "HISTORY_TOMBSTONE_PATH" to OneFile,
        "OTHER_MODE_OPENS_PATH" to OneFile,
        "HISTORY_REFRESH_CURSOR_PATH" to OneFile,
        "AIMOGE_REFRESH_CURSOR_PATH" to OneFile,
        "SITE_REFRESH_PAUSE_PATH" to OneFile,
    )

    private val declaration = Regex("""const\s+val\s+(\w+)\s*=\s*"(private/[^"]*)"""")

    private val paths: Map<String, String> by lazy {
        ProductionCode.files.flatMap { file -> declaration.findAll(file.text).map { it.groupValues[1] to it.groupValues[2] } }.toMap()
    }

    @Test fun everyPrivateFolderSaysHowItsLeftoversGo() {
        assertEquals("folders and the table", paths.keys.toSortedSet(), table.keys.toSortedSet())
    }

    @Test fun aPathSaidToBeOneFileIsOneFile() {
        val notOneFile = table.filterValues { it == OneFile }.keys.filterNot { name ->
            paths[name]?.substringAfterLast('/')?.let { '.' in it } == true
        }
        assertEquals(emptyList<String>(), notOneFile)
    }

    @Test fun everyNamedCleanupExistsAndUsesItsFolder() {
        val code = ProductionCode.files.filter { it.extension == "kt" }.map { it.text }
        val missing = table.flatMap { (folder, cleanup) ->
            if (cleanup !is By) return@flatMap emptyList()
            cleanup.functions.filterNot { function ->
                code.any { text ->
                    val open = Regex("""\bfun\s+(?:[\w.<>]+\.)?$function\s*\(""").find(text)?.range?.last ?: return@any false
                    folder in body(text, open)
                }
            }.map { "$folder: $it" }
        }
        assertEquals(emptyList<String>(), missing)
    }

    /**
     * The body of the function whose parameter list opens at [open]: a block to its closing brace, or an expression body
     * (`= …`) to the next declaration at the start of a line.
     */
    private fun body(text: String, open: Int): String {
        val afterParameters = closing(text, open, '(', ')') + 1
        val start = text.indexOfAny(charArrayOf('{', '='), afterParameters).takeIf { it >= 0 } ?: return ""
        if (text[start] == '{') return text.substring(start, closing(text, start, '{', '}'))
        val end = Regex("""\n(?=[A-Za-z@/])""").find(text, start)?.range?.first ?: text.length
        return text.substring(start, end)
    }

    /** Where the bracket opening at [start] closes (the end of [text] when it never does). */
    private fun closing(text: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        for (i in start until text.length) {
            when (text[i]) { open -> depth++; close -> if (--depth == 0) return i }
        }
        return text.length - 1
    }

}
