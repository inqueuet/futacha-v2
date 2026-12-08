package com.valoser.futacha.shared.ui.futaber

import androidx.compose.ui.test.junit4.createComposeRule
import com.valoser.futacha.shared.compat.CompatCatalogLayout
import com.valoser.futacha.shared.compat.CompatCatalogPreference
import com.valoser.futacha.shared.compat.CompatCatalogSort
import com.valoser.futacha.shared.compat.CompatibilityStore
import com.valoser.futacha.shared.compat.androidCompatibilityStore
import com.valoser.futacha.shared.compat.close
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.util.JvmFileSystem
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Audits 97 and 98: a failed read of the board's catalog preference was kept as the defaults, so the next toggle
 * saved default sort/layout over the stored row; a failed save left the unsaved value on screen.
 */
@RunWith(RobolectricTestRunner::class)
class FutaberCatalogPreferenceFailureTest {
    @get:Rule val compose = createComposeRule()

    private val board = BoardSummary("b", "二次元裏", "", "https://may.2chan.net/b/", "")

    private fun withStore(block: (CompatibilityStore) -> Unit) {
        val root = Files.createTempDirectory("futacha-catalog-pref").toFile()
        val real = androidCompatibilityStore(JvmFileSystem(root))
        try {
            kotlinx.coroutines.runBlocking { real.initialize() }
            block(real)
        } finally {
            real.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aFailedReadNeverSavesTheDefaultsOverTheStoredRow() = withStore { real ->
        val key = futaberNgScopeKey(board)!!
        val stored = CompatCatalogPreference(key, sort = CompatCatalogSort.NEW, layout = CompatCatalogLayout.LIST, replyPriorityEnabled = false)
        var loads = 0
        val saved = mutableListOf<CompatCatalogPreference>()
        val store = object : CompatibilityStore by real {
            override suspend fun loadCatalogPreference(boardKey: String): CompatCatalogPreference {
                loads++
                if (loads == 1) error("database locked")
                return stored
            }
            override suspend fun saveCatalogPreference(preference: CompatCatalogPreference) { saved += preference }
        }
        var extras: FutaberCatalogExtras? = null
        compose.setContent {
            extras = rememberFutaberCatalogExtras(
                board, CatalogMode.Catalog, FutaberDisplaySettings(), emptyMap(), emptyList(), listOf(board), store, {}, {}
            )
        }
        compose.waitForIdle()
        assertEquals(1, loads)
        // The failed read is not "ready with defaults": a tap reads again and saves nothing.
        extras!!.refreshActions.first { it.id == "reply-priority" }.onClick()
        compose.waitForIdle()
        assertEquals(2, loads)
        assertTrue(saved.isEmpty(), "$saved")
        // Read now: the toggle keeps the stored sort and layout.
        val action = extras!!.refreshActions.first { it.id == "reply-priority" }
        assertEquals("レス数による優先表示をオンにする", action.label)
        action.onClick()
        // The save runs after the store learns the boards (IO), outside Compose's idle tracking.
        compose.waitUntil(5_000) { saved.isNotEmpty() }
        assertEquals(listOf(stored.copy(replyPriorityEnabled = true)), saved)
    }

    /** Audit 98: a save that fails puts the action back to what is stored instead of showing the unsaved value. */
    @Test
    fun aFailedSaveGoesBackToTheStoredValue() = withStore { real ->
        val key = futaberNgScopeKey(board)!!
        val stored = CompatCatalogPreference(key, replyPriorityEnabled = false)
        val notices = mutableListOf<String>()
        val store = object : CompatibilityStore by real {
            override suspend fun loadCatalogPreference(boardKey: String): CompatCatalogPreference = stored
            override suspend fun saveCatalogPreference(preference: CompatCatalogPreference) { error("disk full") }
        }
        var extras: FutaberCatalogExtras? = null
        compose.setContent {
            extras = rememberFutaberCatalogExtras(
                board, CatalogMode.Catalog, FutaberDisplaySettings(), emptyMap(), emptyList(), listOf(board), store, {}, { notices += it }
            )
        }
        compose.waitForIdle()
        extras!!.refreshActions.first { it.id == "reply-priority" }.onClick()
        compose.waitUntil(5_000) { notices.isNotEmpty() }
        compose.waitForIdle()
        assertEquals("レス数による優先表示をオンにする", extras!!.refreshActions.first { it.id == "reply-priority" }.label)
    }
}
