package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.isFallenSitePage
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.aimoge.withAimogeAutomaticFetch
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation

/**
 * A thread page as a screen of the frozen modes takes it: fetched (marked automatic when a timer asked), filled in from
 * the archives when the parser cut it short (only the shared repository does), and told fallen when the site answers a
 * fallen thread with its posts (あいもげ's [ThreadPage.archived]).
 *
 * Every fetch of a thread page by those modes' screens, read-aloud and bulk refreshes goes through [fetchShownThreadPage]
 * (`ThreadPageFetchArchitectureTest`). Before, ftutter's 「タブを全て更新」 fetched the raw page itself: a fallen あいもげ
 * thread was recorded alive, and its tab showed the page unfilled and unlinked.
 */
internal class ShownThreadPage(val content: ThreadPageContent, val siteFallen: Boolean) {
    val page: ThreadPage get() = content.page
}

internal suspend fun fetchShownThreadPage(
    repository: BoardRepository,
    boardUrl: String,
    threadId: String,
    /** The thread's address for the archives' supplement. */
    threadUrl: String,
    automatic: Boolean = false,
    /** A page fetched ahead (the catalog's opener) in place of a fetch. */
    handed: ThreadPageContent? = null,
    /**
     * Given the page as the site sent it when the archives are to be asked for more of it: a screen with nothing on it
     * shows it meanwhile (it waited up to some 8 seconds for archives that did not answer). Null: no screen waits.
     */
    onFirstPage: (suspend (ThreadPage) -> Unit)?,
): ShownThreadPage {
    val fetched = handed ?: if (automatic) {
        withAimogeAutomaticFetch { repository.getThreadContent(boardUrl, threadId) }
    } else {
        repository.getThreadContent(boardUrl, threadId)
    }
    val content = (repository as? FutachaSharedBoardRepository)?.let { shared ->
        // A supplement that fails leaves the page as fetched: the posts the site gave are still shown.
        runSuspendCatchingPreservingCancellation { shared.supplement(threadUrl, fetched) { onFirstPage?.invoke(fetched.page) } }.getOrElse { fetched }
    } ?: fetched
    return ShownThreadPage(content, content.page.isFallenSitePage())
}
