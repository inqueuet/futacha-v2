package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WatchSnapshotBuilderTest {
    @Test
    fun build_sortsBoardsAndThreadsAndComputesCounts() {
        val boards = listOf(
            board(id = "b", name = "B", pinned = false),
            board(id = "a", name = "A", pinned = true)
        )
        val older = history(
            threadId = "100",
            boardId = "b",
            title = "雑談",
            replyCount = 10,
            lastVisited = 1_000L
        )
        val newer = history(
            threadId = "200",
            boardId = "a",
            title = "猫スレ",
            replyCount = 20,
            lastVisited = 2_000L
        )
        val previousReplyCounts = mapOf(
            newer.toWatchThreadKey() to 18,
            older.toWatchThreadKey() to 10
        )

        val snapshot = WatchSnapshotBuilder(nowMillis = { 9_999L }).build(
            boards = boards,
            history = listOf(older, newer),
            watchWords = listOf(" 猫 ", "猫"),
            previousReplyCounts = previousReplyCounts
        )

        assertEquals(9_999L, snapshot.generatedAtMillis)
        assertEquals(listOf("a", "b"), snapshot.boards.map { it.id })
        assertEquals(listOf("200", "100"), snapshot.threads.map { it.threadId })
        assertEquals(listOf("猫"), snapshot.watchWords)
        assertEquals(2, snapshot.unreadTotal)
        assertEquals(1, snapshot.watchMatchTotal)
        assertTrue(snapshot.threads.first().isWatchWordMatch)
        assertFalse(snapshot.threads.last().isWatchWordMatch)
    }

    @Test
    fun build_usesBoardSnapshotAsDisplaySourceWhenAvailable() {
        val board = board(id = "b", name = "最新板名", url = "https://may.2chan.net/b/")
        val entry = history(
            threadId = "100",
            boardId = "b",
            boardName = "古い板名",
            boardUrl = "http://may.2chan.net/b/futaba.php",
            title = "本文",
            replyCount = 1
        )

        val thread = WatchSnapshotBuilder(nowMillis = { 1L }).build(
            boards = listOf(board),
            history = listOf(entry),
            watchWords = emptyList()
        ).threads.single()

        assertEquals("最新板名", thread.boardName)
        assertEquals("https://may.2chan.net/b/", thread.boardUrl)
    }

    @Test
    fun build_buildsLatestPlainTextPreviewPosts() {
        val entry = history(threadId = "100", boardId = "b", title = "title", replyCount = 4)
        val page = ThreadPage(
            threadId = "100",
            boardTitle = null,
            expiresAtLabel = null,
            deletedNotice = null,
            posts = listOf(
                post("1", "<b>古い</b>"),
                post("2", "A&amp;B<br>二行目"),
                post("3", "削除", isDeleted = true),
                post("4", "長い本文です".repeat(20))
            )
        )

        val snapshot = WatchSnapshotBuilder(
            maxPreviewPosts = 2,
            maxPreviewTextLength = 12,
            nowMillis = { 1L }
        ).build(
            boards = listOf(board(id = "b")),
            history = listOf(entry),
            watchWords = emptyList(),
            threadPages = mapOf(entry.toWatchThreadKey() to page)
        )

        val previews = snapshot.threads.single().previewPosts
        assertEquals(listOf("2", "4"), previews.map { it.postId })
        assertEquals("A&B 二行目", previews.first().text)
        assertTrue(previews.last().text.endsWith("..."))
        assertEquals(15, previews.last().text.length)
    }

    @Test
    fun build_limitsThreadsAndHandlesMissingPreviousCountsAsZeroNewReplies() {
        val entries = (1..3).map { index ->
            history(
                threadId = index.toString(),
                boardId = "b",
                title = "title-$index",
                replyCount = index,
                lastVisited = index.toLong()
            )
        }

        val snapshot = WatchSnapshotBuilder(
            maxThreads = 2,
            nowMillis = { 1L }
        ).build(
            boards = listOf(board(id = "b")),
            history = entries,
            watchWords = emptyList()
        )

        assertEquals(listOf("3", "2"), snapshot.threads.map { it.threadId })
        assertEquals(0, snapshot.unreadTotal)
        assertEquals(listOf(0, 0), snapshot.threads.map { it.newReplyCount })
    }

    @Test
    fun build_clampsMalformedReplyCountsWithoutIntegerOverflow() {
        val first = history(
            threadId = "1",
            boardId = "b",
            title = "first",
            replyCount = Int.MAX_VALUE,
            lastVisited = 2L
        )
        val second = history(
            threadId = "2",
            boardId = "b",
            title = "second",
            replyCount = Int.MAX_VALUE,
            lastVisited = 1L
        )
        val malformed = history(
            threadId = "3",
            boardId = "b",
            title = "malformed",
            replyCount = -1,
            lastVisited = 0L
        )

        val snapshot = WatchSnapshotBuilder(nowMillis = { 1L }).build(
            boards = listOf(board(id = "b")),
            history = listOf(first, second, malformed),
            watchWords = emptyList(),
            previousReplyCounts = mapOf(
                first.toWatchThreadKey() to Int.MIN_VALUE,
                second.toWatchThreadKey() to 0,
                malformed.toWatchThreadKey() to 0
            )
        )

        assertEquals(Int.MAX_VALUE, snapshot.unreadTotal)
        assertEquals(Int.MAX_VALUE, snapshot.threads[0].newReplyCount)
        assertEquals(0, snapshot.threads[2].replyCount)
        assertEquals(0, snapshot.threads[2].newReplyCount)
    }

    @Test
    fun build_attachesReadAloudStatusOnlyToMatchingThread() {
        val active = history(
            threadId = "100",
            boardId = "b",
            title = "active",
            replyCount = 10,
            lastVisited = 2_000L
        )
        val inactive = history(
            threadId = "200",
            boardId = "b",
            title = "inactive",
            replyCount = 20,
            lastVisited = 1_000L
        )

        val snapshot = WatchSnapshotBuilder(nowMillis = { 10_000L }).build(
            boards = listOf(board(id = "b")),
            history = listOf(active, inactive),
            watchWords = emptyList(),
            readAloudStatus = WatchReadAloudStatus(
                boardId = "b",
                boardUrl = "https://may.2chan.net/b/",
                threadId = "100",
                state = WatchReadAloudPlaybackState.Speaking,
                postId = "42",
                currentIndex = 4,
                totalPosts = 10,
                updatedAtMillis = 9_999L
            )
        )

        val activeStatus = snapshot.threads.first { it.threadId == "100" }.readAloudStatus
        assertEquals(WatchReadAloudPlaybackState.Speaking, activeStatus?.state)
        assertEquals("42", activeStatus?.postId)
        assertEquals(null, snapshot.threads.first { it.threadId == "200" }.readAloudStatus)
    }

    @Test
    fun build_dropsStaleReadAloudStatus() {
        val entry = history(
            threadId = "100",
            boardId = "b",
            title = "active",
            replyCount = 10
        )

        val snapshot = WatchSnapshotBuilder(nowMillis = { 20 * 60 * 1000L }).build(
            boards = listOf(board(id = "b")),
            history = listOf(entry),
            watchWords = emptyList(),
            readAloudStatus = WatchReadAloudStatus(
                boardId = "b",
                boardUrl = "https://may.2chan.net/b/",
                threadId = "100",
                state = WatchReadAloudPlaybackState.Paused,
                postId = "42",
                currentIndex = 4,
                totalPosts = 10,
                updatedAtMillis = 1L
            )
        )

        assertEquals(null, snapshot.threads.single().readAloudStatus)
    }

    @Test
    fun withReadAloudStatusUpdate_appliesStatusToMatchingThreadOnly() {
        val snapshot = watchSnapshot(
            threads = listOf(
                watchThread(threadId = "100"),
                watchThread(threadId = "200")
            )
        )

        val updated = snapshot.withReadAloudStatusUpdate(
            update = WatchReadAloudStatusUpdate(
                status = WatchReadAloudStatus(
                    boardId = "b",
                    boardUrl = "https://may.2chan.net/b/",
                    threadId = "100",
                    state = WatchReadAloudPlaybackState.Speaking,
                    postId = "42",
                    currentIndex = 3,
                    totalPosts = 10,
                    updatedAtMillis = 1_000L
                ),
                updatedAtMillis = 1_000L
            ),
            nowMillis = 1_001L,
            byNumber = false
        )

        assertEquals(WatchReadAloudPlaybackState.Speaking, updated.threads[0].readAloudStatus?.state)
        assertEquals(null, updated.threads[1].readAloudStatus)
    }

    @Test
    fun withReadAloudStatusUpdate_clearsStatusWhenUpdateIsNull() {
        val snapshot = watchSnapshot(
            threads = listOf(
                watchThread(
                    threadId = "100",
                    readAloudStatus = WatchReadAloudStatus(
                        boardId = "b",
                        boardUrl = "https://may.2chan.net/b/",
                        threadId = "100",
                        state = WatchReadAloudPlaybackState.Paused,
                        postId = "42",
                        currentIndex = 3,
                        totalPosts = 10,
                        updatedAtMillis = 1_000L
                    )
                )
            )
        )

        val updated = snapshot.withReadAloudStatusUpdate(
            update = WatchReadAloudStatusUpdate(
                status = null,
                updatedAtMillis = 2_000L
            ),
            nowMillis = 2_001L, byNumber = false)

        assertEquals(null, updated.threads.single().readAloudStatus)
    }

    @Test
    fun withReadAloudStatusUpdate_doesNotOverwriteNewerStatusWithOlderUpdate() {
        val currentStatus = WatchReadAloudStatus(
            boardId = "b",
            boardUrl = "https://may.2chan.net/b/",
            threadId = "100",
            state = WatchReadAloudPlaybackState.Paused,
            postId = "50",
            currentIndex = 5,
            totalPosts = 10,
            updatedAtMillis = 3_000L
        )
        val snapshot = watchSnapshot(
            threads = listOf(
                watchThread(threadId = "100", readAloudStatus = currentStatus)
            )
        )

        val updated = snapshot.withReadAloudStatusUpdate(
            update = WatchReadAloudStatusUpdate(
                status = WatchReadAloudStatus(
                    boardId = "b",
                    boardUrl = "https://may.2chan.net/b/",
                    threadId = "100",
                    state = WatchReadAloudPlaybackState.Speaking,
                    postId = "42",
                    currentIndex = 3,
                    totalPosts = 10,
                    updatedAtMillis = 2_000L
                ),
                updatedAtMillis = 2_000L
            ),
            nowMillis = 3_001L,
            byNumber = false
        )

        assertEquals(currentStatus, updated.threads.single().readAloudStatus)
    }

    @Test
    fun build_capsBoardsWatchWordsAndSerializedPayloadSize() {
        val boards = (1..100).map { index ->
            board(id = "b$index", name = "板$index", pinned = index % 10 == 0)
        }
        val history = (1..100).map { index ->
            history(
                threadId = index.toString(),
                boardId = "b${(index % 100) + 1}",
                title = "監視対象の長いスレタイトル$index",
                replyCount = 100 + index,
                lastVisited = index.toLong()
            )
        }
        val pages = history.takeLast(20).associate { entry ->
            entry.toWatchThreadKey() to ThreadPage(
                threadId = entry.threadId,
                boardTitle = null,
                expiresAtLabel = null,
                deletedNotice = null,
                posts = (1..10).map { postIndex ->
                    post(
                        id = "${entry.threadId}-$postIndex",
                        messageHtml = "本文".repeat(200)
                    )
                }
            )
        }

        val snapshot = WatchSnapshotBuilder(nowMillis = { 1L }).build(
            boards = boards,
            history = history,
            watchWords = (1..100).map { " 監視ワード$it".repeat(4) },
            threadPages = pages
        )
        val encoded = Json.encodeToString(WatchSnapshot.serializer(), snapshot)

        assertEquals(80, snapshot.boards.size)
        assertEquals(20, snapshot.threads.size)
        assertEquals(50, snapshot.watchWords.size)
        assertTrue(snapshot.watchWords.all { it.length <= 40 })
        assertTrue(encoded.encodeToByteArray().size < 64 * 1024)
    }

    private fun board(
        id: String,
        name: String = id,
        category: String = "cat",
        url: String = "https://may.2chan.net/$id/",
        pinned: Boolean = false
    ): BoardSummary = BoardSummary(
        id = id,
        name = name,
        category = category,
        url = url,
        description = "",
        pinned = pinned
    )

    /**
     * The watch took 8 replies, the phone then read up to 10: the replies the phone read are not new on the watch, which
     * takes this count as its baseline when the thread was opened on the phone. A reply after them is new.
     */
    @Test
    fun repliesReadOnThePhoneAreNotNewOnTheWatch() {
        val read = history(threadId = "300", boardId = "b", title = "t", replyCount = 10, lastVisited = 5_000L)
            .copy(lastViewedSnapshot = com.valoser.futacha.shared.model.ThreadViewedSnapshot(10, "10", 5_000L))
        fun newReplies(entry: com.valoser.futacha.shared.model.ThreadHistoryEntry) = WatchSnapshotBuilder(nowMillis = { 6_000L }).build(
            boards = listOf(board(id = "b")), history = listOf(entry), watchWords = emptyList(),
            previousReplyCounts = mapOf(entry.toWatchThreadKey() to 8)
        ).threads.single().newReplyCount
        assertEquals(0, newReplies(read))
        assertEquals(1, newReplies(read.copy(replyCount = 11)))
        // Nothing read on the phone: counted from what the watch took, as before.
        assertEquals(2, newReplies(read.copy(lastViewedSnapshot = null)))
    }

    /**
     * What was read on the phone goes on its own (held at the replies there are, 0 when none were), apart from what the
     * watch received; the counts an older watch reads stay as they were (the larger of the two).
     */
    @Test
    fun whatThePhoneReadGoesApartFromWhatTheWatchReceived() {
        for (replies in 0..12) for (read in listOf<Int?>(null, 0, 3, 8, 12, 20)) for (acked in listOf<Int?>(null, 0, 5, 12)) {
            val entry = history(threadId = "300", boardId = "b", title = "t", replyCount = replies, lastVisited = 5_000L)
                .copy(lastViewedSnapshot = read?.let { com.valoser.futacha.shared.model.ThreadViewedSnapshot(it, "$it", 5_000L) })
            val sent = WatchSnapshotBuilder(nowMillis = { 6_000L }).build(
                boards = listOf(board(id = "b")), history = listOf(entry), watchWords = emptyList(),
                previousReplyCounts = acked?.let { mapOf(entry.toWatchThreadKey() to it) }.orEmpty()
            ).threads.single()
            val readOnPhone = read?.coerceIn(0, replies)
            val where = "replies $replies, read $read, received $acked"
            assertEquals(readOnPhone ?: 0, sent.phoneReadCount, where)
            assertEquals(acked?.let { maxOf(it, readOnPhone ?: 0) }, sent.previousReplyCount, where)
        }
    }

    private fun history(
        threadId: String,
        boardId: String,
        title: String,
        replyCount: Int,
        lastVisited: Long = 1_000L,
        boardName: String = boardId,
        boardUrl: String = "https://may.2chan.net/$boardId/"
    ): ThreadHistoryEntry = ThreadHistoryEntry(
        threadId = threadId,
        boardId = boardId,
        title = title,
        titleImageUrl = "",
        boardName = boardName,
        boardUrl = boardUrl,
        lastVisitedEpochMillis = lastVisited,
        replyCount = replyCount
    )

    private fun post(
        id: String,
        messageHtml: String,
        isDeleted: Boolean = false
    ): Post = Post(
        id = id,
        author = null,
        subject = null,
        timestamp = "now",
        messageHtml = messageHtml,
        imageUrl = null,
        thumbnailUrl = null,
        isDeleted = isDeleted
    )

    private fun watchSnapshot(
        threads: List<WatchThreadSummary>
    ): WatchSnapshot = WatchSnapshot(
        generatedAtMillis = 1L,
        boards = emptyList(),
        threads = threads,
        watchWords = emptyList(),
        unreadTotal = 0,
        watchMatchTotal = 0
    )

    private fun watchThread(
        threadId: String,
        readAloudStatus: WatchReadAloudStatus? = null
    ): WatchThreadSummary = WatchThreadSummary(
        threadId = threadId,
        boardId = "b",
        boardName = "b",
        boardUrl = "https://may.2chan.net/b/",
        title = "title",
        thumbnailUrl = null,
        replyCount = 0,
        previousReplyCount = null,
        newReplyCount = 0,
        lastVisitedEpochMillis = 1L,
        isWatchWordMatch = false,
        previewPosts = emptyList(),
        readAloudStatus = readAloudStatus
    )
}
