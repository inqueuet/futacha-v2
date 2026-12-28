package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.util.finallyCleaning
import kotlinx.coroutines.ensureActive
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.Post

internal fun ftutterHistoryIsFallen(history: ThreadHistoryEntry?): Boolean =
    history?.threadStatus?.isDead == true || history?.isAutoRefreshDisabled == true

/**
 * 表示に使う状態。落ちの記録は2通り（今の `threadStatus.isDead` と、以前の記録・`.ftt` の sureOti の
 * `isAutoRefreshDisabled`）あるので、どちらでも「落ち」を出す（L18。拡張「タブの隔離・落ち状態」ON の時に以前の印が消えていた）。
 */
internal fun ftutterDisplayStatus(history: ThreadHistoryEntry?): com.valoser.futacha.shared.model.ThreadStatus? =
    if (ftutterHistoryIsFallen(history)) (history?.threadStatus ?: com.valoser.futacha.shared.model.ThreadStatus()).copy(isDead = true)
    else history?.threadStatus

/** Background refreshes only publish history, so a held page must be checked against its latest count. */
internal fun ftutterThreadPageIsStale(page: ThreadPage, history: ThreadHistoryEntry?): Boolean =
    !ftutterHistoryIsFallen(history) && (history?.replyCount ?: 0) > page.posts.size

internal fun ftutterHistoryMarkAlive(
    history: List<ThreadHistoryEntry>, boardId: String, threadId: String, now: Long
): List<ThreadHistoryEntry> = com.valoser.futacha.shared.ui.futaber.futaberHistoryMarkAlive(
    history, boardId, threadId, now
).map { entry ->
    if (entry.boardId == boardId && entry.threadId == threadId)
        entry.copy(threadStatus = entry.threadStatus?.copy(isDead = false))
    else entry
}

internal fun ftutterHistoryAfterLiveLoad(
    history: List<ThreadHistoryEntry>, boardId: String, threadId: String, posts: List<Post>, now: Long
): List<ThreadHistoryEntry> = ftutterHistoryMarkAlive(
    ftutterHistoryAfterLoad(history, boardId, threadId, posts),
    boardId, threadId, now
)

/**
 * Which answer about a thread is the newest: answers are known by when they were asked for. The refresh of all tabs
 * writes its answers ten at a time, up to minutes after it got them; one asked for before what the thread's own screen has
 * since shown changes nothing (it recorded an older number of posts, and a thread fallen meanwhile as alive).
 */
internal class FtutterThreadAnswers {
    class Asked internal constructor(internal val number: Long)

    private var last = 0L
    private val newest = LinkedHashMap<String, Long>()

    @Synchronized fun begin(): Asked = Asked(++last)

    /** The answer to [asked] is about to be shown or written; false when a newer one already was (must be read). */
    @Synchronized fun adopt(thread: String, asked: Asked): Boolean {
        if (overtaken(thread, asked)) return false
        newest.remove(thread)
        newest[thread] = asked.number
        // One let go here is only no longer guarded.
        while (newest.size > MAX_THREADS) { val _ = newest.remove(newest.keys.first()) }
        return true
    }

    @Synchronized fun overtaken(thread: String, asked: Asked): Boolean = (newest[thread] ?: 0L) > asked.number

    private companion object { const val MAX_THREADS = 500 }
}

/** 「タブを全て更新」のタブ1件の結果（L131）。 */
internal sealed interface FtutterTabRefreshResult {
    val boardId: String
    val threadId: String
    /** When this answer was asked for ([FtutterThreadAnswers]). */
    val asked: FtutterThreadAnswers.Asked
    data class Loaded(
        override val boardId: String, override val threadId: String, override val asked: FtutterThreadAnswers.Asked, val posts: List<Post>
    ) : FtutterTabRefreshResult
    data class Fallen(
        override val boardId: String, override val threadId: String, override val asked: FtutterThreadAnswers.Asked
    ) : FtutterTabRefreshResult

    val threadKey: String get() = "$boardId/$threadId"
}

/** What a refresh of all tabs came to: tabs that could not be fetched, and results that could not be saved. */
internal data class FtutterTabRefreshCount(val notFetched: Int, val notSaved: Int)

/** 404/410 で落ちたと確かめたスレの行（落ちの2通りの記録をどちらも立てる）。 */
internal fun ftutterHistoryEntryMarkFallen(entry: ThreadHistoryEntry): ThreadHistoryEntry = entry.copy(
    isAutoRefreshDisabled = true,
    threadStatus = (entry.threadStatus ?: com.valoser.futacha.shared.model.ThreadStatus()).copy(isDead = true)
)

/**
 * 「タブを全て更新」の結果を1回の走査で履歴へ当てる（L131：以前はタブごとに共有の履歴全体（最大2万件）を書き直した）。
 * 他のスレの行は同じ実体のまま。
 */
internal fun ftutterHistoryAfterTabRefresh(
    history: List<ThreadHistoryEntry>, results: List<FtutterTabRefreshResult>, now: Long
): List<ThreadHistoryEntry> {
    if (results.isEmpty()) return history
    val byKey = results.associateBy { it.boardId to it.threadId }
    return history.map { entry ->
        when (val result = byKey[entry.boardId to entry.threadId]) {
            null -> entry
            is FtutterTabRefreshResult.Loaded ->
                ftutterHistoryAfterLiveLoad(listOf(entry), result.boardId, result.threadId, result.posts, now).single()
            is FtutterTabRefreshResult.Fallen -> ftutterHistoryEntryMarkFallen(entry)
        }
    }
}

internal data class FtutterTabRefreshTarget(val url: String, val boardId: String, val threadId: String)

/** One tab as fetched: alive with its posts, or fallen by the site's own answer (あいもげ's archived page). */
internal sealed interface FtutterTabPage {
    data class Live(val posts: List<Post>) : FtutterTabPage
    data object SiteFallen : FtutterTabPage
}

/**
 * One tab of 「タブを全て更新」, taken as the thread screen takes it ([fetchShownThreadPage]: filled in from the archives,
 * told fallen by the site) and linked as this mode links it, then kept for the tab. Before, the raw page was kept and
 * every answer counted alive, so a fallen あいもげ thread was recorded alive.
 */
internal suspend fun ftutterFetchTab(
    repository: com.valoser.futacha.shared.repo.BoardRepository,
    board: com.valoser.futacha.shared.model.BoardSummary,
    target: FtutterTabRefreshTarget,
    remember: (url: String, page: com.valoser.futacha.shared.model.ThreadPage) -> Unit,
): FtutterTabPage {
    val shown = com.valoser.futacha.shared.ui.board.fetchShownThreadPage(
        repository, board.url, target.threadId, com.valoser.futacha.shared.classic.futaber.futaberCompatThreadUrl(board, target.threadId),
        onFirstPage = null // no screen waits for this page
    )
    val linked = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        shown.page.ftutterRelinked(checkCancelled = { ensureActive() })
    }
    remember(target.url, linked)
    return if (shown.siteFallen) FtutterTabPage.SiteFallen else FtutterTabPage.Live(linked.posts)
}

/**
 * タブを順に取り直し、結果をためて [FTUTTER_TAB_REFRESH_BATCH] 件ごと・最後・中止の時にまとめて [apply] へ渡す（L131）。
 * 取り消されても、それまでに取れた分は当てる。[fetch] は取れたページ（生きている、またはサイトが落ちたと答えた）を返し、
 * 取れなければ投げる（[isGone] が真なら落ち）。[apply] は保存できた時だけ true を返す。
 */
internal suspend fun ftutterRefreshTabs(
    targets: List<FtutterTabRefreshTarget>,
    answers: FtutterThreadAnswers,
    fetch: suspend (FtutterTabRefreshTarget, FtutterThreadAnswers.Asked) -> FtutterTabPage,
    isGone: (Throwable) -> Boolean,
    apply: suspend (List<FtutterTabRefreshResult>) -> Boolean,
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    /** Told once, also when the run is cancelled: the results it had were saved (or not) by then. */
    onEnd: (FtutterTabRefreshCount) -> Unit,
) {
    var failed = 0
    var notSaved = 0
    val pending = mutableListOf<FtutterTabRefreshResult>()
    suspend fun flush() {
        if (pending.isEmpty()) return
        val batch = pending.toList()
        pending.clear()
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { if (!apply(batch)) notSaved += batch.size }
    }
    // What was loaded is applied however the run ends, its failure kept with the run's own (flush is uncancellable).
    finallyCleaning({ try { flush() } finally { onEnd(FtutterTabRefreshCount(failed, notSaved)) } }) {
        targets.forEachIndexed { index, target ->
            onProgress(index, targets.size)
            val asked = answers.begin()
            try {
                pending += when (val got = fetch(target, asked)) {
                    is FtutterTabPage.Live -> FtutterTabRefreshResult.Loaded(target.boardId, target.threadId, asked, got.posts)
                    FtutterTabPage.SiteFallen -> FtutterTabRefreshResult.Fallen(target.boardId, target.threadId, asked)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                failed++
                if (isGone(error)) pending += FtutterTabRefreshResult.Fallen(target.boardId, target.threadId, asked)
            }
            if (pending.size >= FTUTTER_TAB_REFRESH_BATCH) flush()
        }
        onProgress(targets.size, targets.size)
    }
}

internal const val FTUTTER_TAB_REFRESH_BATCH = 10

internal class FtutterThreadMemory {
    private val pages = LinkedHashMap<String, ThreadPage>()
    private val refresh = mutableSetOf<String>()
    private val openings = LinkedHashMap<String, com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit>()
    /** Threads opened afresh (from the catalog, the history, a link), which start at the top when [FtutterExtension.OPEN_AT_TOP] is on. */
    private val atTop = mutableSetOf<String>()
    fun open(url: String, refreshOnOpen: Boolean, postCount: Int? = null, lastPostId: String? = null, startAtTop: Boolean = false) {
        if (refreshOnOpen) refresh += url else refresh -= url
        if (startAtTop) atTop += url else atTop -= url
        openings.remove(url)
        openings[url] = com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit().apply { initialize(postCount) { lastPostId } }
        while (openings.size > 12) openings.remove(openings.keys.first())
    }
    fun opening(url: String): com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit =
        openings.getOrPut(url) { com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit() }

    fun page(url: String): ThreadPage? = pages[url]
    fun takeRefresh(url: String): Boolean = refresh.remove(url)
    /** Whether this opening asked for the top; asked once, so coming back to the thread (from settings) keeps its place. */
    fun takeStartAtTop(url: String): Boolean = atTop.remove(url)
    fun put(url: String, page: ThreadPage) {
        pages.remove(url); pages[url] = page
        while (pages.size > 12) pages.remove(pages.keys.first())
    }
    fun remove(url: String) { pages.remove(url); refresh.remove(url); atTop.remove(url); openings.remove(url) }
}
