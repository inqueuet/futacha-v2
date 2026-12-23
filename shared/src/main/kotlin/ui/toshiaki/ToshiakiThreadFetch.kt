@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.classic.isFallenSitePage
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrlFromUrl
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val TOSHIAKI_ARCHIVE_CANDIDATE_TIMEOUT_MILLIS = 4_000L
private val toshiakiThreadGoneHttpRegex = Regex("HTTP(?: error)?[${REGEX_SPACE}]+(?:404|410)(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
private val toshiakiSourceThreadIdRegex = Regex("""/res/(\p{Nd}+)\.html?""", RegexOption.IGNORE_CASE)

/** Identifies which network tier supplied a compatibility thread page. */
internal enum class ToshiakiThreadFetchSource {
    CACHE,
    PRIMARY,
    ARCHIVE,
    MERGED
}

internal data class ToshiakiThreadFetchResult(
    val page: ThreadPage,
    val source: ToshiakiThreadFetchSource,
    /**
     * True when the live board returned 404/410 and the page shown here came
     * from an archive.  The archive copy is still useful for viewing, but it
     * must not make the read-aloud poller believe that the live thread is
     * still active.
     */
    val primaryThreadGone: Boolean = false,
    val primaryThreadConfirmedAlive: Boolean = source == ToshiakiThreadFetchSource.PRIMARY
)

internal fun resolveCompatThreadDeadState(previouslyDead: Boolean, fetched: ToshiakiThreadFetchResult): Boolean =
    when {
        fetched.primaryThreadGone -> true
        fetched.primaryThreadConfirmedAlive -> false
        else -> previouslyDead
    }

internal fun shouldFetchCompatThread(
    manual: Boolean,
    refreshOnActivation: Boolean,
    cachedPostCount: Int
): Boolean = manual || refreshOnActivation || cachedPostCount <= 0

/**
 * Failure details are kept so the UI can retain the reference app-era 404/410 dead-thread behavior
 * even though the actual three-tier request sequence is shared and unit-testable.
 */
internal class ToshiakiThreadFetchException(
    val primaryFailure: Throwable?,
    val fallbackFailure: Throwable?
) : IllegalStateException(
    (primaryFailure ?: fallbackFailure)?.message ?: "thread load failed",
    primaryFailure ?: fallbackFailure
)

/**
 * A compatibility thread is considered gone only for an explicit 404/410.
 * In particular, a timeout or another transient network failure must not stop
 * hands-free read-aloud polling.
 */
internal fun isCompatThreadGoneFailure(failure: Throwable?): Boolean {
    var current = failure
    while (current != null) {
        if (current is NetworkException && current.statusCode in setOf(404, 410)) {
            return true
        }
        if (current.message.orEmpty().contains(toshiakiThreadGoneHttpRegex)) {
            return true
        }
        current = current.cause
    }
    return false
}

/**
 * Reads a thread from the configured cache first, then the live board, then the archive.
 * Cancellation is never converted into a fallback request: leaving a screen must stop all
 * network work immediately.
 */
internal const val TOSHIAKI_CACHE_FETCH_TIMEOUT_MILLIS = 4_000L

internal suspend fun loadCompatThreadWithFallback(
    sourceUrl: String,
    cacheEnabled: Boolean,
    cacheBaseUrl: String?,
    expectedReplyCount: Int? = null,
    archiveLoader: (suspend (String) -> ThreadPage)? = null,
    /** The site's own archived copy (あいもげ `snapshot.json`), tried first when the live thread is gone; null = none. */
    siteArchiveLoader: (suspend () -> ThreadPage?)? = null,
    loader: suspend (String) -> ThreadPage
): Result<ToshiakiThreadFetchResult> {
    suspend fun attempt(url: String): Result<ThreadPage> = try {
        Result.success(loader(url))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Result.failure(failure)
    }

    val cacheUrl = if (cacheEnabled) {
        buildCompatCacheThreadUrl(sourceUrl, cacheBaseUrl)
    } else {
        null
    }
    val cacheResult: Result<ThreadPage>? = cacheUrl
        ?.takeIf { it != sourceUrl }
        // A slow cache server must not hold the screen on "キャッシュサーバから読み込んでいます" until the whole
        // load times out: give it the same 4 s as the shared repository, then read the live board (may 1449261335).
        ?.let { url -> withTimeoutOrNull(TOSHIAKI_CACHE_FETCH_TIMEOUT_MILLIS) { attempt(url) } ?: Result.failure(
            IllegalStateException("キャッシュサーバーの応答がありません")
        ) }
    val cachedPage = cacheResult?.getOrNull()
    // A cache copy behind the count the catalog shows is stale: ask the live board as well (ふたばスレ 1447418590
    // No.1447421274), and keep what it says (toshiakiLiveOverStaleCache).
    val liveOverStaleCache = if (cachedPage != null && expectedReplyCount != null &&
        cachedPage.posts.size < expectedReplyCount + 1
    ) toshiakiLiveOverStaleCache(cachedPage, attempt(sourceUrl)) else null
    when (liveOverStaleCache) {
        is ToshiakiStaleCacheAnswer.Live -> return Result.success(liveOverStaleCache.result)
        is ToshiakiStaleCacheAnswer.Cache, null -> Unit
    }
    val cacheLiveness = (liveOverStaleCache as? ToshiakiStaleCacheAnswer.Cache)
    if (cachedPage != null) {
        val expectedPostCount = expectedReplyCount?.plus(1)
        val needsArchiveSupplement = archiveLoader != null && (
            cachedPage.isTruncated ||
                (expectedPostCount != null && cachedPage.posts.size < expectedPostCount)
            )
        if (needsArchiveSupplement) {
            val archivePages = loadArchivePages(sourceUrl, archiveLoader, cachedPage.threadId)
            val merged = withContext(AppDispatchers.parsing) {
                mergeCompatThreadPages(cachedPage, archivePages)
            }
            if (merged.posts.size > cachedPage.posts.size ||
                (cachedPage.isTruncated && !merged.isTruncated)
            ) {
                return Result.success(ToshiakiThreadFetchResult(
                    merged, ToshiakiThreadFetchSource.MERGED,
                    primaryThreadGone = cacheLiveness?.gone == true,
                    primaryThreadConfirmedAlive = cacheLiveness?.alive == true
                ))
            }
        }
        return Result.success(ToshiakiThreadFetchResult(
            cachedPage, ToshiakiThreadFetchSource.CACHE,
            primaryThreadGone = cacheLiveness?.gone == true,
            primaryThreadConfirmedAlive = cacheLiveness?.alive == true
        ))
    }

    val primaryResult = attempt(sourceUrl)
    if (primaryResult.isSuccess) {
        val primaryPage = primaryResult.getOrThrow()
        // あいもげ answers a fallen thread with its posts: kept, but the thread is treated as gone (replies closed).
        if (primaryPage.isFallenSitePage()) {
            return Result.success(ToshiakiThreadFetchResult(
                primaryPage, ToshiakiThreadFetchSource.PRIMARY, primaryThreadGone = true, primaryThreadConfirmedAlive = false
            ))
        }
        val expectedPostCount = expectedReplyCount?.plus(1)
        val needsArchiveSupplement = archiveLoader != null && (
            primaryPage.isTruncated ||
                (expectedPostCount != null && primaryPage.posts.size < expectedPostCount)
            )
        if (needsArchiveSupplement) {
            val archivePages = loadArchivePages(sourceUrl, archiveLoader, primaryPage.threadId)
            val merged = withContext(AppDispatchers.parsing) {
                mergeCompatThreadPages(primaryPage, archivePages)
            }
            if (merged.posts.size > primaryPage.posts.size ||
                (primaryPage.isTruncated && !merged.isTruncated)
            ) {
                return Result.success(ToshiakiThreadFetchResult(
                    merged, ToshiakiThreadFetchSource.MERGED, primaryThreadConfirmedAlive = true
                ))
            }
        }
        return Result.success(ToshiakiThreadFetchResult(primaryPage, ToshiakiThreadFetchSource.PRIMARY))
    }

    if (siteArchiveLoader != null && isCompatThreadGoneFailure(primaryResult.exceptionOrNull())) {
        val sitePage = try {
            siteArchiveLoader()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        if (sitePage != null) {
            return Result.success(ToshiakiThreadFetchResult(sitePage, ToshiakiThreadFetchSource.ARCHIVE, primaryThreadGone = true))
        }
    }

    // The archive provider is a separate fallback tier. A custom cache endpoint must not
    // accidentally replace it, otherwise a cache outage would skip the historical archive.
    val archiveResults = if (archiveLoader != null) {
        loadArchivePagesWithResults(sourceUrl, archiveLoader)
    } else {
        val archiveUrl = buildInqueuetArchiveThreadUrlFromUrl(sourceUrl)
        if (archiveUrl != null && archiveUrl != cacheUrl) {
            listOf(archiveUrl to attempt(archiveUrl).mapCatching { validateCompatArchiveThreadPage(sourceUrl, it) })
        } else {
            emptyList()
        }
    }
    val firstArchiveIndex = archiveResults.indexOfFirst { it.second.isSuccess }
    val archivedPage = archiveResults.getOrNull(firstArchiveIndex)?.second?.getOrNull()
    if (archivedPage != null) {
        val additionalPages = archiveResults.drop(firstArchiveIndex + 1)
            .mapNotNull { it.second.getOrNull() }
        val merged = if (additionalPages.isEmpty()) archivedPage else {
            withContext(AppDispatchers.parsing) {
                mergeCompatThreadPages(archivedPage, additionalPages)
            }
        }
        return Result.success(
            ToshiakiThreadFetchResult(
                page = merged,
                source = ToshiakiThreadFetchSource.ARCHIVE,
                primaryThreadGone = isCompatThreadGoneFailure(primaryResult.exceptionOrNull())
            )
        )
    }

    return Result.failure(
        ToshiakiThreadFetchException(
            primaryFailure = primaryResult.exceptionOrNull(),
            fallbackFailure = archiveResults.firstNotNullOfOrNull { it.second.exceptionOrNull() }
                ?: cacheResult?.exceptionOrNull()
        )
    )
}

/** What the live board said when it was asked because the cache's copy was behind the known count. */
internal sealed interface ToshiakiStaleCacheAnswer {
    /** The live page is shown: it has at least the cache's posts (newer deletions and bodies than the copy). */
    data class Live(val result: ToshiakiThreadFetchResult) : ToshiakiStaleCacheAnswer

    /** The cache's copy is shown, with what the live board said of the thread: gone (404/410, fallen) or alive. */
    data class Cache(val gone: Boolean, val alive: Boolean) : ToshiakiStaleCacheAnswer
}

/**
 * The live board's answer to a stale cache copy, never thrown away: a live page with at least the copy's posts is shown
 * (an equal count with a deletion is the live one); a shorter live page still says the thread is alive; 404/410 or a
 * fallen page says it is gone (the read-aloud stops); another failure says nothing. Before, only a longer live page was
 * kept: a gone thread stayed alive and a dead tab never came back.
 */
internal fun toshiakiLiveOverStaleCache(cached: ThreadPage, live: Result<ThreadPage>): ToshiakiStaleCacheAnswer {
    val page = live.getOrNull()
        ?: return ToshiakiStaleCacheAnswer.Cache(gone = isCompatThreadGoneFailure(live.exceptionOrNull()), alive = false)
    if (page.isFallenSitePage()) return ToshiakiStaleCacheAnswer.Cache(gone = true, alive = false)
    if (page.posts.size >= cached.posts.size) {
        return ToshiakiStaleCacheAnswer.Live(ToshiakiThreadFetchResult(page, ToshiakiThreadFetchSource.PRIMARY))
    }
    return ToshiakiStaleCacheAnswer.Cache(gone = false, alive = true)
}

/**
 * Archive pages used to supplement a cached/live page. An archive answer for a different
 * thread (redirect, wrong mapping) must never be merged into the source thread (C7),
 * mirroring FutachaSharedBoardRepository.supplement.
 */
private suspend fun loadArchivePages(
    sourceUrl: String,
    archiveLoader: suspend (String) -> ThreadPage,
    baseThreadId: String
): List<ThreadPage> {
    val expectedThreadId = toshiakiSourceThreadIdRegex.find(sourceUrl)?.groupValues?.getOrNull(1)
        ?: baseThreadId
    return loadArchivePagesWithResults(sourceUrl, archiveLoader)
        .mapNotNull { it.second.getOrNull() }
        .filter { it.threadId == expectedThreadId && it.posts.isNotEmpty() }
}

private fun validateCompatArchiveThreadPage(sourceUrl: String, page: ThreadPage): ThreadPage {
    val expected = toshiakiSourceThreadIdRegex.find(sourceUrl)?.groupValues?.getOrNull(1)
    require(expected == null || page.threadId == expected) { "過去ログのスレッド番号が一致しません" }
    return page
}

/**
 * Every archive candidate's answer, in the candidates' order. They are asked at the same time under one deadline for all
 * ([TOSHIAKI_ARCHIVE_CANDIDATE_TIMEOUT_MILLIS]), so the whole wait is that deadline whatever the number of candidates.
 * Before, each was waited for in turn (four candidates of may: up to 16 s, 12 s after the first had answered).
 */
private suspend fun loadArchivePagesWithResults(
    sourceUrl: String,
    archiveLoader: suspend (String) -> ThreadPage
): List<Pair<String, Result<ThreadPage>>> = coroutineScope {
    val candidates = buildCompatArchiveThreadCandidates(sourceUrl)
    val answers = arrayOfNulls<Result<ThreadPage>>(candidates.size)
    withTimeoutOrNull(TOSHIAKI_ARCHIVE_CANDIDATE_TIMEOUT_MILLIS) {
        candidates.mapIndexed { index, archiveUrl ->
            launch {
                answers[index] = try {
                    Result.success(validateCompatArchiveThreadPage(sourceUrl, archiveLoader(archiveUrl)))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Result.failure(failure)
                }
            }
        }.joinAll()
    }
    candidates.mapIndexed { index, archiveUrl ->
        archiveUrl to (answers[index] ?: Result.failure(IllegalStateException("archive candidate timeout")))
    }
}

/** How a thread screen loads as it opens: refreshed or not, and whether the cache server is passed by. */
internal data class ToshiakiOpenLoad(val refresh: Boolean, val bypassCache: Boolean)

/**
 * The load as a thread screen opens. After the person's own post it is refreshed from the live board: the cache server
 * has not seen the post, and its copy with the old count was taken as fresh (the post did not show).
 */
internal fun toshiakiOpenLoad(afterPost: Boolean, searchJump: Boolean, reloadOnOpen: Boolean): ToshiakiOpenLoad =
    ToshiakiOpenLoad(refresh = afterPost || searchJump || reloadOnOpen, bypassCache = afterPost)
