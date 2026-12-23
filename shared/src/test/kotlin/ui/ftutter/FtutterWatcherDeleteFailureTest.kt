package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The keyword patrol's results in ふたったー風: a delete (of one row, or of every row) whose write fails is told, and the
 * rows stay as they were. The buttons threw the answer away, so a failed delete looked like a press that did nothing.
 */
@RunWith(RobolectricTestRunner::class)
class FtutterWatcherDeleteFailureTest {
    @get:Rule val compose = createComposeRule()

    private class FaultStore(val inner: ClassicStore) : ClassicStore by inner {
        @Volatile var failure: Exception? = null
        override suspend fun savePreferences(values: Map<String, String?>) {
            failure?.let { throw it }
            inner.savePreferences(values)
        }
    }

    private lateinit var root: File
    private lateinit var base: AndroidCompatibilityStore
    private lateinit var store: FaultStore
    private val notices = mutableListOf<String>()

    /** Today's: the list drops results that are old by the clock. */
    private val now = System.currentTimeMillis()

    private fun result(thread: String) = ClassicWatchResult(
        history = ClassicHistoryEntry(
            canonicalUrl = "https://may.2chan.net/b/res/$thread.htm", originalUrl = "https://may.2chan.net/b/res/$thread.htm",
            boardKey = compatBoardKey("https://may.2chan.net/b/"), boardName = "板", threadNo = thread, title = "猫のスレ$thread",
            thumbnailUrl = "", replyCount = 12, contentUpdatedAtEpochMillis = now,
        ),
        keyword = "猫", insertedAtEpochMillis = now, active = true,
    )

    /** Made by each test (through [show]): the store's statement log is named after the test that makes it. */
    private fun makeStore() = runBlocking {
        root = Files.createTempDirectory("ftutter-watcher-delete").toFile()
        base = androidCompatibilityStore(JvmFileSystem(root))
        base.initialize()
        val json = Json { ignoreUnknownKeys = true }
        base.savePreferences(
            mapOf(
                "compat.watcher.result.1" to json.encodeToString(ClassicWatchResult.serializer(), result("101")),
                "compat.watcher.result.2" to json.encodeToString(ClassicWatchResult.serializer(), result("102")),
            ),
        )
        store = FaultStore(base)
    }

    @After fun tearDown() {
        if (::base.isInitialized) base.close()
        if (::root.isInitialized) root.deleteRecursively()
    }

    private fun show() {
        makeStore()
        val loader = com.valoser.futacha.shared.ui.screenshot.ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            androidx.compose.runtime.CompositionLocalProvider(
                com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader provides loader,
                com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader provides loader,
            ) {
                FtutterWatcherScreen(store, FakeBoardRepository(), emptyList(), onOpen = { _, _, _ -> }, onNotice = { notices += it }, onBack = {})
            }
        }}
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("ftutter-watcher-row").fetchSemanticsNodes().size == 2 }
    }

    private fun rows() = compose.onAllNodesWithTag("ftutter-watcher-row").fetchSemanticsNodes().size

    /** The 削除 button inside the first row (「すべて削除」 is not a row's). */
    private fun pressFirstRowDelete() {
        compose.onAllNodes(hasText("削除") and hasAnyAncestor(hasTestTag("ftutter-watcher-row")), useUnmergedTree = true)[0]
            .performClick()
    }

    private fun pressDeleteAll() {
        compose.onNodeWithTag("ftutter-watcher-clear").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("削除") and hasAnyAncestor(isDialog())).performClick()
    }

    @Test fun aFailedDeleteOfOneRowIsToldAndEveryRowStays() {
        show()
        store.failure = IOException("disk full")
        pressFirstRowDelete()
        compose.waitUntil(5_000) { notices.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(listOf(FTUTTER_WATCH_RESULTS_NOT_DELETED), notices)
        assertEquals(2, rows())
    }

    @Test fun aFailedDeleteOfEveryRowIsToldAndEveryRowStays() {
        show()
        store.failure = IOException("disk full")
        pressDeleteAll()
        compose.waitUntil(5_000) { notices.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(listOf(FTUTTER_WATCH_RESULTS_NOT_DELETED), notices)
        assertEquals(2, rows())
    }

    @Test fun aDeleteThatIsWrittenTellsNothingAndTheRowGoes() {
        show()
        pressFirstRowDelete()
        compose.waitUntil(5_000) { rows() == 1 }
        assertEquals(emptyList(), notices)
        pressDeleteAll()
        compose.waitUntil(5_000) { rows() == 0 }
        assertEquals(emptyList(), notices)
    }
}
