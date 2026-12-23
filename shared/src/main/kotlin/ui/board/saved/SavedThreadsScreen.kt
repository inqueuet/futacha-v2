package com.valoser.futacha.shared.ui.board.saved

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.util.cutText
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.repository.SavedThreadRepository
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import kotlin.math.pow
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.FutachaScreenSnackbarHost
import com.valoser.futacha.shared.ui.board.ProvideThreadTextSizeTypography
import com.valoser.futacha.shared.ui.board.formatSize
/**
 * 保存済みスレッド一覧画面
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedThreadsScreen(
    repository: SavedThreadRepository,
    onThreadClick: (SavedThread) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    bodyTextSize: ThreadBodyTextSize = ThreadBodyTextSize.Standard,
    recoverUnindexedThreads: Boolean = false,
    /** Extra content under the summary (ふたちゃ shows its MHT files here); null changes nothing. */
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
    /**
     * The list as last loaded, kept by the caller (the futacha mode keeps it with the back stack entry, 11-5). Null
     * makes a fresh one with the screen, which loads as before.
     */
    listState: SavedThreadsListViewModel? = null
) {
    val list = remember(listState, repository) { (listState ?: SavedThreadsListViewModel()).apply { bind(repository) } }
    var threads by list::threads
    var isLoading by list::isLoading
    var totalSize by list::totalSize
    var loadError by list::loadError
    var deleteConfirmTarget by remember(repository) { mutableStateOf<SavedThread?>(null) }
    var deletingThread by remember(repository) { mutableStateOf<SavedThread?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val notices = com.valoser.futacha.shared.ui.board.rememberFutachaNotices(snackbarHostState)
    val coroutineScope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()

    suspend fun reloadSavedThreads(showLoadingState: Boolean, showAsScreenError: Boolean): Boolean {
        if (showLoadingState) {
            isLoading = true
        }
        if (showAsScreenError) {
            loadError = null
        }
        try {
            // Also once the index came from an older backup after a damaged index.json: saves indexed since are on disk
            // but were no longer listed (the auto-save repository says no; it is never recovered).
            if (recoverUnindexedThreads || repository.needsRecoveryAfterADamagedIndex()) {
                val _ = repository.recoverUnindexedThreads().getOrThrow()
            }
            loadSavedThreadsSnapshot(repository).getOrThrow().let { snapshot ->
                threads = snapshot.threads
                totalSize = snapshot.totalSize
            }
            list.loaded()
            return true
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // A timeout from loadSavedThreadsSnapshot is a load failure, not a
            // cancellation of this screen; treat it like any other error.
            val message = buildSavedThreadsLoadErrorMessage(e)
            if (showAsScreenError) {
                loadError = message
            } else {
                snackbarHostState.showSnackbar(message)
            }
            return false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = buildSavedThreadsLoadErrorMessage(e)
            if (showAsScreenError) {
                loadError = message
            } else {
                snackbarHostState.showSnackbar(message)
            }
            return false
        } finally {
            if (showLoadingState) {
                isLoading = false
            }
        }
    }

    // System Back / the iOS edge swipe return to the caller like the toolbar button;
    // without this Android Back finished the Activity from the saved-thread list.
    BackHandler(onBack = onBack)

    // FIX: データ読み込みにタイムアウトとエラーハンドリングを追加
    LaunchedEffect(repository) {
        // A list already loaded (back from a thread in the futacha mode) stays on show while it reloads; a failure
        // then comes as a snackbar instead of replacing the list.
        val shown = list.hasLoaded
        reloadSavedThreads(showLoadingState = !shown, showAsScreenError = !shown)
    }

    // Read the summary state in this composition scope. Reading it only inside Scaffold's
    // subcomposed topBar can leave the initial loading value cached after the list has loaded.
    val savedThreadsSummary = buildSavedThreadsSummaryText(
        threadCount = threads.size,
        totalSize = totalSize,
        isLoading = isLoading
    )
    ProvideThreadTextSizeTypography(bodyTextSize) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("保存済みスレッド")
                },
                navigationIcon = {
                    IconButton(onClick = {
                        onBack()
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "戻る"
                        )
                    }
                }
            )
        },
        snackbarHost = { FutachaScreenSnackbarHost(snackbarHostState) },
        modifier = modifier
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            savedThreadsSummary?.let { summary ->
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            extraContent?.invoke(this)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
            when (val contentState = resolveSavedThreadsContentState(isLoading, loadError, threads)) {
                SavedThreadsContentState.Loading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                is SavedThreadsContentState.Error -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = contentState.message,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error
                        )
                        Button(onClick = {
                            coroutineScope.launch {
                                reloadSavedThreads(showLoadingState = true, showAsScreenError = true)
                            }
                        }) {
                            Text("再試行")
                        }
                    }
                }
                SavedThreadsContentState.Empty -> {
                    Text(
                        text = "保存済みスレッドがありません",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                is SavedThreadsContentState.Data -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        uniqueItems(contentState.threads, key = { it.storageId ?: "${it.boardId}:${it.threadId}" }) { thread ->
                            SavedThreadCard(
                                thread = thread,
                                onClick = {
                                    onThreadClick(thread)
                                },
                                onDeleteClick = {
                                    deleteConfirmTarget = thread
                                }
                            )
                        }
                    }
                }
            }
            }
        }

        // 削除確認ダイアログ
        deleteConfirmTarget?.let { thread ->
            FutachaAppLockAwareWindow { AlertDialog(
                onDismissRequest = {
                    deleteConfirmTarget = null
                },
                title = { Text("スレッドを削除") },
                text = {
                    Text("「${thread.title}」を削除しますか？\nこの操作は取り消せません。")
                },
                confirmButton = {
                    TextButton(
                        enabled = deletingThread == null,
                        onClick = {
                            // Close the dialog first (showSnackbar suspends for
                            // seconds) and ignore repeated taps while deleting.
                            if (deletingThread != null) return@TextButton
                            deletingThread = thread
                            deleteConfirmTarget = null
                            // The delete runs on lasting work (leaving the screen does not stop it half way); what it
                            // tells goes to the app's notices, seen on whatever screen is up then.
                            lastingWork.asScope.launchAlwaysCleaning(cleanUp = { deletingThread = null }) {
                                val deleteOutcome = resolveSavedThreadsDeleteUiOutcome(
                                    deleteSavedThreadAndReload(
                                        repository = repository,
                                        thread = thread
                                    )
                                )
                                deletingThread = null
                                deleteOutcome.updatedSnapshot?.let { snapshot ->
                                    threads = snapshot.threads
                                    totalSize = snapshot.totalSize
                                }
                                notices(deleteOutcome.message)
                            }
                        }
                    ) {
                        Text("削除")
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        deleteConfirmTarget = null
                    }) {
                        Text("キャンセル")
                    }
                }
            ) }
        }
    }
    }
}

/**
 * 保存済みスレッドカード
 */
@Composable
private fun SavedThreadCard(
    thread: SavedThread,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // メイン情報
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // タイトル
                Text(
                    text = thread.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                // 板名
                Text(
                    text = thread.boardName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // ステータスバッジ
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusBadge(status = thread.status)
                }

                // 統計情報
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StatItem("投稿", thread.postCount.toString())
                    StatItem("画像", thread.imageCount.toString())
                    StatItem("動画", thread.videoCount.toString())
                    StatItem("容量", formatSize(thread.totalSize))
                }

                // 保存日時
                Text(
                    text = "保存日時: ${formatDate(thread.savedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 削除ボタン
            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.align(Alignment.Top)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "削除",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/**
 * ステータスバッジ
 */
@Composable
private fun StatusBadge(status: SaveStatus) {
    val (text, color) = when (status) {
        SaveStatus.DOWNLOADING -> savedThreadStatusLabel(status) to MaterialTheme.colorScheme.primary
        SaveStatus.COMPLETED -> savedThreadStatusLabel(status) to MaterialTheme.colorScheme.tertiary
        SaveStatus.FAILED -> savedThreadStatusLabel(status) to MaterialTheme.colorScheme.error
        SaveStatus.PARTIAL -> savedThreadStatusLabel(status) to MaterialTheme.colorScheme.secondary
    }

    AssistChip(
        onClick = {},
        label = {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = color.copy(alpha = 0.1f),
            labelColor = color
        ),
        border = null
    )
}

/**
 * 統計アイテム
 */
@Composable
private fun StatItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

internal fun formatDecimal(value: Double, decimals: Int): String {
    val factor = 10.0.pow(decimals)
    val rounded = kotlin.math.round(value * factor) / factor
    val parts = rounded.toString().split('.')
    val fraction = parts.getOrNull(1).orEmpty().padEnd(decimals, '0').cutText(decimals)
    return "${parts.first()}.$fraction"
}

internal fun savedThreadStatusLabel(status: SaveStatus): String {
    return when (status) {
        SaveStatus.DOWNLOADING -> "ダウンロード中"
        SaveStatus.COMPLETED -> "完了"
        SaveStatus.FAILED -> "失敗"
        SaveStatus.PARTIAL -> "一部"
    }
}

/**
 * 日時をフォーマット
 */
@OptIn(kotlin.time.ExperimentalTime::class)
internal fun formatDate(epochMillis: Long): String {
    val instant = Instant.fromEpochMilliseconds(epochMillis)
    val dateTime = instant.toLocalDateTime(TimeZone.currentSystemDefault())
    return dateTime.format(DateText.SLASH_DATE_MINUTE)
}
