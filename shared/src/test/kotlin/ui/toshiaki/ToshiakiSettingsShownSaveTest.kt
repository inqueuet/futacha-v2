package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The settings screen never keeps showing a setting whose save failed: it goes back to the store's value, unless a later
 * change of the same setting was asked meanwhile (that one decides). The cache server's address must be HTTPS, and a
 * refused one is said in the dialog. Before, the screen showed a switch as changed and only said the failure, so a cache
 * switch shown OFF stayed ON in the app.
 */
@RunWith(RobolectricTestRunner::class)
class ToshiakiSettingsShownSaveTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var storage: AndroidCompatibilityStore
    private lateinit var loader: ImageLoader

    @BeforeTest fun prepare() {
        loader = ImageLoader.Builder(ApplicationProvider.getApplicationContext()).build()
    }

    private fun makeStore(preferences: Map<String, String> = emptyMap()) {
        storage = androidCompatibilityStore(JvmFileSystem(Files.createTempDirectory("settings-shown").toFile()))
        runBlocking {
            storage.initialize()
            if (preferences.isNotEmpty()) storage.savePreferences(preferences)
        }
    }

    @AfterTest fun cleanup() {
        loader.shutdown()
        if (::storage.isInitialized) runBlocking { storage.closeForTest() }
    }

    private fun show(path: String, store: ClassicStore, preferences: Map<String, String>) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                    com.valoser.futacha.shared.ui.WithTestLastingWork {
                        ToshiakiSettingsScreen(path, store, preferences, null, onNavigate = {}, onBack = {})
                    }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("compat-settings-list-$path")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun row(path: String, key: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("compat-settings-list-$path").performScrollToNode(hasTestTag("compat-setting-$key"))
        return compose.onNodeWithTag("compat-setting-$key")
    }

    private fun box(key: String) = compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("compat-setting-$key")))

    private fun failureIsSaid() {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("操作に失敗しました", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @Test fun aFailedSaveOfTheCacheSwitchShowsItAsStoredAgain() {
        val on = mapOf(TOSHIAKI_CACHE_ENABLED_KEY to "ON")
        makeStore(on)
        show("network", object : ClassicStore by storage {
            override suspend fun savePreference(key: String, value: String) = throw IOException("disk full")
        }, on)
        box(TOSHIAKI_CACHE_ENABLED_KEY).assertIsOn()
        row("network", TOSHIAKI_CACHE_ENABLED_KEY).performClick()
        failureIsSaid()
        box(TOSHIAKI_CACHE_ENABLED_KEY).assertIsOn()
        assertEquals("ON", runBlocking { storage.loadPreference(TOSHIAKI_CACHE_ENABLED_KEY) })
    }

    @Test fun aFailedSaveOfAnOrdinarySwitchShowsItAsStoredAgain() {
        makeStore()
        show("catalog", object : ClassicStore by storage {
            override suspend fun savePreference(key: String, value: String) = throw IOException("disk full")
        }, emptyMap())
        val before = box("catalogPullToRefresh").fetchSemanticsNode().config
        row("catalog", "catalogPullToRefresh").performClick()
        failureIsSaid()
        assertEquals(before[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState],
            box("catalogPullToRefresh").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState])
    }

    /**
     * Three changes of one switch, each held: the first fails while the third is still running, so the third (the latest)
     * stays shown; the store's value then would be the one before all three.
     */
    @Test fun anEarlierSaveThatFailsLeavesTheLatestChangeShown() {
        makeStore()
        val gates = List(3) { CompletableDeferred<Unit>() }
        var calls = 0
        val stored = java.util.concurrent.atomic.AtomicInteger()
        show("network", object : ClassicStore by storage {
            override suspend fun savePreference(key: String, value: String) {
                val at = calls++
                gates[at].await()
                if (at == 0) throw IOException("disk full")
                storage.savePreference(key, value)
                stored.incrementAndGet()
            }
        }, emptyMap())
        box(TOSHIAKI_CACHE_ENABLED_KEY).assertIsOff()
        // OFF → ON needs the warning's confirmation; ON → OFF and OFF → ON again then.
        row("network", TOSHIAKI_CACHE_ENABLED_KEY).performClick()
        compose.onNodeWithText("OK").performClick()
        row("network", TOSHIAKI_CACHE_ENABLED_KEY).performClick()
        row("network", TOSHIAKI_CACHE_ENABLED_KEY).performClick()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        box(TOSHIAKI_CACHE_ENABLED_KEY).assertIsOn()
        gates[0].complete(Unit)
        failureIsSaid()
        box(TOSHIAKI_CACHE_ENABLED_KEY).assertIsOn()
        gates[1].complete(Unit)
        gates[2].complete(Unit)
        // Waits on the saves themselves: polling the store would add a timing-dependent number of reads to the
        // statement log.
        compose.waitUntil(5_000) { stored.get() == 2 }
        compose.waitForIdle()
        assertEquals("ON", runBlocking { storage.loadPreference(TOSHIAKI_CACHE_ENABLED_KEY) })
        box(TOSHIAKI_CACHE_ENABLED_KEY).assertIsOn()
    }

    @Test fun aPlainHttpAddressIsRefusedInTheDialog() {
        makeStore()
        show("network", storage, emptyMap())
        row("network", TOSHIAKI_CACHE_BASE_URL_KEY).performClick()
        compose.onNodeWithTag("compat-cache-endpoint-field").performTextReplacement("http://may.example.com")
        compose.onNodeWithText("保存").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("HTTPSのサーバーroot（https://ホスト名）を入力してください").assertExists()
        assertNull(runBlocking { storage.preferences.first()[TOSHIAKI_CACHE_BASE_URL_KEY] })
    }

    @Test fun onlyAnHttpsServerRootIsAnAddress() {
        assertEquals("https://may.example.com", normalizeCompatCacheBaseUrl("https://may.example.com/"))
        assertEquals("https://may.example.com:8443", normalizeCompatCacheBaseUrl("HTTPS://may.example.com:8443"))
        for (refused in listOf("http://may.example.com", "ftp://may.example.com", "may.example.com", "https://may.example.com/api")) {
            assertNull(normalizeCompatCacheBaseUrl(refused), refused)
        }
        // A stored plain HTTP address counts as not set: the default (HTTPS) server is used, never the HTTP one.
        assertTrue(effectiveCompatCacheBaseUrl("http://may.example.com").startsWith("https://"))
    }

    @Test fun aFailedSaveGoesBackOnlyWhileItIsTheLatestChange() {
        val saves = ToshiakiShownSettingSaves()
        val first = saves.ask(setOf("a"))
        val second = saves.ask(setOf("a"))
        val other = saves.ask(setOf("b"))
        assertFalse(saves.isLatest(setOf("a"), first))
        assertTrue(saves.isLatest(setOf("a"), second))
        assertTrue(saves.isLatest(setOf("b"), other))
        assertFalse(saves.isLatest(setOf("a", "b"), second), "a change of two keys is the latest only for both")
        assertEquals(mapOf("x" to "2"), toshiakiSavedValuesPutBack(mapOf("x" to "2", "y" to "3"), "y", emptyMap()))
        assertEquals(mapOf("x" to "2", "y" to "9"), toshiakiSavedValuesPutBack(mapOf("x" to "2", "y" to "3"), "y", mapOf("y" to "9")))
    }
}
