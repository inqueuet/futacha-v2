package com.valoser.futacha

import kotlinx.coroutines.withTimeout
import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.createFileSystem
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What a write leaves when its commit fails (L92) or its caller is cancelled after the commit (L93). */
@RunWith(AndroidJUnit4::class)
class CompatStoreCommitInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "compat_commit_${System.nanoTime()}.db"
    private val boardUrl = "https://may.2chan.net/b/"
    private val boardKey = compatBoardKey(boardUrl)
    private val board = ClassicBoard(boardKey, "may", boardUrl, boardUrl, 0)
    private val fileSystem = createFileSystem(context)
    private lateinit var store: AndroidCompatibilityStore
    /** The store's clock: it moves only when a test moves it, so no expiry runs beside a check. */
    @Volatile private var now = 1_000_000L

    @Before fun prepare() = runBlocking {
        store = AndroidCompatibilityStore(context, attachmentFileSystem = fileSystem, databaseName = databaseName,
            currentTimeMillis = { now })
        store.initialize()
    }

    @After fun cleanUp() {
        if (::store.isInitialized) runBlocking { store.closeForTest() }
        context.deleteDatabase(databaseName)
    }

    @Test fun aWriteWhoseCommitFailsIsNotShown() = runBlocking {
        // A row breaking a deferred foreign key makes the COMMIT itself fail, as a full disk would.
        store.beforeCommitForTest = { db ->
            db.execSQL("PRAGMA defer_foreign_keys=ON")
            db.execSQL("INSERT INTO compat_catalog_dropped(board_key, thread_id, item_json, dropped_at) VALUES('missing', '1', '{}', 0)")
        }
        val failure = runCatching { store.upsertBoard(board) }.exceptionOrNull()
        store.beforeCommitForTest = null

        assertTrue("The commit failed: $failure", failure is SQLiteException)
        assertTrue("A board not committed is not shown", store.boards.first().none { it.key == boardKey })
    }

    @Test fun aDeletedBoardsDraftAttachmentGoesEvenWhenTheCallerIsCancelledAfterTheCommit() = runBlocking {
        store.upsertBoard(board)
        val locator = persistCompatPostAttachment(fileSystem, "build:$boardKey", ImageData(byteArrayOf(1, 2, 3), "a.png")).getOrThrow()
        store.saveBuildDraft(ClassicBuildDraft(boardKey, comment = "draft", attachmentUri = locator, updatedAtEpochMillis = 1))
        assertTrue(fileSystem.readBytes(locator).isSuccess)

        lateinit var deleting: Job
        store.beforeCommitForTest = { deleting.cancel() }
        deleting = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { store.deleteBoard(boardKey) }
        deleting.start()
        deleting.join()
        store.beforeCommitForTest = null

        assertTrue("The deletion committed", store.boards.first().none { it.key == boardKey })
        assertTrue("Its draft's attachment is gone with it", fileSystem.readBytes(locator).isFailure)
    }

    /**
     * A closed tab's draft and its picture stay in the closed record for the undo, and go with the record once it is over.
     * The test closed at a time long past by the store's own clock, so the expiry ran beside its check: it could fail on
     * right code, and it would have passed had the close thrown the picture away at once.
     */
    @Test fun aClosedTabsReplyAttachmentStaysForTheUndoAndGoesWithItsExpiredRecord() = runBlocking {
        val url = "${boardUrl}res/123.htm"
        val tabKey = com.valoser.futacha.shared.site.compatTabKey(url)
        store.upsertBoard(board)
        store.openTab(com.valoser.futacha.shared.classic.ClassicTab(tabKey, url, url, boardKey, "may", "123", "題", insertedAtEpochMillis=1, contentUpdatedAtEpochMillis=1))
        val locator = persistCompatPostAttachment(fileSystem, tabKey, ImageData(byteArrayOf(1,2,3), "reply.png")).getOrThrow()
        store.saveDraft(com.valoser.futacha.shared.classic.ClassicReplyDraft(tabKey, attachmentUri=locator, updatedAtEpochMillis=1))
        val batch = checkNotNull(store.closeTabs(setOf(tabKey), now, closedBy = "futaber"))
        assertTrue(store.tabs.first().isEmpty())
        assertTrue(store.loadDraft(tabKey) == null)
        assertTrue("The picture is there for the undo", fileSystem.readBytes(locator).isSuccess)

        now = batch.expiresAtEpochMillis
        withTimeout(30_000) { checkNotNull(store.closedBatchExpiryJobForTest) { "nothing waits for the record to end" }.join() }
        assertTrue("The expired record took its picture", fileSystem.readBytes(locator).isFailure)
    }

    @Test fun failedModeTabDeletionKeepsReplyAttachmentAndTab() = runBlocking {
        val url = "${boardUrl}res/123.htm"
        val tabKey = com.valoser.futacha.shared.site.compatTabKey(url)
        store.upsertBoard(board)
        store.openTab(com.valoser.futacha.shared.classic.ClassicTab(tabKey, url, url, boardKey, "may", "123", "題", insertedAtEpochMillis=1, contentUpdatedAtEpochMillis=1))
        val locator = persistCompatPostAttachment(fileSystem, tabKey, ImageData(byteArrayOf(1,2,3), "reply.png")).getOrThrow()
        store.saveDraft(com.valoser.futacha.shared.classic.ClassicReplyDraft(tabKey, attachmentUri=locator, updatedAtEpochMillis=1))
        store.beforeCommitForTest = { throw SQLiteException("audit rollback") }
        val failure = runCatching { store.closeTabs(setOf(tabKey), 100, closedBy = "futaber") }.exceptionOrNull()
        store.beforeCommitForTest = null
        assertTrue(failure is SQLiteException)
        assertTrue(store.tabs.first().any { it.key == tabKey })
        assertTrue(fileSystem.readBytes(locator).isSuccess)
        store.closeTabs(setOf(tabKey), 100)
        Unit
    }

    /** Plan B8b: ふたばー風's old strip row is not reconciled any more; writing it closes nothing. */
    @Test fun writingTheOldFutaberRowClosesNoSharedTab() = runBlocking {
        val url = "${boardUrl}res/123.htm"
        val tabKey = com.valoser.futacha.shared.site.compatTabKey(url)
        store.importModernBoards(listOf(com.valoser.futacha.shared.model.BoardSummary("may-b", "may", "", boardUrl, "")))
        store.openTab(com.valoser.futacha.shared.classic.ClassicTab(tabKey, url, url, boardKey, "may", "123", "題", insertedAtEpochMillis=1, contentUpdatedAtEpochMillis=1))
        store.savePreference("compat.futaber.tabs", com.valoser.futacha.shared.ui.futaber.encodeFutaberTabs(listOf(com.valoser.futacha.shared.classic.futaber.FutaberTabKey("may-b", "123"))))
        store.savePreference("compat.futaber.tabs", com.valoser.futacha.shared.ui.futaber.encodeFutaberTabs(emptyList()))
        assertTrue(store.tabs.first().any { it.key == tabKey })
        store.closeTabs(setOf(tabKey), 100)
        Unit
    }

}
