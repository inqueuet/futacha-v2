package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An app file kept as a primary and a `.backup` copy is a `CopiedFile` (util/CopiedFile.kt): it writes both copies with
 * the same content and reads them into a type that tells missing, read, set aside and "could not be read now" apart. The
 * cookie file kept the content from before each write as its backup (a damaged primary brought deleted cookies back),
 * and the deletions of the history read a failed read as no deletions, which the move to the tables then took.
 *
 * The files below keep their own backup rule, each for the reason given; a new one fails here until it is a `CopiedFile`
 * or is added with its reason.
 */
class CopiedFileArchitectureTest {
    @Test fun aFileWithABackupCopyIsACopiedFile() {
        val breaking = ProductionCode.files.filterNot { it.name == "CopiedFile" || it.name in OWN_RULE }.flatMap { file ->
            breaches(file.text).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("a .backup copy outside CopiedFile", emptyList<String>(), breaking)
    }

    /** Each file on the list still has a backup of its own: a renamed or moved one would leave a line that checks nothing. */
    @Test fun everyFileWithItsOwnRuleIsStillThere() {
        val stale = OWN_RULE.keys.filter { name -> ProductionCode.files.none { it.name == name && breaches(it.text).isNotEmpty() } }
        assertEquals(emptyList<String>(), stale)
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            val backupPath = "${'$'}storagePath.backup"
            fileSystem.writeString("${'$'}path.backup", content)
            private const val TOMBSTONE_BACKUP = "private/history_tombstones.json.backup"
        """
        assertEquals(3, breaches(earlier).size)
        val now = """
            private val file = CopiedFile(fileSystem, storagePath, MAX_COOKIE_FILE_BYTES, "PersistentCookieStorage", decode, encode)
            // A comment may name "cookies.json.backup".
            val paths = CopiedFile.pathsOf("private/history_tombstones.json")
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    private fun breaches(code: String): List<String> =
        code.lines().map { it.substringBefore("//") }.filter { BACKUP.containsMatchIn(it) }.map { it.trim() }

    private companion object {
        /** A string that ends a path in `.backup` (a plain one, or one built with a template). */
        val BACKUP = Regex("""\.backup"""")

        val OWN_RULE = mapOf(
            // The saved threads' index: a deletion writes both copies at once (the person's erase must not come back),
            // and other changes refresh the backup at most every ten minutes; it moves to the tables, as the history did.
            "SavedThreadRepositoryIndexSupport" to "index rule",
            "SavedThreadRepositorySupport" to "index rule",
            "SavedThreadRepository" to "index rule, and each saved thread's metadata.json",
            "SavedThreadRepositoryDeletionSupport" to "the deletes' own records of what they remove (journals, not copies)",
            "SavedThreadIndexImporter" to "the index's files, moved to the tables",
            "SavedThreadIndexChoice" to "the index's files, looked for before the move",
            // A thread's metadata.json lives in the save folder (one the person may have picked), written by the thread
            // save's journal, not an app file.
            "ThreadSaveService" to "metadata.json in the save folder",
            "SavedThreadArchivePayloadSupport" to "metadata.json in the save folder",
            // The history's file store: a typed read of its own (absent, unreadable, broken and rebuilt from the
            // entries); the backup lags a reorder only, still holding every thread. Only the source of the move to the
            // tables now.
            "AppStateHistoryFileStore" to "the history manifest",
            "HistoryStoreChoice" to "the history manifest, looked for before the move",
            // Names of files offered to another app (the paths only; nothing is read or written there).
            "FutachaShareUris" to "paths offered to the share provider",
        )
    }
}
