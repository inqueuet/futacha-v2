package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.FutachaPostExtraActionRows
import com.valoser.futacha.shared.ui.board.LocalDelPostAndNg
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.ManualPostMarkActions
import com.valoser.futacha.shared.ui.board.PostActionPreview
import com.valoser.futacha.shared.ui.board.futachaReportConfirmationBody
import com.valoser.futacha.shared.ui.board.rememberStableTextInputState

/** 「レスメニューの大きさ」：the rows and their words grow together; the sheet scrolls when they no longer fit. */
@Composable
private fun ThreadPostMenuScale(content: @Composable () -> Unit) {
    val percent = com.valoser.futacha.shared.ui.toshiaki.toshiakiPostMenuScalePercent(LocalFutachaSharedFeatures.current
        ?.value("thread", com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY))
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides
            if (percent == 100) density else androidx.compose.ui.unit.Density(density.density * percent / 100f, density.fontScale),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun ThreadPostActionSheet(
    post: Post,
    onDismiss: () -> Unit,
    onQuote: () -> Unit,
    onNgRegister: () -> Unit,
    onSaidane: () -> Unit,
    isSaidaneEnabled: Boolean = true,
    onDelRequest: () -> Unit,
    onDelete: () -> Unit,
    onQuickQuote: (() -> Unit)? = null,
    onSelectCopy: (() -> Unit)? = null,
    onSelectSearch: (() -> Unit)? = null
) {
    var showReportConfirmation by remember(post.id) { mutableStateOf(false) }
    var alsoNg by remember(post.id) { mutableStateOf(false) }
    val delAndNg = LocalDelPostAndNg.current
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    FutachaAppLockAwareWindow { ModalBottomSheet(
        onDismissRequest = {
            onDismiss()
        },
        sheetState = sheetState
    ) { ThreadPostMenuScale {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            PostActionPreview(post.id, post.messageHtml)
            ManualPostMarkActions(post.id)
            Text(
                text = "No.${post.id} の操作",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            ListItem(
                leadingContent = {
                    Icon(Icons.Outlined.FormatQuote, contentDescription = null)
                },
                headlineContent = { Text("引用") },
                supportingContent = { Text("レス内容を返信欄にコピー") },
                modifier = Modifier.clickable {
                    onQuote()
                }
            )
            ListItem(
                leadingContent = {
                    Icon(Icons.Rounded.Block, contentDescription = null)
                },
                headlineContent = {
                    Text("NG登録")
                },
                supportingContent = {
                    Text("IDやワードをNG管理に追加")
                },
                modifier = Modifier.clickable {
                    onNgRegister()
                }
            )
            ListItem(
                leadingContent = {
                    Icon(Icons.Outlined.ThumbUp, contentDescription = null)
                },
                headlineContent = { Text("そうだね") },
                supportingContent = { Text("レスにそうだねを送信") },
                modifier = Modifier
                    .alpha(if (isSaidaneEnabled) 1f else 0.5f)
                    .clickable(
                        enabled = isSaidaneEnabled,
                        onClick = {
                            onSaidane()
                        }
                    )
            )
            ListItem(
                leadingContent = {
                    Icon(Icons.Outlined.Flag, contentDescription = null)
                },
                headlineContent = {
                    Text("DEL 依頼")
                },
                supportingContent = { Text("掲示板管理者へ削除依頼を送信") },
                modifier = Modifier.clickable {
                    showReportConfirmation = true
                }
            )
            ListItem(
                leadingContent = {
                    Icon(Icons.Outlined.Delete, contentDescription = null)
                },
                headlineContent = { Text("削除 (本人)") },
                supportingContent = { Text("削除キーでレスまたは画像を削除") },
                modifier = Modifier.clickable {
                    onDelete()
                }
            )
            if (LocalFutachaSharedFeatures.current != null &&
                onQuickQuote != null && onSelectCopy != null && onSelectSearch != null
            ) {
                FutachaPostExtraActionRows(onQuickQuote, onSelectCopy, onSelectSearch)
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    } } }
    if (showReportConfirmation) FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = { showReportConfirmation = false },
            title = { Text("削除依頼 No.${post.id}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(futachaReportConfirmationBody(post.id))
                    // Owner 2026-12-09 (standard parts): the row is the checkbox, for a tap on its words and for TalkBack.
                    if (delAndNg != null) Row(
                        Modifier.fillMaxWidth()
                            .toggleable(value = alsoNg, role = androidx.compose.ui.semantics.Role.Checkbox) { alsoNg = it },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = alsoNg, onCheckedChange = null)
                        Text("このレスをNGにも登録")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showReportConfirmation = false
                    if (alsoNg && delAndNg != null) { onDismiss(); delAndNg(post) }
                    else onDelRequest()
                }) {
                    Text("通報する")
                }
            },
            dismissButton = {
                TextButton(onClick = { showReportConfirmation = false }) {
                    Text("キャンセル")
                }
            }
        )
    }
}

@Composable
internal fun DeleteByUserDialog(
    post: Post,
    password: String,
    onPasswordChange: (String) -> Unit,
    imageOnly: Boolean,
    onImageOnlyChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val passwordInputState = rememberStableTextInputState(
        text = password,
        onTextChange = onPasswordChange
    )
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {
            onDismiss()
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
            }) {
                Text("削除")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
            }) {
                Text("キャンセル")
            }
        },
        title = { Text("No.${post.id} を削除") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = passwordInputState.value,
                    onValueChange = { nextValue ->
                        passwordInputState.onValueChange(nextValue)
                    },
                    label = { Text("削除キー") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                // Owner 2026-12-09 (standard parts): the row is the checkbox, for a tap on its words and for TalkBack.
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .toggleable(value = imageOnly, role = androidx.compose.ui.semantics.Role.Checkbox) { onImageOnlyChange(it) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = imageOnly,
                        onCheckedChange = null
                    )
                    Text("画像だけ消す")
                }
            }
        }
    ) }
}
