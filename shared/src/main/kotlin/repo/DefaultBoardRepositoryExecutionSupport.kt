package com.valoser.futacha.shared.repo

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.network.HttpBoardApiPostingFailureKind
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.network.classifyHttpBoardApiPostingFailure
import com.valoser.futacha.shared.network.extractHttpBoardApiPostingWaitSeconds
import com.valoser.futacha.shared.network.formatHttpBoardApiPostingWaitLabel
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.Waited
import com.valoser.futacha.shared.util.withLockWithin
import com.valoser.futacha.shared.util.withPermitWithin
import com.valoser.futacha.shared.util.isWithinEpochInterval
import com.valoser.futacha.shared.util.safeEpochElapsedMillis
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

private const val DEFAULT_BOARD_REPOSITORY_POSTTIME_INFERRED_WAIT_SECONDS = 3600L
internal const val DEFAULT_BOARD_REPOSITORY_COOKIE_SETUP_FAILURE_TTL_MILLIS = 60_000L

/**
 * How long a request that does not depend on the catalog layout waits for
 * another caller's in-flight cookie setup before proceeding without it. The
 * setup can take ~70 s (two 35 s attempts) on a bad line.
 */
internal const val DEFAULT_BOARD_REPOSITORY_COOKIE_SETUP_WAIT_MILLIS = 1_000L

/** [unfinished]: as [DefaultBoardRepositoryHelperFetchResult.unfinished]. */
internal data class DefaultBoardRepositoryOpImageFetchResult(
    val url: String?,
    val unfinished: Boolean = false
)

/**
 * A helper lookup's answer. [unfinished] is true when it did not finish: no permit in time, over its time, or the read
 * failed (after the auth retry around it had its turn: the read lets its failure through, so a cookie gone stale is set
 * up again instead of being taken for "none").
 */
internal data class DefaultBoardRepositoryHelperFetchResult<T>(
    val value: T?,
    val unfinished: Boolean
)

internal data class DefaultBoardRepositoryBoardInitLock(
    val mutex: Mutex,
    var holders: Int = 0
)

internal data class DefaultBoardRepositoryCookieSetupFailure(
    val recordedAtMillis: Long
)

internal suspend fun initializeDefaultBoardRepositoryCookies(
    board: String,
    logTag: String,
    initializedBoards: MutableSet<String>,
    cookieRepository: CookieRepository?,
    boardInitMutex: kotlinx.coroutines.sync.Mutex,
    boardInitializationMutexes: MutableMap<String, DefaultBoardRepositoryBoardInitLock> = mutableMapOf(),
    cookieSetupFailures: MutableMap<String, DefaultBoardRepositoryCookieSetupFailure> = mutableMapOf(),
    forceSetup: Boolean = false,
    requireSetup: suspend () -> Boolean = { false },
    onSetupCompleted: suspend () -> Unit = {},
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    negativeCacheTtlMillis: Long = DEFAULT_BOARD_REPOSITORY_COOKIE_SETUP_FAILURE_TTL_MILLIS,
    /**
     * True for callers whose [requireSetup] can only be false (requests that do
     * not depend on the catalog layout). They skip the per-board lock when the
     * board is already usable, so a catalog re-setup in flight does not hold
     * thread loads, replies or deletions behind its network call.
     */
    layoutIndependent: Boolean = false,
    /** For [layoutIndependent] callers without [forceSetup]: bound on waiting for another caller's setup. */
    maxSetupWaitMillis: Long = DEFAULT_BOARD_REPOSITORY_COOKIE_SETUP_WAIT_MILLIS,
    fetchCatalogSetup: suspend (String) -> Unit
) {
    if (layoutIndependent && !resolveDefaultBoardRepositoryCookieInitializationState(
            initializedBoards = initializedBoards,
            board = board,
            cookieRepository = cookieRepository,
            boardInitMutex = boardInitMutex,
            requireSetup = false
        )
    ) {
        return
    }
    val boardInitializationLock = boardInitMutex.withLock {
        val entry = boardInitializationMutexes.getOrPut(board) {
            DefaultBoardRepositoryBoardInitLock(Mutex())
        }
        entry.holders += 1
        entry
    }

    try {
        val mutex = boardInitializationLock.mutex
        if (layoutIndependent && !forceSetup) {
            // Only waits for a setup in flight to end: the lock is given back at once.
            if (mutex.withLockWithin(maxSetupWaitMillis) {} == Waited.GaveUp) {
                Logger.w(logTag, "Cookie setup for board $board is still running; continuing without waiting")
                return
            }
            // The in-flight setup normally made the board usable meanwhile.
            if (!resolveDefaultBoardRepositoryCookieInitializationState(
                    initializedBoards = initializedBoards,
                    board = board,
                    cookieRepository = cookieRepository,
                    boardInitMutex = boardInitMutex,
                    requireSetup = false
                )
            ) {
                return
            }
        }
        mutex.withLock {
            val setupRequired = requireSetup()
            val shouldInitialize = resolveDefaultBoardRepositoryCookieInitializationState(
                initializedBoards = initializedBoards,
                board = board,
                cookieRepository = cookieRepository,
                boardInitMutex = boardInitMutex,
                requireSetup = setupRequired
            )
            if (!shouldInitialize) return

            if (!setupRequired && hasDefaultBoardRepositoryCookies(cookieRepository, board)) {
                // The failure map is shared across boards and also touched by the
                // repository under boardInitMutex; the per-board lock alone lets two
                // boards mutate the same HashMap concurrently.
                boardInitMutex.withLock { cookieSetupFailures.remove(board) }
                Logger.d(logTag, "Skipping catalog setup for board $board (existing cookies found)")
                onSetupCompleted()
                return
            }

            if (!forceSetup && shouldSkipDefaultBoardRepositoryCookieSetup(
                    failure = boardInitMutex.withLock { cookieSetupFailures[board] },
                    nowMillis = nowMillis,
                    negativeCacheTtlMillis = negativeCacheTtlMillis
                )
            ) {
                return
            }

            var fetchedSetup = false
            try {
                fetchCatalogSetup(board)
                fetchedSetup = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(logTag, "Failed to initialize cookies for board $board", e)
            }

            val hasCookies = hasDefaultBoardRepositoryCookies(cookieRepository, board)
            // A setup that was asked for and failed is not done because older cookies are there: the layout stayed unset
            // (a catalog cut at about 300 threads) for as long as the app ran.
            val setupCompleted = (hasCookies || cookieRepository == null) && (fetchedSetup || (hasCookies && !setupRequired))
            if (setupCompleted) {
                boardInitMutex.withLock { cookieSetupFailures.remove(board) }
                markDefaultBoardRepositoryBoardInitialized(
                    initializedBoards = initializedBoards,
                    board = board,
                    boardInitMutex = boardInitMutex
                )
                onSetupCompleted()
            } else {
                boardInitMutex.withLock {
                    cookieSetupFailures[board] = DefaultBoardRepositoryCookieSetupFailure(nowMillis)
                }
                Logger.w(logTag, "Cookie initialization incomplete for board $board; will retry on next request")
            }
        }
    } finally {
        withContext(NonCancellable) {
            boardInitMutex.withLock {
                val current = boardInitializationMutexes[board]
                if (current === boardInitializationLock) {
                    current.holders -= 1
                    if (current.holders <= 0) {
                        boardInitializationMutexes.remove(board)
                    }
                }
            }
        }
    }
}

internal suspend fun <T> withDefaultBoardRepositoryAuthRetry(
    board: String,
    logTag: String,
    ensureCookiesInitialized: suspend (String, Boolean) -> Unit,
    invalidateCookies: suspend (String) -> Unit,
    refreshLimiter: DefaultBoardRepositoryAuthRefreshLimiter? = null,
    block: suspend () -> T
): T {
    val firstError = try {
        ensureCookiesInitialized(board, false)
        return block().also { refreshLimiter?.clear(board) }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        if (!isDefaultBoardRepositoryLikelyCookieAuthFailure(e)) throw e
        e
    }
    if (refreshLimiter != null && !refreshLimiter.mayRefresh(board)) {
        // The last fresh setup did not cure this board's auth error.
        Logger.w(logTag, "Operation failed for board $board; cookie refresh is cooling down: ${firstError.message}")
        throw firstError
    }
    Logger.w(logTag, "Operation failed for board $board, retrying with fresh cookies: ${firstError.message}")
    invalidateCookies(board)
    ensureCookiesInitialized(board, true)
    return try {
        block().also { refreshLimiter?.clear(board) }
    } catch (e: Exception) {
        if (e !is CancellationException && isDefaultBoardRepositoryLikelyCookieAuthFailure(e)) {
            refreshLimiter?.recordUnresolved(board)
        }
        throw e
    }
}

internal suspend fun <T> runDefaultBoardRepositoryWithInitializedCookies(
    board: String,
    cookieRepository: CookieRepository?,
    ensureCookiesInitialized: suspend (String, Boolean) -> Unit,
    block: suspend () -> T
): T {
    ensureCookiesInitialized(board, true)
    // As a post: the cookies the site hands out with a refusal are the ones the next try needs. Dropped, every try was
    // refused for the same reason. Not `?.commitEvenOnFailure { } ?: block()`: a block whose result is null would run a
    // second time.
    return if (cookieRepository != null) cookieRepository.commitEvenOnFailure { block() } else block()
}

internal suspend fun <T> runDefaultBoardRepositoryPostingWithInitializedCookies(
    board: String,
    cookieRepository: CookieRepository?,
    ensureCookiesInitialized: suspend (String, Boolean) -> Unit,
    block: suspend () -> T
): T {
    val exec: suspend () -> T = {
        ensureCookiesInitialized(board, true)
        block()
    }
    return try {
        // Not `?.commitEvenOnFailure { } ?: exec()`: a post whose result is null would be sent a second time
        // (audit 2026-12-08 S18-01).
        if (cookieRepository != null) cookieRepository.commitEvenOnFailure { exec() } else exec()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        throw enrichDefaultBoardRepositoryPostingFailureWithPosttimeEstimate(
            board = board,
            cookieRepository = cookieRepository,
            error = e
        )
    }
}

internal fun shouldSkipDefaultBoardRepositoryCookieSetup(
    failure: DefaultBoardRepositoryCookieSetupFailure?,
    nowMillis: Long,
    negativeCacheTtlMillis: Long
): Boolean {
    val recordedAtMillis = failure?.recordedAtMillis ?: return false
    return isWithinEpochInterval(
        nowMillis = nowMillis,
        startedAtMillis = recordedAtMillis,
        intervalMillis = negativeCacheTtlMillis.coerceAtLeast(1L) - 1L
    )
}

@OptIn(ExperimentalTime::class)
internal suspend fun enrichDefaultBoardRepositoryPostingFailureWithPosttimeEstimate(
    board: String,
    cookieRepository: CookieRepository?,
    error: Exception,
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    inferredWaitSeconds: Long = DEFAULT_BOARD_REPOSITORY_POSTTIME_INFERRED_WAIT_SECONDS
): Exception {
    val networkError = error as? NetworkException ?: return error
    val message = networkError.message?.trim().orEmpty()
    if (message.isEmpty()) return error
    if (extractHttpBoardApiPostingWaitSeconds(message) != null) return error
    if (classifyHttpBoardApiPostingFailure(message) != HttpBoardApiPostingFailureKind.IP_RESTRICTION) {
        return error
    }
    val posttimeMillis = resolveDefaultBoardRepositoryPosttimeMillis(
        board = board,
        cookieRepository = cookieRepository
    ) ?: return error
    val elapsedSeconds = safeEpochElapsedMillis(nowMillis, posttimeMillis) / 1000L
    val remainingSeconds = inferredWaitSeconds - elapsedSeconds
    if (remainingSeconds <= 0L) {
        return NetworkException(
            message = "$message 1時間の推定待機時間を過ぎましたが、サーバーの制限が続いています。" +
                "保存済み情報は削除せず、サーバー応答を確認してください",
            statusCode = networkError.statusCode,
            cause = networkError
        )
    }
    val waitLabel = formatHttpBoardApiPostingWaitLabel(remainingSeconds)
    val guidance = "あと約${waitLabel}投稿できない可能性があります。" +
        "1時間基準の推定です。保存済み情報は削除せず、そのままお待ちください"
    return NetworkException(
        message = "$message $guidance",
        statusCode = networkError.statusCode,
        cause = networkError
    )
}

private suspend fun resolveDefaultBoardRepositoryPosttimeMillis(
    board: String,
    cookieRepository: CookieRepository?
): Long? {
    if (cookieRepository == null) return null
    val boardUrl = runCatching { Url(board) }.getOrNull()
    return cookieRepository.requestCookies()
        .asSequence()
        .filter { it.name == "posttime" }
        .filter { boardUrl == null || it.matchesDefaultBoardRepositoryCookieScope(boardUrl) }
        .mapNotNull { it.value.toLongOrNull() }
        .maxOrNull()
}

private fun StoredCookie.matchesDefaultBoardRepositoryCookieScope(url: Url): Boolean {
    val host = url.host.lowercase()
    val cookieDomain = domain.lowercase().removePrefix(".")
    val domainMatches = host == cookieDomain || host.endsWith(".$cookieDomain")
    if (!domainMatches) return false
    val requestPath = url.encodedPath.ifBlank { "/" }
    return path == "/" || requestPath.startsWith(path)
}

internal suspend fun fetchDefaultBoardRepositoryOpImageWithPermit(
    semaphoreTimeoutMillis: Long,
    fetchTimeoutMillis: Long,
    semaphore: Semaphore,
    fetch: suspend () -> String?
): DefaultBoardRepositoryOpImageFetchResult {
    val fetchResult = runDefaultBoardRepositoryHelperWithPermit(
        semaphoreTimeoutMillis = semaphoreTimeoutMillis,
        fetchTimeoutMillis = fetchTimeoutMillis,
        semaphore = semaphore,
        fetch = fetch
    )
    return DefaultBoardRepositoryOpImageFetchResult(
        url = fetchResult.value,
        unfinished = fetchResult.unfinished
    )
}

internal suspend fun <T> runDefaultBoardRepositoryHelperWithPermit(
    semaphoreTimeoutMillis: Long,
    fetchTimeoutMillis: Long,
    semaphore: Semaphore,
    fetch: suspend () -> T?
): DefaultBoardRepositoryHelperFetchResult<T> {
    // A sub-millisecond/single-millisecond timeout can expire while a
    // dispatcher hop is still starting the request, so the request body is
    // never entered at all. That makes cancellation timing observable as a
    // missing network attempt and causes unstable retry/cache behavior. Keep
    // the caller's timeout semantics while allowing a small scheduling window.
    val effectiveFetchTimeoutMillis = fetchTimeoutMillis.coerceAtLeast(25L)
    val waited = semaphore.withPermitWithin(semaphoreTimeoutMillis) {
        var completed = false
        val value = withSilenceLimitOrNull(effectiveFetchTimeoutMillis) {
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { fetch() }
                .onSuccess { completed = true }
                .onFailure { failure -> Logger.w("DefaultBoardRepository", "A thread head lookup failed: ${failure.message}") }
                .getOrNull()
        }
        DefaultBoardRepositoryHelperFetchResult(
            value = value,
            unfinished = !completed
        )
    }
    return when (waited) {
        is Waited.Ran -> waited.value
        Waited.GaveUp -> DefaultBoardRepositoryHelperFetchResult(value = null, unfinished = true)
    }
}

internal suspend fun resolveDefaultBoardRepositoryOpImageUrl(
    fetchThreadHead: suspend () -> String,
    extractOpImageUrl: suspend (String) -> String?
): String? {
    // A failed read goes on: the auth retry around the lookup must see it, and the permit helper answers it as unfinished.
    val snippet = fetchThreadHead()
    return extractOpImageUrl(snippet)
}
