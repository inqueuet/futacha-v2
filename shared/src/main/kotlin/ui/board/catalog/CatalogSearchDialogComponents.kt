package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.ui.image.LocalThumbnailGifAnimation
import com.valoser.futacha.shared.ui.image.stillPicture
import com.valoser.futacha.shared.ui.image.thumbnailStaysStill
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.util.CuttableSavedText
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.drawnCropped
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.MediaThumbnailFallbackIcon
import com.valoser.futacha.shared.ui.board.thread.ThreadFormDialog
import com.valoser.futacha.shared.ui.board.buildPastThreadSearchEmptyMessage
import com.valoser.futacha.shared.ui.board.buildPastThreadSearchIdleMessage
import com.valoser.futacha.shared.ui.board.buildPastThreadSearchNoticeTitle
import com.valoser.futacha.shared.ui.board.rememberImeClauseHighlight
import com.valoser.futacha.shared.ui.board.rememberSyncedTextInput

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CreateThreadDialog(
    boardName: String?,
    boardUrl: String = "",
    attachmentPickerPreference: AttachmentPickerPreference,
    preferredFileManagerPackage: String?,
    name: String,
    onNameChange: (String) -> Unit,
    email: String,
    onEmailChange: (String) -> Unit,
    title: String,
    onTitleChange: (String) -> Unit,
    comment: String,
    onCommentChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    selectedImage: com.valoser.futacha.shared.util.SanitizedAttachment?,
    onImageSelected: (com.valoser.futacha.shared.util.SanitizedAttachment?) -> Unit,
    pendingInput: ImageData?,
    onPendingInputChange: (ImageData?) -> Unit,
    isSubmitEnabled: Boolean,
    attachmentsEnabled: Boolean = true,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    bodyTextSize: ThreadBodyTextSize = ThreadBodyTextSize.Standard
) {
    val emailPresets = remember { listOf("ID表示", "IP表示", "sage") }

    ThreadFormDialog(
        title = "スレ立て",
        boardUrl = boardUrl,
        draftKey = com.valoser.futacha.shared.ui.board.thread.futachaPostDraftKey(boardUrl, threadId = null),
        subtitle = boardName?.takeIf { it.isNotBlank() },
        barColorScheme = MaterialTheme.colorScheme,
        attachmentPickerPreference = attachmentPickerPreference,
        preferredFileManagerPackage = preferredFileManagerPackage,
        emailPresets = emailPresets,
        comment = comment,
        onCommentChange = onCommentChange,
        name = name,
        onNameChange = onNameChange,
        email = email,
        onEmailChange = onEmailChange,
        subject = title,
        onSubjectChange = onTitleChange,
        password = password,
        onPasswordChange = onPasswordChange,
        selectedImage = selectedImage,
        onImageSelected = onImageSelected,
        pendingInput = pendingInput,
        onPendingInputChange = onPendingInputChange,
        onDismiss = onDismiss,
        onSubmit = onSubmit,
        onClear = onClear,
        isSubmitEnabled = isSubmitEnabled,
        attachmentsEnabled = attachmentsEnabled,
        sendDescription = "スレ立て",
        showSubject = true,
        showPassword = true,
        bodyTextSize = bodyTextSize
    )
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun PastThreadSearchNoticeDialog(
    scope: com.valoser.futacha.shared.network.ArchiveSearchScope?,
    onDismiss: () -> Unit,
    onContinue: (doNotShowAgain: Boolean) -> Unit
) {
    var doNotShowAgain by rememberSaveable { mutableStateOf(false) }

    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {
            onDismiss()
        },
        icon = {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null
            )
        },
        title = { Text(buildPastThreadSearchNoticeTitle()) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.valoser.futacha.shared.ui.board.pastThreadSearchNoticeMessages(scope).forEach { message ->
                        Text(
                            text = "・$message",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        // Owner 2026-12-09 (standard parts): the row is the checkbox for TalkBack too.
                        .toggleable(value = doNotShowAgain, role = androidx.compose.ui.semantics.Role.Checkbox) {
                            doNotShowAgain = it
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = doNotShowAgain,
                        onCheckedChange = null
                    )
                    Text(
                        text = "次回から表示しない",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onContinue(doNotShowAgain)
            }) {
                Text("検索へ進む")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
            }) {
                Text("閉じる")
            }
        }
    ) }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun PastThreadSearchDialog(
    initialQuery: String,
    onDismiss: () -> Unit,
    onSearch: (query: String) -> Unit
) {
    var query by rememberSaveable(initialQuery, stateSaver = CuttableSavedText) { mutableStateOf(initialQuery) }
    val queryInputState = rememberSyncedTextInput(
        text = query,
        onTextChange = { query = it }
    )

    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {
            onDismiss()
        },
        icon = {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null
            )
        },
        title = { Text("過去スレ検索") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    state = queryInputState.state,
                    inputTransformation = queryInputState.inputTransformation,
                    outputTransformation = rememberImeClauseHighlight(queryInputState.state),
                    label = { Text("スレタイ / スレNo.") },
                    placeholder = { Text("例: テスト") },
                    lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSearch(query)
            }) {
                Text("検索")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
            }) {
                Text("キャンセル")
            }
        }
    ) }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun PastThreadSearchResultSheet(
    state: ArchiveSearchState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onItemSelected: (ArchiveSearchItem) -> Unit,
    query: String,
    archiveScope: com.valoser.futacha.shared.network.ArchiveSearchScope?,
    /** The search of every place ([pastSearchAllSourcesOf]); null hides the button (no client, no words, あいもげ). */
    searchAllSources: (suspend () -> com.valoser.futacha.shared.network.ArchiveSearchAnswer)?
) {
    val currentSearchAll by androidx.compose.runtime.rememberUpdatedState(searchAllSources)
    val extraScope = androidx.compose.runtime.rememberCoroutineScope()
    var expanded by remember(query, archiveScope, state) { mutableStateOf<ArchiveSearchState?>(null) }
    val shownState = expanded ?: state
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "過去スレ検索結果",
                style = MaterialTheme.typography.titleMedium
            )
            // Every place's search: its answer is shown here, and its retry asks every place again (not the usual search).
            fun searchAllSources() {
                val search = currentSearchAll ?: return
                expanded = ArchiveSearchState.Loading
                extraScope.launch {
                    // Only leaving the sheet cancels this; a timeout inside is an answer that ends the spinner.
                    expanded = catalogArchiveSearchStateOf(search())
                }
            }
            if (searchAllSources != null) {
                TextButton(enabled = shownState !is ArchiveSearchState.Loading, onClick = { searchAllSources() }) { Text("他の保存先も検索") }
            }
            (shownState as? ArchiveSearchState.Success)?.note?.let { note ->
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when (val state = shownState) {
                ArchiveSearchState.Idle -> {
                    Text(
                        text = buildPastThreadSearchIdleMessage(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                ArchiveSearchState.Loading -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text("検索中…")
                    }
                }

                is ArchiveSearchState.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        TextButton(onClick = {
                            if (expanded != null) searchAllSources() else onRetry()
                        }) {
                            Text("再試行")
                        }
                    }
                }

                is ArchiveSearchState.Success -> {
                    if (state.items.isEmpty()) {
                        Text(
                            text = buildPastThreadSearchEmptyMessage(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 24.dp)
                        ) {
                        itemsIndexed(state.items, key = { index, item -> "${item.server}/${item.board}/${item.threadId}:$index" }) { _, item ->
                                PastSearchResultRow(
                                    item = item,
                                    onClick = {
                                        onItemSelected(item)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    } }
}

@Composable
private fun PastSearchResultRow(
    item: ArchiveSearchItem,
    onClick: () -> Unit
) {
    val imageLoader = LocalFutachaImageLoader.current
    val platformContext = LocalPlatformContext.current
    val density = LocalDensity.current
    val thumbnailSizePx = remember(density) {
        with(density) { 56.dp.roundToPx() }
    }
    val still = thumbnailStaysStill(item.thumbUrl, LocalThumbnailGifAnimation.current)
    val thumbnailRequest = remember(platformContext, item.thumbUrl, thumbnailSizePx, still) {
        ImageRequest.Builder(platformContext)
            .data(item.thumbUrl)
            .crossfade(false)
            .size(thumbnailSizePx, thumbnailSizePx).drawnCropped(true)
            .stillPicture(still)
            .build()
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        tonalElevation = 1.dp,
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val painter = rememberAsyncImagePainter(
                model = thumbnailRequest,
                imageLoader = imageLoader
            )
            val painterState by painter.state.collectAsStateWithLifecycle()
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                when (painterState) {
                    is AsyncImagePainter.State.Error, is AsyncImagePainter.State.Empty -> {
                        MediaThumbnailFallbackIcon(
                            url = item.thumbUrl,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    else -> {
                        Image(
                            painter = painter,
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.title.orEmpty().ifBlank { "無題" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${item.server}/${item.board}  No.${item.threadId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (item.replyCount > 0 || item.totalBytes != null) {
                    Text(
                        text = buildPastSearchResultMetaText(item),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                item.status?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                item.uploadedAt?.let { uploadedAt ->
                    Text(
                        text = "uploaded: $uploadedAt",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun buildPastSearchResultMetaText(item: ArchiveSearchItem): String {
    return buildList {
        if (item.replyCount > 0) add("${item.replyCount}レス")
        item.totalBytes?.let { add(formatPastSearchBytes(it)) }
    }.joinToString(" / ")
}

private fun formatPastSearchBytes(bytes: Long): String {
    if (bytes < 1024L) return "${bytes}B"
    val kib = bytes / 1024.0
    if (kib < 1024.0) return "${kib.toOneDecimalString()}KB"
    val mib = kib / 1024.0
    return "${mib.toOneDecimalString()}MB"
}

private fun Double.toOneDecimalString(): String {
    val scaled = (this * 10.0).roundToLong()
    val whole = scaled / 10L
    val fraction = scaled % 10L
    return if (fraction == 0L) "$whole" else "$whole.$fraction"
}
