package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A clear the person asked for on the settings screen (the archive reports' data, the thread cache) that fails is said,
 * and its dialog closes, so that the words, which the screen shows behind that window, are read; what is left stays shown
 * as left. Before, the archive reports' delete closed its dialog as if done and said nothing, and a failed cache clear
 * only read the usage again; then the dialog stayed open over the words that told the failure.
 */
@RunWith(RobolectricTestRunner::class)
class ToshiakiSettingsClearFailureTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var storage: AndroidCompatibilityStore
    private lateinit var loader: ImageLoader

    @BeforeTest fun prepare() {
        loader = ImageLoader.Builder(ApplicationProvider.getApplicationContext()).build()
    }

    /** Made in each test method, so the statement log names it after its test. */
    private fun makeStore() {
        storage = androidCompatibilityStore(JvmFileSystem(Files.createTempDirectory("settings-clear").toFile()))
        runBlocking { storage.initialize() }
    }

    @AfterTest fun cleanup() {
        loader.shutdown()
        if (::storage.isInitialized) runBlocking { storage.closeForTest() }
    }

    private fun show(path: String, store: ClassicStore) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme {
                CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                    ToshiakiSettingsScreen(path, store, emptyMap(), null, onNavigate = {}, onBack = {})
                }
            }
        }}
    }

    private fun open(path: String, key: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("compat-settings-list-$path")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("compat-settings-list-$path").performScrollToNode(hasTestTag("compat-setting-$key"))
        compose.onNodeWithTag("compat-setting-$key").performClick()
        compose.waitForIdle()
    }

    private fun failureIsSaid() {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("操作に失敗しました", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun stored() = runBlocking { storage.archiveReportOutboxStats() }

    private fun enqueueOne() = runBlocking {
        val _ = storage.noteViewed("https://may.2chan.net/b/res/1.htm", nowEpochMillis = 1_700_000_000_000L)
    }

    @Test fun aFailedDeleteOfTheArchiveReportsIsSaidAndItsDialogCloses() {
        makeStore()
        enqueueOne()
        val before = stored()
        assertEquals(1, before.total)
        show("root", object : ClassicStore by storage {
            override suspend fun clearArchiveReportOutbox(): Int = throw IOException("disk full")
        })
        open("root", "archiveReportClear")
        compose.onNodeWithText("削除する").performClick()
        failureIsSaid()
        compose.onNodeWithText("未送信、再送待ち", substring = true).assertDoesNotExist()
        assertEquals(before, stored())
    }

    @Test fun aDeleteOfTheArchiveReportsThatWentThroughClosesItsDialog() {
        makeStore()
        enqueueOne()
        show("root", storage)
        open("root", "archiveReportClear")
        compose.onNodeWithText("削除する").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("未送信、再送待ち", substring = true)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(0, stored().total)
    }

    @Test fun aFailedClearOfTheThreadCacheIsSaidAndItsDialogCloses() {
        makeStore()
        show("storage", object : ClassicStore by storage {
            override suspend fun clearThreadSnapshotCache(): Long = throw IOException("disk full")
        })
        open("storage", "dummyThreadCacheClear")
        compose.onNodeWithText("削除する").performClick()
        failureIsSaid()
        compose.onNodeWithText("保存済みのスレッド本文を削除します", substring = true).assertDoesNotExist()
    }
}

/** Notes [url] as a view with the archive reports' switch on: the switch is turned on (when not yet) and its ticket taken. */
private suspend fun com.valoser.futacha.shared.classic.ClassicStore.noteViewed(
    url: String,
    nowEpochMillis: Long,
): com.valoser.futacha.shared.classic.ArchiveReportEnqueueResult {
    val key = com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
    if (loadPreference(key) != "ON") savePreference(key, "ON")
    return enqueueArchiveReport(url, nowEpochMillis, checkNotNull(archiveReportTicket()))
}
