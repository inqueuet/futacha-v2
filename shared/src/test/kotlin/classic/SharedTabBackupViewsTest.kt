package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.*
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.mode.ExperienceProfile

/** Plan B10: the settings backup carries each mode's marks on the shared tabs. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SharedTabBackupViewsTest {
    private val boardUrl = "https://may.2chan.net/b/"
    private val boardKey = compatBoardKey(boardUrl)
    private val board = ClassicBoard(boardKey, "may", boardUrl, boardUrl, 0)
    private val futaber = ExperienceProfile.FUTABER.persistedValue
    private val ftutter = ExperienceProfile.FTUTTER.persistedValue
    private fun url(no: Int) = "${boardUrl}res/$no.htm"
    private fun tab(no: Int, title: String = "スレ$no") = ClassicTab(
        compatTabKey(url(no)), url(no), url(no), boardKey, "may", "$no", title,
        insertedAtEpochMillis = no.toLong(), contentUpdatedAtEpochMillis = no.toLong()
    )

    private fun <T> withStore(block: suspend (AndroidCompatibilityStore) -> T): T = runBlocking {
        val root = Files.createTempDirectory("shared-tab-backup-views").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try { store.initialize(); store.upsertBoard(board); block(store) }
        finally { store.close(); root.deleteRecursively() }
    }

    private suspend fun AndroidCompatibilityStore.order(profile: String) =
        loadTabViews(profile).map { view -> view.tabKey }

    private suspend fun AndroidCompatibilityStore.restore(payload: String) =
        importSettingsBackup(payload, restoreUserSettings = true, restoreNgRules = false)

    @Test fun theMarksComeBackInEachModesOrder() {
        val payload = withStore { source ->
            source.openSharedTab(tab(1), futaber)
            source.openSharedTab(tab(2), futaber)
            source.openSharedTab(tab(2), ftutter)
            source.openSharedTab(tab(3), ftutter, ClassicTabPlacement.FIRST)
            source.exportSettingsBackup()
        }
        withStore { target ->
            target.restore(payload)
            assertEquals(listOf(tab(1).key, tab(2).key), target.order(futaber))
            assertEquals(listOf(tab(3).key, tab(2).key), target.order(ftutter))
        }
    }

    @Test fun aRestoreAddsTheMarksAfterTheOnesHereNow() {
        val payload = withStore { source ->
            source.openSharedTab(tab(1), futaber)
            source.openSharedTab(tab(9), futaber)
            source.exportSettingsBackup()
        }
        withStore { target ->
            target.openSharedTab(tab(9), futaber)
            target.openSharedTab(tab(8), futaber)
            target.restore(payload)
            assertEquals(listOf(tab(9).key, tab(8).key, tab(1).key), target.order(futaber))
        }
    }

    @Test fun anOlderFileWithoutMarksRestoresItsTabsAndLeavesTheMarksHere() {
        val payload = withStore { source ->
            source.openSharedTab(tab(1), futaber)
            source.exportSettingsBackup()
        }
        val parsed = Json.parseToJsonElement(payload).jsonObject
        assertTrue("tabViews" in parsed)
        val older = JsonObject(parsed - "tabViews").toString()
        withStore { target ->
            target.openSharedTab(tab(2), ftutter)
            target.restore(older)
            assertEquals(setOf(tab(1).key, tab(2).key), target.tabs.first().map { it.key }.toSet())
            assertEquals(emptyList(), target.order(futaber))
            assertEquals(listOf(tab(2).key), target.order(ftutter))
        }
    }

    @Test fun aRestoreOfOnlyTheNgRulesAppliesNoMarks() {
        val payload = withStore { source ->
            source.openSharedTab(tab(1), futaber)
            source.exportSettingsBackup()
        }
        withStore { target ->
            target.importSettingsBackup(payload, restoreUserSettings = false, restoreNgRules = true)
            assertEquals(emptyList(), target.order(futaber))
        }
    }

    @Test fun aMarkThatCannotApplyIsDroppedAndFailsNothing() {
        val restored = listOf(
            ClassicSharedTabView("kept", futaber, 5, 1L),
            ClassicSharedTabView("no-such-tab", futaber, 6, 1L),
            ClassicSharedTabView("kept", "a-later-mode", 0, 1L),
            ClassicSharedTabView("kept", futaber, 7, 1L)
        )
        assertEquals(
            listOf(ClassicSharedTabView("kept", futaber, 0, 1L)),
            classicMergedBackupTabViews(emptyList(), restored, setOf("kept"))
        )
    }

    @Test fun onlyTheBackedUpTabsCarryMarks() {
        val views = listOf(ClassicSharedTabView(tab(1).key, futaber, 0, 1L), ClassicSharedTabView("gone", futaber, 1, 1L))
        assertEquals(listOf(views.first()), classicBackupTabViews(views, listOf(tab(1))))
    }

    @Test fun theTrimAfterARestoreCountsTheRestoredMarks() = withStore { store ->
        val base = decodeCompatSettingsBackup(store.exportSettingsBackup())
        val tabs = (1..CLASSIC_SHARED_TAB_LIMIT_MAX).map { tab(it) }
        val views = tabs.mapIndexed { index, item ->
            ClassicSharedTabView(item.key, if (index < 500) futaber else ftutter, index, 1L)
        }
        store.restore(encodeCompatSettingsBackup(base.copy(tabs = tabs, tabViews = views)))
        assertEquals(CLASSIC_SHARED_TAB_LIMIT_MAX, store.tabs.first().size, "the restore keeps every tab")
        // The next tab passes the largest limit: the trim ranks by the restored marks.
        store.openTab(tab(5_000))
        val kept = store.tabs.first().map { it.key }.toSet()
        assertTrue(kept.size < CLASSIC_SHARED_TAB_LIMIT_MAX + 1, "the trim ran")
        assertTrue(tab(1).key in kept, "a tab another mode lists stays")
        assertFalse(tab(501).key in kept, "the oldest tab only ふたったー風 lists goes first")
        assertEquals(kept.size - 1, store.loadTabViews(futaber).size + store.loadTabViews(ftutter).size, "a mark goes with its tab (the new tab has none)")
    }

    @Test fun theLargestTabListWithMarksFitsTheFile() {
        val tabs = (1..990).map { tab(100_000_000 + it, "題".repeat(200)) }
        val views = tabs.flatMapIndexed { index, item ->
            listOf(ClassicSharedTabView(item.key, futaber, index, 1_794_000_000_000L), ClassicSharedTabView(item.key, ftutter, index, 1_794_000_000_000L))
        }
        val encoded = encodeCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1L, boards = listOf(board), tabs = tabs, tabViews = views))
        assertTrue(encoded.encodeToByteArray().size <= MAX_COMPAT_SETTINGS_BACKUP_BYTES)
        assertEquals(1_980, decodeCompatSettingsBackup(encoded).tabViews.size)
    }

    @Test fun marksNeverMakeABackupThatFitsFail() {
        val value = "x".repeat(MAX_COMPAT_PREFERENCE_VALUE_CHARS)
        val count = (MAX_COMPAT_SETTINGS_BACKUP_BYTES - 40_000) / (value.length + 40)
        val preferences = (1..count).associate { "compat.test.$it" to value }
        val views = (0 until 3_000).map { ClassicSharedTabView("key$it", futaber, it, 1L) }
        val encoded = encodeCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1L, preferences = preferences, tabViews = views))
        val decoded = decodeCompatSettingsBackup(encoded)
        assertEquals(emptyList(), decoded.tabViews)
        assertEquals(count, decoded.preferences.size)
    }

    @Test fun absurdlyManyMarksAreRefused() {
        val views = (0..MAX_COMPAT_BACKUP_TAB_VIEWS).map { ClassicSharedTabView("key$it", futaber, it, 1L) }
        assertFailsWith<IllegalArgumentException> {
            validateCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1L, tabViews = views))
        }
    }
}
