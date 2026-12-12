@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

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
internal suspend fun loadToshiakiThreadLocked(
    manual: Boolean, refreshOnActivation: Boolean, bypassCache: Boolean,
    archiveBaseUrl: String?,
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
    var boardDefaultText by boardDefaultTextRef
    var error by opening.errorState
    var loading by opening.loadingState
    var manualRefreshNotice by opening.manualRefreshNoticeState
    var newReplyNotice by opening.newReplyNoticeState
    var openingLivePage by opening.openingLivePageState
    var openingLiveSnapshot by opening.openingLiveSnapshotState
    var ownReplyIncreases by opening.ownReplyIncreasesState
    var ownReplyNotice by opening.ownReplyNoticeState
    var readAloudThreadGone by readAloud.readAloudThreadGoneState
    var snapshot by opening.snapshotState
    var undoRefreshSnapshot by opening.undoRefreshSnapshotState
    loadMutex.withLock {
           fun isCatalogTitlePlaceholder(value: String, posts: List<ClassicPostSnapshot>): Boolean {
               val normalized = value.trim()
               if (isCompatPlaceholderTabTitle(normalized)) {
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

           suspend fun inferThreadTitle(
               existingTitle: String,
               posts: List<ClassicPostSnapshot>
           ): String = withContext(AppDispatchers.parsing) {
               val catalogTitle = existingTitle.trim()
                   .takeIf { it.isNotEmpty() && !isCatalogTitlePlaceholder(it, posts) }
               val opFirstLine = posts.firstOrNull()
                   ?.messageHtml
                   ?.toCompatPlainText()
                   ?.let { extractFirstUsableTitleLine(it, keepJoiners = true) }
               catalogTitle ?: opFirstLine ?: existingTitle
           }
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
               if (tab.thumbnailUrl.isNullOrBlank()) {
                   toshiakiSnapshotThumbnail(cached, tab.threadNo)?.let { thumbnail ->
                       store.updateTabIfPresent(tab.key) { current ->
                           current.takeIf { it.thumbnailUrl.isNullOrBlank() }?.copy(thumbnailUrl = thumbnail)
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
                               scrollAnchor = tab.scrollAnchor
                           )
                       )
                   }
               }
               // A tab restored from a snapshot may still carry the direct-link
               // fallback `No.<id>` even though its cached OP contains the real
               // subject.  Resolve it before deciding that no network refresh is
               // needed, otherwise a force-stop/relaunch keeps the wrong title
               // forever.
               if (cached != null && isCatalogTitlePlaceholder(tab.title, cached.posts)) {
                   val inferredTitle = inferThreadTitle(tab.title, cached.posts)
                   if (inferredTitle != tab.title) {
                       store.updateTabIfPresent(tab.key) { current -> current.copy(title = inferredTitle) }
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
                               scrollAnchor = tab.scrollAnchor
                           )
                       )
                   }
               }
               // A cached body is shown immediately, but a tab activation still
               // needs one live request. Otherwise returning from another thread
               // (or from the post screen) leaves this tab at its old reply count.
               if (shouldFetchCompatThread(manual, refreshOnActivation, cached?.posts?.size ?: 0)) {
               val activeRepository = repository
               if (activeRepository == null) {
                   error = "通信機能を初期化できませんでした"
               } else {
                   val cacheEnabled = canUseCompatCacheServer(
                       settingEnabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON" && !bypassCache,
                       serverAvailable = preferences[TOSHIAKI_CACHE_AVAILABLE_KEY] == "ON",
                       sourceUrl = tab.originalUrl,
                       currentReplyCount = tab.replyCount,
                       responseThreshold = preferences[TOSHIAKI_CACHE_RESPONSE_THRESHOLD_KEY]
                           ?.toIntOrNull()
                           ?: DEFAULT_COMPAT_CACHE_RESPONSE_THRESHOLD
                   )
                   val fetchResult = try {
                       withTimeoutOrNull(TOSHIAKI_THREAD_LOAD_TIMEOUT_MILLIS) {
                           loadCompatThreadWithFallback(
                               sourceUrl = tab.originalUrl,
                               cacheEnabled = cacheEnabled,
                               cacheBaseUrl = archiveBaseUrl,
                               loader = activeRepository::getThreadByUrl,
                               expectedReplyCount = tab.replyCount,
                               archiveLoader = httpClient?.let { client ->
                                   { archiveUrl -> fetchCompatArchiveThreadPage(client, archiveUrl) }
                               },
                               siteArchiveLoader = classicSiteArchiveLoader(activeRepository, tab.originalUrl)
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
                       if (!loadedFromArchive) {
                           val learnedDefaultText = withContext(AppDispatchers.parsing) {
                               learnCompatBoardDefaultText(boardDefaultText, newSnapshot.posts)
                           }
                           if (learnedDefaultText != boardDefaultText) {
                               boardDefaultText = learnedDefaultText
                               store.savePreference(
                                   classicBoardDefaultSubjectPreferenceKey(tab.boardKey),
                                   learnedDefaultText.defaultSubject
                               )
                               store.savePreference(
                                   classicBoardDefaultNamePreferenceKey(tab.boardKey),
                                   learnedDefaultText.defaultName
                               )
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
                       val resolvedThreadTitle = inferThreadTitle(tab.title, newSnapshot.posts)
                       val visibleLocalSnapshot = snapshot?.takeIf { it.posts.isNotEmpty() }
                           ?: cached?.takeIf { it.posts.isNotEmpty() }
                       val preserveLocalSnapshot = shouldPreferLocalCompatSnapshot(
                           visibleLocalSnapshot, newSnapshot,
                           serverDropsRemovedPosts = canonicalizeSiteThreadUrl(tab.originalUrl)?.site == BoardSite.AIMOGE
                       )
                       val committed = !preserveLocalSnapshot && store.saveThreadSnapshot(newSnapshot)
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
                       } else if (committed) {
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
                           store.updateTabIfPresent(tab.key) { current ->
                               current.copy(
                                   title = resolvedThreadTitle,
                                   thumbnailUrl = thumbnailUrl,
                                   replyCount = replyCount,
                                   checkedReplyCount = replyCount,
                                   contentUpdatedAtEpochMillis = now,
                                   snapshotRevision = now,
                                   // An archive response can be valid even after
                                   // the live board has returned 404/410. Keep
                                   // that distinction for the tab and TTS poller.
                                   isDead = primaryThreadGone,
                                   isDeleted = if (loadedFromArchive) current.isDeleted else statusFlags.isDeleted,
                                   isIsolated = if (loadedFromArchive) current.isIsolated else statusFlags.isIsolated,
                                   isExploded = if (loadedFromArchive) current.isExploded else statusFlags.isAdminDeleted,
                                   isOld = loadedFromArchive || archiveSupplemented
                               )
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
                                   scrollAnchor = tab.scrollAnchor
                               )
                           )
                       }
                       readAloudThreadGone = primaryThreadGone
                       if (
                           committed && !loadedFromArchive &&
                           preferences[com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY] == "ON"
                       ) {
                           runSuspendCatchingPreservingCancellation {
                               store.enqueueArchiveReport(tab.originalUrl, now)
                           }
                               .onSuccess { queued ->
                                   if (queued.inserted || queued.sendableCount > 0) {
                                       onArchiveReportEnqueued(queued.dueCount)
                                   }
                               }
                       }
                       error = when {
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
                           store.updateTabIfPresent(tab.key) { current ->
                               current.takeUnless(ClassicTab::isDead)?.copy(isDead = true)
                           }
                       }
                   }
               }
           }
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
