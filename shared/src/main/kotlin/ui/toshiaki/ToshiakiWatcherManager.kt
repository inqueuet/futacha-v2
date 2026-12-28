package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.repo.BoardRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import com.valoser.futacha.shared.util.fieldEdit

@OptIn(ExperimentalTime::class)
@Composable
internal fun ToshiakiWatcherManager(
    store: ClassicStore,
    repository: BoardRepository?,
    onDismiss: () -> Unit,
    onResultsChanged: () -> Unit,
    onOpenExternal: (() -> Result<Unit>)? = null,
    onOpenHelp: (() -> Unit)? = null,
    /** Where the results are listed, named in the instructions; null keeps the other modes' drawer wording. */
    resultsLocation: String? = null
) {
    val preferences by store.preferences.collectAsStateWithLifecycle(emptyMap())
    val boards by store.boards.collectAsStateWithLifecycle(emptyList())
    val rules = remember(preferences) { watchRulesToShow(preferences) }
    val unreadable = remember(preferences) { readStoredWatchRules(preferences) == StoredWatchRules.Unreadable }
    val scope = rememberCoroutineScope()
    val watchLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var diagnosticsOpen by remember { mutableStateOf(false) }
    if (diagnosticsOpen) WatchDiagnosticsDialog(store, repository, onDismiss = { diagnosticsOpen = false })
    val watcher = remember(store) { ClassicWatcherRepository(store) }
    var word by remember { mutableStateOf("") }
    var boardKey by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var boardMenu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var actionJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val openNotificationSettings = rememberCompatWatcherNotificationSettings()
    val requestNotificationPermission = rememberCompatWatcherNotificationPermission { granted ->
        scope.launch {
            try {
                watchLastingWork.async { store.savePreference(CLASSIC_WATCH_NOTIFY_KEY, if (granted) "ON" else "OFF") }.await()
                message = if (granted) "通知を有効にしました" else "通知が許可されていません。端末のアプリ設定を確認してください。"
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { message = error.message ?: "通知設定を保存できませんでした" }
        }
    }
    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        actionJob = scope.launch {
            try { action() } catch (error: CancellationException) { throw error }
            catch (error: Exception) { message = error.message ?: "処理に失敗しました" }
            finally { busy = false }
        }
    }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = { actionJob?.cancel(); onDismiss() },
        properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = !busy),
        title = { Text("巡回管理") },
        text = {
            // Up to 500 keyword rules: compose only the rows in view. The parts before and after
            // the rules are single items, so they are composed as one block exactly as before.
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
              item {
              Column(Modifier.fillMaxWidth()) {
                if (unreadable) Text(UNREADABLE_WATCH_RULES_NOTICE, color = MaterialTheme.colorScheme.error)
                Text("キーワードを含むカタログのタイトルを探します。結果は${resultsLocation ?: "ドロワーの「巡回」"}に保存され、開いたスレッドだけが閲覧履歴に入ります。")
                Text("標準はアプリ内巡回です。にじろぐのインストールや起動は不要です。自動巡回は画面を閉じてもOSの判断で実行されますが、省電力・強制停止などで遅延・停止します。")
                onOpenHelp?.let { openHelp -> TextButton(onClick = openHelp) { Text("履歴・巡回のヘルプ") } }
                TextButton(onClick = { diagnosticsOpen = true }) { Text("監視の確認状況") }
                Text("1. キーワードと板を選んで追加　2. 今すぐ巡回　3. ${resultsLocation ?: "ドロワーの巡回"}で結果を確認")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(preferences[CLASSIC_WATCH_ENABLED_KEY] != "OFF", enabled = !busy,
                        onCheckedChange = { runAction { watchLastingWork.async { store.savePreference(CLASSIC_WATCH_ENABLED_KEY, if (it) "ON" else "OFF") }.await() } },
                        modifier = Modifier.toshiakiControlLabel("自動巡回"))
                    Text("自動巡回", Modifier.toshiakiLabelReadByControl())
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(preferences[CLASSIC_WATCH_WIFI_KEY] == "ON", enabled = !busy,
                        onCheckedChange = { runAction { watchLastingWork.async { store.savePreference(CLASSIC_WATCH_WIFI_KEY, if (it) "ON" else "OFF") }.await() } },
                        modifier = Modifier.toshiakiControlLabel("自動巡回は従量制でない回線のみ"))
                    Text("自動巡回は従量制でない回線のみ", Modifier.toshiakiLabelReadByControl())
                }
                if (preferences[CLASSIC_WATCH_WIFI_KEY] == "ON") {
                    Text("回線を判別できない場合は自動巡回しません。", style = MaterialTheme.typography.bodySmall)
                }
                TextField(word, { word = fieldEdit(word, it, 100) }, label = { Text("キーワード") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(preferences[CLASSIC_WATCH_NOTIFY_KEY] != "OFF", enabled = !busy,
                        onCheckedChange = { if (it) requestNotificationPermission() else runAction { watchLastingWork.async { store.savePreference(CLASSIC_WATCH_NOTIFY_KEY, "OFF") }.await() } },
                        modifier = Modifier.toshiakiControlLabel("バックグラウンド巡回の新着を通知"))
                    Text("バックグラウンド巡回の新着を通知", Modifier.toshiakiLabelReadByControl())
                }
                TextButton(enabled = !busy, onClick = requestNotificationPermission) { Text("端末の通知を許可") }
                TextButton(onClick = { openNotificationSettings().onFailure { message = it.message } }) { Text("通知音・振動（端末の設定）") }
                Box {
                    TextButton(onClick = { boardMenu = true }) { Text(toshiakiWatchBoardLabel(boardKey, boards)) }
                    DropdownMenu(boardMenu, { boardMenu = false }) {
                        DropdownMenuItem(text = { Text("すべての板") }, onClick = { boardKey = null; boardMenu = false })
                        boards.forEach { board ->
                            DropdownMenuItem(text = { Text(board.name) }, onClick = { boardKey = board.key; boardMenu = false })
                        }
                    }
                }
                Row {
                    TextButton(enabled = !busy && word.isNotBlank(), onClick = {
                        runAction {
                            val index = editing
                            val rule = ClassicWatchRule(word.trim(), boardKey, index?.let { rules.getOrNull(it)?.enabled } ?: true)
                            watcher.editShown(rules) { next -> if (index != null && index in next.indices) next[index] = rule else next.add(rule) }
                            word = ""; editing = null
                        }
                    }) { Text(if (editing == null) "追加" else "変更を保存") }
                    if (editing != null) TextButton(onClick = { editing = null; word = "" }) { Text("取消") }
                }
              }
              }
              itemsIndexed(rules) { index, rule ->
                Column(Modifier.fillMaxWidth()) {
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val ruleBoard = toshiakiWatchBoardLabel(rule.boardKey, boards)
                        Checkbox(rule.enabled, enabled = !busy, onCheckedChange = { enabled ->
                            runAction { watcher.editShown(rules) { it[index] = rule.copy(enabled = enabled) } }
                        }, modifier = Modifier.toshiakiControlLabel("${rule.word}、$ruleBoard"))
                        Column {
                            Text(rule.word, Modifier.toshiakiLabelReadByControl())
                            Text(ruleBoard, Modifier.toshiakiLabelReadByControl())
                        }
                    }
                    Row {
                        TextButton(enabled = !busy, onClick = { editing = index; word = rule.word; boardKey = rule.boardKey }) { Text("編集") }
                        TextButton(enabled = !busy && index > 0, onClick = {
                            runAction { watcher.editShown(rules) { it.add(index - 1, it.removeAt(index)) }; editing = null }
                        }) { Text("↑") }
                        TextButton(enabled = !busy && index < rules.lastIndex, onClick = {
                            runAction { watcher.editShown(rules) { it.add(index + 1, it.removeAt(index)) }; editing = null }
                        }) { Text("↓") }
                        TextButton(enabled = !busy, onClick = { runAction { watcher.editShown(rules) { it.removeAt(index) }; editing = null } }) { Text("削除") }
                    }
                }
              }
              item {
              Column(Modifier.fillMaxWidth()) {
                TextButton(enabled = !busy && repository != null, onClick = {
                    runAction {
                        val result = refreshCompatTabsInBackground(store, repository!!,
                            nowEpochMillis = Clock.System.now().toEpochMilliseconds(),
                            checkUpdates = false, checkExistence = false, checkWatchWords = true)
                        message = toshiakiWatchPatrolNotice(result)
                        onResultsChanged()
                    }
                }) { Text(if (busy) "処理中…" else "今すぐ巡回（現在の回線を使用）") }
                if (onOpenExternal != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(preferences[CLASSIC_WATCH_EXTERNAL_KEY] == "ON", enabled = !busy, onCheckedChange = {
                            runAction { watchLastingWork.async { store.savePreference(CLASSIC_WATCH_EXTERNAL_KEY, if (it) "ON" else "OFF") }.await(); onResultsChanged() }
                        }, modifier = Modifier.toshiakiControlLabel("外部にじろぐの結果を表示"))
                        Text("外部にじろぐの結果を表示", Modifier.toshiakiLabelReadByControl())
                    }
                    Text("この画面の設定と「今すぐ巡回」はアプリ内巡回用です。外部の巡回は、にじろぐ側で設定・開始してください。")
                    TextButton(onClick = { onOpenExternal().onFailure { message = it.message } }) { Text("外部にじろぐを開く") }
                }
                message?.let { Text(it) }
              }
              }
            }
        },
        confirmButton = { TextButton(onClick = { actionJob?.cancel(); onDismiss() }) { Text(if (busy) "中止して閉じる" else "閉じる") } }
    ) }
}

/** What "今すぐ巡回" tells when it is over; not "完了" when the time left some unchecked (re-audit L81). */
internal fun toshiakiWatchPatrolNotice(result: ClassicBackgroundRefreshResult): String =
    (if (result.unfinished > 0) "巡回中断" else "巡回完了") +
        "：新着${result.newWatchMatches.size}件／失敗${result.failures}件${result.unfinishedNotice}"

/** The board a watch word is for, as its row and the form's button both say it: a deleted board is not 「すべての板」. */
internal fun toshiakiWatchBoardLabel(boardKey: String?, boards: List<com.valoser.futacha.shared.classic.ClassicBoard>): String =
    if (boardKey == null) "すべての板" else boards.firstOrNull { it.key == boardKey }?.name ?: "削除された板"
