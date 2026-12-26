package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.ui.toshiaki.ARCHIVE_SILENCE_LIMIT_MILLIS
import com.valoser.futacha.shared.ui.toshiaki.ArchiveHttpStatusException
import com.valoser.futacha.shared.ui.toshiaki.askArchivesInTurn
import com.valoser.futacha.shared.ui.toshiaki.mergedArchiveCopy
import com.valoser.futacha.shared.network.statusCodeOrNull
import com.valoser.futacha.shared.classic.readSiteArchive
import com.valoser.futacha.shared.classic.siteArchivedThreadContent
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrl
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrlFromUrl
import com.valoser.futacha.shared.network.extractArchiveSearchScope
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.ui.toshiaki.buildCompatArchiveThreadCandidates
import com.valoser.futacha.shared.ui.toshiaki.fetchCompatArchiveThreadPage
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.SilenceLimitException
import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.ui.board.httpClient
internal data class ThreadArchiveFallbackPlan(
    val scope: ArchiveSearchScope?,
    val threadUrl: String?
)

internal fun buildThreadArchiveFallbackPlan(
    threadId: String,
    threadTitle: String?,
    boardUrl: String,
    threadUrlOverride: String?
): ThreadArchiveFallbackPlan {
    val sourceUrl = threadUrlOverride?.trim()?.takeIf { it.isNotBlank() } ?: boardUrl
    return ThreadArchiveFallbackPlan(
        scope = extractArchiveSearchScope(sourceUrl),
        threadUrl = threadUrlOverride
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { buildInqueuetArchiveThreadUrlFromUrl(it) }
            ?: buildInqueuetArchiveThreadUrl(boardUrl, threadId)
    )
}

/** The board's own archive is one place only, so it is given longer than one of several. */
private const val SITE_ARCHIVE_SILENCE_LIMIT_MILLIS = 8_000L

internal suspend fun performThreadArchiveFallback(
    httpClient: FutachaHttp?,
    repository: BoardRepository,
    threadId: String,
    threadTitle: String?,
    boardUrl: String,
    threadUrlOverride: String?,
    archiveSearchJson: Json,
    onSearchFailure: (String) -> Unit = {},
    onSuccessLog: (String) -> Unit = {}
): ArchiveFallbackOutcome {
    // The site's own archive first (あいもげ `snapshot.json`); Futaba repositories answer null and nothing changes.
    val siteArchive = withSilenceLimitOrNull(SITE_ARCHIVE_SILENCE_LIMIT_MILLIS) { readSiteArchive(repository, boardUrl, threadId) }
        ?: Result.failure(SilenceLimitException(SITE_ARCHIVE_SILENCE_LIMIT_MILLIS))
    siteArchive.getOrNull()?.let { content ->
        return ArchiveFallbackOutcome.Success(content.page, threadUrl = null, embeddedHtml = content.embeddedHtml)
    }
    // An archive that did not answer may have the thread: it is never counted as not having it.
    var unreached = siteArchive.exceptionOrNull()?.let(::archiveDidNotAnswer) == true
    fun nothingToAsk() = if (unreached) ArchiveFallbackOutcome.Unreached else ArchiveFallbackOutcome.NoMatch
    if (httpClient == null) return nothingToAsk()
    val plan = buildThreadArchiveFallbackPlan(
        threadId = threadId,
        threadTitle = threadTitle,
        boardUrl = boardUrl,
        threadUrlOverride = threadUrlOverride
    )
    val matchUrl = plan.threadUrl ?: return nothingToAsk()
    // The plan only produces validated inqueuet URLs. Recover the original
    // thread URL also when a previous load already switched to that archive.
    val archiveUrl = Url(matchUrl)
    val sourceUrl = "https://${archiveUrl.host.substringBefore('.')}.2chan.net${archiveUrl.encodedPath}"
    val answers = askArchivesInTurn(
        buildCompatArchiveThreadCandidates(sourceUrl), threadId, ARCHIVE_SILENCE_LIMIT_MILLIS, enough = { !it.isTruncated }
    ) { candidate ->
        if (candidate == matchUrl) withContext(AppDispatchers.io) { repository.getThreadContentByUrl(candidate) }
        else ThreadPageContent(fetchCompatArchiveThreadPage(httpClient, candidate))
    }
    answers.forEach { answer ->
        val error = answer.content.exceptionOrNull() ?: return@forEach
        if (archiveDidNotAnswer(error)) unreached = true
        onSearchFailure("アーカイブ取得失敗: ${answer.url} (${error.message})")
    }
    val merged = mergedArchiveCopy(answers)
        ?: return if (unreached) ArchiveFallbackOutcome.Unreached else ArchiveFallbackOutcome.NotFound
    val first = answers.first { it.content.isSuccess }
    onSuccessLog(buildArchiveRefreshSuccessLogMessage(threadId))
    return ArchiveFallbackOutcome.Success(
        page = merged,
        // Retry the live source on refresh. Third-party landing pages require the archive fetcher rather than the
        // regular parser.
        threadUrl = if (first.url == matchUrl) matchUrl else sourceUrl,
        embeddedHtml = first.content.getOrNull()?.embeddedHtml.orEmpty()
    )
}

/**
 * True when [error] says that an archive did not answer (no connection, a timeout, a server error or a refusal), so that
 * whether it has the thread is not known. A 404/410, and a page that came without the thread, are answers.
 */
internal fun archiveDidNotAnswer(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause }.take(16).toList()
    val status = causes.firstNotNullOfOrNull { (it as? ArchiveHttpStatusException)?.status } ?: error.statusCodeOrNull()
    if (status != null) return status != 404 && status != 410
    return causes.any { it is okio.IOException || it is com.valoser.futacha.shared.network.NetworkException }
}
