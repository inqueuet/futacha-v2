package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.BoardApi
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.parser.HtmlParser
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.ConditionalThreadFetchResult
import com.valoser.futacha.shared.network.HttpConditionalValidators
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY

class HistoryRefresherTest {
    /** L29: a row an older version made for a saved thread whose board is gone (saved.invalid) is kept, not fetched. */
    @Test
    fun refresh_keepsButNeverFetchesTheSavedThreadPlaceholderRows() = runBlocking {
        val board = boardSummary()
        val placeholder = historyEntry(threadId = "123", title = "saved")
            .copy(boardId = "gone", boardUrl = "https://saved.invalid/gone")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(placeholder))
        val repository = FakeHistoryBoardRepository()
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(placeholder))

        assertEquals(0, repository.getThreadCalls)
        assertEquals(listOf(placeholder), store.history.first())
    }

    @Test
    fun refresh_updatesHistoryEntryFromFetchedThread() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123", title = "old")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board-new",
                titleLine = "new title",
                thumbnailUrl = "thumb-new",
                replyCount = 2
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(
            boardsSnapshot = listOf(board),
            historySnapshot = listOf(entry)
        )

        val updated = store.history.first().single()
        assertEquals("new title", updated.title)
        assertEquals("thumb-new", updated.titleImageUrl)
        assertEquals("board-new", updated.boardName)
        assertEquals(2, updated.replyCount)
        assertEquals(1, repository.getThreadCalls)
    }

    /** L88: the refresh writes from the row it read at the start; a post made meanwhile keeps its mark and time. */
    @Test
    fun refresh_keepsASelfPostMadeWhileTheThreadWasBeingFetched() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123", title = "old")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        var postedAt: Long? = null
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board-new",
                titleLine = "new title",
                thumbnailUrl = "thumb-new",
                replyCount = 3
            )
            onGetThread = {
                store.addSelfPostIdentifier(threadId = "123", identifier = "3", boardId = board.id)
                postedAt = store.history.first().single().lastSelfPostEpochMillis
            }
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        val updated = store.history.first().single()
        assertEquals(3, updated.replyCount)
        assertTrue(postedAt != null)
        assertTrue(updated.hasSelfPost)
        assertEquals(postedAt, updated.lastSelfPostEpochMillis)
    }

    @Test
    fun refresh_reusesUnchangedThreadAfterNotModified() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123", title = "old").copy(hasAutoSave = true)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val etag = HttpConditionalValidators(etag = "\"abc\"", lastModified = null)
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board-new",
                titleLine = "new title",
                thumbnailUrl = "thumb-new",
                replyCount = 1
            )
            responseValidators = etag
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        val afterFull = store.history.first().single()

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(afterFull))

        assertEquals(listOf<HttpConditionalValidators?>(null, etag), repository.receivedValidators)
        assertEquals(1, repository.getThreadCalls)
        val afterNotModified = store.history.first().single()
        assertEquals("new title", afterNotModified.title)
        assertEquals(afterFull.replyCount, afterNotModified.replyCount)
        assertFalse(afterNotModified.isAutoRefreshDisabled)
        assertEquals(afterFull.lastVisitedEpochMillis, afterNotModified.lastVisitedEpochMillis)
        assertTrue(
            requireNotNull(afterNotModified.lastConfirmedAliveEpochMillis) >=
                requireNotNull(afterFull.lastConfirmedAliveEpochMillis)
        )
    }

    @Test
    fun refresh_abortsEarlyWhenAWholeBackgroundWindowFails() = runBlocking {
        val board = boardSummary()
        val entries = (1..20).map { historyEntry(threadId = "$it") }
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(entries)
        val repository = FakeHistoryBoardRepository().apply {
            entries.forEach { threadErrors[board.url to it.threadId] = NetworkException("connection refused") }
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        val failure = assertFailsWith<NetworkException> {
            refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 20)
        }

        assertTrue(failure.message.orEmpty().startsWith("Aborting history refresh"), failure.message)
        assertEquals(10, repository.getThreadCalls)
    }

    @Test
    fun refresh_leavesThreadsForTheNextRunWhenTheBudgetIsSpent() = runBlocking {
        val board = boardSummary()
        val entries = (1..4).map { historyEntry(threadId = "$it") }
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(entries)
        val repository = FakeHistoryBoardRepository().apply {
            entries.forEach {
                threadPages[board.url to it.threadId] = threadPage(
                    threadId = it.threadId,
                    boardTitle = "board",
                    titleLine = "title",
                    thumbnailUrl = "thumb",
                    replyCount = 1
                )
            }
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        // No time left for even one fetch: nothing starts, and the answer says so (two were told as refreshed).
        val nothing = refresher.refresh(
            boardsSnapshot = listOf(board),
            historySnapshot = entries,
            maxThreadsPerRun = 2,
            threadFetchTimeoutMillisOverride = 1_000L,
            runBudgetMillis = 0L
        )
        assertEquals(emptyList(), repository.fetchedThreadIds)
        assertEquals(HistoryRefresher.RefreshResult(totalThreads = 2, failedThreads = 0, notReached = 2), nothing)

        // The next run starts with the threads the first one could not reach.
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 2)
        assertEquals(setOf("1", "2"), repository.fetchedThreadIds.toSet())
        assertEquals(2, repository.fetchedThreadIds.size)
    }

    @Test
    fun refresh_windowCursorSurvivesANewRefresherInstance() = runBlocking {
        val board = boardSummary()
        val entries = (1..3).map { historyEntry(threadId = "$it") }
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(entries)
        val repository = FakeHistoryBoardRepository().apply {
            entries.forEach {
                threadPages[board.url to it.threadId] = threadPage(
                    threadId = it.threadId,
                    boardTitle = "board",
                    titleLine = "title",
                    thumbnailUrl = "thumb",
                    replyCount = 1
                )
            }
        }
        val fileSystem = InMemoryFileSystem()
        fun newRefresher() = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            fileSystem = fileSystem,
            maxConcurrency = 1
        )

        newRefresher().refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 1)
        // A worker cold start: a new process has a new refresher.
        newRefresher().refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 1)

        assertEquals(listOf("1", "2"), repository.fetchedThreadIds)
    }

    /** A run stopped before or as it reads where the last one ended leaves that place as it is, at every call it stops at. */
    @Test
    fun aRunStoppedBeforeItReadItsPlaceKeepsTheStoredPlace() = runBlocking {
        val board = boardSummary()
        val entries = (1..3).map { historyEntry(threadId = "$it") }
        var tried = 0
        for (stopAt in 0..12) {
            val store = AppStateStore(FakePlatformStateStorage())
            store.setHistory(entries)
            val repository = FakeHistoryBoardRepository().apply {
                entries.forEach { threadPages[board.url to it.threadId] = threadPage(threadId = it.threadId, boardTitle = "board", titleLine = "title", thumbnailUrl = "thumb", replyCount = 1) }
            }
            val disk = InMemoryFileSystem()
            fun refresher(files: com.valoser.futacha.shared.util.FileSystem) = HistoryRefresher(stateStore = store, repository = repository, dispatcher = Dispatchers.Default, fileSystem = files, maxConcurrency = 1)
            refresher(disk).refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 1)
            var calls = 0
            val stopping = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(com.valoser.futacha.shared.util.FileSystem::class.java)) { _, method, args ->
                if (calls++ == stopAt && repository.fetchedThreadIds.size == 1) { tried++; throw kotlinx.coroutines.CancellationException("test: the worker is stopped") }
                try { method.invoke(disk, *args.orEmpty()) } catch (thrown: java.lang.reflect.InvocationTargetException) { throw thrown.targetException }
            } as com.valoser.futacha.shared.util.FileSystem
            try {
                refresher(stopping).refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 1)
            } catch (_: kotlinx.coroutines.CancellationException) { /* Stopped. */ }
            if (repository.fetchedThreadIds.size == 1) refresher(disk).refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 1)
            assertEquals(listOf("1", "2"), repository.fetchedThreadIds.take(2), "stopped at the file system's call $stopAt")
        }
        assertTrue(tried > 0, "no run was stopped")
    }

    @Test
    fun refresh_cancelledRunStartsTheNextRunAtTheFirstUnfinishedThread() = runBlocking {
        val board = boardSummary()
        val entries = (1..5).map { historyEntry(threadId = "$it") }
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(entries)
        val secondFetchStarted = CompletableDeferred<Unit>()
        val repository = FakeHistoryBoardRepository().apply {
            entries.forEach {
                threadPages[board.url to it.threadId] = threadPage(
                    threadId = it.threadId,
                    boardTitle = "board",
                    titleLine = "title",
                    thumbnailUrl = "thumb",
                    replyCount = 1
                )
            }
        }
        // The second fetch hangs until the run is cancelled, like an iOS BGTask expiry.
        repository.onGetThread = {
            if (repository.fetchedThreadIds.size == 2 && !secondFetchStarted.isCompleted) {
                secondFetchStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val fileSystem = InMemoryFileSystem()
        fun newRefresher() = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            fileSystem = fileSystem,
            maxConcurrency = 1
        )

        val run = launch {
            newRefresher().refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 3)
        }
        secondFetchStarted.await()
        run.cancelAndJoin()
        // The window was 1..3: one finished, one was cut off, one never started.
        val (finished, cutOff) = repository.fetchedThreadIds.toList()
        assertEquals(setOf("1", "2"), setOf(finished, cutOff))

        // A new process starts at the first unfinished thread of that window
        // instead of after it (4, 5, 1), so 3 and the cut-off one are not skipped.
        newRefresher().refresh(boardsSnapshot = listOf(board), historySnapshot = entries, maxThreadsPerRun = 3)
        val next = repository.fetchedThreadIds.drop(2)
        val expectedStart = if (finished == "1") 1 else 0
        // Fetches start concurrently, so only the window's members are fixed, not their order.
        assertEquals(3, next.size)
        assertEquals(entries.drop(expectedStart).take(3).map { it.threadId }.toSet(), next.toSet())
    }

    @Test
    fun refresh_treatsAnEvictedAutoSaveAsMissing() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123").copy(hasAutoSave = true)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board",
                titleLine = "title",
                thumbnailUrl = "thumb",
                replyCount = 1
            )
            responseValidators = HttpConditionalValidators(etag = "\"abc\"", lastModified = null)
        }
        // Nothing is indexed: the size cap evicted the save after the flag was set.
        val autoSaves = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = AUTO_SAVE_DIRECTORY)
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSaves,
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())

        // Never answered from the conditional path while no save exists, so the
        // whole page is fetched and can be saved again.
        assertEquals(listOf<HttpConditionalValidators?>(null, null), repository.receivedValidators)
        assertEquals(2, repository.getThreadCalls)
    }

    @Test
    fun refresh_fetchesWholePageWhileTheThreadHasNoAutoSave() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board-new",
                titleLine = "new title",
                thumbnailUrl = "thumb-new",
                replyCount = 1
            )
            responseValidators = HttpConditionalValidators(etag = "\"abc\"", lastModified = null)
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        // The page is needed to create the missing auto-save.
        assertEquals(listOf<HttpConditionalValidators?>(null, null), repository.receivedValidators)
        assertEquals(2, repository.getThreadCalls)
    }

    @Test
    fun refresh_dropsBufferedUpdatesWhenGenerationCommitGateRejects() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123", title = "old")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "new-board",
                titleLine = "must not commit",
                thumbnailUrl = "new-thumb",
                replyCount = 2
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        assertFailsWith<HistoryRefreshCommitRejectedException> {
            refresher.refresh(
                boardsSnapshot = listOf(board),
                historySnapshot = listOf(entry),
                historyCommitGate = { false }
            )
        }

        assertEquals("old", store.history.first().single().title)
        assertEquals("thumb-old", store.history.first().single().titleImageUrl)
        assertEquals(1, repository.getThreadCalls)
    }

    @Test
    fun refresh_rejectsConcurrentRunsAcrossInstances() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123", title = "old")
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val firstRepository = FakeHistoryBoardRepository().apply {
            onGetThread = {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board",
                titleLine = "first",
                thumbnailUrl = "thumb-first",
                replyCount = 1
            )
        }
        val secondRepository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board",
                titleLine = "second",
                thumbnailUrl = "thumb-second",
                replyCount = 2
            )
        }
        val firstRefresher = HistoryRefresher(
            stateStore = store,
            repository = firstRepository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )
        val secondRefresher = HistoryRefresher(
            stateStore = store,
            repository = secondRepository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        val firstRefresh = async {
            firstRefresher.refresh(
                boardsSnapshot = listOf(board),
                historySnapshot = listOf(entry)
            )
        }
        firstStarted.await()

        assertFailsWith<HistoryRefresher.RefreshAlreadyRunningException> {
            secondRefresher.refresh(
                boardsSnapshot = listOf(board),
                historySnapshot = listOf(entry)
            )
        }

        releaseFirst.complete(Unit)
        firstRefresh.await()
        assertEquals(0, secondRepository.getThreadCalls)
    }

    @Test
    fun refresh_keepsExistingReplyCountWhenFetchedThreadIsTruncated() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "123", title = "old").copy(replyCount = 120)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "123"] = threadPage(
                threadId = "123",
                boardTitle = "board-new",
                titleLine = "new title",
                thumbnailUrl = "thumb-new",
                replyCount = 1,
                isTruncated = true,
                truncationReason = "Parse timeout exceeded (5001ms > 5000ms)"
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(
            boardsSnapshot = listOf(board),
            historySnapshot = listOf(entry)
        )

        val updated = store.history.first().single()
        assertEquals("new title", updated.title)
        assertEquals(120, updated.replyCount)
    }

    @Test
    fun refresh_skips404ThreadOnSubsequentRuns() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "404")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadErrors[board.url to "404"] = NetworkException("gone", statusCode = 404)
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        assertEquals(1, repository.getThreadCalls)
        val updated = store.history.first().single()
        assertEquals(entry.threadId, updated.threadId)
        assertTrue(updated.isAutoRefreshDisabled)
    }

    @Test
    fun refresh_usesArchiveFallbackWhenThreadIsMissing() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "555", title = "old archive title")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadErrors[board.url to "555"] = NetworkException("gone", statusCode = 404)
            threadPagesByUrl["https://may.inqueuet.com/b/res/555.htm"] = threadPage(
                threadId = "555",
                boardTitle = "archive-board",
                titleLine = "archive title",
                thumbnailUrl = "archive-thumb",
                replyCount = 1
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            httpClient = (createArchiveClient(
                """
                    {"results":[
                      {"threadId":"555","server":"may","board":"b","title":"archive candidate","htmlUrl":"https://may.inqueuet.com/b/res/555.htm","thumbUrl":"https://may.inqueuet.com/b/thumb/555s.jpg"}
                    ]}
                """.trimIndent()
            )),
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        val updated = store.history.first().single()
        assertEquals("archive title", updated.title)
        assertEquals("archive-thumb", updated.titleImageUrl)
        // L90: the row stays on its own board, not the archive's address and page title.
        assertEquals("board-old", updated.boardName)
        assertEquals(entry.boardUrl, updated.boardUrl)
        assertTrue(updated.isAutoRefreshDisabled)
        assertEquals(true, updated.threadStatus?.isDead)
        assertEquals(1, repository.getThreadCalls)
        assertEquals(1, repository.getThreadByUrlCalls)
    }

    @Test
    fun refresh_archiveFallbackBuildsThreadUrlWhenHistoryHasBoardUrl() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(
            threadId = "556",
            title = "old archive title",
            boardUrl = "https://may.2chan.net/b/futaba.php"
        )
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadErrors[board.url to "556"] = NetworkException("gone", statusCode = 404)
            threadPagesByUrl["https://may.inqueuet.com/b/res/556.htm"] = threadPage(
                threadId = "556",
                boardTitle = "archive-board",
                titleLine = "archive title",
                thumbnailUrl = "archive-thumb",
                replyCount = 1
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            httpClient = createThreadHtmlClient("<html></html>"),
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        val updated = store.history.first().single()
        assertEquals("archive title", updated.title)
        assertEquals("https://may.2chan.net/b/futaba.php", updated.boardUrl)
        assertEquals(1, repository.getThreadByUrlCalls)
    }

    /**
     * L90: a row without a board id is found by its board address; while the archive's address was written
     * over it the update could not find the row and was dropped, so the fall mark was never stored.
     */
    @Test
    fun refresh_archiveFallbackMarksARowWithoutBoardIdAsFallen() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "557", boardId = "")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadErrors[board.url to "557"] = NetworkException("gone", statusCode = 404)
            threadPagesByUrl["https://may.inqueuet.com/b/res/557.htm"] = threadPage(
                threadId = "557",
                boardTitle = "archive-board",
                titleLine = "archive title",
                thumbnailUrl = "archive-thumb",
                replyCount = 4
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            httpClient = createThreadHtmlClient("<html></html>"),
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        val updated = store.history.first().single()
        assertEquals(1, repository.getThreadByUrlCalls)
        assertEquals("archive title", updated.title)
        assertEquals(4, updated.replyCount)
        assertEquals(entry.boardUrl, updated.boardUrl)
        assertTrue(updated.isAutoRefreshDisabled)
        assertEquals(true, updated.threadStatus?.isDead)
    }

    /** L90 (decided): rows an earlier archive refresh pointed at the archive's board are put back on their own. */
    @Test
    fun refresh_repairsRowsAnArchiveRefreshPointedAtTheArchiveBoard() = runBlocking {
        val board = boardSummary()
        val fallen = com.valoser.futacha.shared.model.ThreadStatus(isDead = true)
        val registered = historyEntry(threadId = "558", boardName = "archive-board", boardUrl = "https://may.inqueuet.com/b")
            .copy(isAutoRefreshDisabled = true, threadStatus = fallen)
        val unregistered = historyEntry(
            threadId = "559",
            boardId = "gone",
            boardName = "archive-gone",
            boardUrl = "https://img.inqueuet.com/b"
        ).copy(isAutoRefreshDisabled = true, threadStatus = fallen)
        val untouched = historyEntry(threadId = "560")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(registered, unregistered, untouched))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "560"] = threadPage(
                threadId = "560",
                boardTitle = "board-new",
                titleLine = "title-560",
                thumbnailUrl = "thumb-old",
                replyCount = 1
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(
            boardsSnapshot = listOf(board),
            historySnapshot = listOf(registered, unregistered, untouched)
        )

        val byThread = store.history.first().associateBy { it.threadId }
        assertEquals(registered.copy(boardUrl = board.url, boardName = board.name), byThread.getValue("558"))
        assertEquals(unregistered.copy(boardUrl = "https://img.2chan.net/b"), byThread.getValue("559"))
        assertEquals(untouched.boardUrl, byThread.getValue("560").boardUrl)
        assertEquals(listOf("560"), repository.fetchedThreadIds)
    }

    @Test
    fun refresh_skipsOnlyAutoSavesWhenStorageIsLow() = runBlocking {
        suspend fun run(low: Boolean): Pair<Int, Boolean> {
            val board = boardSummary()
            val entry = historyEntry(threadId = "j-storage")
            val fileSystem = InMemoryFileSystem()
            val autoSaves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
            val store = AppStateStore(FakePlatformStateStorage())
            store.setHistory(listOf(entry))
            val repository = FakeHistoryBoardRepository().apply {
                threadPages[board.url to "j-storage"] = textOnlyThreadPage("j-storage")
            }
            HistoryRefresher(
                stateStore = store,
                repository = repository,
                dispatcher = Dispatchers.Default,
                autoSavedThreadRepository = autoSaves,
                httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
                fileSystem = fileSystem,
                maxConcurrency = 1,
                autoSaveMaxConcurrency = 1,
                maxAutoSavesPerRefresh = 1,
                isStorageLowForAutoSave = { low }
            ).refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
            return autoSaves.getAllThreads().size to repository.fetchedThreadIds.contains("j-storage")
        }
        // Enough space: today's behaviour, the thread is fetched and auto-saved.
        assertEquals(1 to true, run(low = false))
        // Low space: the thread is still fetched (history update), but nothing is saved.
        assertEquals(0 to true, run(low = true))
    }

    @Test
    fun refresh_continuesAPartialAutoSaveWithoutNewReplies() = runBlocking {
        val board = boardSummary()
        val threadId = "g5-continue"
        val entry = historyEntry(threadId = threadId)
        val fileSystem = InMemoryFileSystem()
        val autoSaves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val etag = HttpConditionalValidators(etag = "\"g5\"", lastModified = null)
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to threadId] = textOnlyThreadPage(threadId)
            responseValidators = etag
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSaves,
            httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        val first = autoSaves.getAllThreads().single()
        // The media budget ran out: the generation was published with media missing.
        autoSaves.updateThread(first.copy(incompleteMediaCount = 3, status = SaveStatus.PARTIAL)).getOrThrow()

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())
        val continued = autoSaves.getAllThreads().single()
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())

        // Same reply count, yet the second refresh fetched the whole page and saved again;
        // the completed generation then lets the third answer from the conditional path.
        assertEquals(listOf(null, null, etag), repository.receivedValidators)
        assertTrue(continued.storageId != first.storageId)
        assertEquals(0, continued.incompleteMediaCount)
        assertEquals(continued.storageId, autoSaves.getAllThreads().single().storageId)
        assertTrue(store.history.first().single().hasAutoSave)
    }

    @Test
    fun refresh_stopsContinuingWhenMissingMediaKeepsFailing() = runBlocking {
        val board = boardSummary()
        val threadId = "g5-stalled"
        val entry = historyEntry(threadId = threadId)
        val fileSystem = InMemoryFileSystem()
        val autoSaves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val etag = HttpConditionalValidators(etag = "\"g5s\"", lastModified = null)
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to threadId] = textOnlyThreadPage(threadId)
            responseValidators = etag
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSaves,
            httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        // A continuation that leaves as much missing as before made no progress: the index
        // marks the generation stalled, as a Worker/BGTask in another process left it.
        val first = autoSaves.getAllThreads().single()
        autoSaves.updateThread(
            first.copy(
                incompleteMediaCount = 2,
                status = SaveStatus.PARTIAL,
                autoSaveContinuationStalledAtMillis = kotlin.time.Clock.System.now().toEpochMilliseconds()
            )
        ).getOrThrow()

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())

        // Not re-saved on every refresh: the unchanged page is answered conditionally.
        assertEquals(listOf(null, etag), repository.receivedValidators)
        assertEquals(first.storageId, autoSaves.getAllThreads().single().storageId)
    }

    @Test
    fun refresh_newRepliesKeepAStalledContinuationFromSavingTwice() = runBlocking {
        val board = boardSummary()
        val threadId = "g44-stalled"
        val entry = historyEntry(threadId = threadId)
        val fileSystem = InMemoryFileSystem()
        val autoSaves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val etag1 = HttpConditionalValidators(etag = "\"g44-1\"", lastModified = null)
        val etag2 = HttpConditionalValidators(etag = "\"g44-2\"", lastModified = null)
        fun page(replyCount: Int) = threadPage(
            threadId = threadId,
            boardTitle = "board",
            titleLine = "title",
            thumbnailUrl = "https://may.2chan.net/b/thumb/${threadId}s.jpg",
            replyCount = replyCount
        )
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to threadId] = page(1)
            responseValidators = etag1
        }
        fun newRefresher() = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSaves,
            httpClient = createMissingMediaClient(),
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )
        val refresher = newRefresher()
        // The thread's media can never be fetched (404).
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        val first = autoSaves.getAllThreads().single()
        assertTrue(first.incompleteMediaCount > 0)
        assertEquals(0L, first.autoSaveContinuationStalledAtMillis)
        // One continuation without progress marks the indexed generation stalled.
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())
        val stalled = autoSaves.getAllThreads().single()
        assertTrue(stalled.storageId != first.storageId)
        assertTrue(stalled.autoSaveContinuationStalledAtMillis > 0L)

        // A new reply is saved once and keeps the stall: missing media did not decrease.
        repository.threadPages[board.url to threadId] = page(2)
        repository.responseValidators = etag2
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())
        val afterReply = autoSaves.getAllThreads().single()
        assertTrue(afterReply.storageId != stalled.storageId)
        assertEquals(stalled.autoSaveContinuationStalledAtMillis, afterReply.autoSaveContinuationStalledAtMillis)
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())
        // G4-4: no second save for the same reply, also in a new process (a new refresher).
        newRefresher().refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())
        assertEquals(listOf(null, null, etag1, etag2, null), repository.receivedValidators)
        assertEquals(afterReply.storageId, autoSaves.getAllThreads().single().storageId)
    }

    @Test
    fun refresh_newReplySaveTakesTheSlotOfAContinuation() = runBlocking {
        val board = boardSummary()
        val continuedId = "h43-cont"
        val repliedId = "h43-new"
        val fileSystem = InMemoryFileSystem()
        val autoSaves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val partial = SavedThread(
            threadId = continuedId,
            boardId = "b",
            boardName = "board",
            title = "title",
            storageId = "b__${continuedId}_gen0",
            thumbnailPath = null,
            savedAt = kotlin.time.Clock.System.now().toEpochMilliseconds(),
            postCount = 1,
            imageCount = 1,
            videoCount = 0,
            totalSize = 1L,
            status = SaveStatus.PARTIAL,
            incompleteMediaCount = 1
        )
        autoSaves.addThreadToIndex(partial, startedAtMillis = Long.MAX_VALUE).getOrThrow()
        val continuedEntry = historyEntry(threadId = continuedId).copy(hasAutoSave = true)
        val repliedEntry = historyEntry(threadId = repliedId)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(continuedEntry, repliedEntry))
        val continuationStarted = CompletableDeferred<Unit>()
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to continuedId] = threadPage(
                threadId = continuedId,
                boardTitle = "board",
                titleLine = "title",
                thumbnailUrl = "https://may.2chan.net/b/thumb/${continuedId}s.jpg",
                replyCount = 1
            )
            threadPages[board.url to repliedId] = textOnlyThreadPage(repliedId)
            // The thread with new replies is fetched only once the continuation holds the only slot.
            onGetThreadFor = { threadId -> if (threadId == repliedId) continuationStarted.await() }
        }
        val fake = FakeHttp(HttpStack.OkHttp) { request ->
            when {
                continuedId in request.url -> {
                    continuationStarted.complete(Unit)
                    awaitCancellation()
                }
                "/src/" in request.encodedPath || "/thumb/" in request.encodedPath ->
                    respond("", status = 404)
                else -> threadHtmlResponse("<html><body>thread html</body></html>")
            }
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSaves,
            httpClient = fake.http,
            fileSystem = fileSystem,
            maxConcurrency = 2,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )

        withTimeout(30_000L) {
            refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(continuedEntry, repliedEntry))
        }

        // H4-3: the thread with new replies got the slot; the continuation is left for later.
        val indexed = autoSaves.getAllThreads().associateBy { it.threadId }
        assertTrue(repliedId in indexed)
        assertEquals(partial.storageId, indexed.getValue(continuedId).storageId)
        assertTrue(store.history.first().single { it.threadId == repliedId }.hasAutoSave)
        // The cancelled continuation left no generation folder behind.
        assertTrue(fileSystem.listFiles(AUTO_SAVE_DIRECTORY).none { continuedId in it })
    }

    @Test
    fun refresh_aSaveCancelledBeforeItsIndexWriteLeavesNoGenerationFolder() = runBlocking {
        // Gemini 12-07 whole-code audit claimed a stopped worker left the staging folder of a save it cut off; the save
        // service drops its own output when cancelled before its metadata, and this keeps it so.
        val board = boardSummary()
        val threadId = "cut-off"
        val fileSystem = InMemoryFileSystem()
        val autoSaves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val entry = historyEntry(threadId = threadId)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val mediaStarted = CompletableDeferred<Unit>()
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to threadId] = threadPage(
                threadId = threadId,
                boardTitle = "board",
                titleLine = "title",
                thumbnailUrl = "https://may.2chan.net/b/thumb/${threadId}s.jpg",
                replyCount = 1
            )
        }
        val fake = FakeHttp(HttpStack.OkHttp) { request ->
            when {
                "/src/" in request.encodedPath || "/thumb/" in request.encodedPath -> {
                    mediaStarted.complete(Unit)
                    awaitCancellation()
                }
                else -> threadHtmlResponse("<html><body>thread html</body></html>")
            }
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSaves,
            httpClient = fake.http,
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )

        val run = launch { refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry)) }
        withTimeout(30_000L) { mediaStarted.await() }
        assertTrue(fileSystem.listFiles(AUTO_SAVE_DIRECTORY).any { threadId in it }, "the save had started writing")
        run.cancelAndJoin()

        assertTrue(autoSaves.getAllThreads().none { it.threadId == threadId })
        assertTrue(fileSystem.listFiles(AUTO_SAVE_DIRECTORY).none { threadId in it })
    }

    /** A disk that calls [onWrite] after each whole-file write, with the file's path. */
    private class WatchedDisk(val inner: InMemoryFileSystem) : com.valoser.futacha.shared.util.FileSystem by inner {
        var onWrite: (String) -> Unit = {}
        override suspend fun writeString(path: String, content: String): Result<Unit> =
            inner.writeString(path, content).also { onWrite(path) }
    }

    /**
     * Cancelled as the save's record is written, so the cancel comes as the save returns: the whole staging folder is
     * removed too (it was left, unindexed, with nothing to find it, as the run noted it only once the save returned).
     */
    @Test
    fun refresh_aSaveCancelledAsItsRecordIsWrittenLeavesNoGenerationFolder() = runBlocking {
        val board = boardSummary()
        val threadId = "cut-at-record"
        val fileSystem = WatchedDisk(InMemoryFileSystem())
        val autoSaves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val entry = historyEntry(threadId = threadId)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to threadId] = threadPage(
                threadId = threadId,
                boardTitle = "board",
                titleLine = "title",
                thumbnailUrl = "thumb",
                replyCount = 1
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSaves,
            httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )
        val recordWritten = CompletableDeferred<Unit>()
        lateinit var run: kotlinx.coroutines.Job
        fileSystem.onWrite = { path ->
            if (threadId in path && path.endsWith("/metadata.json")) {
                run.cancel()
                recordWritten.complete(Unit)
            }
        }
        run = launch { refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry)) }
        run.join()

        assertTrue(recordWritten.isCompleted, "the cancel came as the record was written")
        assertTrue(autoSaves.getAllThreads().none { it.threadId == threadId })
        assertTrue(fileSystem.inner.listFiles(AUTO_SAVE_DIRECTORY).none { threadId in it })
    }

    @Test
    fun refresh_autoSavesThreadAndMarksHistoryEntry() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "777")
        val fileSystem = InMemoryFileSystem()
        val autoSavedRepository = SavedThreadRepository(
            fileSystem = fileSystem,
            baseDirectory = AUTO_SAVE_DIRECTORY
        )
        val storage = CountingHistoryWriteStorage()
        val store = AppStateStore(storage)
        store.setHistory(listOf(entry))
        storage.historyWriteCount = 0
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "777"] = threadPage(
                threadId = "777",
                boardTitle = "board-auto",
                titleLine = "auto saved title",
                thumbnailUrl = "thumb-auto",
                replyCount = 1
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSavedRepository,
            httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        val saved = autoSavedRepository.getAllThreads().single()
        val updated = store.history.first().single()
        assertEquals("777", saved.threadId)
        assertTrue(updated.hasAutoSave)
        assertEquals("auto saved title", updated.title)
        assertEquals(1, storage.historyWriteCount)
    }

    private enum class Deletion { ROW, CLEAR }
    private enum class DeletedWhen { BEFORE_THE_RUN, DURING_THE_FETCH, AT_THE_INDEX_COMMIT }
    private enum class HistoryGiven { PASSED_IN, READ_BY_THE_RUN }

    /**
     * A row deleted (or the history cleared) before the run with a list read earlier, while its thread is fetched, or
     * just before its save is indexed, never comes back as an auto-save: no index entry, no folder, no history row.
     * Each delete is followed by a pause, so the save begins on a later millisecond than the deletion.
     */
    @Test
    fun refresh_neverIndexesAnAutoSaveOfARowDeletedAfterTheRunLearnedOfIt() = runBlocking {
        val problems = mutableListOf<String>()
        for (deletion in Deletion.entries) for (moment in DeletedWhen.entries) for (given in HistoryGiven.entries) {
            if (moment == DeletedWhen.BEFORE_THE_RUN && given == HistoryGiven.READ_BY_THE_RUN) continue // nothing to read
            val case = "$deletion $moment, history $given"
            val board = boardSummary()
            val entry = historyEntry(threadId = "779")
            val fileSystem = InMemoryFileSystem()
            val autoSavedRepository = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
            val store = AppStateStore(FakePlatformStateStorage())
            store.setHistory(listOf(entry))
            val delete: suspend () -> Unit = {
                when (deletion) {
                    Deletion.ROW -> com.valoser.futacha.shared.ui.dismissHistoryEntry(store, autoSavedRepository, entry = entry)
                    Deletion.CLEAR -> com.valoser.futacha.shared.ui.clearHistory(store, autoSavedRepository, onSkippedThreadsCleared = {})
                }
                delay(5)
            }
            val repository = FakeHistoryBoardRepository().apply {
                threadPages[board.url to "779"] = threadPage(
                    threadId = "779", boardTitle = "board-auto", titleLine = "deleted meanwhile", thumbnailUrl = "thumb-auto", replyCount = 1
                )
                if (moment == DeletedWhen.DURING_THE_FETCH) onGetThread = delete
            }
            val refresher = HistoryRefresher(
                stateStore = store, repository = repository, dispatcher = Dispatchers.Default,
                autoSavedThreadRepository = autoSavedRepository,
                httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
                fileSystem = fileSystem, maxConcurrency = 1, autoSaveMaxConcurrency = 1, maxAutoSavesPerRefresh = 1
            )
            if (moment == DeletedWhen.BEFORE_THE_RUN) delete()
            refresher.refresh(
                boardsSnapshot = listOf(board),
                historySnapshot = if (given == HistoryGiven.PASSED_IN) listOf(entry) else null,
                autoSaveCommitGate = { commit ->
                    if (moment == DeletedWhen.AT_THE_INDEX_COMMIT) delete()
                    commit()
                    true
                }
            )
            val indexed = autoSavedRepository.getAllThreads().map { it.threadId }
            if (indexed.isNotEmpty()) problems += "$case: indexed $indexed"
            val folders = fileSystem.listFiles(AUTO_SAVE_DIRECTORY).filter { "779" in it }
            if (folders.isNotEmpty()) problems += "$case: folders $folders"
            val rows = store.history.first().map { it.threadId }
            if (rows.isNotEmpty()) problems += "$case: history $rows"
        }
        assertEquals(emptyList<String>(), problems)
    }

    /** A row still there after the run is auto-saved as before, whether the history was passed in or read. */
    @Test
    fun refresh_stillAutoSavesARowNobodyDeleted() = runBlocking {
        for (given in HistoryGiven.entries) {
            val board = boardSummary()
            val entry = historyEntry(threadId = "780")
            val fileSystem = InMemoryFileSystem()
            val autoSavedRepository = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
            val store = AppStateStore(FakePlatformStateStorage())
            store.setHistory(listOf(entry))
            val repository = FakeHistoryBoardRepository().apply {
                threadPages[board.url to "780"] = threadPage(
                    threadId = "780", boardTitle = "board-auto", titleLine = "kept", thumbnailUrl = "thumb-auto", replyCount = 1
                )
                onGetThread = { delay(5) }
            }
            HistoryRefresher(
                stateStore = store, repository = repository, dispatcher = Dispatchers.Default,
                autoSavedThreadRepository = autoSavedRepository,
                httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
                fileSystem = fileSystem, maxConcurrency = 1, autoSaveMaxConcurrency = 1, maxAutoSavesPerRefresh = 1
            ).refresh(boardsSnapshot = listOf(board), historySnapshot = if (given == HistoryGiven.PASSED_IN) listOf(entry) else null)
            assertEquals(listOf("780"), autoSavedRepository.getAllThreads().map { it.threadId }, "$given")
        }
    }

    @Test
    fun refresh_discardsStagedAutoSaveWhenGenerationCommitGateRejects() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "778")
        val fileSystem = InMemoryFileSystem()
        val autoSavedRepository = SavedThreadRepository(
            fileSystem = fileSystem,
            baseDirectory = AUTO_SAVE_DIRECTORY
        )
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "778"] = threadPage(
                threadId = "778",
                boardTitle = "board-auto",
                titleLine = "stale auto save",
                thumbnailUrl = "thumb-auto",
                replyCount = 1
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSavedRepository,
            httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )

        refresher.refresh(
            boardsSnapshot = listOf(board),
            historySnapshot = listOf(entry),
            autoSaveCommitGate = { false }
        )

        assertTrue(autoSavedRepository.getAllThreads().isEmpty())
        assertFalse(store.history.first().single().hasAutoSave)
        assertTrue(fileSystem.listFiles(AUTO_SAVE_DIRECTORY).isEmpty())
    }

    @Test
    fun refresh_doesNotMarkHistoryEntryAutoSavedWhenIndexWriteFails() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "777")
        val fileSystem = IndexWriteFailingFileSystem()
        val autoSavedRepository = SavedThreadRepository(
            fileSystem = fileSystem,
            baseDirectory = AUTO_SAVE_DIRECTORY
        )
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "777"] = threadPage(
                threadId = "777",
                boardTitle = "board-auto",
                titleLine = "auto saved title",
                thumbnailUrl = "thumb-auto",
                replyCount = 1
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = autoSavedRepository,
            httpClient = createThreadHtmlClient("<html><body>thread html</body></html>"),
            fileSystem = fileSystem,
            maxConcurrency = 1,
            autoSaveMaxConcurrency = 1,
            maxAutoSavesPerRefresh = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        assertTrue(autoSavedRepository.getAllThreads().isEmpty())
        assertFalse(store.history.first().single().hasAutoSave)
    }

    @Test
    fun refresh_skipListIsScopedPerBoardForSameThreadId() = runBlocking {
        val missingBoard = boardSummary(id = "b1", name = "board-1", url = "https://may.2chan.net/b/futaba.php")
        val activeBoard = boardSummary(id = "b2", name = "board-2", url = "https://dat.2chan.net/img/futaba.php")
        val missingEntry = historyEntry(
            threadId = "900",
            boardId = missingBoard.id,
            boardName = missingBoard.name,
            boardUrl = "https://may.2chan.net/b/res/900.htm"
        )
        val activeEntry = historyEntry(
            threadId = "900",
            boardId = activeBoard.id,
            boardName = activeBoard.name,
            boardUrl = "https://dat.2chan.net/img/res/900.htm"
        )
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(missingEntry, activeEntry))
        val repository = FakeHistoryBoardRepository().apply {
            threadErrors[missingBoard.url to "900"] = NetworkException("gone", statusCode = 404)
            threadPages[activeBoard.url to "900"] = threadPage(
                threadId = "900",
                boardTitle = "active-board",
                titleLine = "active title",
                thumbnailUrl = "active-thumb",
                replyCount = 3
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(
            boardsSnapshot = listOf(missingBoard, activeBoard),
            historySnapshot = listOf(missingEntry, activeEntry)
        )
        refresher.refresh(
            boardsSnapshot = listOf(missingBoard, activeBoard),
            historySnapshot = store.history.first()
        )

        assertEquals(3, repository.getThreadCalls)
        val updated = store.history.first()
        assertEquals("title-900", updated.first { it.boardId == missingBoard.id }.title)
        assertEquals("active title", updated.first { it.boardId == activeBoard.id }.title)
    }

    @Test
    fun clearSkippedThreads_allowsRetryAfter404() = runBlocking {
        val board = boardSummary()
        val entry = historyEntry(threadId = "404")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(entry))
        val repository = FakeHistoryBoardRepository().apply {
            threadErrors[board.url to "404"] = NetworkException("gone", statusCode = 404)
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        refresher.clearSkippedThreads()
        refresher.refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))

        assertEquals(2, repository.getThreadCalls)
    }

    @Test
    fun refresh_recordsPartialFailuresWithoutDiscardingSuccessfulUpdates() = runBlocking {
        val okBoard = boardSummary(id = "ok", name = "ok-board", url = "https://may.2chan.net/ok/futaba.php")
        val failingBoard = boardSummary(id = "ng", name = "ng-board", url = "https://may.2chan.net/ng/futaba.php")
        val okEntry = historyEntry(threadId = "101", boardId = okBoard.id, boardName = okBoard.name, boardUrl = "https://may.2chan.net/ok/res/101.htm")
        val failingEntry = historyEntry(threadId = "202", boardId = failingBoard.id, boardName = failingBoard.name, boardUrl = "https://may.2chan.net/ng/res/202.htm")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(okEntry, failingEntry))
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[okBoard.url to "101"] = threadPage(
                threadId = "101",
                boardTitle = "ok-board-new",
                titleLine = "updated ok title",
                thumbnailUrl = "ok-thumb",
                replyCount = 4
            )
            threadErrors[failingBoard.url to "202"] = IllegalStateException("backend down")
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        val result = refresher.refresh(
            boardsSnapshot = listOf(okBoard, failingBoard),
            historySnapshot = listOf(okEntry, failingEntry)
        )
        assertEquals(HistoryRefresher.RefreshResult(totalThreads = 2, failedThreads = 1, notReached = 0), result)
        assertEquals("履歴を更新しました（2件中1件は取得できませんでした）", com.valoser.futacha.shared.ui.historyRefreshFailureMessage(
            com.valoser.futacha.shared.ui.HistoryRefreshPartlyFailedException(result)))

        val updated = store.history.first()
        assertEquals("updated ok title", updated.first { it.threadId == "101" }.title)
        assertEquals("title-202", updated.first { it.threadId == "202" }.title)
        val error = refresher.lastRefreshError.first()
        assertEquals(1, error?.errorCount)
        assertEquals(2, error?.totalThreads)
        assertEquals(1, error?.stageCounts?.get("thread_refresh"))
        assertEquals("202", error?.errors?.single()?.threadId)
    }

    @Test
    fun refresh_recordsArchiveLookupFailuresAsPartialErrors() = runBlocking {
        val archiveBoard = boardSummary(id = "b", name = "archive-board", url = "https://may.2chan.net/b/futaba.php")
        val okBoard = boardSummary(id = "img", name = "img-board", url = "https://dat.2chan.net/img/futaba.php")
        val archiveEntry = historyEntry(threadId = "404", boardId = archiveBoard.id, boardName = archiveBoard.name, boardUrl = "https://may.2chan.net/b/res/404.htm")
        val okEntry = historyEntry(threadId = "505", boardId = okBoard.id, boardName = okBoard.name, boardUrl = "https://dat.2chan.net/img/res/505.htm")
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(archiveEntry, okEntry))
        val repository = FakeHistoryBoardRepository().apply {
            threadErrors[archiveBoard.url to "404"] = NetworkException("gone", statusCode = 404)
            threadPages[okBoard.url to "505"] = threadPage(
                threadId = "505",
                boardTitle = "img-new",
                titleLine = "ok title",
                thumbnailUrl = "ok-thumb",
                replyCount = 2
            )
        }
        val refresher = HistoryRefresher(
            stateStore = store,
            repository = repository,
            dispatcher = Dispatchers.Default,
            httpClient = createFailingArchiveClient("archive unavailable"),
            maxConcurrency = 1
        )

        refresher.refresh(
            boardsSnapshot = listOf(archiveBoard, okBoard),
            historySnapshot = listOf(archiveEntry, okEntry)
        )

        val updated = store.history.first()
        assertEquals("ok title", updated.first { it.threadId == "505" }.title)
        assertEquals("title-404", updated.first { it.threadId == "404" }.title)
        val error = refresher.lastRefreshError.first()
        assertEquals(1, error?.stageCounts?.get("archive_lookup"))
        assertEquals("404", error?.errors?.single()?.threadId)
    }

    /**
     * A save owed for a page is owed until it is indexed: three threads with saved generations get a new reply, each
     * run has one slot, and the threads left without one are saved by the next runs though their pages are the same and
     * the server answers 304 to validators it sent. Before, the row's count went ahead and the next run compared with it (no
     * save), and the validators were kept before the save (a 304 skipped it for good).
     */
    @Test
    fun refresh_aSaveThatFoundNoSlotIsStillOwedByTheNextRun() = runBlocking {
        val board = boardSummary()
        val ids = listOf("701", "702", "703")
        val fileSystem = InMemoryFileSystem()
        val saves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val store = AppStateStore(FakePlatformStateStorage())
        val etag = HttpConditionalValidators(etag = "\"same\"", lastModified = null)
        val repository = FakeHistoryBoardRepository().apply { responseValidators = etag }
        fun pages(replies: Int) = ids.forEach { id ->
            // Text only: a saved generation owes no pictures, so no continuation fetches the whole page anyway.
            repository.threadPages[board.url to id] = threadPage(id, "board", "title-$id", "thumb-$id", replyCount = replies)
                .let { page -> page.copy(posts = page.posts.map { it.copy(imageUrl = null, thumbnailUrl = null) }) }
        }
        fun refresher() = HistoryRefresher(
            stateStore = store, repository = repository, dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = saves, httpClient = createThreadHtmlClient("<html><body>t</body></html>"),
            fileSystem = fileSystem, maxConcurrency = 1, autoSaveMaxConcurrency = 1, maxAutoSavesPerRefresh = 1
        )
        suspend fun HistoryRefresher.run() = refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())
        store.setHistory(ids.map { historyEntry(threadId = it) })
        pages(1)
        repeat(ids.size) { refresher().run() }
        assertEquals(ids.toSet(), saves.getAllThreads().map { it.threadId }.toSet(), "each thread has a saved generation")
        pages(2)
        // One slot a run, one refresher (its validators kept between runs): each run saves one thread, and the rows of
        // the others already show the new count.
        val same = refresher()
        repeat(ids.size) { same.run() }
        val newest = saves.getAllThreads().groupBy { it.threadId }.mapValues { (_, g) -> g.maxByOrNull { it.savedAt }!!.postCount }
        assertEquals(ids.associateWith { 2 }, newest, "every thread's newest save holds the new reply")
    }

    /**
     * A post deleted and a body replaced with the count unchanged (あいもげ keeps its highest number after a deletion)
     * is saved again: compared with the saved generation's fingerprint, not the count.
     */
    @Test
    fun refresh_aChangeWithTheCountUnchangedIsSavedAgain() = runBlocking {
        val board = boardSummary()
        val fileSystem = InMemoryFileSystem()
        val saves = SavedThreadRepository(fileSystem = fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
        val store = AppStateStore(FakePlatformStateStorage())
        val repository = FakeHistoryBoardRepository()
        val page = threadPage("801", "board", "title", "thumb", replyCount = 3)
        repository.threadPages[board.url to "801"] = page
        suspend fun run() = HistoryRefresher(
            stateStore = store, repository = repository, dispatcher = Dispatchers.Default,
            autoSavedThreadRepository = saves, httpClient = createThreadHtmlClient("<html><body>t</body></html>"),
            fileSystem = fileSystem, maxConcurrency = 1, autoSaveMaxConcurrency = 1, maxAutoSavesPerRefresh = 1
        ).refresh(boardsSnapshot = listOf(board), historySnapshot = store.history.first())
        store.setHistory(listOf(historyEntry(threadId = "801")))
        run()
        val first = saves.getAllThreads().single().savedAt
        run()
        assertEquals(1, saves.getAllThreads().size, "the same page is not saved again")
        repository.threadPages[board.url to "801"] = page.copy(posts = page.posts.mapIndexed { i, post ->
            if (i == 1) post.copy(messageHtml = "削除されました", isDeleted = true) else post
        })
        Thread.sleep(5)
        run()
        val newest = saves.getAllThreads().maxByOrNull { it.savedAt }!!
        assertTrue(newest.savedAt > first, "the change is saved")
        val metadata = saves.loadThreadMetadata("801", newest.boardId).getOrThrow()
        assertTrue(metadata.posts[1].isDeleted)
    }

    /** あいもげ answers a fallen thread with its posts: the row takes them but is not alive, and its refresh stops. */
    @Test
    fun refresh_aFallenPageWithItsPostsIsNotAlive() = runBlocking {
        val board = boardSummary()
        val store = AppStateStore(FakePlatformStateStorage())
        val repository = FakeHistoryBoardRepository().apply {
            threadPages[board.url to "901"] = threadPage("901", "board", "title", "thumb", replyCount = 4).copy(archived = true)
        }
        val entry = historyEntry(threadId = "901")
        store.setHistory(listOf(entry))
        HistoryRefresher(stateStore = store, repository = repository, dispatcher = Dispatchers.Default, maxConcurrency = 1)
            .refresh(boardsSnapshot = listOf(board), historySnapshot = listOf(entry))
        val after = store.history.first().single()
        assertEquals(4, after.replyCount)
        assertTrue(after.isAutoRefreshDisabled)
        assertEquals(true, after.threadStatus?.isDead)
        assertEquals(entry.lastConfirmedAliveEpochMillis, after.lastConfirmedAliveEpochMillis)
    }
}

private class FakeHistoryBoardRepository : BoardRepository {
    override suspend fun getPostingCapabilities(board: String, threadId: String?) =
        com.valoser.futacha.shared.network.defaultBoardPostingCapabilities(board)

    val threadPages = mutableMapOf<Pair<String, String>, ThreadPage>()
    val threadErrors = mutableMapOf<Pair<String, String>, Throwable>()
    val threadPagesByUrl = mutableMapOf<String, ThreadPage>()
    var getThreadCalls = 0
    var getThreadByUrlCalls = 0
    var onGetThread: suspend () -> Unit = {}
    var onGetThreadFor: suspend (threadId: String) -> Unit = {}
    /** Validators the fake server sends; a request echoing them gets 304. */
    var responseValidators: HttpConditionalValidators? = null
    val receivedValidators = mutableListOf<HttpConditionalValidators?>()

    override suspend fun getThreadIfModified(
        board: String,
        threadId: String,
        validators: HttpConditionalValidators?
    ): ConditionalThreadFetchResult {
        receivedValidators += validators
        if (validators != null && validators == responseValidators) {
            return ConditionalThreadFetchResult.NotModified
        }
        return ConditionalThreadFetchResult.Modified(getThread(board, threadId), responseValidators)
    }

    override suspend fun getCatalog(board: String, mode: CatalogMode): List<CatalogItem> = emptyList()

    override suspend fun fetchOpImageUrl(board: String, threadId: String): String? = null

    val fetchedThreadIds = mutableListOf<String>()

    override suspend fun getThread(board: String, threadId: String): ThreadPage {
        getThreadCalls += 1
        fetchedThreadIds += threadId
        onGetThread()
        onGetThreadFor(threadId)
        threadErrors[board to threadId]?.let { throw it }
        return threadPages[board to threadId] ?: error("Missing thread for $board/$threadId")
    }

    override suspend fun getThreadByUrl(threadUrl: String): ThreadPage {
        getThreadByUrlCalls += 1
        return threadPagesByUrl[threadUrl] ?: error("Missing thread for $threadUrl")
    }

    override suspend fun voteSaidane(board: String, threadId: String, postId: String) = Unit

    override suspend fun requestDeletion(board: String, threadId: String, postId: String, reasonCode: String) = Unit

    override suspend fun deleteByUser(
        board: String,
        threadId: String,
        postId: String,
        password: String,
        imageOnly: Boolean
    ) = Unit

    override suspend fun replyToThread(
        board: String,
        threadId: String,
        name: String,
        email: String,
        subject: String,
        comment: String,
        password: String,
        attachment: com.valoser.futacha.shared.util.SanitizedAttachment?,
        textOnly: Boolean
    ): String? = null

    override suspend fun createThread(
        board: String,
        name: String,
        email: String,
        subject: String,
        comment: String,
        password: String,
        attachment: com.valoser.futacha.shared.util.SanitizedAttachment?,
        textOnly: Boolean
    ): String? = null

    override fun close() = Unit

    override fun closeAsync() = kotlinx.coroutines.Job().apply { complete() }

    override suspend fun clearOpImageCache(board: String?, threadId: String?) = Unit

    override suspend fun invalidateCookies(board: String) = Unit
}

private fun createArchiveClient(
    responseBody: String
): FutachaHttp = FakeHttp(HttpStack.OkHttp) { archiveJsonResponse(responseBody) }.http

private fun createThreadHtmlClient(
    responseBody: String
): FutachaHttp = FakeHttp(HttpStack.OkHttp) { threadHtmlResponse(responseBody) }.http

/** Thread HTML is served; every image and thumbnail answers 404. */
private fun createMissingMediaClient(): FutachaHttp = FakeHttp(HttpStack.OkHttp) { request ->
    if ("/src/" in request.encodedPath || "/thumb/" in request.encodedPath) {
        respond("", status = 404)
    } else {
        threadHtmlResponse("<html><body>thread html</body></html>")
    }
}.http

private fun createFailingArchiveClient(
    message: String
): FutachaHttp = FakeHttp(HttpStack.OkHttp) { fail(java.io.IOException(message)) }.http

private fun FakeHttpScope.archiveJsonResponse(
    body: String
): FakeResponse = respond(
    body,
    status = 200,
    headers = mapOf("Content-Type" to "application/json")
)

private fun FakeHttpScope.threadHtmlResponse(
    body: String
): FakeResponse = respond(
    body,
    status = 200,
    headers = mapOf(
        "Content-Type" to "text/html; charset=UTF-8",
        "Content-Length" to body.encodeToByteArray().size.toString()
    )
)


private fun boardSummary(): BoardSummary {
    return boardSummary(
        id = "b",
        name = "board",
        url = "https://may.2chan.net/b/futaba.php"
    )
}

private fun boardSummary(
    id: String,
    name: String,
    url: String
): BoardSummary {
    return BoardSummary(
        id = id,
        name = name,
        category = "",
        url = url,
        description = ""
    )
}

private fun historyEntry(
    threadId: String,
    title: String = "title-$threadId",
    boardId: String = "b",
    boardName: String = "board-old",
    boardUrl: String = "https://may.2chan.net/b/res/$threadId.htm"
): ThreadHistoryEntry {
    return ThreadHistoryEntry(
        threadId = threadId,
        boardId = boardId,
        title = title,
        titleImageUrl = "thumb-old",
        boardName = boardName,
        boardUrl = boardUrl,
        lastVisitedEpochMillis = 1L,
        replyCount = 1
    )
}

private fun textOnlyThreadPage(threadId: String): ThreadPage = ThreadPage(
    threadId = threadId,
    boardTitle = "board",
    expiresAtLabel = null,
    deletedNotice = null,
    posts = listOf(
        Post(
            id = "1",
            author = "author",
            subject = null,
            timestamp = "24/01/01(月)00:00:00",
            messageHtml = "title<br>rest",
            imageUrl = null,
            thumbnailUrl = null
        )
    ),
    isTruncated = false,
    truncationReason = null
)

private fun threadPage(
    threadId: String,
    boardTitle: String,
    titleLine: String,
    thumbnailUrl: String,
    replyCount: Int,
    isTruncated: Boolean = false,
    truncationReason: String? = null
): ThreadPage {
    val posts = buildList {
        add(
            Post(
                id = "1",
                author = "author",
                subject = null,
                timestamp = "24/01/01(月)00:00:00",
                messageHtml = "$titleLine<br>rest",
                imageUrl = "https://may.2chan.net/src/$threadId.jpg",
                thumbnailUrl = thumbnailUrl
            )
        )
        repeat((replyCount - 1).coerceAtLeast(0)) { index ->
            add(
                Post(
                    id = "${index + 2}",
                    author = "author",
                    subject = null,
                    timestamp = "24/01/01(月)00:00:00",
                    messageHtml = "reply-${index + 2}",
                    imageUrl = null,
                    thumbnailUrl = null
                )
            )
        }
    }
    return ThreadPage(
        threadId = threadId,
        boardTitle = boardTitle,
        expiresAtLabel = null,
        deletedNotice = null,
        posts = posts,
        isTruncated = isTruncated,
        truncationReason = truncationReason
    )
}

private suspend fun waitUntil(
    message: String,
    attempts: Int = 20,
    delayMillis: Long = 50L,
    predicate: suspend () -> Boolean
) {
    repeat(attempts) { attempt ->
        if (predicate()) return
        if (attempt < attempts - 1) {
            delay(delayMillis)
        }
    }
    error("Timed out waiting for $message")
}

private class IndexWriteFailingFileSystem(
    private val delegate: InMemoryFileSystem = InMemoryFileSystem()
) : FileSystem by delegate {
    override suspend fun writeString(path: String, content: String): Result<Unit> {
        return if (path.endsWith("/index.json") || path.endsWith("/index.json.backup")) {
            Result.failure(IllegalStateException("index write failed for $path"))
        } else {
            delegate.writeString(path, content)
        }
    }

    override suspend fun writeString(base: SaveLocation, relativePath: String, content: String): Result<Unit> {
        return if (
            relativePath == "index.json" ||
            relativePath == "index.json.backup"
        ) {
            Result.failure(IllegalStateException("index write failed for $relativePath"))
        } else {
            delegate.writeString(base, relativePath, content)
        }
    }
}

private class CountingHistoryWriteStorage : BaseInMemoryPlatformStateStorage() {
    var historyWriteCount = 0

    override suspend fun updateHistoryJson(value: String) {
        historyWriteCount += 1
        super.updateHistoryJson(value)
    }
}
