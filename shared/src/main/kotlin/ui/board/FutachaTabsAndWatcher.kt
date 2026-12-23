package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.model.ThreadPresence
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.classic.shownSiteTabs
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.toshiaki.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Clock
import com.valoser.futacha.shared.site.compatBoardKey

@Composable
internal fun FutachaDrawerTools(onOpenThread: (ThreadHistoryEntry) -> Unit) {
    val features = LocalFutachaSharedFeatures.current ?: return
    var tabsOpen by remember { mutableStateOf(false) }
    var watcherOpen by remember { mutableStateOf(false) }
    val colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground)
    Row(Modifier.fillMaxWidth()) {
        TextButton(onClick = { tabsOpen = true }, colors = colors, modifier = Modifier.weight(1f)) { Text("タブ一覧") }
        TextButton(onClick = { watcherOpen = true }, colors = colors, modifier = Modifier.weight(1f)) { Text("巡回") }
    }
    if (tabsOpen) FutachaTabsDialog(features, features.repository, onOpenThread, onDismiss = { tabsOpen = false })
    if (watcherOpen) FutachaWatcherDialog(features, onOpenThread, onDismiss = { watcherOpen = false })
}

/** Owner 2026-12-09 (standard parts): the row is the checkbox, for a tap on its words and for TalkBack. */
@Composable
private fun ProtectFavoritesRow(protect: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.testTag("futacha-tabs-protect").toggleable(value = protect, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = protect, onCheckedChange = null)
        Text("お気に入りを保護")
    }
}

@Composable
internal fun FutachaTabsDialog(
    features: FutachaSharedFeatures,
    repository: BoardRepository?,
    onOpenThread: (ThreadHistoryEntry) -> Unit,
    onDismiss: () -> Unit
) {
    val tabs by remember(features.store) { features.store.tabs.shownSiteTabs() }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<ClassicTab?>(null) }
    var protect by remember { mutableStateOf(true) }
    var undo by remember { mutableStateOf<ClosedTabBatch?>(null) }
    var busy by remember { mutableStateOf(false) }
    val messages = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var message by messages.state
    // The running action; "キャンセル" stops it (audit L30: the check of every tab went on after cancelling and closed
    // the tabs it found later, with the buttons off meanwhile).
    var running by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // A close a person asked for runs on lasting work, so closing the dialog never stops it half way; "キャンセル" stops
    // only the check of the tabs before it (the close itself is written whole).
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    fun perform(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) {
        if (busy) return
        busy = true
        // The flag is cleared however the work ends, also when "キャンセル" stops it before it started.
        running = lastingWork.launchAlwaysCleaning(cleanUp = { busy = false }) {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { messages.tell(failure.message ?: "タブを更新できませんでした") }
        }
    }
    LaunchedEffect(features.store) {
        try { undo = features.store.loadPendingClosedTabs(Clock.System.now().toEpochMilliseconds()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { message = "閉じたタブの記録を読み込めませんでした" }
    }
    FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, title = { Text("タブ一覧 (${tabs.size})") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it) }
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                uniqueItems(tabs, key = { it.key }) { tab ->
                    ListItem(
                        headlineContent = { Row(verticalAlignment = Alignment.CenterVertically) {
                            // may 1448795734: like としあき(仮)'s tab list, a fallen tab carries a 落ち mark.
                            val badge = threadStatusBadgeText(tab.confirmedStatus())
                            if (badge.isNotEmpty()) Text(badge, color = Color.White, fontSize = 12.sp,
                                modifier = Modifier.padding(end = 6.dp).background(Color.Black.copy(alpha = 0.85f))
                                    .padding(horizontal = 4.dp).testTag("futacha-tab-status-${tab.key}"))
                            // Grey whenever a mark is shown (落ち・隔離・削除), the same rule as the mark.
                            Text(tab.title, color = if (badge.isNotEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
                        } },
                        supportingContent = { Column {
                            val status = threadStatusText(tab.confirmedStatus())
                            Text("${tab.boardName}・${tab.replyCount}レス${if (status.isEmpty()) "" else "・$status"}")
                            CatalogNewRepliesBadge(tab.unreadCount)
                        } },
                        leadingContent = { TextButton(enabled = !busy, onClick = { perform {
                            // Closed meanwhile (Gone): the list follows the store and no longer shows it.
                            when (toggleFutachaTabFavorite(features.store, tab.key)) { TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit }
                        } }) { Text(if (tab.favorite) "★" else "☆") } },
                        trailingContent = { TextButton(enabled = !busy, onClick = { selected = tab; protect = true }) { Text("整理") } },
                        // may 1449250038: a long press opens the same 「タブを整理」 as the 整理 button.
                        modifier = Modifier.testTag("futacha-tab-row-${tab.key}").combinedClickable(
                            onLongClick = { if (!busy) { selected = tab; protect = true } }
                        ) { onDismiss(); onOpenThread(tab.toFutachaHistoryEntry()) }
                    )
                }
            }
            if (tabs.isEmpty()) Text("開いているスレッドはありません")
            Row {
                TextButton(enabled = !busy && repository != null, onClick = { perform {
                    val result = refreshCompatTabsInBackground(features.store, requireNotNull(repository), maxTabs = 100)
                    messages.tell(futachaCheckAllTabsNotice(result))
                } }) { Text("全タブを確認") }
                // Also offered by the host's snackbar for a tab closed elsewhere: once restored there, not here.
                val offeredUndo = undo?.takeUnless(features.closedTabsUndo::isRestored)
                TextButton(enabled = !busy && offeredUndo != null, modifier = Modifier.testTag("futacha-tabs-undo"), onClick = { perform {
                    offeredUndo?.let { features.closedTabsUndo.restore(features.store, it) }; undo = null
                } }) { Text("元に戻す") }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }) }
    selected?.let { tab -> FutachaAppLockAwareWindow {
        AlertDialog(onDismissRequest = { running?.cancel(); running = null; selected = null }, properties = DialogProperties(dismissOnClickOutside = !busy), title = { Text("タブを整理") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                ProtectFavoritesRow(protect) { protect = it }
                listOf(
                    "このスレを閉じる" to ToshiakiDrawerTabCloseAction.SELECTED,
                    "これより下を閉じる" to ToshiakiDrawerTabCloseAction.BELOW,
                    "他のスレを閉じる" to ToshiakiDrawerTabCloseAction.OTHERS,
                    "落ちたスレを閉じる" to ToshiakiDrawerTabCloseAction.DEAD,
                    "すべて閉じる" to ToshiakiDrawerTabCloseAction.ALL
                ).forEach { (label, action) ->
                    TextButton(enabled = !busy, onClick = { perform {
                        // Undone with this list's own "元に戻す"; the host's snackbar is not asked to offer it again.
                        val closed = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { features.store.closeTabs(toshiakiDrawerTabCloseKeys(features.store.tabs.first(), tab.key, action, protect), Clock.System.now().toEpochMilliseconds(), closedBy = com.valoser.futacha.shared.mode.ExperienceProfile.FUTACHA.persistedValue) }
                        // Nothing matched: nothing was closed, and the earlier close can still be undone.
                        if (closed == null) messages.tell("閉じるタブはありませんでした") else { undo = closed; message = null }
                        selected = null
                    } }) { Text(label) }
                    if (action == ToshiakiDrawerTabCloseAction.DEAD && repository != null) {
                        TextButton(enabled = !busy, modifier = Modifier.testTag("futacha-tabs-close-dead-checked"),
                            onClick = { perform {
                                val keys = futachaCheckedDeadTabCloseKeys({ features.store.tabs.first() }, protect) { url ->
                                    repository.probeThread(url) == ThreadPresence.GONE
                                }
                                if (keys.isEmpty()) {
                                    messages.tell("落ちたスレは見つかりませんでした")
                                } else {
                                    undo = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { features.store.closeTabs(keys, Clock.System.now().toEpochMilliseconds(), closedBy = com.valoser.futacha.shared.mode.ExperienceProfile.FUTACHA.persistedValue) }
                                    messages.tell("落ちたスレを${keys.size}件閉じました")
                                }
                                selected = null
                            } }) { Text("確認して落ちたスレを閉じる") }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { running?.cancel(); running = null; selected = null }) { Text("キャンセル") } })
    } }
}

/**
 * 「確認して落ちたスレを閉じる」: like 「落ちたスレを閉じる」 but asks the server about every
 * tab first (としあき(仮)'s explicit check: up to 4 at once, 10 s each; a failed check
 * counts as alive). Favorites stay when [protectFavorites].
 */
internal suspend fun futachaCheckedDeadTabCloseKeys(
    currentTabs: suspend () -> List<ClassicTab>,
    protectFavorites: Boolean,
    probeGone: suspend (String) -> Boolean
): Set<String> = checkCompatDeadTabCloseKeys(
    tabs = currentTabs(),
    protectFavorites = protectFavorites,
    currentTabs = currentTabs,
    probeGone = probeGone
)

/**
 * Second line of a crawl-result row: the word it matched, the board, the reply count and whether the
 * thread has gone. Spelled like としあき(仮) and ふたばー風 (the word in 「」, "落ち" for a dropped thread).
 */
internal fun futachaWatcherSubtitle(entry: ToshiakiExternalWatcherEntry): String = buildString {
    entry.extractedKeyword?.trim()?.takeIf { it.isNotEmpty() }?.let { append("「").append(it).append("」") }
    append(entry.boardName.orEmpty())
    append("・").append(entry.replyCount).append("レス")
    if (!entry.active) append("・落ち")
}

internal const val FUTACHA_WATCHER_DELETE_ALL_CONFIRMATION =
    "巡回結果をすべて削除しますか？\nふたちゃ・としあき(仮)・ふたばー風で共有している結果が消えます。"

/** The confirmation of "すべて削除" for the list shown: にじろぐ's rows go from にじろぐ, only the [count] shown. */
internal fun futachaWatcherDeleteAllConfirmation(fromNijilog: Boolean, count: Int): String =
    if (fromNijilog) "表示中のにじろぐ(仮)の結果 ${count}件を、にじろぐ(仮)から削除しますか？\n表示されていない結果は消えません。"
    else FUTACHA_WATCHER_DELETE_ALL_CONFIRMATION

@Composable
private fun FutachaWatcherDialog(features: FutachaSharedFeatures, onOpenThread: (ThreadHistoryEntry) -> Unit, onDismiss: () -> Unit) {
    val watcher = rememberCompatExternalWatcher(features.store)
    val results = rememberPatrolResults(watcher)
    val scope = rememberCoroutineScope()
    val snapshot = results.snapshot ?: ToshiakiExternalWatcherSnapshot()
    var managing by remember { mutableStateOf(false) }
    // The rows the confirmation names, as they were shown when it opened (a read since changes neither them nor the source).
    var confirmDeleteAll by remember { mutableStateOf<Pair<Boolean, List<ShownPatrolResult>>?>(null) }
    FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, title = { Text("巡回結果") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            snapshot.message?.let { Text(it) }
            results.notice?.let { Text(it) }
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(snapshot.entries.distinctBy { it.key }, key = { it.key }) { entry ->
                    ListItem(headlineContent = { Text(entry.title) },
                        supportingContent = { Text(futachaWatcherSubtitle(entry)) },
                        trailingContent = { entry.shown?.let { shown -> TextButton(onClick = { scope.launch {
                            // Its answer is shown from results.notice; the row is the list's, read again after it.
                            val _ = results.delete(shown)
                        } }) { Text("削除") } } },
                        modifier = Modifier.clickable {
                            val parsed = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(entry.threadUrl)
                            if (parsed != null) {
                                onDismiss()
                                onOpenThread(ThreadHistoryEntry(parsed.threadNo, compatBoardKey(parsed.canonicalBoardUrl),
                                    entry.title, entry.thumbnailUrl.orEmpty(), entry.boardName.orEmpty(), entry.threadUrl,
                                    entry.updatedAtEpochMillis, entry.replyCount))
                            }
                        })
                }
            }
            if (snapshot.entries.isEmpty()) Text("巡回管理からキーワードを登録できます")
            TextButton(onClick = { managing = true }) { Icon(Icons.Filled.Settings, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("巡回管理") }
            TextButton(onClick = { results.reload() }) { Text("保存済み結果を再読込") }
            TextButton(enabled = results.deletable.isNotEmpty(), onClick = {
                confirmDeleteAll = snapshot.fromNijilog to results.deletable
            }) { Text("すべて削除") }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }) }
    confirmDeleteAll?.let { (fromNijilog, shown) -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { confirmDeleteAll = null },
        title = { Text("巡回結果の削除") }, text = { Text(futachaWatcherDeleteAllConfirmation(fromNijilog, shown.size)) },
        confirmButton = { TextButton(onClick = {
            confirmDeleteAll = null
            scope.launch { results.deleteShown(shown) } // its answer is shown from results.notice
        }) { Text("すべて削除する") } },
        dismissButton = { TextButton(onClick = { confirmDeleteAll = null }) { Text("キャンセル") } }) } }
    if (managing) FutachaAppLockAwareWindow { ToshiakiWatcherManager(features.store, features.repository,
        onDismiss = { managing = false; results.reload() }, onResultsChanged = { results.reload() },
        onOpenExternal = watcher::openManager,
        onOpenHelp = { managing = false; onDismiss(); features.openSettings("help") }) }
}

/** What the tab list's "全タブを確認" tells when it is over, with what the time left unchecked (re-audit L81). */
internal fun futachaCheckAllTabsNotice(result: ClassicBackgroundRefreshResult): String =
    "更新${result.updatedTabs}件・落ち${result.deadTabs}件・失敗${result.failures}件${result.unfinishedNotice}"
