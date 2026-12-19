package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatSettingsBackupRestoreTrimTest {
    /** A tab's key is its thread's, as every tab the app writes has it. */
    private fun tabKeyOf(no: Int) = com.valoser.futacha.shared.site.compatTabKey("https://may.2chan.net/b/res/$no.htm")
    private val board = ClassicBoard("may-b", "虹裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)

    private fun tab(no: Int, favorite: Boolean = false): ClassicTab {
        val url = "https://may.2chan.net/b/res/$no.htm"
        return ClassicTab(
            key = tabKeyOf(no),
            canonicalUrl = url,
            originalUrl = url,
            boardKey = board.key,
            boardName = board.name,
            threadNo = no.toString(),
            title = "スレ$no",
            favorite = favorite,
            insertedAtEpochMillis = no.toLong(),
            contentUpdatedAtEpochMillis = no.toLong()
        )
    }

    @Test
    fun restoreTrimKeepsFavouritesAndTheRestoredActiveTabLikeAndroid() = runBlocking {
        val directory = Files.createTempDirectory("compat-restore-trim").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.upsertBoard(board)
            // The ten oldest tabs; one favourite and the one the backup selects.
            (1..10).forEach { no -> store.openTab(tab(no, favorite = no == 1)) }
            val backup = ClassicSettingsBackup(
                exportedAtEpochMillis = 1_000L,
                boards = listOf(board),
                tabs = (11..1_000).map(::tab),
                workspace = ClassicWorkspaceRecord(activeTabKey = tabKeyOf(2))
            )
            val activeBefore = store.workspace.first().activeTabKey
            // Past the largest limit some tabs would close at once: the restore is refused whole (it trimmed 109 and
            // said it restored the rest).
            kotlin.test.assertFailsWith<ClassicRestoreRefusedException> {
                store.importSettingsBackup(encodeCompatSettingsBackup(backup), restoreUserSettings = true, restoreNgRules = false)
            }

            val keys = store.tabs.first().map(ClassicTab::key)
            assertEquals((1..10).map(::tabKeyOf).toSet(), keys.toSet(), "the device's tabs stay and none of the file's went in")
            assertTrue(tabKeyOf(1) in keys, "favourite tab stays")
            assertFalse(tabKeyOf(11) in keys)
            assertEquals(activeBefore, store.workspace.first().activeTabKey, "nor did the file's selection")
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun exportLeavesPostDeleteKeysOutButOldBackupsStillRestoreThem() = runBlocking {
        val directory = Files.createTempDirectory("compat-backup-delete-key").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.upsertBoard(board)
            val oldBackup = ClassicSettingsBackup(
                exportedAtEpochMillis = 1L,
                boards = listOf(board),
                preferences = mapOf(
                    "compat.common.commonPostDeleteKey" to "pass1234",
                    "compat.lastDeleteKey" to "legacy",
                    "compat.thread.threadFontSize" to "18"
                )
            )
            store.importSettingsBackup(
                encodeCompatSettingsBackup(oldBackup.settingsOnly()),
                restoreUserSettings = true,
                restoreNgRules = false
            )
            assertEquals("pass1234", store.preferences.first()["compat.common.commonPostDeleteKey"])

            val exported = decodeCompatSettingsBackup(store.exportSettingsBackup())
            assertFalse("compat.common.commonPostDeleteKey" in exported.preferences)
            assertFalse("compat.lastDeleteKey" in exported.preferences)
            assertFalse("pass1234" in store.exportSettingsBackup())
            assertEquals("18", exported.preferences["compat.thread.threadFontSize"])

            // Restoring a new backup (without the key) keeps the device's delete key.
            store.importSettingsBackup(
                encodeCompatSettingsBackup(exported.settingsOnly()),
                restoreUserSettings = true,
                restoreNgRules = false
            )
            assertEquals("pass1234", store.preferences.first()["compat.common.commonPostDeleteKey"])
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }
}
