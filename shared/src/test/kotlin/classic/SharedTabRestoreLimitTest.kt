package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey

/** Audit round 4, M1 (plan 1-7): a settings restore raises the shared tab limit once instead of closing the restored tabs. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SharedTabRestoreLimitTest {
    private val base = "https://may.2chan.net/b/"
    private val board = ClassicBoard(compatBoardKey(base), "may", base, base, 0)
    private fun url(no: Int) = "${base}res/$no.htm"
    private fun tab(no: Int, favorite: Boolean = false) = ClassicTab(
        compatTabKey(url(no)), url(no), url(no), board.key, "may", "$no", "スレ$no", favorite = favorite,
        insertedAtEpochMillis = no.toLong(), contentUpdatedAtEpochMillis = no.toLong()
    )

    private fun withStore(block: suspend (AndroidCompatibilityStore) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("restore-limit").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.upsertBoard(board)
            block(store)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    private fun backupOf(tabs: List<ClassicTab>) =
        encodeCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1L, boards = listOf(board), tabs = tabs))

    private suspend fun AndroidCompatibilityStore.restore(payload: String) =
        importSettingsBackup(payload, restoreUserSettings = true, restoreNgRules = false)

    @Test fun aRestoreOnADeviceWithTheDefaultLimitKeepsEveryTab() = withStore { store ->
        val report = store.restore(backupOf((1..300).map { tab(it) }))
        assertEquals(300, store.tabs.first().size)
        assertEquals(300, report.tabsImported)
        assertEquals("300", store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
    }

    @Test fun theStarsLeaveTenMoreThanThemselves() = withStore { store ->
        store.restore(backupOf((1..195).map { tab(it, favorite = true) }))
        assertEquals("205", store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
    }

    @Test fun aHigherLimitIsNotLoweredAndARestoreThatFitsChangesNothing() = withStore { store ->
        store.restore(backupOf((1..20).map { tab(it) }))
        assertEquals(null, store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
        store.savePreference(CLASSIC_SHARED_TAB_LIMIT_KEY, "400")
        store.restore(backupOf((21..120).map { tab(it) }))
        assertEquals("400", store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
    }

    @Test fun aSettingsRestoreOfNoTabsDoesNotRaiseTheLimit() = withStore { store ->
        store.addTabsIfAbsent((1..150).map { tab(it) })
        store.savePreference(CLASSIC_SHARED_TAB_LIMIT_KEY, "100")
        store.restore(backupOf(emptyList()))
        assertEquals("100", store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
    }

    @Test fun anNgOnlyRestoreDoesNotRaiseTheLimit() = withStore { store ->
        store.importSettingsBackup(backupOf((1..300).map { tab(it) }), restoreUserSettings = false, restoreNgRules = true)
        assertEquals(null, store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
        assertEquals(0, store.tabs.first().size)
    }

    @Test fun theLimitStopsAtTheLargestValueAndPastItTheRestoreIsRefused() = withStore { store ->
        store.restore(backupOf((1..CLASSIC_SHARED_TAB_LIMIT_MAX).map { tab(it) }))
        assertEquals("$CLASSIC_SHARED_TAB_LIMIT_MAX", store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
        assertEquals(CLASSIC_SHARED_TAB_LIMIT_MAX, store.tabs.first().size, "every tab of the file is kept")
        // Ten more than the largest limit keeps: refused whole, the tabs and the limit as they were.
        kotlin.test.assertFailsWith<ClassicRestoreRefusedException> { store.restore(backupOf((2_001..2_010).map { tab(it) })) }
        assertEquals(CLASSIC_SHARED_TAB_LIMIT_MAX, store.tabs.first().size)
    }
}
