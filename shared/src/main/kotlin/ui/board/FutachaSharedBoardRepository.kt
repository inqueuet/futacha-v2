package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.boardSiteOf
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey

@Composable
internal fun rememberFutachaSharedRepository(repository: BoardRepository): BoardRepository {
    val features = LocalFutachaSharedFeatures.current
    return remember(repository, features?.store, features?.httpClient) {
        // An opened MHT file is the page itself: no shared cache or supplement in front of it (re-audit M30).
        if (features == null || repository is FutachaStaticThreadRepository) repository else FutachaSharedBoardRepository(repository, features.store, features.httpClient, features.catalogCache, entryRefreshOffered = true)
    }
}

private val SUPPLEMENT_SOURCE_THREAD_ID_REGEX = Regex("""/res/(\p{Nd}+)\.html?""", RegexOption.IGNORE_CASE)

/** Reads common preferences at the start of each request; no profile-specific copy is stored. */
internal class FutachaSharedBoardRepository(
    private val delegate: BoardRepository,
    private val store: ClassicStore,
    private val httpClient: FutachaHttp?,
    private val catalogCache: FutachaCatalogMemoryCache = FutachaCatalogMemoryCache(),
    /** Whether the mode shows 「板一覧から開いた時だけ更新して先頭へ」 (ふたちゃ alone): the others never follow a value set there. */
    private val entryRefreshOffered: Boolean
) : BoardRepository by delegate {
    override suspend fun getCatalogFetchSettings(): CatalogFetchSettings =
        classicCatalogFetchSettingsFromPreferences(store.preferences.first()) ?: delegate.getCatalogFetchSettings()

    /**
     * あいもげ boards go straight to [delegate]: no cache server, supplement, Futaba address or cxyl (AM-B4). The
     * Futaba paths below are left exactly as they were.
     */
    /** A site of its own is read from itself alone: no Futaba catalog settings, cache server or archive. */
    private fun isAnotherSite(url: String): Boolean = boardSiteOf(url) != BoardSite.FUTABA

    private val catalogMutex = Mutex()
    private val openedCatalogs = mutableSetOf<String>()
    override suspend fun getThread(board: String, threadId: String): ThreadPage = getThreadContent(board, threadId).page
    override suspend fun getThreadByUrl(threadUrl: String): ThreadPage = getThreadContentByUrl(threadUrl).page
    override suspend fun getCatalogPage(board: String, mode: CatalogMode): CatalogPageContent {
        if (isAnotherSite(board)) return delegate.getCatalogPage(board, mode)
        val preferences = store.preferences.first()
        val cacheKey = "$board|$mode"
        val firstOpen = catalogMutex.withLock { openedCatalogs.add(cacheKey) }
        // 「板一覧から開いた時だけ更新して先頭へ」：coming back from a thread keeps the list without asking here at all.
        val reloadSetting = if (entryRefreshOffered && preferences.classicPreferenceValue("catalog", TOSHIAKI_CATALOG_ENTRY_REFRESH_KEY) == "ON") "ON"
            else preferences.classicPreferenceValue("catalog", "catalogOpenWithReload")
        if (firstOpen && reloadSetting != "ON") {
            // Returning within this session reuses the list the user just saw.
            catalogCache.get(cacheKey)?.let { return it }
        }
        // A disk snapshot can be days old (e.g. after a restart); only an explicit
        // "OFF" opts into showing it without fetching.
        if (firstOpen && reloadSetting == "OFF") {
            mode.sharedCatalogSort()?.let { sort ->
                store.loadCatalogSnapshot(compatBoardKey(board), sort)?.let { snapshot ->
                    return CatalogPageContent(snapshot.items).also { catalogCache.put(cacheKey, it) }
                }
            }
        }
        val settings = classicCatalogFetchSettingsFromPreferences(preferences)
        val page = if (settings == null || canonicalizeBoardUrl(board) == null) delegate.getCatalogPage(board, mode)
            else delegate.getCatalogPageWithSettings(board, mode, settings)
        catalogCache.put(cacheKey, page)
        return page
    }

    /** MIX fetch: the same three branches as [getCatalogPage], but no first-open cache, disk snapshot or cache write (C-L11). */
    suspend fun fetchCatalogPageForMix(board: String, mode: CatalogMode): CatalogPageContent =
        fetchMixCatalogPageWith(delegate, store, board, mode)

    // getCatalog (watcher, update checks) must use the same layout as the
    // catalog screen, or each call switches the board's catalog setup.
    override suspend fun getCatalog(board: String, mode: CatalogMode): List<CatalogItem> {
        if (isAnotherSite(board)) return delegate.getCatalog(board, mode)
        val settings = classicCatalogFetchSettingsFromPreferences(store.preferences.first())
        if (settings == null || canonicalizeBoardUrl(board) == null) return delegate.getCatalog(board, mode)
        return delegate.getCatalogWithSettings(board, mode, settings)
    }

    override suspend fun getThreadContent(board: String, threadId: String): ThreadPageContent {
        if (isAnotherSite(board)) return delegate.getThreadContent(board, threadId)
        val canonicalBoard = canonicalizeBoardUrl(board) ?: return delegate.getThreadContent(board, threadId)
        return load("${canonicalBoard}res/$threadId.htm") { delegate.getThreadContent(board, threadId) }
    }

    override suspend fun getThreadContentByUrl(threadUrl: String): ThreadPageContent {
        if (isAnotherSite(threadUrl)) return delegate.getThreadContentByUrl(threadUrl)
        if (canonicalizeThreadUrl(threadUrl) == null || !threadUrl.contains(".2chan.net/")) return delegate.getThreadContentByUrl(threadUrl)
        return load(threadUrl) { delegate.getThreadContentByUrl(threadUrl) }
    }

    private suspend fun load(source: String, primary: suspend () -> ThreadPageContent): ThreadPageContent {
        val preferences = store.preferences.first()
        val expected = store.tabs.first().firstOrNull { it.key == compatTabKey(source) }?.replyCount
        val useCache = canUseCompatCacheServer(preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON",
            toshiakiCacheServerAnswering(preferences), source, expected ?: 0,
            preferences[TOSHIAKI_CACHE_RESPONSE_THRESHOLD_KEY]?.toIntOrNull() ?: DEFAULT_COMPAT_CACHE_RESPONSE_THRESHOLD)
        val cached = if (useCache) buildCompatCacheThreadUrl(source, preferences[TOSHIAKI_CACHE_BASE_URL_KEY])?.let { url ->
            try { withSilenceLimitOrNull(TOSHIAKI_CACHE_SILENCE_LIMIT_MILLIS) { delegate.getThreadContentByUrl(url) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        } else null
        return compatCacheOrOrigin(cached, expected, primary)
    }

    /**
     * [content] filled in from the archives when it lacks replies known to exist. Archives that do not answer take some
     * seconds: [beforeAsking] runs first, only when they are asked, so a screen can show the page it has meanwhile.
     */
    suspend fun supplement(
        source: String, content: ThreadPageContent, beforeAsking: (suspend () -> Unit)? = null
    ): ThreadPageContent {
        // A read-only copy (an opened MHT file) is shown as it was saved: it never goes to the network.
        if (delegate is FutachaStaticThreadRepository) return content
        // あいもげ leaves removed posts out on purpose, and no other site's thread is in the Futaba archives: never "fill" it from them (AM-B4).
        if (isAnotherSite(source)) return content
        val expected = store.tabs.first().firstOrNull { it.key == compatTabKey(source) }?.replyCount
        val needsSupplement = compatThreadPageIsShort(content.page, expected)
        val client = httpClient
        if (!needsSupplement || client == null) return content
        beforeAsking?.invoke()
        val candidates = buildCompatArchiveThreadCandidates(source)
        val expectedThreadId = SUPPLEMENT_SOURCE_THREAD_ID_REGEX.find(source)?.groupValues?.getOrNull(1)
            ?: content.page.threadId
        fun whole(page: ThreadPage) = !page.isTruncated && page.posts.size >= (expected ?: content.page.posts.lastIndex) + 1
        suspend fun filled(archived: ThreadPage) = withContext(AppDispatchers.parsing) { mergeCompatThreadPages(content.page, listOf(archived)) }
        val answers = askArchivesInTurn(
            candidates, expectedThreadId, ARCHIVE_SUPPLEMENT_SILENCE_LIMIT_MILLIS, enough = { whole(filled(it)) }
        ) { url -> ThreadPageContent(fetchCompatArchiveThreadPage(client, url)) }
        val merged = filled(mergedArchiveCopy(answers) ?: return content)
        return content.copy(page = merged)
    }
}

/** A small session cache also covers navigation before the disk snapshot effect completes. */
internal class FutachaCatalogMemoryCache {
    private val mutex = Mutex()
    private val entries = linkedMapOf<String, CatalogPageContent>()
    suspend fun get(key: String): CatalogPageContent? = mutex.withLock {
        entries.remove(key)?.also { entries[key] = it }
    }
    suspend fun put(key: String, page: CatalogPageContent) = mutex.withLock {
        entries.remove(key)
        entries[key] = page
        while (entries.size > 4) entries.remove(entries.keys.first())
    }
}

private suspend fun fetchMixCatalogPageWith(
    repository: BoardRepository, store: ClassicStore, board: String, mode: CatalogMode
): CatalogPageContent {
    if (boardSiteOf(board) != BoardSite.FUTABA) return repository.getCatalogPage(board, mode)
    val settings = classicCatalogFetchSettingsFromPreferences(store.preferences.first())
    return if (settings == null || canonicalizeBoardUrl(board) == null) repository.getCatalogPage(board, mode)
    else repository.getCatalogPageWithSettings(board, mode, settings)
}

/** The MIX fetch for any repository: the wrapper's own entry when present, otherwise the same branches. */
internal suspend fun fetchMixCatalogPage(
    repository: BoardRepository, store: ClassicStore, board: String, mode: CatalogMode
): CatalogPageContent =
    (repository as? FutachaSharedBoardRepository)?.fetchCatalogPageForMix(board, mode)
        ?: fetchMixCatalogPageWith(repository, store, board, mode)

/**
 * A page that lacks replies known to exist (fewer posts than the opening one plus [expectedReplyCount]) or that was cut
 * short. The one test of the cache's answer and of the archive supplement.
 */
internal fun compatThreadPageIsShort(page: com.valoser.futacha.shared.model.ThreadPage, expectedReplyCount: Int?): Boolean =
    page.isTruncated || expectedReplyCount?.let { page.posts.size < it + 1 } == true

/**
 * The cache server's answer stands in for the origin only when it has every reply known: a shorter answer (or one cut
 * short) goes to the origin, which has the newest replies the archives would not. The cache stays the answer when the
 * origin fails or has less.
 */
internal suspend fun compatCacheOrOrigin(
    cached: ThreadPageContent?,
    expectedReplyCount: Int?,
    origin: suspend () -> ThreadPageContent
): ThreadPageContent {
    if (cached != null && !compatThreadPageIsShort(cached.page, expectedReplyCount)) return cached
    val fromOrigin = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { origin() }
        .getOrElse { failure -> return cached ?: throw failure }
    return if (cached != null && cached.page.posts.size > fromOrigin.page.posts.size) cached else fromOrigin
}
