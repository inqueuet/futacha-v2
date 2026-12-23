@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.ui.privacy.privacyWindowFilter
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import coil3.compose.AsyncImage
import com.valoser.futacha.shared.classic.ClassicExtractionKind
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.classicReferenceThreadNgCandidates
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.classicReferencePostContextLabels
import com.valoser.futacha.shared.classic.ClassicPosterIdentityProgress
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.ExperimentalFoundationApi
import com.valoser.futacha.shared.util.fieldEdit

@Composable
internal fun ToshiakiImageNgRegistrationDialog(
    imageUrl: String,
    initialMemo: String,
    onDismiss: () -> Unit,
    onRegister: (memo: String, localOnly: Boolean) -> Unit
) {
    var memo by remember(initialMemo) { mutableStateOf(initialMemo) }
    var localOnly by remember { mutableStateOf(true) }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("NG画像に登録") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                AsyncImage(
                    model = imageUrl,
                    imageLoader = LocalFutachaImageLoader.current,
                    contentDescription = "登録するNG画像",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(96.dp).background(Color.Black.copy(alpha = 0.13f))
                )
                Spacer(Modifier.height(12.dp))
                TextField(
                    value = memo,
                    onValueChange = { memo = fieldEdit(memo, it, MAX_COMPAT_NG_MEMO_CHARS) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 1,
                    maxLines = 4,
                    label = { Text("メモ") }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = localOnly, onCheckedChange = { localOnly = it })
                    Text("この板のみ")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRegister(memo.trim(), localOnly) }) { Text("登録する") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

/** Positions a quote popup around the clicked response instead of pinning it below the toolbar. */
internal class ToshiakiReplyPopupPositionProvider(
    private val anchorY: Int,
    private val minimumTopY: Int
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect,
        windowSize: IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val minTop = minimumTopY.coerceIn(0, windowSize.height)
        val bottom = anchorY.coerceIn(minTop, windowSize.height)
        val top = (bottom - popupContentSize.height).coerceAtLeast(minTop)
        val maxTop = (windowSize.height - popupContentSize.height).coerceAtLeast(minTop)
        return IntOffset(
            ((windowSize.width - popupContentSize.width) / 2).coerceAtLeast(0),
            top.coerceAtMost(maxTop)
        )
    }
}

@Composable
internal fun ToshiakiInlineMediaContextDialog(
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onReloadThumbnail: () -> Unit,
    onNgImage: () -> Unit,
    onCopyUrl: () -> Unit,
    onBrowser: () -> Unit,
    onShareUrl: () -> Unit,
    onShareImage: () -> Unit,
    searchTargets: List<ToshiakiImageSearchTarget> = ToshiakiImageSearchTarget.entries,
    onSearchTarget: (ToshiakiImageSearchTarget) -> Unit = {}
) {
    val entries = buildList<Pair<String, () -> Unit>> {
        val actions = listOf(onSave, onReloadThumbnail, onNgImage, onCopyUrl, onBrowser, onShareUrl, onShareImage)
        toshiakiThreadImageContextBaseLabels().zip(actions).forEach(::add)
        searchTargets.forEach { target ->
            add(target.label to { onSearchTarget(target) })
        }
    }
    ToshiakiLegacyChoiceDialog(
        onDismiss = onDismiss,
        choices = entries.map { it.first },
        onChoice = { choice -> entries.first { it.first == choice }.second() },
        testTag = "compat-thread-image-context-menu"
    )
}

@Composable
internal fun ToshiakiExtractionMenuDialog(
    ngCount: Int,
    onDismiss: () -> Unit,
    onKeyword: () -> Unit,
    onExtract: (ClassicExtractionKind, String) -> Unit
) {
    val entries = listOf(
        "自分の書き込み" to ClassicExtractionKind.OWN,
        "そうだねが多い" to ClassicExtractionKind.MANY_SAIDANE,
        "返信が多い" to ClassicExtractionKind.MANY_REPLIES,
        "削除されたレス" to ClassicExtractionKind.DELETED,
        "URLを含むレス" to ClassicExtractionKind.CONTAINS_URL,
        "画像レス" to ClassicExtractionKind.HAS_IMAGE
    )
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("抽出") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                entries.forEach { (label, kind) ->
                    TextButton(onClick = { onExtract(kind, label) }, modifier = Modifier.fillMaxWidth()) {
                        Text(label, modifier = Modifier.fillMaxWidth())
                    }
                }
                TextButton(onClick = onKeyword, modifier = Modifier.fillMaxWidth()) {
                    Text("キーワード", modifier = Modifier.fillMaxWidth())
                }
                TextButton(
                    onClick = { onExtract(ClassicExtractionKind.NG, "NG($ngCount)") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("NG($ngCount)", modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

@Composable
internal fun ToshiakiReplyPreviewPopup(
    posts: List<ClassicPostSnapshot>,
    ownPostNos: Set<String>,
    fontSize: Int,
    thumbnailSize: Int,
    upsThumbnailSize: Int = thumbnailSize,
    upsThumbnailMethod: String? = null,
    wifiConnected: Boolean = false,
    anchorY: Int = 0,
    minimumTopY: Int = 0,
    hideDefaultNameAndSubject: Boolean,
    simpleQuoteCount: Boolean,
    saidaneDisplayMode: String,
    saidaneThreshold: Int,
    privacyAlpha: Float,
    posterIdentityProgress: Map<String, List<ClassicPosterIdentityProgress>> = emptyMap(),
    onDismiss: () -> Unit,
    onQuoteClick: (Int, String) -> Unit,
    onUrlClick: (String) -> Unit,
    onMediaUrlClick: (String, ClassicPostSnapshot) -> Unit,
    onLongClick: (ClassicPostSnapshot) -> Unit,
    onHeaderClick: (ClassicPostSnapshot) -> Unit,
    onHeaderLongClick: (ClassicPostSnapshot) -> Unit,
    onMediaClick: (ClassicPostSnapshot) -> Unit,
    onMediaLongClick: (ClassicPostSnapshot) -> Unit
) {
    FutachaAppLockAwareWindow { Popup(
        popupPositionProvider = remember(anchorY, minimumTopY) {
            ToshiakiReplyPopupPositionProvider(anchorY, minimumTopY)
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true, dismissOnBackPress = true)
    ) {
        Surface(
            // Leave room for the status/action bar even on compact test
            // windows and small phones; the list remains scrollable inside.
            modifier = Modifier.privacyWindowFilter().fillMaxWidth().heightIn(max = 480.dp).testTag("compat-quote-popup"),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp
        ) {
            val quoteListState = remember(posts) { androidx.compose.foundation.lazy.LazyListState() }
            LazyColumn(Modifier.fillMaxWidth(), state = quoteListState) {
                uniqueItems(posts, key = { "${it.postNo}:${it.position}" }) { post ->
                    ToshiakiPostRow(
                        post = post,
                        ownPostNos = ownPostNos,
                        fontSize = fontSize,
                        thumbnailSize = thumbnailSize,
                        upsThumbnailSize = upsThumbnailSize,
                        upsThumbnailMethod = upsThumbnailMethod,
                        wifiConnected = wifiConnected,
                        privacyAlpha = privacyAlpha,
                        hideDefaultNameAndSubject = hideDefaultNameAndSubject,
                        simpleQuoteCount = simpleQuoteCount,
                        saidaneDisplayMode = saidaneDisplayMode,
                        saidaneThreshold = saidaneThreshold,
                        posterIdentityProgress = posterIdentityProgress[post.postNo].orEmpty(),
                        onQuoteClick = { query -> onQuoteClick(post.position, query) },
                        onUrlClick = onUrlClick,
                        onMediaUrlClick = { url -> onMediaUrlClick(url, post) },
                        onLongClick = { onLongClick(post) },
                        onHeaderClick = { onHeaderClick(post) },
                        onHeaderLongClick = { onHeaderLongClick(post) },
                        onMediaClick = { onMediaClick(post) },
                        onMediaLongClick = { onMediaLongClick(post) }
                    )
                }
            }
        }
    } }
}

@Composable
fun ToshiakiPostContextDialog(
    post: ClassicPostSnapshot,
    onDismiss: () -> Unit,
    onWeb: () -> Unit,
    onExtract: () -> Unit,
    onNg: () -> Unit,
    onDel: () -> Unit,
    onDelete: () -> Unit,
    onSaidane: () -> Unit,
    onQuick: () -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    markControls: @Composable () -> Unit = {},
    menuScalePercent: Int = 100
) {
    val screenWidthDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value }
    val size = toshiakiPostMenuSize(menuScalePercent, screenWidthDp)
    val actions = listOf(onWeb, onExtract, onNg, onDel, onDelete, onSaidane, onQuick, onReply, onCopy)
    val labels = classicReferencePostContextLabels().flatten()
    val rows = labels.zip(actions).chunked(3)
    // Keep the familiar action grid and outside-tap dismissal, with the
    // selected body above it so the target is clear before any action.
    FutachaAppLockAwareWindow { Popup(
        alignment = Alignment.Center,
        offset = IntOffset(0, with(LocalDensity.current) { 35.dp.roundToPx() }),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true, dismissOnBackPress = true)
    ) {
        Surface(
            modifier = Modifier.width(size.widthDp.dp).testTag("compat-post-menu"),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp
        ) {
            // On a short screen the menu scrolls instead of leaving it, at every size (18-20 only when it is large).
            Column(Modifier.verticalScroll(rememberScrollState())) {
                com.valoser.futacha.shared.ui.board.PostActionPreview(post.postNo, post.messageHtml)
                markControls()
                HorizontalDivider()
                rows.forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { (label, action) ->
                            Box(
                                modifier = Modifier.width((size.widthDp / 3f).dp).height(size.cellHeightDp.dp)
                                    .clickable(onClick = action)
                                    .semantics { role = Role.Button },
                                contentAlignment = Alignment.Center
                            ) { Text(label, maxLines = 1, fontSize = (14f * size.fontScale).sp) }
                        }
                    }
                }
            }
        }
    } }
}

@Composable
internal fun ToshiakiPostNgDialog(
    post: ClassicPostSnapshot,
    onDismiss: () -> Unit,
    onRegister: (ClassicNgKind, String, Boolean) -> Unit
) {
    var onlyThisThread by remember(post.postNo) {
        mutableStateOf(true)
    }
    val candidates = classicReferenceThreadNgCandidates(post).map { candidate ->
        candidate.kind to (candidate.value to candidate.value)
    }.ifEmpty {
        // Anonymous posts without a stable ID/IP/name can still be hidden.
        listOf(ClassicNgKind.THREAD_POST_NO to ("この投稿 No.${post.postNo}" to post.postNo))
    }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = null,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = onlyThisThread, onCheckedChange = { onlyThisThread = it })
                    Text("このスレッドのみ")
                }
                candidates.forEach { (kind, item) ->
                    TextButton(
                        onClick = { onRegister(kind, item.second, onlyThisThread) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(item.first, modifier = Modifier.fillMaxWidth()) }
                }
            }
        },
        confirmButton = {},
        dismissButton = {}
    ) }
}
