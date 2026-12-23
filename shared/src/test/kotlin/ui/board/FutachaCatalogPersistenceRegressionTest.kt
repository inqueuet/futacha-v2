package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogCreateThreadBindings
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogPastThreadSearchFailureMessage
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogPersistenceBindings
import com.valoser.futacha.shared.ui.board.catalog.addCatalogNgWord
import com.valoser.futacha.shared.ui.board.catalog.addWatchWord
import com.valoser.futacha.shared.ui.board.catalog.emptyCreateThreadDraft
import com.valoser.futacha.shared.ui.board.thread.buildThreadNgPersistenceBindings
import com.valoser.futacha.shared.ui.board.thread.buildThreadNgMutationCallbacks

class FutachaCatalogPersistenceRegressionTest {

    @Test
    fun createThread_clearsDraftAndRefreshesWithoutWaitingForSnackbar() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val board = BoardSummary(
            id = "b",
            name = "Board",
            category = "cat",
            url = "https://may.2chan.net/b/futaba.php",
            description = ""
        )
        var draft = CreateThreadDraft(name = "name", title = "title", comment = "comment", password = "key")
        var image: com.valoser.futacha.shared.util.SanitizedAttachment? = com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "a.jpg"))
        var isSubmitting = false
        var refreshCount = 0
        var snackbarShown = false
        val bindings = buildCatalogCreateThreadBindings(
            sendRecord = com.valoser.futacha.shared.ui.board.FutachaSendRecord(),
            coroutineScope = scope,
            lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(scope),
            activeRepository = FakeBoardRepository(),
            stateStore = null,
            currentBoard = { board },
            currentDraft = { draft },
            currentImage = { image },
            currentIsSubmitting = { isSubmitting },
            setIsSubmitting = { isSubmitting = it },
            setSendAttempt = {},
            setCreateThreadDraft = { draft = it },
            setCreateThreadImage = { image = it },
            setShowCreateThreadDialog = {},
            updateLastUsedDeleteKey = {},
            // A real snackbar suspends until it is dismissed.
            showSnackbar = { snackbarShown = true; awaitCancellation() },
            performRefresh = { refreshCount += 1 }
        )

        bindings.submitCreateThread()
        repeat(5) { yield() }

        assertTrue(snackbarShown)
        assertEquals(emptyCreateThreadDraft(), draft)
        assertEquals(null, image)
        assertEquals(1, refreshCount)
        assertFalse(isSubmitting)
        scope.cancel()
    }

    /** A send that failed has ended: the screen is free while its notice is still up, and a new send is not cleared by it. */
    @Test
    fun aFailedCreateThreadIsOverBeforeItsNoticeGoes() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val board = BoardSummary("b", "Board", "cat", "https://may.2chan.net/b/futaba.php", "")
        var submitting = false
        var noticeShown = 0
        var attempt: com.valoser.futacha.shared.ui.board.FutachaSendAttempt? = null
        val bindings = buildCatalogCreateThreadBindings(
            sendRecord = com.valoser.futacha.shared.ui.board.FutachaSendRecord(),
            coroutineScope = scope,
            lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(scope),
            activeRepository = object : com.valoser.futacha.shared.repo.BoardRepository by FakeBoardRepository() {
                override suspend fun createThread(
                    board: String, name: String, email: String, subject: String, comment: String, password: String,
                    attachment: com.valoser.futacha.shared.util.SanitizedAttachment?, textOnly: Boolean,
                ): String? = throw java.io.IOException("connection lost")
            },
            stateStore = null,
            currentBoard = { board },
            currentDraft = { CreateThreadDraft(name = "", title = "", comment = "comment", password = "key") },
            currentImage = { null },
            currentIsSubmitting = { submitting },
            setIsSubmitting = { submitting = it },
            setSendAttempt = { attempt = it },
            setCreateThreadDraft = {},
            setCreateThreadImage = {},
            setShowCreateThreadDialog = {},
            updateLastUsedDeleteKey = {},
            showSnackbar = { noticeShown++; awaitCancellation() },
            performRefresh = {}
        )
        bindings.submitCreateThread()
        repeat(8) { yield() }
        assertEquals(1, noticeShown)
        assertFalse(submitting)
        assertEquals(null, attempt)
        scope.cancel()
    }

    @Test
    fun ngWordEdits_fromTheSameStaleSnapshotAreBothKept() = runBlocking {
        val store = AppStateStore(FakePlatformStateStorage())
        val scope = CoroutineScope(coroutineContext + Job())
        val persistence = buildThreadNgPersistenceBindings(
            coroutineScope = scope,
            stateStore = store,
            onFallbackHeadersChanged = {},
            onFallbackWordsChanged = {}
        )
        val callbacks = buildThreadNgMutationCallbacks(
            // The UI has not observed either write yet.
            currentHeaders = { emptyList() },
            currentWords = { emptyList() },
            isFilteringEnabled = { true },
            setFilteringEnabled = {},
            persistHeaders = persistence.persistHeaders,
            persistWords = persistence.persistWords,
            showMessage = {}
        )

        callbacks.onAddWord("first")
        callbacks.onAddWord("second")
        callbacks.onAddHeader("ID:abc")
        scope.coroutineContext[Job]!!.children.toList().joinAll()

        assertEquals(listOf("first", "second"), store.ngWords.first())
        assertEquals(listOf("ID:abc"), store.ngHeaders.first())

        callbacks.onRemoveWord("first")
        callbacks.onRemoveWord("second")
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        assertEquals(emptyList(), store.ngWords.first())
        scope.cancel()
    }

    @Test
    fun catalogWatchWordEdits_areAppliedToTheLatestStoredList() = runBlocking {
        val store = AppStateStore(FakePlatformStateStorage())
        val scope = CoroutineScope(coroutineContext + Job())
        val told = mutableListOf<com.valoser.futacha.shared.state.WordListEdit>()
        val bindings = buildCatalogPersistenceBindings(
            coroutineScope = scope,
            stateStore = store,
            currentBoardSettingKeys = { com.valoser.futacha.shared.state.BoardSettingKeys("img") },
            onFallbackCatalogNgWordsChanged = {},
            onFallbackWatchWordsChanged = {}
        )

        bindings.persistCatalogNgWords.persistListEdit(listOf("a"), edit = { addCatalogNgWord(it, "a").updatedWords }) { told += it }
        bindings.persistCatalogNgWords.persistListEdit(listOf("b"), edit = { addCatalogNgWord(it, "b").updatedWords }) { told += it }
        bindings.persistGlobalWatchWords.persistListEdit(listOf("w1"), edit = { addWatchWord(it, "w1").updatedWords }) { told += it }
        bindings.persistGlobalWatchWords.persistListEdit(listOf("w2"), edit = { addWatchWord(it, "w2").updatedWords }) { told += it }
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        bindings.persistBoardWatchWords.persistListEdit(listOf("w1", "w2", "x"), edit = { addWatchWord(it, "x").updatedWords }) { told += it }
        scope.coroutineContext[Job]!!.children.toList().joinAll()

        assertEquals(listOf("a", "b"), store.catalogNgWords.first())
        assertEquals(listOf("w1", "w2"), store.watchWords.first())
        assertEquals(listOf("w1", "w2", "x"), store.boardWatchWords.first()["img"])
        assertEquals(List(5) { com.valoser.futacha.shared.state.WordListEdit.SAVED }, told, "each edit is told after its write")
        scope.cancel()
    }

    /** A refused edit (the stored list unreadable) is told as refused, never as 追加しました. */
    @Test
    fun aRefusedListEditIsToldAsRefused() = runBlocking {
        val storage = FakePlatformStateStorage()
        storage.updateCatalogNgWordsJson("[\"壊れ")
        val store = AppStateStore(storage)
        val scope = CoroutineScope(coroutineContext + Job())
        val shown = mutableListOf<String>()
        val bindings = buildCatalogPersistenceBindings(
            coroutineScope = scope, stateStore = store,
            onFallbackCatalogNgWordsChanged = {}, onFallbackWatchWordsChanged = {}
        )
        val mutation = addCatalogNgWord(emptyList(), "a")
        bindings.persistCatalogNgWords.persistListEdit(mutation.updatedWords, edit = { addCatalogNgWord(it, "a").updatedWords }) { outcome ->
            shown += outcome.message(mutation.message)
        }
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        assertEquals(listOf(com.valoser.futacha.shared.state.WordListEdit.UNREADABLE.message(mutation.message)), shown)
        assertEquals("[\"壊れ", storage.catalogNgWordsJson.first())
        scope.cancel()
    }

    /** 「共通設定に戻す」 is told after the write, as it went: it said the words were put back before anything was written. */
    @Test
    fun puttingTheBoardWatchWordsBackIsToldAsItWent() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        val keys = com.valoser.futacha.shared.state.BoardSettingKeys("img")
        val told = mutableListOf<com.valoser.futacha.shared.state.WordListEdit>()
        val bindings = buildCatalogPersistenceBindings(
            coroutineScope = scope, stateStore = store, currentBoardSettingKeys = { keys },
            onFallbackCatalogNgWordsChanged = {}, onFallbackWatchWordsChanged = {}
        )
        val damaged = """{"img":["""
        storage.updateBoardWatchWordsJson(damaged)
        bindings.clearBoardWatchWordsOverride { told += it }
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        assertEquals(listOf(com.valoser.futacha.shared.state.WordListEdit.UNREADABLE), told)
        assertEquals(damaged, storage.boardWatchWordsJson.first())

        storage.updateBoardWatchWordsJson("{}")
        assertEquals(com.valoser.futacha.shared.state.WordListEdit.SAVED, store.setBoardWatchWords(keys, listOf("a")))
        bindings.clearBoardWatchWordsOverride { told += it }
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        assertEquals(com.valoser.futacha.shared.state.WordListEdit.SAVED, told.last())
        assertEquals(emptyMap(), store.boardWatchWords.first())
        scope.cancel()
    }

    @Test
    fun pastThreadSearchFailureMessage_reportsTimeouts() {
        val timeout = runCatching {
            runBlocking { withTimeout(1) { awaitCancellation() } }
        }.exceptionOrNull()
        assertTrue(timeout is TimeoutCancellationException)
        assertEquals("検索がタイムアウトしました", buildCatalogPastThreadSearchFailureMessage(timeout!!))
        assertEquals("boom", buildCatalogPastThreadSearchFailureMessage(IllegalStateException("boom")))
    }

    @Test
    fun cookieMutationFailureMessage_includesDetail() {
        assertEquals("Cookieを削除できませんでした: disk full", buildCookieMutationFailureMessage(IllegalStateException("disk full")))
        assertEquals("Cookieを削除できませんでした", buildCookieMutationFailureMessage(null))
    }
}
