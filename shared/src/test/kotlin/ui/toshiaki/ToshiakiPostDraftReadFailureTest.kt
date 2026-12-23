package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * としあき's post form with a stored draft it could not read in full: a picture that could not be read now stays in the
 * draft, and after a draft that could not be read, an edit keeps every field not edited and goes after the stored body.
 */
@RunWith(RobolectricTestRunner::class)
class ToshiakiPostDraftReadFailureTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/852.htm"
    private val boardKey = compatBoardKey(boardUrl)
    private val board = ClassicBoard(boardKey, "b", boardUrl, boardUrl, 0)
    private val tab = ClassicTab(compatTabKey(threadUrl), threadUrl, threadUrl, boardKey, "b", "852", "スレ",
        insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)

    private fun withDraft(block: (com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore, JvmFileSystem, String) -> Unit) {
        val directory = Files.createTempDirectory("toshiaki-draft-read-failure").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            val locator = runBlocking {
                store.initialize()
                store.upsertBoard(board)
                store.openTab(tab)
                val locator = persistCompatPostAttachment(fileSystem, tab.key, ImageData(byteArrayOf(1, 2, 3, 4), "a.png")).getOrThrow()
                store.saveDraft(ClassicReplyDraft(tab.key, name = "名前", comment = "保存した本文", attachmentUri = locator,
                    deleteKey = "key", updatedAtEpochMillis = 1L))
                locator
            }
            block(store, fileSystem, locator)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    private val loader by lazy { com.valoser.futacha.shared.ui.screenshot.ScreenFixtures.imageLoader() }

    private fun show(store: ClassicStore, fileSystem: FileSystem) = compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
        // The restored picture is shown, as in the app.
        androidx.compose.runtime.CompositionLocalProvider(
            com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader provides loader,
            com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader provides loader
        ) {
            ToshiakiProfileTheme("mono") {
                ToshiakiPostScreen(tab, board, FakeBoardRepository(), store = store, preferences = emptyMap(), appVersion = "test",
                    fileSystem = fileSystem, onToolbarEdit = {}, onPostSent = {}, onOpenHelp = {}, onBack = {})
            }
        }
    }}

    @Test
    fun aPictureThatCouldNotBeReadStaysInTheDraft() = withDraft { store, fileSystem, locator ->
        val unreadable = object : FileSystem by fileSystem {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
                if (path.contains("attachment")) Result.failure(IOException("read failed for a moment")) else fileSystem.readByteStream(path, block)
        }
        show(store, unreadable)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(TOSHIAKI_DRAFT_ATTACHMENT_UNREAD_NOTICE).fetchSemanticsNodes().isNotEmpty() }
        // Well past the 300 ms save of an opened form.
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        val kept = assertNotNull(runBlocking { store.loadDraft(tab.key) })
        assertEquals(locator, kept.attachmentUri)
        assertEquals("保存した本文", kept.comment)
    }

    @Test
    fun anEditAfterAFailedReadKeepsTheFieldsNotEdited() = withDraft { store, fileSystem, locator ->
        val reads = AtomicInteger()
        val flaky = object : ClassicStore by store {
            override suspend fun loadDraft(tabKey: String): ClassicReplyDraft? =
                if (reads.getAndIncrement() == 0) throw IOException("read failed for a moment") else store.loadDraft(tabKey)
        }
        show(flaky, fileSystem)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("下書きを読み込めませんでした").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("compat-post-comment-field").performTextInput("追記")
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.waitUntil(5_000) { runBlocking { store.loadDraft(tab.key) }?.comment == "保存した本文\n追記" }
        val kept = assertNotNull(runBlocking { store.loadDraft(tab.key) })
        assertEquals("名前", kept.name)
        assertEquals(locator, kept.attachmentUri)
        assertEquals("key", kept.deleteKey)
        // Saved again after another edit: joined once.
        compose.onNodeWithTag("compat-post-comment-field").performTextInput("2")
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.waitUntil(5_000) { runBlocking { store.loadDraft(tab.key) }?.comment?.endsWith("2") == true }
        assertEquals("保存した本文\n追記2", runBlocking { store.loadDraft(tab.key) }?.comment)
    }
}
