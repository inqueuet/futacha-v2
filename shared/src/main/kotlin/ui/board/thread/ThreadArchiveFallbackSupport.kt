package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.ui.toshiaki.ArchiveHttpStatusException
import com.valoser.futacha.shared.network.statusCodeOrNull
import com.valoser.futacha.shared.classic.readSiteArchive
import com.valoser.futacha.shared.model.ThreadPage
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
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource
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
    val siteArchive = readSiteArchive(repository, boardUrl, threadId)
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
    var partialContent: ThreadPageContent? = null
    var partialUrl: String? = null
    val candidates = buildCompatArchiveThreadCandidates(sourceUrl)
    // Reserve time for merging and returning a partial result within the outer timeout.
    val started = TimeSource.Monotonic.markNow()
    for ((index, candidate) in candidates.withIndex()) {
        val remainingMillis = ARCHIVE_FALLBACK_TIMEOUT_MS - 500L - started.elapsedNow().inWholeMilliseconds
        if (remainingMillis <= 0L) {
            unreached = true
            break
        }
        // Fast misses donate their unused budget to later providers (FTBucket needs three reads).
        val providerTimeout = (remainingMillis / (candidates.size - index)).coerceIn(1L, 4_000L)
        val content = try {
            withTimeoutOrNull(providerTimeout) {
                if (candidate == matchUrl) {
                    withContext(AppDispatchers.io) { repository.getThreadContentByUrl(candidate) }
                } else {
                    ThreadPageContent(fetchCompatArchiveThreadPage(httpClient, candidate))
                }.also {
                    require(it.page.posts.isNotEmpty() && it.page.threadId == threadId) {
                        "対象スレッドの本文を取得できませんでした"
                    }
                }
            }.also { if (it == null) unreached = true }
        } catch (e: CancellationException) {
            throw e
        } catch (error: Throwable) {
            if (archiveDidNotAnswer(error)) unreached = true
            onSearchFailure("アーカイブ取得失敗: $candidate (${error.message})")
            null
        }
        if (content != null) {
            val merged = partialContent?.let { previous ->
                previous.copy(page = withContext(AppDispatchers.parsing) {
                    com.valoser.futacha.shared.ui.toshiaki.mergeCompatThreadPages(previous.page, listOf(content.page))
                })
            } ?: content
            if (merged.page.isTruncated) {
                partialContent = merged
                if (partialUrl == null) partialUrl = if (candidate == matchUrl) matchUrl else sourceUrl
                continue
            }
            onSuccessLog(buildArchiveRefreshSuccessLogMessage(threadId))
            return ArchiveFallbackOutcome.Success(
                page = merged.page,
                // Retry the live source on refresh. Third-party landing pages
                // require the archive fetcher rather than the regular parser.
                threadUrl = if (candidate == matchUrl) matchUrl else sourceUrl,
                embeddedHtml = merged.embeddedHtml
            )
        }
    }
    partialContent?.let { partial -> return ArchiveFallbackOutcome.Success(partial.page,
        partialUrl ?: sourceUrl, partial.embeddedHtml) }
    return if (unreached) ArchiveFallbackOutcome.Unreached else ArchiveFallbackOutcome.NotFound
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
