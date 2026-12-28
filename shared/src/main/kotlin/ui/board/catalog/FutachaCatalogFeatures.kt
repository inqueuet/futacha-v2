package com.valoser.futacha.shared.ui.board.catalog

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_TAB_SELECTOR_SCALE_KEY
import com.valoser.futacha.shared.ui.TabStripScale
import com.valoser.futacha.shared.classic.probeVanishedThreadsGone
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.classic.*
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.mode.ModeVolumeKey
import com.valoser.futacha.shared.ui.board.FutabaServerSearchDialog
import com.valoser.futacha.shared.ui.board.FutachaDraftFormBinding
import com.valoser.futacha.shared.ui.board.FutachaDraftOwner
import com.valoser.futacha.shared.ui.board.FutachaDraftPersistenceEffect
import com.valoser.futacha.shared.ui.board.FutachaImageNgRegistration
import com.valoser.futacha.shared.ui.board.FutachaNgManagementDialog
import com.valoser.futacha.shared.ui.board.thread.FutachaThreadTool
import com.valoser.futacha.shared.ui.board.LocalFutachaScrollRefreshEnabled
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.LocalFutachaTabStrip
import com.valoser.futacha.shared.ui.board.thread.catalogWithViewedThreadFirst
import com.valoser.futacha.shared.ui.board.futachaReportConfirmationBody
import com.valoser.futacha.shared.ui.board.sendReportAndOptionalNgOutcome
import com.valoser.futacha.shared.ui.board.thread.viewedThreadFirstKey
import com.valoser.futacha.shared.ui.board.intValue
import com.valoser.futacha.shared.ui.board.sharedCatalogSort
import com.valoser.futacha.shared.ui.board.toFutachaHistoryEntry

/**
 * The catalog's "スレッド文の長さ" cut, applied when a title is shown. Search, NG and watch words see the whole title
 * (seq53: the cut used to happen before them, so a word after the cut was never found).
 */
internal val LocalFutachaCatalogSourceTitleLimit = compositionLocalOf<Int?> { null }

/** [display] cut to [limit] when it is the catalog's own title (a head-metadata title was never cut). */
internal fun futachaCatalogSourceTitle(display: String, item: CatalogItem, limit: Int?): String =
    if (limit != null && display == item.title) display.cutText(limit) else display

internal val LocalFutachaCatalogReplyIndicators = compositionLocalOf<Map<String, ClassicCatalogReplyIndicator>> { emptyMap() }

internal val LocalFutachaCatalogTools = compositionLocalOf<List<FutachaThreadTool>> { emptyList() }

/** 「モード選択」の「隔離」：隔離されたスレの一覧を開く。null の板（隔離が無い所）では出さない。 */
internal val LocalFutachaOpenIsolated = compositionLocalOf<(() -> Unit)?> { null }

internal val LocalFutachaCatalogLongPress = compositionLocalOf<((CatalogItem) -> Unit)?> { null }

/** A del waiting for its confirmation, and whether the thread is also hidden from the catalog. */
private data class FutachaCatalogReport(val item: CatalogItem, val alsoNg: Boolean)

/** The thread's page address for "copy URL" / "open in browser": the board's own resolution, else what the catalog gave. */
internal enum class FutachaCatalogLongPress { NONE, NG, ADD_TAB, DEL, MENU }

internal fun futachaCatalogLongPressAction(setting: String?): FutachaCatalogLongPress = when (setting ?: "menu") {
    "none", "何もしない" -> FutachaCatalogLongPress.NONE
    "ng", "NGスレッドに登録" -> FutachaCatalogLongPress.NG
    "add", "タブに追加する" -> FutachaCatalogLongPress.ADD_TAB
    "del", "delを送信する" -> FutachaCatalogLongPress.DEL
    else -> FutachaCatalogLongPress.MENU
}

@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun registerFutachaCatalogNgThread(store: ClassicStore, boardKey: String, item: CatalogItem) {
    val value = item.threadUrl
    check(store.upsertNgRule(ClassicNgRule(classicNgRuleId(ClassicNgKind.CATALOG_REFUSE, boardKey, value),
        ClassicNgKind.CATALOG_REFUSE, boardKey, value, Clock.System.now().toEpochMilliseconds(), memo = item.title.orEmpty().cutText(300))))
}

@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun addFutachaCatalogTab(store: ClassicStore, board: BoardSummary, boardKey: String, item: CatalogItem,
    replyCount: Int? = item.replyCount) {
    val now = Clock.System.now().toEpochMilliseconds()
    val candidate = ClassicTab(compatTabKey(item.threadUrl), item.threadUrl, item.threadUrl,
        boardKey, board.name, item.id, item.title.orEmpty(), thumbnailUrl = item.thumbnailUrl,
        replyCount = replyCount ?: 0, insertedAtEpochMillis = now, contentUpdatedAtEpochMillis = now)
    // Plan B9: the shared opening keeps an existing tab's place, star and marks (merged inside the store's lock).
    store.importModernBoards(listOf(board))
    check(store.openSharedTab(candidate, profile = null)) { "タブに追加できませんでした" }
}

@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun requestFutachaCatalogDeletion(repository: BoardRepository, boardUrl: String, item: CatalogItem) {
    repository.requestDeletion(boardUrl, item.id, item.id, "110")
}

/** The board address the ふたちゃ catalog features key on: the Futaba canonical one, or the あいもげ board shape (seq65-66). */
internal fun futachaCatalogFeatureBoardUrl(url: String): String? =
    com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf(url)

internal fun futachaCatalogThreadUrl(boardUrl: String, item: CatalogItem): String =
    // An あいもげ thread has its own address (/b/{slug}/thread/{uuid}); the Futaba res/N.htm form does not apply (seq65-66).
    if (com.valoser.futacha.shared.site.aimogeBoardShapeOf(boardUrl) != null) item.threadUrl else runCatching { BoardUrlResolver.resolveThreadUrl(boardUrl, item.id) }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: item.threadUrl

@Composable
internal fun FutachaCatalogFeatureHost(
    board: BoardSummary?, mode: CatalogMode, state: CatalogUiState,
    repository: BoardRepository, onOpenThread: (CatalogItem) -> Unit,
    onRestore: (CatalogUiState.Success) -> Unit,
    /** Kept with the list itself (CatalogRuntimeViewModel), not by this screen. */
    shownMarks: CatalogShownMarks,
    onScrollPage: (Int) -> Unit, onScrollTop: () -> Unit,
    onRefresh: () -> Unit,
    onOpenHistoryThread: (ThreadHistoryEntry) -> Unit,
    ngFilteringEnabled: Boolean = true,
    /** The screen's new-thread form; kept as the board's draft while "下書きを端末に保存" is on (FutachaDraftPersistence.kt). */
    createThreadDraft: FutachaDraftFormBinding? = null,
    viewedFirstThreadId: String? = null,
    /** ふたちゃ's history, for "既読のスレに色を付ける". */
    readHistory: List<ThreadHistoryEntry> = emptyList(),
    content: @Composable (CatalogUiState) -> Unit
) {
    val features = LocalFutachaSharedFeatures.current
    // Site-aware: an あいもげ board gets the same catalog features (long-press menu, NG) as a Futaba one (seq65-66);
    // the Futaba-only ones (DEL, cache search, liveness probes) are gated by [futabaBoard] below.
    val boardUrl = board?.url?.let(::futachaCatalogFeatureBoardUrl)
    if (features == null || board == null || boardUrl == null) { content(state); return }
    val futabaBoard = canonicalizeBoardUrl(boardUrl) != null
    // The past-log search and the isolated threads are Futaba's own: ふたボード, with addresses of the same shape, has none.
    val twoChanBoard = futabaBoard && !com.valoser.futacha.shared.site.isOfAnotherSiteThanFutaba(boardUrl)
    val cachedImageLoader = com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader.current
    val boardKey = compatBoardKey(boardUrl)
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val scope = rememberCoroutineScope()
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val openUrl = rememberUrlLauncher()
    // null until the store delivered its rules (the app-wide state usually has
    // them already); an empty initial list let NG'd threads flash first.
    val rules by features.store.ngRules.collectAsStateWithLifecycle<List<ClassicNgRule>?>(features.ngRulesState?.value)
    val tabs by features.store.tabs.collectAsStateWithLifecycle(emptyList())
    var stripVisible by remember(boardKey) { mutableStateOf(features.value("design", "designTabSelectorOpened") == "ON") }
    LaunchedEffect(features.value("design", "designTabSelectorOpened")) {
        stripVisible = features.value("design", "designTabSelectorOpened") == "ON"
    }
    var preference by remember(boardKey) { mutableStateOf(ClassicCatalogPreference(boardKey)) }
    var dropped by remember(boardKey) { mutableStateOf<List<ClassicDroppedCatalogItem>>(emptyList()) }
    val shown = remember(shownMarks, boardKey, mode) { shownMarks.of(boardKey, mode) }
    var ngOpen by remember { mutableStateOf(false) }
    var serverSearchOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var droppedOpen by remember { mutableStateOf(false) }
    var droppedIsolatedOnly by remember { mutableStateOf(false) }
    val openIsolated: () -> Unit = remember { { droppedIsolatedOnly = true; droppedOpen = true } }
    var undoOpen by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<CatalogItem?>(null) }
    var pendingReport by remember(boardKey) { mutableStateOf<FutachaCatalogReport?>(null) }
    var reporting by remember(boardKey) { mutableStateOf(false) }
    var imageNg by remember { mutableStateOf<CatalogItem?>(null) }
    val messages = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var message by messages.state
    if (createThreadDraft != null) {
        FutachaDraftPersistenceEffect(
            features.store, features.fileSystem, FutachaDraftOwner.Build(boardKey),
            enabled = features.value("control", FUTACHA_DRAFT_PERSIST_PREFERENCE_KEY) == "ON",
            form = createThreadDraft, onMessage = { message = it }
        )
    }
    // A tab added, a DEL sent: on lasting work, so leaving the catalog does not stop it half way.
    fun action(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) { lastingWork.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { messages.tell(error.message ?: "操作できませんでした") }
    } }
    LaunchedEffect(boardKey, mode) {
        try {
            features.store.importModernBoards(listOf(board))
            preference = features.store.loadCatalogPreference(boardKey)
            dropped = features.store.loadDroppedCatalogItems(boardKey)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { message = "カタログ設定を読み込めませんでした" }
    }
    LaunchedEffect(undoOpen, boardKey, mode) {
        if (!undoOpen) return@LaunchedEffect
        try {
            mode.sharedCatalogSort()?.let { sort ->
                val stored = (1..4).mapNotNull { generation ->
                    features.store.loadCatalogSnapshot(boardKey, sort, generation)
                        ?.let { CatalogUiState.Success(CatalogPageContent(it.items), loadedFor = mode) }
                }
                // Generations seen in this session come first; the disk copy may
                // not yet contain the newest one while its save is still running.
                // Compared off the main thread: each generation is up to thousands of items (2026-12-15).
                val latestItems = shown.latest?.content?.items
                val seen = shown.previous
                shown.previous = withContext(AppDispatchers.parsing) {
                    (seen + stored)
                        .filter { it.content.items != latestItems }
                        .distinctBy { it.content.items }
                        .take(4)
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "カタログ履歴を読み込めませんでした" }
    }
    val latestOnScrollTop by rememberUpdatedState(onScrollTop)
    LaunchedEffect(state, boardKey, mode) {
        val success = catalogHistoryListFor(state, mode) ?: return@LaunchedEffect
        // The very list taken before (the screen came back from a thread): its marks stay.
        if (success === shown.latest) return@LaunchedEffect
        if (withContext(AppDispatchers.parsing) { success.content.items == shown.latest?.content?.items }) {
            shown.replyDeltas = emptyMap()
            return@LaunchedEffect
        }
        val wasRestoring = shown.restoring
        shown.restoring = false
        shown.replyDeltas = emptyMap()
        if (!wasRestoring) shown.latest?.let { shown.previous = (listOf(it) + shown.previous).take(4) }
        val hadLatest = shown.latest != null
        shown.latest = success
        if (!wasRestoring) {
            // Scroll before the (up to 5 s) liveness probes below, not after them.
            if (hadLatest && features.value("catalog", "catalogReloadScrollTop") == "ON") latestOnScrollTop()
            // On lasting work: the list is marked as taken above, so a thread opened during the probes left it out of the
            // stored history for good. A newer list of this catalog stops the save of the one before.
            shown.saving?.cancel()
            shown.saving = lastingWork.launch { try {
                val now = Clock.System.now().toEpochMilliseconds()
                mode.sharedCatalogSort()?.let { sort ->
                    val trackDropped = futabaBoard && features.value("catalog", "catalogFindThreadDeleted") == "ON"
                    val requestedCount = features.intValue("catalog", "catalogThreadSize", 100..3000) ?: 300
                    // Only threads a probe found gone are recorded as deleted: one past the 64th, past the 5 s, or whose
                    // probe told nothing (a failure, a busy server) is not.
                    val tracking = if (!trackDropped) null else FutachaDroppedTracking(requestedCount) { vanished ->
                        probeVanishedThreadsGone(vanished, maxProbes = 64, totalTimeoutMillis = 5_000) { repository.probeThread(it.threadUrl) }
                    }
                    when (saveFutachaCatalogGeneration(features.store, boardKey, sort, success.content.items, now, tracking) { shown.replyDeltas = it }) {
                        is FutachaCatalogGeneration.Saved, FutachaCatalogGeneration.Same -> Unit
                        // Another screen kept saving its catalog: the history keeps that one, and this screen its own list.
                        FutachaCatalogGeneration.Superseded -> Unit
                    }
                    dropped = features.store.loadDroppedCatalogItems(boardKey)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { messages.tell("カタログ履歴を保存できませんでした") } }
        }
    }
    // The change is applied to the value stored now, not to what this screen holds: right after the board opens that is
    // still the default, and the other items were saved with their default values (re-audit L37).
    fun savePreference(change: (ClassicCatalogPreference) -> ClassicCatalogPreference) { action {
        val next = change(features.store.loadCatalogPreference(boardKey))
        features.store.saveCatalogPreference(next); preference = next
    } }
    fun register(item: CatalogItem) { action {
        registerFutachaCatalogNgThread(features.store, boardKey, item)
        selected = null
    } }
    fun addTab(item: CatalogItem) { action {
        addFutachaCatalogTab(features.store, board, boardKey, item)
        selected = null
    } }
    fun requestDeletion(item: CatalogItem, alsoNg: Boolean) {
        // Claim the action before launching: two clicks in the same frame must send only once.
        if (!futabaBoard) { selected = null; message = "この板ではDEL依頼を送れません"; return }
        if (reporting) return
        reporting = true
        selected = null
        pendingReport = null
        action {
            try {
                if (alsoNg) {
                    val outcome = sendReportAndOptionalNgOutcome(true, { requestFutachaCatalogDeletion(repository, boardUrl, item) },
                        { registerFutachaCatalogNgThread(features.store, boardKey, item) }, ngOf = "このスレッド")
                    if (outcome.succeeded) features.notify(outcome.text) else messages.tell(outcome.text)
                } else {
                    requestFutachaCatalogDeletion(repository, boardUrl, item)
                    features.notify("DEL依頼を送信しました")
                }
            } finally {
                reporting = false
            }
        }
    }
    val viewedFirstKey = viewedThreadFirstKey(board.url)
    val viewedFirstEnabled = features.rawValue(viewedFirstKey) == "ON"
    val tools = listOf(
        FutachaThreadTool("更新時に閲覧スレを先頭へ：" + if (viewedFirstEnabled) "ON" else "OFF", Icons.Rounded.VerticalAlignTop) {
            action { features.store.savePreference(viewedFirstKey, if (viewedFirstEnabled) "OFF" else "ON") }
        },
        FutachaThreadTool(if (stripVisible) "タブバーを隠す" else "タブバーを表示", Icons.Rounded.Tab) { stripVisible = !stripVisible },
        FutachaThreadTool("更新前のカタログ", Icons.Rounded.History, mode.sharedCatalogSort() != null) { undoOpen = true },
        FutachaThreadTool("消えたスレ・隔離", Icons.Rounded.Inventory2) { droppedIsolatedOnly = false; droppedOpen = true },
        FutachaThreadTool(if (preference.replyPriorityEnabled) "レス数による優先表示を解除" else "レス数による優先表示", Icons.AutoMirrored.Rounded.Sort) {
            val turnOn = !preference.replyPriorityEnabled
            savePreference { it.copy(replyPriorityEnabled = turnOn) }
        },
        FutachaThreadTool(if (preference.showNonPriority) "少ないレスを非表示" else "少ないレスも表示", Icons.Rounded.FilterList) {
            val show = !preference.showNonPriority
            savePreference { it.copy(showNonPriority = show) }
        },
        FutachaThreadTool("NGの詳細管理", Icons.Rounded.Block) { ngOpen = true },
    ) + listOfNotNull(
        if (twoChanBoard) FutachaThreadTool("過去スレ検索", Icons.Rounded.Search) { searchOpen = true } else null
    ) + listOf(
        FutachaThreadTool("表示・取得の詳細設定", Icons.Rounded.Settings) { features.openSettings("catalog") }
    ) + listOfNotNull(
        if (features.httpClient != null && com.valoser.futacha.shared.network.serverPostSearchTitle(boardUrl) != null)
            FutachaThreadTool(com.valoser.futacha.shared.network.serverPostSearchTitle(boardUrl).orEmpty(), Icons.Rounded.Search) { serverSearchOpen = true } else null
    )
    if (serverSearchOpen && features.httpClient != null) FutabaServerSearchDialog(
        features.httpClient, boardUrl, { serverSearchOpen = false }, { serverSearchOpen = false; onOpenThread(it) }
    )
    val volume = features.displayValue("control", "controlCatalogVolumeKey")
    val owner = remember { Any() }
    val scroll by rememberUpdatedState(onScrollPage)
    val volumeKeys = com.valoser.futacha.shared.mode.volumeKeyBus()
    DisposableEffect(volume) {
        volumeKeys.register(owner) { key ->
            if (volume == "スクロール") { scroll(if (key == ModeVolumeKey.UP) -1 else 1); true } else false
        }
        onDispose { volumeKeys.unregister(owner) }
    }
    val items = (state as? CatalogUiState.Success)?.content?.items.orEmpty()
    val scopedRules = remember(rules, boardKey, ngFilteringEnabled) {
        if (ngFilteringEnabled) classicCatalogRulesForBoard(rules.orEmpty(), boardKey) else emptyList()
    }
    val rulesReady = rules != null || !ngFilteringEnabled
    val phashRules = remember(scopedRules) { scopedRules.filter { it.kind == ClassicNgKind.CATALOG_IMAGE_PHASH } }
    val threshold = features.value("thread", "threadImageNgPhashThreshold")?.toIntOrNull() ?: ClassicImagePhash.DEFAULT_THRESHOLD
    // Bounded like the compatibility catalog (per image, a few at a time) and
    // published in batches, so matching threads disappear while the rest load.
    val phashes by produceState(emptyMap<String, String>(), items, phashRules) {
        val client = features.httpClient
        if (phashRules.isEmpty() || client == null) {
            value = emptyMap()
            return@produceState
        }
        // Known hashes for every picture; only the unknown ones are fetched.
        val candidates = withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
            items.mapNotNull { item -> com.valoser.futacha.shared.ui.toshiaki.toshiakiCatalogPhashRequestUrl(item)?.let { item.id to it } }
        }
        val thumbnails = items.associate { it.id to it.thumbnailUrl }
        com.valoser.futacha.shared.ui.toshiaki.findImagePhashes(client, features.store, "FutachaCatalog", candidates,
            fetch = com.valoser.futacha.shared.ui.toshiaki.ImagePhashFetch(
                cachedImageLoader = cachedImageLoader,
                fallbackImageUrl = thumbnails::get,
                resolveMissingUrl = { id -> com.valoser.futacha.shared.ui.toshiaki.resolveCompatCatalogPhashUrl(thumbnails[id]) { repository.fetchOpImageUrl(boardUrl, id) } },
            ),
        ) { value = it.hashes }
    }
    // Only the preferences this projection uses are keys; others must not restart it.
    val titleLimit = features.intValue("catalog", "catalogTitleLength", 10..30)
    val delayFewReplies = features.intValue("catalog", "delayFewReplies", 0..30)
    val appendDropped = features.value("catalog", "catalogAppendDropped") == "ON"
    val projection by produceState<FutachaCatalogProjection?>(null, items, scopedRules, rulesReady, preference,
        delayFewReplies, appendDropped, threshold, phashes, dropped) {
        if (!rulesReady) return@produceState
        value = FutachaCatalogProjection(items, withContext(AppDispatchers.parsing) {
            val index = buildCompatCatalogRuleIndex(scopedRules)
            val similar = com.valoser.futacha.shared.classic.SimilarPictures.ofRules(phashRules, threshold)
            val filtered = items.filterNot { item -> index.hides(item) || similar.matches(phashes[item.id]) }
            val prioritized = projectCompatCatalogItems(filtered, preference.replyPriorityEnabled,
                delayFewReplies ?: preference.fewRepliesDelay,
                preference.showNonPriority, index::extracts)
            val combined = appendCompatDroppedCatalogItems(prioritized, dropped.filterNot { index.hides(it.item) },
                appendDropped)
            combined
        })
    }
    val projected = resolveFutachaCatalogProjectedItems(projection, items)
    val strip: (@Composable () -> Unit)? = if (!stripVisible) null else ({
        ToshiakiTabSelector(tabs, null, false, { tab -> onOpenHistoryThread(tab.toFutachaHistoryEntry()) },
            { tab -> action { features.store.closeTabs(setOf(tab.key), Clock.System.now().toEpochMilliseconds(), closedBy = com.valoser.futacha.shared.mode.ExperienceProfile.FUTACHA.persistedValue)?.let(features.onTabsClosed) } },
            scale = TabStripScale.of(features.value("design", TOSHIAKI_TAB_SELECTOR_SCALE_KEY)),
            onCheckUpdates = { action { refreshCompatTabsInBackground(features.store, repository, maxTabs = 100) } }, onReload = onRefresh,
            longTapAction = features.displayValue("control", "controlTabSelectorLongTap") ?: "選択メニュー", privacyAlpha = 1f)
    })
    val longPressHandler: (CatalogItem) -> Unit = { item ->
            when (futachaCatalogLongPressAction(features.value("control", "controlCatalogLongTap"))) {
                FutachaCatalogLongPress.NONE -> Unit
                FutachaCatalogLongPress.NG -> register(item)
                FutachaCatalogLongPress.ADD_TAB -> addTab(item)
                FutachaCatalogLongPress.DEL -> requestDeletion(item, alsoNg = false)
                FutachaCatalogLongPress.MENU -> selected = item
            }
    }
    var titleNgItem by remember(boardKey) { mutableStateOf<CatalogItem?>(null) }
    var titleWatchItem by remember(boardKey) { mutableStateOf<CatalogItem?>(null) }
    var titleNgText by remember(boardKey) { mutableStateOf("") }
    var titleNgError by remember(boardKey) { mutableStateOf<String?>(null) }
    val currentLongPress = rememberUpdatedState(longPressHandler)
    val stableLongPress = remember { { item: CatalogItem -> currentLongPress.value(item) } }
    // Up to 3,000 thread addresses are normalised for this: done off the main thread, and the marks shown keep the last
    // ones until the new ones are ready (re-audit L38: rebuilt on the main thread whenever the tabs changed).
    val replyIndicators by androidx.compose.runtime.produceState(emptyMap<String, ClassicCatalogReplyIndicator>(), items, tabs, shown.replyDeltas) {
        value = kotlinx.coroutines.withContext(AppDispatchers.parsing) { buildCatalogReplyIndicators(items, tabs, shown.replyDeltas) }
    }
    // Made again only when the list or the placement changes (L31: up to 3,000 rows on every recomposition).
    val viewedFirstItems = remember(projected, viewedFirstThreadId, viewedFirstEnabled) {
        projected?.let { catalogWithViewedThreadFirst(it, viewedFirstThreadId.takeIf { viewedFirstEnabled }) }
    }
    // may 1449174385: the "+N" marks can be turned off (default ON), read threads tinted (default OFF).
    val showReplyBadges = features.value("catalog", com.valoser.futacha.shared.ui.toshiaki.FUTACHA_CATALOG_NEW_REPLIES_BADGE_KEY) != "OFF"
    val readColorOn = features.value("catalog", com.valoser.futacha.shared.ui.toshiaki.FUTACHA_CATALOG_READ_COLOR_KEY) == "ON"
    val readThreadIds = remember(readColorOn, readHistory, board) {
        if (readColorOn) com.valoser.futacha.shared.ui.futaber.futaberReadThreadIds(readHistory, board) else null
    }
    CompositionLocalProvider(LocalFutachaCatalogTools provides tools,
        LocalFutachaCatalogReplyIndicators provides (if (showReplyBadges) replyIndicators else emptyMap()),
        LocalFutachaCatalogReadThreadIds provides readThreadIds,
        LocalFutachaCatalogSourceTitleLimit provides titleLimit,
        LocalFutachaTabStrip provides strip,
        LocalFutachaScrollRefreshEnabled provides (features.value("catalog", "catalogPullToRefresh") != "OFF"),
        LocalFutachaOpenIsolated provides openIsolated.takeIf { twoChanBoard },
        LocalFutachaCatalogLongPress provides stableLongPress) {
        content(when {
            state !is CatalogUiState.Success -> state
            // Not projected yet: showing the raw items would flash NG'd threads.
            projected == null -> CatalogUiState.Loading
            else -> state.copy(content = state.content.copy(items = viewedFirstItems ?: projected))
        })
    }
    if (undoOpen) FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { undoOpen = false }, title = { Text("更新前のカタログ") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) { shown.previous.forEachIndexed { index, snapshot -> TextButton(onClick = {
            shown.restoring = true; onRestore(snapshot); undoOpen = false
        }) { Text("${index + 1}回前 (${snapshot.content.items.size}スレ)") } } }
    }, confirmButton = { TextButton(onClick = { undoOpen = false }) { Text("閉じる") } }) }
    if (ngOpen) FutachaNgManagementDialog(features, boardKey, null, board.name, onDismiss = { ngOpen = false })
    if (searchOpen) FutachaAppLockAwareWindow { ToshiakiCatalogCacheSearchDialog(features.httpClient, features.store, boardKey, boardUrl,
        localHistory = features.store.history.collectAsStateWithLifecycle(emptyList()).value,
        initialSearchHistory = normalizeCompatCacheSearchHistory(features.preferences[TOSHIAKI_CACHE_SEARCH_HISTORY_KEY].orEmpty()),
        onSearchHistoryChanged = { values -> action { features.store.savePreference(TOSHIAKI_CACHE_SEARCH_HISTORY_KEY, values.joinToString("\n")) } },
        onDismiss = { searchOpen = false }, onOpenThread = { searchOpen = false; onOpenThread(it) }) }
    if (droppedOpen) FutachaAppLockAwareWindow { Dialog(onDismissRequest = { droppedOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ToshiakiDroppedCatalogScreen(board.name, dropped, { droppedOpen = false }, { droppedOpen = false; onOpenThread(it) }, {
            features.store.deleteDroppedCatalogItems(boardKey, ClassicCatalogDroppedClass.DIE)
            dropped = features.store.loadDroppedCatalogItems(boardKey)
        }, isolatedOnly = droppedIsolatedOnly,
            onEnableTracking = { action { features.store.savePreference(TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY, "ON") }; Unit }
                .takeIf { futabaBoard && features.value("catalog", "catalogFindThreadDeleted") != "ON" })
    } }
    selected?.let { item -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { selected = null }, title = { Text(item.title.orEmpty()) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            TextButton(onClick = { selected = null; onOpenThread(item) }) { Text("スレッドを開く") }
            TextButton(onClick = { addTab(item) }) { Text("タブに追加") }
            TextButton(onClick = { register(item) }) { Text("NGスレッドに登録") }
            if (features.appStateStore != null) TextButton(modifier = Modifier.testTag("futacha-catalog-title-ng"), onClick = {
                titleNgItem = item; titleNgText = item.title.orEmpty(); titleNgError = null; selected = null
            }) { Text("題名からNGワードを登録") }
            if (features.appStateStore != null) TextButton(modifier = Modifier.testTag("futacha-catalog-title-watch"), onClick = {
                titleWatchItem = item; selected = null
            }) { Text("題名から監視ワードを登録") }
            if (item.fullImageUrl != null || item.thumbnailUrl != null) TextButton(onClick = { imageNg = item; selected = null }) { Text("NG画像に登録") }
            if (futabaBoard) for (alsoNg in listOf(false, true)) {
                TextButton(enabled = !reporting, onClick = { selected = null; pendingReport = FutachaCatalogReport(item, alsoNg) }) {
                    Text(if (alsoNg) "DEL依頼を送信してNGスレッドに登録" else "DEL依頼を送信")
                }
            }
            TextButton(onClick = {
                selected = null
                clipboard.setText(futachaCatalogThreadUrl(boardUrl, item)) { features.notifyCopied("URLをコピーしました") }
            }) { Text("URLをコピー") }
            TextButton(onClick = {
                openUrl(futachaCatalogThreadUrl(boardUrl, item))
                selected = null
            }) { Text("ブラウザで開く") }
        }
    }, confirmButton = { TextButton(onClick = { selected = null }) { Text("閉じる") } }) } }
    titleNgItem?.let { _ -> FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = { titleNgItem = null },
            title = { Text("題名からNGワードを登録") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("残した語句を含む題名のスレをカタログで隠します。要らない部分を消してから登録してください。")
                androidx.compose.material3.OutlinedTextField(titleNgText, { titleNgText = it; titleNgError = null },
                    modifier = Modifier.fillMaxWidth().testTag("futacha-catalog-title-ng-field"), label = { Text("NGワード") })
                titleNgError?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
            } },
            confirmButton = { TextButton(modifier = Modifier.testTag("futacha-catalog-title-ng-save"), onClick = {
                val store = features.appStateStore ?: return@TextButton
                val word = titleNgText
                scope.launch {
                    // Decided on the stored list and written in one step: a word another screen added meanwhile stays.
                    val result = store.decideCatalogNgWords { current ->
                        when (val decided = futachaAddCatalogNgWord(current, word)) {
                            is FutachaTitleNgResult.Added -> decided.words to decided
                            is FutachaTitleNgResult.Rejected -> null to decided
                        }
                    }
                    when (result) {
                        null -> titleNgError = "NGワードを読み込めないため、登録できませんでした"
                        is FutachaTitleNgResult.Rejected -> titleNgError = result.reason
                        is FutachaTitleNgResult.Added -> {
                            titleNgItem = null
                            features.notify("NGワード「${word.trim()}」を登録しました")
                        }
                    }
                }
            }) { Text("登録") } },
            dismissButton = { TextButton(onClick = { titleNgItem = null }) { Text("キャンセル") } }
        )
    } }
    titleWatchItem?.let { item ->
        com.valoser.futacha.shared.ui.toshiaki.ToshiakiWordPickDialog(
            text = item.title.orEmpty(),
            list = com.valoser.futacha.shared.ui.toshiaki.PickedWordList.WATCH,
            onDismiss = { titleWatchItem = null },
            onRegister = { word ->
                titleWatchItem = null
                action {
                    val saved = features.appStateStore?.addWatchWord(word, com.valoser.futacha.shared.state.boardSettingKeys(board))
                    if (saved != null) features.notify(saved.message("監視ワード「$word」を登録しました"))
                }
            }
        )
    }
    pendingReport?.let { (item, alsoNg) -> FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = { pendingReport = null },
            title = { Text("削除依頼 No.${item.id}") },
            text = { Text(futachaReportConfirmationBody(item.id, alsoNg)) },
            confirmButton = { TextButton(onClick = { requestDeletion(item, alsoNg) }, enabled = !reporting) { Text("通報する") } },
            dismissButton = { TextButton(onClick = { pendingReport = null }) { Text("キャンセル") } }
        )
    } }
    imageNg?.let { item -> FutachaImageNgRegistration(features, boardKey, ClassicImageNgSource.CATALOG,
        com.valoser.futacha.shared.ui.toshiaki.toshiakiCatalogPhashRequestUrl(item).orEmpty(), item.title.orEmpty(), { imageNg = null },
        resolveMissingImageUrl = { com.valoser.futacha.shared.ui.toshiaki.resolveCompatCatalogPhashUrl(item.thumbnailUrl) {
            repository.fetchOpImageUrl(boardUrl, item.id)
        } },
        previewImageUrl = item.thumbnailUrl ?: item.fullImageUrl.orEmpty()) }
    message?.let { text -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { message = null }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { message = null }) { Text("閉じる") } }) } }
}

internal class FutachaCatalogProjection(
    val source: List<CatalogItem>,
    val items: List<CatalogItem>
)

/**
 * The projected catalog to show, or null while none exists for these items.
 * A projection of earlier items is kept while the new one computes (refresh or
 * setting change), except the empty one made before the first load finished.
 */
internal fun resolveFutachaCatalogProjectedItems(
    projection: FutachaCatalogProjection?,
    items: List<CatalogItem>
): List<CatalogItem>? {
    if (projection == null) return null
    if (projection.source !== items && projection.source.isEmpty() && items.isNotEmpty()) return null
    return projection.items
}
