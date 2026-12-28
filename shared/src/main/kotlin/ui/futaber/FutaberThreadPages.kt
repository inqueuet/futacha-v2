package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.futaber.futaberCompatThreadUrl
import com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.ui.board.ShownThreadPage
import com.valoser.futacha.shared.ui.board.fetchShownThreadPage
import com.valoser.futacha.shared.ui.board.thread.PageAdoption
import com.valoser.futacha.shared.ui.board.thread.resolveThreadLoadFallbackState
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.ui.board.thread.ThreadArchivesSilentException
import kotlinx.serialization.json.Json

/** What a page put on the screen is told to, as it is when the page comes. */
internal class FutaberPageListeners(
    val onPageLoaded: (List<Post>) -> Unit,
    val onLivePageConfirmed: () -> Unit,
    val onConfirmedGone: () -> Unit,
    val loadOfflineCopy: (suspend () -> ThreadPage?)?,
    val offlineNotice: String?,
    /** Keeps a page read from the board as the device's copy of the thread; null for a repository that is not the board. */
    val onKeepCopy: ((ThreadPage) -> Unit)? = null,
)

/**
 * The one way a page of the thread shown is loaded and put on the screen: the refreshes and the reading that waits for
 * new posts both come here. The page, whether the thread is up, what 「更新前に戻す」 goes back to and what the auto-save
 * keeps change together. (The reading had a loader of its own, which changed the page alone: its posts were not
 * auto-saved, a fallen thread still took actions, and its older answer replaced the page of a refresh.)
 *
 * It does not wait for the screen to be drawn: the reading goes on with the screen off.
 */
internal class FutaberThreadPages(
    private val threadLoad: FutaberThreadLoadState,
    private val board: BoardSummary,
    private val ref: FutaberThreadRef,
    private val repository: BoardRepository,
    private val archiveHttpClient: FutachaHttp?,
    private val archiveSearchJson: Json,
    private val autoSaver: FutaberThreadAutoSaver,
    private val newCount: FutaberNewCountNotice,
    private val listeners: () -> FutaberPageListeners,
) {
    /** A refresh (or the opening): it shows that it is loading, and why it failed. */
    @Suppress("TooGenericExceptionCaught") // whatever ends the load is told on the screen; a cancellation is rethrown
    suspend fun refresh(handed: Result<ThreadPageContent>?, automatic: Boolean) {
        val ticket = threadLoad.adoption.begin()
        threadLoad.load = threadLoad.load.copy(isLoading = true, errorMessage = null)
        try {
            val taken = fetch(automatic, handed?.getOrThrow()) { first -> showFirst(ticket, first) }
            val _ = putLive(ticket, taken) // an answer a newer page overtook is dropped
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            newCount.disarm()
            if (!putFallen(ticket, error) && !threadLoad.adoption.overtaken(ticket)) {
                threadLoad.liveConfirmed = false
                threadLoad.confirmedGone = false
                showCopyOrError(ticket, error)
            }
        }
        // Not when cancelled: the refresh that took over is loading.
        threadLoad.load = threadLoad.load.copy(isLoading = false)
    }

    /**
     * The posts of the thread as they are now, put on the screen as a refresh does; null when the thread has fallen.
     * A failed fetch is thrown: the reading asks again.
     */
    @Suppress("TooGenericExceptionCaught") // rethrown unless it says that the thread has fallen
    suspend fun postsForReading(): List<Post>? {
        val ticket = threadLoad.adoption.begin()
        try {
            // The probe is small; the page is asked for either way: a fallen thread is told, and looked up in the
            // archives, by the same code as for a refresh.
            val gone = repository.probeThread(futaberHistoryThreadUrl(board, ref.threadId)) == ThreadPresence.GONE
            if (gone && threadLoad.confirmedGone) return null
            val _ = putLive(ticket, fetch(automatic = false, handed = null, onFirstPage = null)) // a newer page is on the screen: that one is read
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (!putFallen(ticket, error)) throw error
        }
        return if (threadLoad.confirmedGone) null else threadLoad.load.page?.posts.orEmpty()
    }

    // A page the parser cut short, or one with fewer posts than the tabs of the other modes expect, is filled in
    // from the archives (only the shared repository does; others return it as it is).
    private suspend fun fetch(
        automatic: Boolean, handed: ThreadPageContent?, onFirstPage: (suspend (ThreadPage) -> Unit)?
    ): ShownThreadPage = fetchShownThreadPage(
        repository, board.url, ref.threadId, futaberCompatThreadUrl(board, ref.threadId), automatic, handed = handed,
        onFirstPage = onFirstPage
    )

    /** The page [showFirst] put on the screen: the whole one takes its place as if the screen had been empty. */
    private var firstShown: ThreadPage? = null

    /** With nothing on the screen, the posts the board gave are read while the archives are asked for the missing ones. */
    private fun showFirst(ticket: PageAdoption.Ticket, first: ThreadPage) {
        if (threadLoad.load.page != null || first.posts.isEmpty() || threadLoad.adoption.overtaken(ticket)) return
        firstShown = first
        threadLoad.load = threadLoad.load.copy(page = first)
        listeners().onPageLoaded(first.posts)
    }

    private suspend fun putLive(ticket: PageAdoption.Ticket, taken: ShownThreadPage): Boolean {
        val page = taken.content.page
        var before = threadLoad.load.page
        var changed = changes(before, page)
        while (before !== threadLoad.load.page) {
            before = threadLoad.load.page
            changed = changes(before, page)
        }
        // From here to the end nothing suspends: the page and all that goes with it change together.
        if (!threadLoad.adoption.adopt(ticket)) return false
        // あいもげ answers a fallen thread with its posts (ThreadPage.archived): shown as fallen, replies closed.
        val siteFallen = taken.siteFallen
        threadLoad.liveConfirmed = !siteFallen
        threadLoad.confirmedGone = siteFallen
        threadLoad.archiveNotice = if (siteFallen) "スレッドは落ちました" else null
        threadLoad.offlineCopyNotice = null
        // Only a load that changed the posts leaves something to go back to.
        if (changed && before !== firstShown) threadLoad.previousPage = before
        firstShown = null
        threadLoad.load = threadLoad.load.copy(page = page, errorMessage = null)
        newCount.onLivePage(page.posts.size)
        val told = listeners()
        told.onPageLoaded(page.posts)
        if (siteFallen) {
            newCount.disarm()
            told.onConfirmedGone()
        } else {
            told.onLivePageConfirmed()
            autoSaver.onLivePage(page)
            told.onKeepCopy?.invoke(page)
        }
        return true
    }

    /** Off the main thread: a long thread takes a moment to compare. A post changed without the count changing counts. */
    private suspend fun changes(shown: ThreadPage?, page: ThreadPage): Boolean =
        shown != null && withContext(AppDispatchers.parsing) { shown.posts != page.posts }

    /**
     * When [error] says the thread has fallen off the board (404/410): its state, and the page of the archives ふたちゃ and
     * としあき(仮) use. The page on screen is kept when none has it. False: [error] says something else.
     */
    private suspend fun putFallen(ticket: PageAdoption.Ticket, error: Throwable): Boolean {
        if (!resolveThreadLoadFallbackState(error, allowOfflineFallback = true).shouldTryArchiveFallback) return false
        if (!threadLoad.adoption.adopt(ticket)) return true
        threadLoad.liveConfirmed = false
        threadLoad.confirmedGone = true
        if (listeners().offlineNotice == null) listeners().onConfirmedGone()
        // The copy on the device first, with nothing on the screen: the archives take their time, or do not answer.
        val _ = showCopy(ticket, error, FUTABER_FALLEN_COPY_NOTICE)
        val archived = when (val answer = futaberArchivedThread(archiveHttpClient, repository, ref.threadId, board.url, archiveSearchJson)) {
            is ArchivedThreadAnswer.Found -> answer.copy
            // The next refresh asks them again either way.
            ArchivedThreadAnswer.None, ArchivedThreadAnswer.Unreached -> {
                if (threadLoad.offlineCopyNotice == null && !threadLoad.adoption.overtaken(ticket)) {
                    showError(if (answer == ArchivedThreadAnswer.Unreached) ThreadArchivesSilentException(error) else error)
                }
                return true
            }
        }
        val visible = threadLoad.load.page
        val visibleIsLocalCopy = threadLoad.offlineCopyNotice != null
        val page = withContext(AppDispatchers.parsing) { archived.over(visible, visibleIsLocalCopy) }
        // A load that began since answered: the thread is as that one says.
        if (threadLoad.adoption.overtaken(ticket)) return true
        threadLoad.archiveNotice = "スレッドは落ちました（過去ログから表示中）"
        threadLoad.offlineCopyNotice = null
        threadLoad.load = threadLoad.load.copy(page = page, errorMessage = null)
        listeners().onPageLoaded(page.posts)
        return true
    }

    /**
     * No connection, a timeout or a server error: with nothing on screen yet, the copy on the device is shown (as in
     * ふたちゃ); a page already on screen is kept as it is.
     */
    private suspend fun showCopyOrError(ticket: PageAdoption.Ticket, error: Throwable) {
        if (!showCopy(ticket, error, FUTABER_AUTO_SAVED_COPY_NOTICE) && !threadLoad.adoption.overtaken(ticket)) showError(error)
    }

    private fun showError(error: Throwable) {
        threadLoad.load = threadLoad.load.copy(errorMessage = futaberFriendlyLoadError(error, "スレッド"))
    }

    /** Whether the copy on the device was put on the screen, which had no page; read however long that takes. */
    private suspend fun showCopy(ticket: PageAdoption.Ticket, error: Throwable, notice: String): Boolean {
        if (threadLoad.load.page != null) return false
        if (!resolveThreadLoadFallbackState(error, allowOfflineFallback = true).shouldTryOfflineFallback) return false
        val copy = listeners().loadOfflineCopy?.let { read ->
            try {
                read()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) { // no copy: the failure of the load is told
                null
            }
        }
        if (copy == null || copy.posts.isEmpty() || threadLoad.adoption.overtaken(ticket) || threadLoad.load.page != null) return false
        threadLoad.offlineCopyNotice = notice
        threadLoad.load = threadLoad.load.copy(page = copy)
        return true
    }
}
