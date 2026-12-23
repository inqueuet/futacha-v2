@file:MustUseReturnValues

package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl

/**
 * [BoardRepository.getArchivedThreadContent] for a thread that is gone, or null (Futaba repositories answer null;
 * a failure is logged and treated as no copy so the existing fallback still runs).
 */
internal suspend fun siteArchivedThreadContent(repository: BoardRepository, boardUrl: String, threadId: String): ThreadPageContent? =
    readSiteArchive(repository, boardUrl, threadId).getOrNull()

/** The same, with why it could not be read: a site that did not answer is not one without the thread. */
internal suspend fun readSiteArchive(repository: BoardRepository, boardUrl: String, threadId: String): Result<ThreadPageContent?> =
    try {
        Result.success(repository.getArchivedThreadContent(boardUrl, threadId))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Logger.w("SiteArchive", "The site's archived copy could not be read: ${failure.message}")
        Result.failure(failure)
    }

/** The site-archive step of としあき(仮)'s thread loading: only for an あいもげ thread address, else null. */
internal fun classicSiteArchiveLoader(repository: BoardRepository, threadUrl: String): (suspend () -> ThreadPage?)? {
    val thread = canonicalizeSiteThreadUrl(threadUrl)?.takeIf { it.site == BoardSite.AIMOGE } ?: return null
    return { siteArchivedThreadContent(repository, thread.canonicalBoardUrl, thread.threadId)?.page }
}

/**
 * True when [page] is a thread that has fallen off (あいもげ answers fallen threads with their posts and
 * [ThreadPage.archived]); the screens then treat it as they treat a Futaba 404/410 and show 「落ちました」, keeping
 * the posts.
 */
fun ThreadPage.isFallenSitePage(): Boolean = archived
