@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.bodyWithoutAddedLines
import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.ThreadSnapshotSave
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl
import com.valoser.futacha.shared.classic.classicSiteArchiveLoader
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicBoardDefaultText
import com.valoser.futacha.shared.classic.classicBoardDefaultNamePreferenceKey
import com.valoser.futacha.shared.classic.classicBoardDefaultSubjectPreferenceKey
import com.valoser.futacha.shared.classic.learnCompatBoardDefaultText
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.parser.extractFirstUsableTitleLine
import com.valoser.futacha.shared.classic.classicReplyCount
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.classic.shouldPreferLocalCompatSnapshot
import com.valoser.futacha.shared.classic.keepSeenRemovedCompatContent
import com.valoser.futacha.shared.classic.parseCompatThreadStatusFlags
import com.valoser.futacha.shared.classic.resolveCompatThreadUpdateNotices
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import com.valoser.futacha.shared.util.StateRef
// Whether a tab title is only a placeholder (a catalog count kept as the title, or `No.<id>`) the thread's own title replaces.
private fun toshiakiIsCatalogTitlePlaceholder(tab: ClassicTab, value: String, posts: List<ClassicPostSnapshot>): Boolean {
    val normalized = value.trim()
    if (com.valoser.futacha.shared.classic.isClassicPlaceholderTitle(normalized)) {
        return true
    }
    val numeric = normalized.toIntOrNull() ?: return false
    // Older catalog snapshots persisted the reply-count badge as the
    // title. Treat it as a placeholder when it matches either the
    // catalog count or the body count, including the OP-inclusive
    // representation used by some boards.
    return numeric == tab.replyCount ||
        numeric == posts.size ||
        numeric == (posts.size - 1).coerceAtLeast(0)
}

// A tab opened from a search of the replies kept the reply found as its name.
private fun toshiakiIsTitleOfAReply(title: String, posts: List<ClassicPostSnapshot>): Boolean {
    val opening = posts.firstOrNull()?.takeUnless { it.isDeleted || it.isIsolated } ?: return false
    fun text(post: ClassicPostSnapshot) = postBodyHtmlFor(bodyWithoutAddedLines(post.messageHtml), PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText()
    return com.valoser.futacha.shared.parser.isTitleOfAReply(
        title, listOf(text(opening), opening.subject), posts.asSequence().drop(1).map(::text)
    )
}

private suspend fun toshiakiInferThreadTitle(
    tab: ClassicTab,
    existingTitle: String,
    posts: List<ClassicPostSnapshot>
): String = withContext(AppDispatchers.parsing) {
    val catalogTitle = existingTitle.trim()
        .takeIf { it.isNotEmpty() && !toshiakiIsCatalogTitlePlaceholder(tab, it, posts) && !toshiakiIsTitleOfAReply(it, posts) }
    val opFirstLine = posts.firstOrNull()
        ?.messageHtml
        ?.let { postBodyHtmlFor(bodyWithoutAddedLines(it), PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText() }
        ?.let { extractFirstUsableTitleLine(it, keepJoiners = true) }
    catalogTitle ?: opFirstLine ?: existingTitle
}

internal suspend fun loadToshiakiThreadLocked(
    manual: Boolean, refreshOnActivation: Boolean, bypassCache: Boolean,
    archiveBaseUrl: String?,
    lasting: com.valoser.futacha.shared.ui.LastingWork,
    boardDefaultTextRef: StateRef<ClassicBoardDefaultText>,
    opening: ToshiakiThreadOpeningState,
    httpClient: FutachaHttp?,
    latestOwnPostNos: State<Set<String>>,
    loadMutex: Mutex,
    onArchiveReportEnqueued: (Int) -> Unit,
    preferences: Map<String, String>,
    readAloud: ToshiakiReadAloudState,
    repository: BoardRepository?,
    store: ClassicStore,
    tab: ClassicTab,
    tabs: List<ClassicTab>,
) {
    var error by opening.errorState
    var loading by opening.loadingState
    var snapshot by opening.snapshotState
    // When the load was asked for: a history row it makes is of a visit then, so a clear of all history made meanwhile
    // keeps the row away (the store refuses a new row visited before the clear).
    val askedAt = Clock.System.now().toEpochMilliseconds()
    loadMutex.withLock {
           // Initial, activation and manual loads all own the indicator while
           // they are running. In particular, a restarted LaunchedEffect must be
           // able to recover the initial state without relying on the default
           // value of `loading`.
           loading = true
           try {
               val cached = store.loadThreadSnapshot(tab.key)?.let { cachedSnapshot ->
                   withContext(AppDispatchers.parsing) { normalizeCompatThreadSnapshot(cachedSnapshot) }
               }?.takeIf { it.posts.isNotEmpty() }
               val previousSnapshot = snapshot?.takeIf { it.posts.isNotEmpty() }
                   ?: cached?.takeIf { it.posts.isNotEmpty() }
               // Keep the currently rendered copy while a refresh is in flight.
               // An empty/stale cache entry must not blank an otherwise valid thread.
               if (cached != null && (snapshot == null || snapshot?.posts.isNullOrEmpty())) {
                   snapshot = cached
               }
               // Cache/archive responses do not have a catalog row to seed the
               // OP thumbnail. Persist the first post's media so tabs and history
               // do not stay transparent after opening a cached/dead thread.
               var unstored = false
               if (tab.thumbnailUrl.isNullOrBlank()) {
                   unstored = !storedOrLogged(lasting, "the thread's thumbnail") {
                       toshiakiSnapshotThumbnail(cached, tab.threadNo)?.let { thumbnail ->
                           when (lasting.async { store.updateTabIfPresent(tab.key) { current ->
                               current.takeIf { it.thumbnailUrl.isNullOrBlank() }?.copy(thumbnailUrl = thumbnail)
                           } }.await()) {
                               // The history keeps its own row whether the tab is open or was closed meanwhile.
                               TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
                           }
                           store.upsertHistory(
                               ClassicHistoryEntry(
                                   canonicalUrl = tab.canonicalUrl,
                                   originalUrl = tab.originalUrl,
                                   boardKey = tab.boardKey,
                                   boardName = tab.boardName,
                                   threadNo = tab.threadNo,
                                   title = tab.title,
                                   thumbnailUrl = thumbnail,
                                   replyCount = tab.replyCount,
                                   contentUpdatedAtEpochMillis = tab.contentUpdatedAtEpochMillis,
                                   scrollAnchor = tab.scrollAnchor,
                                   lastVisitedEpochMillis = askedAt
                               )
                           )
                       }
                   }
               }
               // A tab restored from a snapshot may still carry the direct-link
               // fallback `No.<id>` even though its cached OP contains the real
               // subject.  Resolve it before deciding that no network refresh is
               // needed, otherwise a force-stop/relaunch keeps the wrong title
               // forever.
               if (cached != null && toshiakiIsCatalogTitlePlaceholder(tab, tab.title, cached.posts)) {
                   unstored = !storedOrLogged(lasting, "the thread's title") {
                       val inferredTitle = toshiakiInferThreadTitle(tab, tab.title, cached.posts)
                       if (inferredTitle != tab.title) {
                           when (lasting.async { store.updateTabIfPresent(tab.key) { current -> current.copy(title = inferredTitle) } }.await()) {
                               // The history keeps its own row whether the tab is open or was closed meanwhile.
                               TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
                           }
                           store.upsertHistory(
                               ClassicHistoryEntry(
                                   canonicalUrl = tab.canonicalUrl,
                                   originalUrl = tab.originalUrl,
                                   boardKey = tab.boardKey,
                                   boardName = tab.boardName,
                                   threadNo = tab.threadNo,
                                   title = inferredTitle,
                                   thumbnailUrl = tab.thumbnailUrl,
                                   replyCount = tab.replyCount,
                                   contentUpdatedAtEpochMillis = tab.contentUpdatedAtEpochMillis,
                                   scrollAnchor = tab.scrollAnchor,
                                   lastVisitedEpochMillis = askedAt
                               )
                           )
                       }
                   } || unstored
               }
               // A cached body is shown immediately, but a tab activation still
               // needs one live request. Otherwise returning from another thread
               // (or from the post screen) leaves this tab at its old reply count.
               if (shouldFetchCompatThread(manual, refreshOnActivation, cached?.posts?.size ?: 0)) {
                   loadToshiakiThreadLive(
                       manual = manual, bypassCache = bypassCache, archiveBaseUrl = archiveBaseUrl, lasting = lasting,
                       boardDefaultTextRef = boardDefaultTextRef, opening = opening, httpClient = httpClient,
                       latestOwnPostNos = latestOwnPostNos, onArchiveReportEnqueued = onArchiveReportEnqueued,
                       preferences = preferences, readAloud = readAloud, repository = repository, store = store,
                       tab = tab, cached = cached, previousSnapshot = previousSnapshot, askedAt = askedAt,
                   )
               }
               if (unstored && error == null) error = TOSHIAKI_THREAD_NOT_STORED_MESSAGE
           } catch (cancelled: CancellationException) {
               throw cancelled
           } catch (failure: Throwable) {
               // A malformed live page, cache payload, or media reference must
               // not terminate the Compose LaunchedEffect (and therefore the
               // whole activity) while opening a real board thread (#29).
               error = failure.toCompatUserMessage("スレッドを取得できませんでした")
           } finally {
               // Pull-to-refresh uses this state for the indicator and gesture lock.
               // Release it even when the request times out or fails.
               loading = false
           }
       } 
}

internal const val TOSHIAKI_THREAD_NOT_STORED_MESSAGE = "スレッドを表示していますが、端末に保存できませんでした"

/**
 * Runs a store write of a load on [lasting], to its end also when the screen goes; false when it failed (logged). The load
 * goes on: what was fetched is shown all the same.
 */
private suspend fun storedOrLogged(
    lasting: com.valoser.futacha.shared.ui.LastingWork,
    what: String,
    @com.valoser.futacha.shared.util.OutlivesTheScreen write: suspend () -> Unit,
): Boolean = lasting.async {
    com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { write() }
        .onFailure { Logger.e("CompatibilityThread", "Could not store $what", it) }
        .isSuccess
}.await()

// The live request of a load (the cache server, the origin and the archive), in a function of its own: a coroutine's
// body grows with each suspension and the variables it keeps, and one past 65,535 code units stops ART (the size
// check of the built reference app holds every method well below it).
private suspend fun loadToshiakiThreadLive(
    manual: Boolean, bypassCache: Boolean,
    archiveBaseUrl: String?,
    lasting: com.valoser.futacha.shared.ui.LastingWork,
    boardDefaultTextRef: StateRef<ClassicBoardDefaultText>,
    opening: ToshiakiThreadOpeningState,
    httpClient: FutachaHttp?,
    latestOwnPostNos: State<Set<String>>,
    onArchiveReportEnqueued: (Int) -> Unit,
    preferences: Map<String, String>,
    readAloud: ToshiakiReadAloudState,
    repository: BoardRepository?,
    store: ClassicStore,
    tab: ClassicTab,
    cached: ClassicThreadSnapshot?,
    previousSnapshot: ClassicThreadSnapshot?,
    askedAt: Long,
) {
    var boardDefaultText by boardDefaultTextRef
    var error by opening.errorState
    var manualRefreshNotice by opening.manualRefreshNoticeState
    var newReplyNotice by opening.newReplyNoticeState
    var openingLivePage by opening.openingLivePageState
    var openingLiveSnapshot by opening.openingLiveSnapshotState
    var ownReplyIncreases by opening.ownReplyIncreasesState
    var ownReplyNotice by opening.ownReplyNoticeState
    var readAloudThreadGone by readAloud.readAloudThreadGoneState
    var snapshot by opening.snapshotState
    var undoRefreshSnapshot by opening.undoRefreshSnapshotState
               val activeRepository = repository
               if (activeRepository == null) {
                   error = "通信機能を初期化できませんでした"
               } else {
                   val cacheEnabled = canUseCompatCacheServer(
                       settingEnabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON" && !bypassCache,
                       serverAvailable = toshiakiCacheServerAnswering(preferences),
                       sourceUrl = tab.originalUrl,
                       currentReplyCount = tab.replyCount,
                       responseThreshold = preferences[TOSHIAKI_CACHE_RESPONSE_THRESHOLD_KEY]
                           ?.toIntOrNull()
                           ?: DEFAULT_COMPAT_CACHE_RESPONSE_THRESHOLD
                   )
                   val fetchResult = try {
                       withSilenceLimitOrNull(TOSHIAKI_THREAD_LOAD_TIMEOUT_MILLIS) {
                           loadCompatThreadWithFallback(
                               sourceUrl = tab.originalUrl,
                               cacheEnabled = cacheEnabled,
                               cacheBaseUrl = archiveBaseUrl,
                               loader = activeRepository::getThreadByUrl,
                               expectedReplyCount = tab.replyCount,
                               archiveLoader = httpClient?.let { client ->
                                   { archiveUrl -> fetchCompatArchiveThreadPage(client, archiveUrl) }
                               },
                               siteArchiveLoader = classicSiteArchiveLoader(activeRepository, tab.originalUrl),
                               // With nothing on the screen yet, the posts in hand are read while the archives are
                               // asked. Only shown: the store, the counts and the notices wait for the whole page.
                               onFirstPage = { first ->
                                   if (snapshot?.posts.isNullOrEmpty() && first.posts.isNotEmpty()) {
                                       val early = withContext(AppDispatchers.parsing) {
                                           first.toCompatThreadSnapshot(tab.key, Clock.System.now().toEpochMilliseconds())
                                       }
                                       if (snapshot?.posts.isNullOrEmpty()) snapshot = early
                                   }
                               }
                           )
                       } ?: Result.failure(IllegalStateException("thread load timeout"))
                   } catch (cancelled: CancellationException) {
                       throw cancelled
                   }
                   val fetched = fetchResult.getOrNull()
                   val page = fetched?.page
                   val loadedFromCache = fetched?.source == ToshiakiThreadFetchSource.CACHE
                   val loadedFromArchive = fetched?.source == ToshiakiThreadFetchSource.ARCHIVE
                   val archiveSupplemented = fetched?.source == ToshiakiThreadFetchSource.MERGED
                   val primaryThreadGone = fetched?.let {
                       resolveCompatThreadDeadState(
                           store.tabs.first().firstOrNull { current -> current.key == tab.key }?.isDead ?: tab.isDead,
                           it
                       )
                   } ?: tab.isDead
                   if (page != null) {
                       val now = Clock.System.now().toEpochMilliseconds()
                       // A live thread can contain thousands of posts.  Mapping
                       // every post (including quote/media metadata) is pure
                       // parsing work and must not run on the Compose/main
                       // dispatcher, otherwise a catalog -> thread transition
                       // can look like an ANR on slower devices.
                       val newSnapshot = withContext(AppDispatchers.parsing) {
                           keepSeenRemovedCompatContent(
                               previous = snapshot ?: cached,
                               fetched = page.toCompatThreadSnapshot(tab.key, now),
                               serverDropsRemovedPosts = canonicalizeSiteThreadUrl(tab.originalUrl)?.site == BoardSite.AIMOGE
                           )
                       }
                       // The page came: it is shown whatever of it can be stored (a full disk, a thread longer than the store takes).
                       var unstored = false
                       if (!loadedFromArchive) {
                           val learnedDefaultText = withContext(AppDispatchers.parsing) {
                               learnCompatBoardDefaultText(boardDefaultText, newSnapshot.posts)
                           }
                           if (learnedDefaultText != boardDefaultText) {
                               boardDefaultText = learnedDefaultText
                               unstored = !storedOrLogged(lasting, "the board's default name and subject") {
                                   lasting.async {
                                       store.savePreference(
                                           classicBoardDefaultSubjectPreferenceKey(tab.boardKey),
                                           learnedDefaultText.defaultSubject
                                       )
                                       store.savePreference(
                                           classicBoardDefaultNamePreferenceKey(tab.boardKey),
                                           learnedDefaultText.defaultName
                                       )
                                   }.await()
                               }
                           }
                       }
                       // A direct thread URL has no catalog item from which to
                       // seed the subject, so it initially uses `No.<id>`.
                       // The legacy reference app replaces that fallback with the subject
                       // parsed from the thread header as soon as the body is
                       // loaded.  Keep the tab and history title in sync with
                       // that value so the top bar/back stack match catalog-open
                       // navigation as well.
                       // `ThreadPage.boardTitle` is the board header (e.g.
                       // 二次元裏＠ふたば), not the thread subject.  For a
                       // direct URL the old reference app uses the OP's first line as the
                       // title; catalog-open tabs already carry the catalog
                       // subject and must keep it.
                       val resolvedThreadTitle = toshiakiInferThreadTitle(tab, tab.title, newSnapshot.posts)
                       val visibleLocalSnapshot = snapshot?.takeIf { it.posts.isNotEmpty() }
                           ?: cached?.takeIf { it.posts.isNotEmpty() }
                       val preserveLocalSnapshot = shouldPreferLocalCompatSnapshot(
                           visibleLocalSnapshot, newSnapshot,
                           serverDropsRemovedPosts = canonicalizeSiteThreadUrl(tab.originalUrl)?.site == BoardSite.AIMOGE
                       )
                       // The tab gets the replies counted from the page (2026-12-15: the save wrote the number of
                       // posts, one more, until the tab write below put it right).
                       var saved: ThreadSnapshotSave? = null
                       var bodyUnstored = false
                       if (!preserveLocalSnapshot) {
                           bodyUnstored = !storedOrLogged(lasting, "the thread's body") {
                               saved = store.saveThreadSnapshot(newSnapshot, TabReplyCount.Counted(page.classicReplyCount()))
                           }
                       }
                       val committedRevision = when (val outcome = saved) {
                           null -> null
                           is ThreadSnapshotSave.Saved -> outcome.revision
                           // A newer body is stored: it is read back below.
                           is ThreadSnapshotSave.Stale -> null
                       }
                       val committed = committedRevision != null
                       val notices = resolveCompatThreadUpdateNotices(
                           previous = previousSnapshot,
                           fetched = newSnapshot,
                           manual = manual,
                           committed = committed,
                           primaryThreadGone = primaryThreadGone
                       )
                       snapshot = if (preserveLocalSnapshot) {
                           // A server-side cache may contain only the prefix it had fetched
                           // before the thread changed. Never replace a fuller device copy
                           // with that shorter response.
                           visibleLocalSnapshot ?: newSnapshot
                       } else if (committed || bodyUnstored) {
                           newSnapshot
                       } else {
                           // A slower request must not replace a newer committed revision.
                           store.loadThreadSnapshot(tab.key)?.let { committedSnapshot ->
                               withContext(AppDispatchers.parsing) {
                                   normalizeCompatThreadSnapshot(committedSnapshot)
                               }
                           } ?: snapshot
                       }
                       if (committed) {
                           if (manual && previousSnapshot != null && previousSnapshot.revision != newSnapshot.revision) {
                               undoRefreshSnapshot = previousSnapshot
                           }
                           newReplyNotice = notices.newReply
                           manualRefreshNotice = notices.manualRefresh
                           val increases = toshiakiOwnReplyIncreases(
                               previousSnapshot?.posts, newSnapshot.posts, latestOwnPostNos.value
                           )
                           ownReplyIncreases = increases
                           if (increases.isNotEmpty()) ownReplyNotice = increases
                       }
                       if (committed) {
                           openingLiveSnapshot = if (!loadedFromArchive && !archiveSupplemented && !primaryThreadGone && !page.isTruncated && page.quoteReferencesComplete) newSnapshot else null
                           openingLivePage = page.takeIf { openingLiveSnapshot != null }
                           val replyCount = page.classicReplyCount()
                           val statusFlags = parseCompatThreadStatusFlags(page.deletedNotice)
                           val thumbnailUrl = com.valoser.futacha.shared.ui.image.updatedHistoryThumbnailUrl(
                               tab.thumbnailUrl, toshiakiSnapshotThumbnail(newSnapshot, tab.threadNo)
                           )
                           // Applied to the stored tab, not the copy captured when this
                           // (up to 75 s) load started: a favourite toggled meanwhile must
                           // survive, and a tab closed meanwhile must stay closed.
                           unstored = !storedOrLogged(lasting, "the thread's tab and history") {
                               when (lasting.async { store.updateTabIfPresent(tab.key) { current ->
                                   current.copy(
                                       title = resolvedThreadTitle,
                                       thumbnailUrl = thumbnailUrl,
                                       replyCount = replyCount,
                                       checkedReplyCount = replyCount,
                                       contentUpdatedAtEpochMillis = now,
                                       // The revision the store kept (the same as now: the body's revision is its fetch time).
                                       snapshotRevision = checkNotNull(committedRevision),
                                       // An archive response can be valid even after
                                       // the live board has returned 404/410. Keep
                                       // that distinction for the tab and TTS poller.
                                       isDead = primaryThreadGone,
                                       isDeleted = if (loadedFromArchive) current.isDeleted else statusFlags.isDeleted,
                                       isIsolated = if (loadedFromArchive) current.isIsolated else statusFlags.isIsolated,
                                       isExploded = if (loadedFromArchive) current.isExploded else statusFlags.isAdminDeleted,
                                       isOld = loadedFromArchive || archiveSupplemented
                                   )
                               } }.await()) {
                                   // The history below keeps its own row whether the tab is open or was closed meanwhile.
                                   TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
                               }
                               store.upsertHistory(
                                   ClassicHistoryEntry(
                                       canonicalUrl = tab.canonicalUrl,
                                       originalUrl = tab.originalUrl,
                                       boardKey = tab.boardKey,
                                       boardName = tab.boardName,
                                       threadNo = tab.threadNo,
                                       title = resolvedThreadTitle,
                                       thumbnailUrl = thumbnailUrl,
                                       replyCount = replyCount,
                                       contentUpdatedAtEpochMillis = now,
                                       scrollAnchor = tab.scrollAnchor,
                                       lastVisitedEpochMillis = askedAt
                                   )
                               )
                           } || unstored
                       }
                       readAloudThreadGone = primaryThreadGone
                       // The switch is the store's, checked in the transaction that notes (not this load's copy of
                       // the settings, read before the fetch: turned off since, the thread was noted all the same).
                       val _ = storedOrLogged(lasting, "the archive report's note") {
                           com.valoser.futacha.shared.ui.board.enqueueViewedThreadArchiveReport(
                               store = store,
                               threadUrl = tab.originalUrl,
                               liveFetch = committed && !loadedFromArchive,
                               nowEpochMillis = now,
                               onEnqueued = onArchiveReportEnqueued,
                           )
                       }
                       error = when {
                           bodyUnstored || unstored -> TOSHIAKI_THREAD_NOT_STORED_MESSAGE
                           primaryThreadGone -> "スレッドは落ちました（過去ログから表示中）"
                           preserveLocalSnapshot -> "端末キャッシュを優先表示（サーバー側の本文が途中まで）"
                           loadedFromCache -> "キャッシュサーバーから表示中"
                           loadedFromArchive -> "過去ログから表示中"
                           archiveSupplemented -> "過去ログから不足レスを補完しました"
                           else -> null
                       }
                   } else {
                       val throwable = fetchResult.exceptionOrNull() ?: IllegalStateException("thread load failed")
                       error = throwable.toCompatUserMessage("スレッドを取得できませんでした")
                       val primaryFailure = (throwable as? ToshiakiThreadFetchException)?.primaryFailure
                       if (isCompatThreadGoneFailure(primaryFailure)) {
                           readAloudThreadGone = true
                           when (lasting.async { store.updateTabIfPresent(tab.key) { current ->
                               current.takeUnless(ClassicTab::isDead)?.copy(isDead = true)
                           } }.await()) {
                               // Marked, marked already, or closed meanwhile: nothing more to do for the tab.
                               TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
                           }
                       }
                   }
               }
}
