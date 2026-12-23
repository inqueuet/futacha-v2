package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.ui.lazy.uniqueItems
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.CatalogDisplayStyle
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.settings.SharedSettingsLink
import com.valoser.futacha.shared.ui.board.SyncedTextInput
import com.valoser.futacha.shared.ui.board.rememberImeClauseHighlight
import com.valoser.futacha.shared.ui.board.rememberSyncedTextInput

private const val DIALOG_MIN_CATALOG_GRID_COLUMNS = 2
private const val DIALOG_MAX_CATALOG_GRID_COLUMNS = 12

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogSettingsSheet(
    onDismiss: () -> Unit,
    onAction: (CatalogSettingsMenuItem) -> Unit
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))

    FutachaAppLockAwareWindow { ModalBottomSheet(
        onDismissRequest = {
            onDismiss()
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "設定メニュー",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            CatalogSettingsMenuItem.entries.forEach { menuItem ->
                ListItem(
                    leadingContent = { Icon(imageVector = menuItem.icon, contentDescription = null) },
                    headlineContent = {
                        Column {
                            Text(menuItem.label)
                            menuItem.description?.let { description ->
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable {
                            onAction(menuItem)
                        }
                )
            }
            LocalFutachaCatalogTools.current.forEach { tool ->
                ListItem(headlineContent = { Text(tool.label) },
                    leadingContent = { Icon(tool.icon, contentDescription = null) }, modifier = Modifier
                    .fillMaxWidth().clickable(enabled = tool.enabled) { onDismiss(); tool.action() })
            }
        }
    } }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun WatchWordsSheet(
    globalWatchWords: List<String>,
    boardWatchWordsOverride: List<String>?,
    effectiveBoardWatchWords: List<String>,
    boardName: String,
    isLoaded: Boolean,
    onAddGlobalWord: (String) -> Unit,
    onRemoveGlobalWord: (String) -> Unit,
    onAddBoardWord: (String) -> Unit,
    onRemoveBoardWord: (String) -> Unit,
    onClearBoardOverride: () -> Unit,
    onDismiss: () -> Unit,
    notices: androidx.compose.material3.SnackbarHostState?,
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    var globalInput by remember { mutableStateOf("") }
    var boardInput by remember { mutableStateOf("") }
    // A word added leaves its field once the list holds it: a word that could not be stored stays, to be added again.
    var globalAsked by remember { mutableStateOf<String?>(null) }
    var boardAsked by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(globalAsked, globalWatchWords) {
        val asked = globalAsked ?: return@LaunchedEffect
        if (addWatchWord(globalWatchWords, asked).shouldPersist) return@LaunchedEffect
        if (globalInput == asked) globalInput = ""
        globalAsked = null
    }
    androidx.compose.runtime.LaunchedEffect(boardAsked, boardWatchWordsOverride, effectiveBoardWatchWords) {
        val asked = boardAsked ?: return@LaunchedEffect
        if (addWatchWord(boardWatchWordsOverride ?: effectiveBoardWatchWords, asked).shouldPersist) return@LaunchedEffect
        if (boardInput == asked) boardInput = ""
        boardAsked = null
    }
    val globalInputState = rememberSyncedTextInput(
        text = globalInput,
        onTextChange = { globalInput = it }
    )
    val boardInputState = rememberSyncedTextInput(
        text = boardInput,
        onTextChange = { boardInput = it }
    )
    val features = LocalFutachaSharedFeatures.current
    var diagnosticsOpen by remember { mutableStateOf(false) }
    if (diagnosticsOpen && features != null) com.valoser.futacha.shared.ui.toshiaki.WatchDiagnosticsDialog(
        store = features.store, repository = features.repository, modernStore = features.appStateStore,
        onDismiss = { diagnosticsOpen = false })
    val boardWords = boardWatchWordsOverride ?: effectiveBoardWatchWords
    val isBoardOverridden = boardWatchWordsOverride != null

    FutachaAppLockAwareWindow { ModalBottomSheet(
        onDismissRequest = {
            onDismiss()
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "監視ワード",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "共通設定と板別設定を編集できます",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = {
                    onDismiss()
                }) {
                    Icon(Icons.Rounded.Close, contentDescription = "閉じる")
                }
            }

            com.valoser.futacha.shared.ui.board.SheetNotice(notices)
            if (features != null) TextButton(onClick = { diagnosticsOpen = true }) { Text("監視の確認状況・今すぐ確認") }

            WatchWordsSection(
                title = "共通",
                description = "板別設定がない板で使われます",
                words = globalWatchWords,
                input = globalInputState,
                onAddWord = {
                    globalAsked = globalInput
                    onAddGlobalWord(globalInput)
                },
                onRemoveWord = onRemoveGlobalWord,
                emptyMessage = "共通の監視ワードは登録されていません",
                enabled = isLoaded,
                modifier = Modifier.weight(1f, fill = false)
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (boardName.isBlank()) "この板" else boardName,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = if (isBoardOverridden) {
                            "板別設定を使用中"
                        } else {
                            "共通設定を継承中"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isBoardOverridden) {
                    TextButton(
                        onClick = {
                            onClearBoardOverride()
                        },
                        enabled = isLoaded
                    ) {
                        Text("共通に戻す")
                    }
                }
            }

            WatchWordsSection(
                title = "板別",
                description = if (isBoardOverridden) "空にするとこの板では監視しません" else "追加するとこの板専用の設定になります",
                words = boardWords,
                input = boardInputState,
                onAddWord = {
                    boardAsked = boardInput
                    onAddBoardWord(boardInput)
                },
                onRemoveWord = onRemoveBoardWord,
                emptyMessage = if (isBoardOverridden) {
                    "この板では監視ワードを使いません"
                } else {
                    "共通の監視ワードを継承しています"
                },
                enabled = isLoaded,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    } }
}

/**
 * Both sections take at most half of the sheet's remaining height (the board
 * header between them stays fixed) and their lists scroll inside it, so a long
 * common list never pushes the board section off-screen.
 */
@Composable
private fun WatchWordsSection(
    title: String,
    description: String,
    words: List<String>,
    input: SyncedTextInput,
    onAddWord: () -> Unit,
    onRemoveWord: (String) -> Unit,
    emptyMessage: String,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        OutlinedTextField(
            state = input.state,
            inputTransformation = input.inputTransformation,
            outputTransformation = rememberImeClauseHighlight(input.state),
            label = { Text("追加するワード") },
            placeholder = { Text("例: 夏休み") },
            lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
            enabled = enabled,
            trailingIcon = {
                IconButton(
                    onClick = {
                        if (input.state.text.isNotBlank()) {
                            onAddWord()
                        }
                    },
                    enabled = enabled && input.state.text.isNotBlank()
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "追加")
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        if (words.isEmpty()) {
            Text(
                text = emptyMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 72.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                uniqueItems(
                    items = words,
                    key = { entry -> "$title:$entry" }
                ) { entry ->
                    ListItem(
                        headlineContent = { Text(entry) },
                        trailingContent = {
                            IconButton(
                                onClick = {
                                    onRemoveWord(entry)
                                },
                                enabled = enabled
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "削除")
                            }
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DisplayStyleDialog(
    currentStyle: CatalogDisplayStyle,
    currentGridColumns: Int,
    onStyleSelected: (CatalogDisplayStyle) -> Unit,
    onGridColumnsSelected: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {
            onDismiss()
        },
        title = { Text("表示スタイル") },
        text = {
            // Owner 2026-12-09 (standard parts): each row is one radio button for TalkBack, in a group.
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                CatalogDisplayStyle.entries.forEach { style ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = style == currentStyle,
                                role = androidx.compose.ui.semantics.Role.RadioButton,
                                onClick = { onStyleSelected(style) }
                            )
                            .padding(vertical = 12.dp, horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = style == currentStyle,
                            onClick = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = style.label,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
                if (currentStyle == CatalogDisplayStyle.Grid && LocalFutachaSharedFeatures.current != null) {
                    SharedSettingsLink("catalog", "列数・文字・画像", "縦持ち・横持ちの列数を共通設定で変更")
                    // The real app sets the columns on the shared page, so the note has to be here too.
                    CatalogManyColumnsNote()
                } else if (currentStyle == CatalogDisplayStyle.Grid) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "列数",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        (DIALOG_MIN_CATALOG_GRID_COLUMNS..DIALOG_MAX_CATALOG_GRID_COLUMNS).forEach { columns ->
                            FilterChip(
                                selected = columns == currentGridColumns,
                                onClick = {
                                    onGridColumnsSelected(columns)
                                },
                                label = { Text("${columns}列") }
                            )
                        }
                    }
                    CatalogManyColumnsNote()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
            }) {
                Text("閉じる")
            }
        }
    ) }
}

// Above 6 columns the titles are not completed from each thread's head (one request per cell would be too many).
internal const val CATALOG_MANY_COLUMNS_NOTE = "7列以上では、カタログの題名をスレッドから補いません"

@Composable
private fun CatalogManyColumnsNote() {
    Text(
        text = CATALOG_MANY_COLUMNS_NOTE,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
}
