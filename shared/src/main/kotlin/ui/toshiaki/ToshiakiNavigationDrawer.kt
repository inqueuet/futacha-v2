@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.valoser.futacha.shared.R
import com.valoser.futacha.shared.classic.ClosedTabBatch
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.distinctCompatTabs
import com.valoser.futacha.shared.classic.distinctCompatHistory
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.classic.toModernThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.dismissHistoryEntries
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException


@Composable
private fun ToshiakiHistoryMetadataRow(
    entry: ClassicHistoryEntry,
    openTab: ClassicTab?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    /** The history tools' marks (落ちた・書き込み済み・保存済み); empty draws the row exactly as before. */
    marks: String = ""
) {
    val palette = LocalCompatibilityPalette.current
    val readCount = openTab?.checkedReplyCount ?: entry.replyCount
    val latestCount = maxOf(entry.replyCount, openTab?.replyCount ?: 0)
    val reply = toshiakiDrawerReplyPresentation(readCount, latestCount)
    val noThumb = toshiakiBitmapPainter(R.drawable.cmn_no_thumb)
    val image = com.valoser.futacha.shared.ui.image.rememberHistoryImagePainter(
        threadId = entry.threadNo,
        boardId = entry.boardKey,
        boardUrl = entry.canonicalUrl,
        thumbnailUrl = entry.thumbnailUrl,
        sizePx = with(LocalDensity.current) { TOSHIAKI_REFERENCE_DRAWER_THREAD_THUMBNAIL_DP.dp.roundToPx() },
        catalogImageLoader = LocalFutachaCatalogImageLoader.current
    )
    // The marks go on a line of their own under the row, so the row itself is laid out as before.
    Column {
    Row(
        modifier = Modifier.fillMaxWidth().height(TOSHIAKI_REFERENCE_DRAWER_THREAD_ROW_DP.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .testTag("compat-drawer-history-row-${entry.canonicalUrl}")
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painter = if (image.state is coil3.compose.AsyncImagePainter.State.Success) image.painter else noThumb,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(TOSHIAKI_REFERENCE_DRAWER_THREAD_THUMBNAIL_DP.dp)
                .testTag("compat-drawer-history-thumb-${entry.canonicalUrl}")
        )
        Spacer(Modifier.width(5.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.title.lineSequence().firstOrNull().orEmpty(), maxLines = 1, fontSize = 16.sp, color = palette.text)
            Text(
                toshiakiDrawerThreadSubtitle(entry.lastVisitedEpochMillis, entry.boardName),
                maxLines = 1,
                fontSize = 12.sp,
                color = palette.uiSecondaryText
            )
        }
        Column(
            Modifier.width(50.dp).testTag("compat-drawer-history-replies-${entry.canonicalUrl}"),
            horizontalAlignment = Alignment.End
        ) {
            Text(reply.readCount, maxLines = 1, fontSize = 16.sp, color = Color(0xFF00897B))
            Text(reply.increase, maxLines = 1, fontSize = 12.sp, color = Color.Red)
        }
    }
    if (marks.isNotEmpty()) ToshiakiHistoryMarksLine(entry.canonicalUrl, marks)
    }
    HorizontalDivider()
}

private const val TOSHIAKI_DRAWER_VISIBLE_TAB_LIMIT = 50

@Composable
internal fun ToshiakiNavigationDrawer(
    page: ClassicDrawerPage,
    tabs: List<ClassicTab>,
    activeTabKey: String?,
    isTabProtected: (String) -> Boolean,
    onTabProtectionChange: (ClassicTab, Boolean) -> Unit,
    histories: List<ClassicHistoryEntry>,
    externalWatcherSnapshot: ToshiakiExternalWatcherSnapshot,
    pendingClose: ClosedTabBatch?,
    onPageSelected: (ClassicDrawerPage) -> Unit,
    onTabSelected: (ClassicTab) -> Unit,
    onHistorySelected: (ClassicHistoryEntry) -> Unit,
    onTabFavoriteToggle: (ClassicTab) -> Unit,
    onTabsClosed: (Set<String>) -> Unit,
    onCheckDeadTabs: suspend (Boolean) -> Set<String>,
    onHistoryDeleted: (ClassicHistoryEntry) -> ToshiakiRowRemoval,
    onHistoryCleared: () -> Unit,
    onExternalWatcherSelected: (ToshiakiExternalWatcherEntry) -> Unit,
    onExternalWatcherDelete: (ToshiakiExternalWatcherEntry) -> ToshiakiRowRemoval,
    onExternalWatcherDeleteAll: () -> Unit,
    onOpenExternalWatcherManager: () -> Unit,
    onRefreshExternalWatcher: () -> Unit,
    onRefreshAllTabs: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
    onUndoClose: () -> Unit,
    /** The history tools (filter, marks, archive, refresh); null when off. See ToshiakiHistoryTools.kt. */
    historyTools: ToshiakiHistoryTools? = null,
    /** "全て削除する" also clears the history every mode shares, own-post records and auto-saved copies. */
    historyClearReachesEveryMode: Boolean = false,
    /** The rows of the shared history that "全て削除する" clears (L61); null when only this mode's are cleared. */
    historyClearCount: (suspend () -> Int)? = null,
    /** Over a thread: leaves it for the list it was opened from (the left-edge swipe opens this drawer, so it is also the way back). */
    leaveThreadLabel: String? = null,
    leaveThreadAtBottom: Boolean = false,
    onLeaveThread: () -> Unit = {}
) {
    var contextTab by remember { mutableStateOf<ClassicTab?>(null) }
    var contextHistory by remember { mutableStateOf<ClassicHistoryEntry?>(null) }
    var confirmHistoryClear by remember { mutableStateOf(false) }
    var sharedHistoryClearCount by remember { mutableStateOf<Int?>(null) }
    var sharedHistoryClearFailed by remember { mutableStateOf(false) }
    LaunchedEffect(confirmHistoryClear) {
        sharedHistoryClearFailed = false
        sharedHistoryClearCount = if (confirmHistoryClear) {
            runSuspendCatchingPreservingCancellation { historyClearCount?.invoke() }
                .onFailure { sharedHistoryClearFailed = true }.getOrNull()
        } else null
    }
    var contextExternalWatcher by remember { mutableStateOf<ToshiakiExternalWatcherEntry?>(null) }
    val transientMessageState = remember { com.valoser.futacha.shared.ui.TimedShowState<String>() }
    var transientMessage by transientMessageState
    var checkingDeadTabs by remember { mutableStateOf(false) }
    val deadTabCheckScope = rememberCoroutineScope()
    val uniqueTabs = remember(tabs) { distinctCompatTabs(tabs) }
    val uniqueHistories = remember(histories) { distinctCompatHistory(histories) }
    val historyToolsView = historyTools?.let { rememberCompatHistoryToolsView(it, uniqueHistories) }
    // The drawer lists only the first tabs; "下/他/全て削除" act on that list. Closing tabs the
    // user cannot see (beyond the cap) was a destructive surprise.
    val displayedTabs = remember(uniqueTabs) { uniqueTabs.take(TOSHIAKI_DRAWER_VISIBLE_TAB_LIMIT) }
    // The reference app keeps the activity action bar visible while the
    // drawer is open. Reserve that 56dp row outside the drawer surface so
    // the history heading and list start at the same vertical position.
    // The drawer's own width is the sheet's. A full-width box made Material's closed position depend on the
    // screen width, and turning the phone left the drawer open (may 1449254472).
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(320.dp)
            .toshiakiReferenceStatusBarPadding()
            .padding(top = 56.dp)
    ) {
        ModalDrawerSheet(
            modifier = Modifier.width(320.dp).fillMaxSize(),
            drawerShape = RoundedCornerShape(0.dp),
            drawerContainerColor = LocalCompatibilityPalette.current.background,
            windowInsets = WindowInsets()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                            .background(LocalCompatibilityPalette.current.chrome),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            toshiakiDrawerHeaderTitle(page, externalWatcherSnapshot),
                            fontSize = 14.sp,
                            color = Color.White
                        )
                    }
                    HorizontalDivider()
                    if (leaveThreadLabel != null && !leaveThreadAtBottom) {
                        TextButton(onClick = onLeaveThread, modifier = Modifier.fillMaxWidth().testTag("compat-drawer-leave-thread")) {
                            Text("← $leaveThreadLabel")
                        }
                    }
                    if (page == ClassicDrawerPage.WATCHER) {
                        TextButton(onClick = onOpenExternalWatcherManager, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.Settings, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("巡回管理")
                        }
                    }
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        when (page) {
                            ClassicDrawerPage.TABS -> {
                                uniqueItems(displayedTabs, key = { it.key }) { tab ->
                                    ToshiakiDismissibleDrawerRow(
                                        itemKey = tab.key,
                                        enabled = !isTabProtected(tab.key),
                                        onDismissed = ToshiakiRowRemoval.done { onTabsClosed(setOf(tab.key)) },
                                        allowRightSwipeOnly = true
                                    ) {
                                        ToshiakiThreadMetadataRow(
                                            tab = tab,
                                            active = tab.key == activeTabKey,
                                            protected = isTabProtected(tab.key),
                                            onClick = { onTabSelected(tab) },
                                            onLongClick = { contextTab = tab }
                                        )
                                    }
                                }
                            }
                            ClassicDrawerPage.HISTORY -> {
                                historyToolsView?.let { view -> toshiakiHistoryToolsHeaderItems(view) { historyTools.settings = com.valoser.futacha.shared.ui.board.HistoryViewSettings.Default } }
                                uniqueItems((historyToolsView?.entries ?: uniqueHistories).take(100), key = { it.canonicalUrl }) { entry ->
                                    ToshiakiDismissibleDrawerRow(
                                        itemKey = entry.canonicalUrl,
                                        onDismissed = onHistoryDeleted(entry),
                                        allowRightSwipeOnly = true
                                    ) {
                                        ToshiakiHistoryMetadataRow(
                                            entry = entry,
                                            openTab = uniqueTabs.firstOrNull { it.canonicalUrl == entry.canonicalUrl },
                                            onClick = { onHistorySelected(entry) },
                                            onLongClick = { contextHistory = entry },
                                            marks = historyToolsView?.marks?.get(entry.canonicalUrl).orEmpty()
                                        )
                                    }
                                }
                            }
                            ClassicDrawerPage.WATCHER -> {
                                if (externalWatcherSnapshot.available && externalWatcherSnapshot.message != null) {
                                    item {
                                        Text(
                                            externalWatcherSnapshot.message,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            color = LocalCompatibilityPalette.current.uiSecondaryText,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                                val externalEntries = externalWatcherSnapshot.entries.take(500)
                                itemsIndexed(
                                    externalEntries,
                                    key = { index, entry ->
                                        // A stale provider database can contain
                                        // duplicate/empty keys.  Keep the
                                        // displayed row stable enough for the
                                        // drawer, but never let malformed
                                        // watcher data crash LazyColumn.
                                        "external-watcher-${entry.key}-${entry.threadUrl}:$index"
                                    }
                                ) { index, entry ->
                                    ToshiakiDismissibleDrawerRow(
                                        itemKey = "external-watcher-${entry.key}-${entry.threadUrl}:$index",
                                        onDismissed = onExternalWatcherDelete(entry),
                                        allowRightSwipeOnly = true
                                    ) {
                                        ToshiakiExternalWatcherMetadataRow(
                                            entry = entry,
                                            onClick = { onExternalWatcherSelected(entry) },
                                            onLongClick = { contextExternalWatcher = entry }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    pendingClose?.let { batch ->
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF323232),
                            contentColor = Color.White,
                            shadowElevation = 4.dp
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    closedThreadUndoMessage(batch),
                                    modifier = Modifier.weight(1f),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(onClick = onUndoClose) {
                                    Text(
                                        "元に戻す",
                                        color = LocalCompatibilityPalette.current.closedThreadUndoAction,
                                        fontSize = 12.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                    if (leaveThreadLabel != null && leaveThreadAtBottom) {
                        TextButton(onClick = onLeaveThread, modifier = Modifier.fillMaxWidth().testTag("compat-drawer-leave-thread")) {
                            Text("← $leaveThreadLabel")
                        }
                    }
                    ToshiakiToolbar(
                        commands = listOf(
                            ToshiakiToolbarCommand("tabs", toshiakiDrawerToolbarArtwork("tabs"), "開いているタブ") { onPageSelected(ClassicDrawerPage.TABS) },
                            ToshiakiToolbarCommand("history", toshiakiDrawerToolbarArtwork("history"), "履歴") { onPageSelected(ClassicDrawerPage.HISTORY) },
                            ToshiakiToolbarCommand("watcher", toshiakiDrawerToolbarArtwork("watcher"), "巡回結果") {
                                onPageSelected(ClassicDrawerPage.WATCHER)
                                onRefreshExternalWatcher()
                            },
                            ToshiakiToolbarCommand("check_all", toshiakiDrawerToolbarArtwork("check_all"), "全タブ更新確認") {
                                onRefreshAllTabs()
                                transientMessage = "全タブの更新確認を開始しました"
                            },
                            ToshiakiToolbarCommand("settings", toshiakiDrawerToolbarArtwork("settings"), "設定", onClick = onOpenSettings)
                        ),
                        iconSize = TOSHIAKI_REFERENCE_DRAWER_TOOLBAR_ICON_DP.dp
                    )
                }
                transientMessage?.let { message ->
                    Text(
                        message,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 64.dp)
                            .background(Color(0xFF646464), RoundedCornerShape(18.dp))
                            .padding(8.dp),
                        color = Color.White,
                        fontSize = 12.sp
                    )
                    with(transientMessageState) { EndsAfter(running = !checkingDeadTabs) { 2_000 } }
                }
            }
        }
    }
    contextTab?.let { selected ->
        var protectFavorites by remember(selected.key) {
            mutableStateOf(TOSHIAKI_REFERENCE_DRAWER_PROTECT_FAVORITES_DEFAULT)
        }
        fun closeCandidates(action: ToshiakiDrawerTabCloseAction) {
            if (action == ToshiakiDrawerTabCloseAction.DEAD) {
                if (checkingDeadTabs) return
                val protect = protectFavorites
                contextTab = null
                checkingDeadTabs = true
                transientMessage = "スレッドの生存確認中…"
                deadTabCheckScope.launch {
                    try {
                        val keys = onCheckDeadTabs(protect)
                        if (keys.isNotEmpty()) onTabsClosed(keys)
                        transientMessage = if (keys.isEmpty()) {
                            "削除できる落ちスレは確認できませんでした"
                        } else {
                            "落ちたスレを${keys.size}件閉じました"
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        transientMessage = failure.toCompatUserMessage("生存確認に失敗しました")
                    } finally {
                        checkingDeadTabs = false
                    }
                }
                return
            }
            val keys = toshiakiDrawerTabCloseKeys(
                tabs = displayedTabs,
                selectedKey = selected.key,
                action = action,
                protectFavorites = protectFavorites
            )
            contextTab = null
            if (keys.isNotEmpty()) onTabsClosed(keys)
        }
        val protected = isTabProtected(selected.key)
        val protectionLabel = if (protected) "スレの保護を解除" else "スレを保護"
        ToshiakiLegacyChoiceDialog(
            onDismiss = { contextTab = null },
            choices = listOf(protectionLabel) + toshiakiDrawerTabContextLabels(),
            testTag = "compat-drawer-tab-context-menu",
            onChoice = { choice ->
                when (choice) {
                    protectionLabel -> onTabProtectionChange(selected, !protected)
                    "お気に入り" -> onTabFavoriteToggle(selected)
                    "削除する" -> closeCandidates(ToshiakiDrawerTabCloseAction.SELECTED)
                    "下のスレを全て削除する" -> closeCandidates(ToshiakiDrawerTabCloseAction.BELOW)
                    "他のスレを全て削除する" -> closeCandidates(ToshiakiDrawerTabCloseAction.OTHERS)
                    "落ちたスレを削除する" -> closeCandidates(ToshiakiDrawerTabCloseAction.DEAD)
                    "全て削除する" -> closeCandidates(ToshiakiDrawerTabCloseAction.ALL)
                }
            },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = protectFavorites,
                        onCheckedChange = { protectFavorites = it },
                        modifier = Modifier.testTag("compat-drawer-protect-favorites")
                    )
                    Text("お気に入りを保護する", fontSize = 14.sp)
                }
            }
        )
    }
    contextHistory?.let { selected ->
        ToshiakiLegacyChoiceDialog(
            onDismiss = { contextHistory = null },
            choices = toshiakiHistoryContextChoices(historyTools != null, historyTools?.refreshAvailable == true),
            onChoice = { choice ->
                when (choice) {
                    // No row to put back from the menu: the delete's failure is told by its own notice.
                    TOSHIAKI_HISTORY_CHOICE_DELETE -> { val _ = onHistoryDeleted(selected).start() }
                    TOSHIAKI_HISTORY_CHOICE_FILTER -> historyTools?.openFilter()
                    TOSHIAKI_HISTORY_CHOICE_ARCHIVE -> historyTools?.openArchive()
                    TOSHIAKI_HISTORY_CHOICE_REFRESH -> historyTools?.let { tools ->
                        if (!tools.refreshing) transientMessage = "履歴の一括更新を開始しました"
                        tools.refresh()
                    }
                    else -> confirmHistoryClear = true
                }
            }
        )
    }
    // A clear of the whole history asks first, saying what it reaches, as ふたばー風 and ふたったー風 do (L61: it went
    // at once, every mode's shared history, own-post records and auto-saved copies included).
    if (confirmHistoryClear) {
        FutachaAppLockAwareWindow { AlertDialog(
            modifier = Modifier.testTag("compat-history-clear-confirm"),
            onDismissRequest = { confirmHistoryClear = false },
            title = { Text("履歴をすべて削除しますか？") },
            // The shared history can hold far more rows than this mode lists (L61).
            text = { Text(when {
                sharedHistoryClearFailed -> "共有履歴の件数を確認できませんでした。履歴は変更していません。開き直して再試行してください。"
                historyClearCount != null && sharedHistoryClearCount == null -> "共有履歴の件数を確認しています…"
                else -> toshiakiHistoryClearConfirmation(maxOf(uniqueHistories.size, sharedHistoryClearCount ?: 0),
                    historyClearReachesEveryMode)
            }) },
            confirmButton = {
                TextButton(enabled = !sharedHistoryClearFailed && (historyClearCount == null || sharedHistoryClearCount != null),
                    onClick = { confirmHistoryClear = false; onHistoryCleared() }) { Text("削除する") }
            },
            dismissButton = { TextButton(onClick = { confirmHistoryClear = false }) { Text("キャンセル") } }
        ) }
    }
    contextExternalWatcher?.let { selected ->
        ToshiakiLegacyChoiceDialog(
            onDismiss = { contextExternalWatcher = null },
            choices = listOf("削除する", "全て削除する", "巡回管理"),
            onChoice = { choice ->
                when (choice) {
                    // No row to put back from the menu: the delete's failure is told by its own notice.
                    "削除する" -> { val _ = onExternalWatcherDelete(selected).start() }
                    "全て削除する" -> onExternalWatcherDeleteAll()
                    "巡回管理" -> onOpenExternalWatcherManager()
                }
            }
        )
    }
}

@Composable
private fun ToshiakiExternalWatcherMetadataRow(
    entry: ToshiakiExternalWatcherEntry,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    val primaryColor = if (entry.active) palette.text else Color(0xFFCCCCCC)
    val secondaryColor = if (entry.active) palette.uiSecondaryText else Color(0xFFCCCCCC)
    val replyColor = if (entry.active) Color(0xFF00897B) else Color(0xFFCCCCCC)
    val noThumb = toshiakiBitmapPainter(R.drawable.cmn_no_thumb)
    Row(
        modifier = Modifier.fillMaxWidth().height(TOSHIAKI_REFERENCE_DRAWER_WATCHER_ROW_DP.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = entry.thumbnailUrl.takeIf { LocalCompatDrawerVisible.current },
            imageLoader = LocalFutachaImageLoader.current,
            contentDescription = null,
            fallback = noThumb,
            error = noThumb,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(TOSHIAKI_REFERENCE_DRAWER_WATCHER_THUMBNAIL_DP.dp)
                .testTag("compat-drawer-watcher-thumb-${entry.key}")
                .graphicsLayer { alpha = if (entry.active) 1f else 0.33f }
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                entry.title.ifBlank { "No.${entry.threadUrl.substringAfterLast('/').substringBefore('.')}" },
                maxLines = 1,
                color = primaryColor,
                fontSize = 16.sp,
                textAlign = TextAlign.Center
            )
            Text(listOfNotNull(entry.boardName, entry.extractedKeyword?.takeIf(String::isNotBlank)).joinToString(" / "), maxLines = 1, color = secondaryColor, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${entry.replyCount}レス${if (entry.active) "" else "・落"}", maxLines = 1, fontSize = 16.sp, color = replyColor, textAlign = TextAlign.Center)
            Text(
                formatCompatDrawerWatcherTimestamp(entry.insertedAtEpochMillis),
                maxLines = 1,
                fontSize = 12.sp,
                color = secondaryColor,
                textAlign = TextAlign.Center
            )
        }
    }
    HorizontalDivider()
}

/**
 * Deletes the history of [entries] in every mode: one pass over the AppState history for all the closed threads, one
 * [dismissHistoryEntries] call, one write for the rows only the shared store has. It runs to the end even when the
 * screen goes away (audit 2026-11-11 P2-M1: per tab it re-read and converted the whole history and wrote once per tab,
 * and leaving the screen stopped it half way).
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun deleteCompatHistoryRowsAtOnce(
    modernStore: com.valoser.futacha.shared.state.AppStateStore?,
    compatibilityStore: ClassicStore,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository?,
    importedHistoryRepository: com.valoser.futacha.shared.repository.SavedThreadRepository?,
    entries: List<ClassicHistoryEntry>
) {
    if (entries.isEmpty()) return
    withContext(NonCancellable) {
        val wanted = entries.map { it.canonicalUrl }.toSet()
        val found: Map<String, List<com.valoser.futacha.shared.model.ThreadHistoryEntry>> =
            modernStore?.readHistory()?.let { history ->
                withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
                    history.mapNotNull { row -> row.toCompatHistoryEntry()?.canonicalUrl?.takeIf { it in wanted }?.let { it to row } }
                        .groupBy({ it.first }, { it.second })
                }
            }.orEmpty()
        val modern = mutableListOf<com.valoser.futacha.shared.model.ThreadHistoryEntry>()
        val sharedOnly = mutableListOf<String>()
        entries.forEach { entry ->
            // Every AppState row of that thread (audit F7): the AppState history can hold it under two board ids.
            val rows = found[entry.canonicalUrl].orEmpty().ifEmpty { listOfNotNull(entry.toModernThreadHistoryEntry()) }
            if (modernStore != null && rows.isNotEmpty()) modern += rows else sharedOnly += entry.canonicalUrl
        }
        if (modernStore != null && modern.isNotEmpty()) {
            val deleted = dismissHistoryEntries(
                stateStore = modernStore,
                autoSavedThreadRepository = autoSavedThreadRepository,
                importedHistoryRepository = importedHistoryRepository,
                compatibilityStore = compatibilityStore,
                entries = modern.distinct(),
            )
            if (sharedOnly.isNotEmpty()) compatibilityStore.deleteHistories(sharedOnly)
            deleted.toldWhenNotDone()
            return@withContext
        }
        if (sharedOnly.isNotEmpty()) compatibilityStore.deleteHistories(sharedOnly)
    }
}

/**
 * としあき(仮)'s store work tells a failure by its message: a deletion that wrote nothing, or left saved copies, is
 * thrown as one (it was only logged, and the person could not tell that a restorable copy stayed).
 */
internal fun com.valoser.futacha.shared.ui.HistoryDeletion.toldWhenNotDone() {
    when (this) {
        com.valoser.futacha.shared.ui.HistoryDeletion.Done -> Unit
        com.valoser.futacha.shared.ui.HistoryDeletion.NotWritten ->
            throw java.io.IOException(com.valoser.futacha.shared.ui.HISTORY_DELETION_NOT_WRITTEN_MESSAGE)
        is com.valoser.futacha.shared.ui.HistoryDeletion.SavedCopiesLeft -> {
            failures.forEach { Logger.e("CompatibilityApp", "History payload deletion failed", it) }
            throw java.io.IOException(com.valoser.futacha.shared.ui.HISTORY_DELETION_COPIES_LEFT_MESSAGE, failures.first())
        }
    }
}
