@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.classic.CLASSIC_UNTITLED_TAB_TITLE
import com.valoser.futacha.shared.ui.privacy.privacyWindowFilter
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.valoser.futacha.shared.classic.ClassicExtractionKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicPostActionCandidate
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.extractCompatPosts
import com.valoser.futacha.shared.classic.ClassicPosterIdentityProgress
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


private val toshiakiAppPostNumberRegex = Regex("[0-9]+")

/**
 * The id and address of a thread just started on [boardCanonicalUrl] from what the board answered: an あいもげ UUID
 * opens its `thread/{UUID}` (before, the first digits of the UUID were taken as a Futaba number and gave 「No.0」),
 * anything else the Futaba `res/{no}.htm` of the first number. Null when there is none.
 */
internal fun toshiakiCreatedThreadOf(boardCanonicalUrl: String, raw: String?): Pair<String, String>? {
    val text = raw?.trim().orEmpty()
    com.valoser.futacha.shared.site.siteThreadUrlOf(boardCanonicalUrl, text)?.let { return text.lowercase() to it }
    if (com.valoser.futacha.shared.site.aimogeBoardShapeOf(boardCanonicalUrl) != null) return null
    val number = toshiakiAppPostNumberRegex.find(text)?.value ?: return null
    return number to "${boardCanonicalUrl.trimEnd('/')}/res/$number.htm"
}
private val toshiakiAppDefaultPostLabelRegex = Regex("No\\.\\p{Nd}+", RegexOption.IGNORE_CASE)

/** A title that only stands in for the thread's own (blank, `No.N`, or a tab another mode made before it had one). */
internal fun isCompatPlaceholderTabTitle(title: String): Boolean {
    val normalized = title.trim()
    return normalized.isBlank() || normalized == CLASSIC_UNTITLED_TAB_TITLE || normalized.matches(toshiakiAppDefaultPostLabelRegex)
}
internal val toshiakiAppTrailingCountRegex = Regex("(\\p{Nd}+)[${REGEX_SPACE}]*$")

internal data class ToshiakiQuoteFrame(
    val title: String,
    val query: String,
    val posts: List<ClassicPostSnapshot>,
    val listState: LazyListState = LazyListState()
)

/**
 * The legacy viewer keeps extraction results in a full-width PopupWindow below
 * the thread action bar. It does not navigate away from the thread, and an
 * outside tap dismisses the window.
 */
private class ToshiakiExtractionPopupPositionProvider(
    private val minimumTopY: Int
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect,
        windowSize: IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val maxTop = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(
            0,
            minimumTopY.coerceIn(0, maxTop)
        )
    }
}

internal fun openCompatExtraction(
    scope: CoroutineScope,
    kind: ClassicExtractionKind,
    title: String,
    snapshot: ClassicThreadSnapshot?,
    tab: ClassicTab,
    ngRules: List<ClassicNgRule>,
    ownPostNos: Set<String>,
    saidaneThreshold: Int,
    quoteThreshold: Int,
    aiHiddenPostNos: Set<String> = emptySet(),
    onFrame: (ToshiakiQuoteFrame) -> Unit
) {
    scope.launch {
        val matches = withContext(AppDispatchers.parsing) {
            extractCompatPosts(
                posts = snapshot?.posts.orEmpty(),
                kind = kind,
                scopeKey = tab.key,
                boardKey = tab.boardKey,
                ngRules = ngRules,
                ownPostNos = ownPostNos,
                saidaneThreshold = saidaneThreshold,
                quoteThreshold = quoteThreshold,
                aiHiddenPostNos = aiHiddenPostNos
            )
        }
        onFrame(ToshiakiQuoteFrame(title, "extract:${kind.name}", matches))
    }
}

internal enum class ToshiakiPostSelectionMode { WEB, REPLY, COPY }

internal data class ToshiakiPostSelectionState(
    val mode: ToshiakiPostSelectionMode,
    val post: ClassicPostSnapshot,
    val candidates: List<ClassicPostActionCandidate>,
    val selected: Set<Int>
)

@Composable
internal fun ToshiakiExtractionResultPopup(
    frame: ToshiakiQuoteFrame,
    ownPostNos: Set<String>,
    fontSize: Int,
    thumbnailSize: Int,
    upsThumbnailSize: Int = thumbnailSize,
    upsThumbnailMethod: String? = null,
    wifiConnected: Boolean = false,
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
    onPostClick: (ClassicPostSnapshot) -> Unit,
    onLongClick: (ClassicPostSnapshot) -> Unit,
    onHeaderClick: (ClassicPostSnapshot) -> Unit,
    onHeaderLongClick: (ClassicPostSnapshot) -> Unit,
    onMediaClick: (ClassicPostSnapshot) -> Unit,
    onMediaLongClick: (ClassicPostSnapshot) -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    val density = LocalDensity.current
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val extractionHeight = with(density) {
        if (windowHeightPx > 0) {
            val bottomSafety = 40.dp.roundToPx()
            val minimumHeight = 240.dp.roundToPx()
            (windowHeightPx - minimumTopY - bottomSafety)
                .coerceAtLeast(minimumHeight)
                .toDp()
        } else {
            480.dp
        }
    }
    FutachaAppLockAwareWindow { Popup(
        popupPositionProvider = remember(minimumTopY) {
            ToshiakiExtractionPopupPositionProvider(minimumTopY)
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = true,
            dismissOnClickOutside = true,
            dismissOnBackPress = true
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(extractionHeight)
                .privacyWindowFilter()
                .testTag("compat-extraction-popup"),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp
        ) {
            Column {
                Text(
                    text = frame.title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.background)
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("compat-extraction-popup-title"),
                    color = palette.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                HorizontalDivider(color = ToshiakiDivider)
                if (frame.posts.isEmpty()) {
                    Text(
                        text = "該当するレスはありません",
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        color = palette.text
                    )
                } else {
                    // Lazy: an image-reply or common-word extraction on a 1000-reply
                    // thread can match hundreds of posts; only visible rows are built.
                    LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("compat-extraction-popup-list"), state = frame.listState) {
                        uniqueItems(frame.posts, key = { "${it.position}:${it.postNo}" }) { post ->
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
                                onClick = { onPostClick(post) },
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
            }
        }
    } }
}

@Composable
internal fun ToshiakiPostSelectionDialog(
    state: ToshiakiPostSelectionState,
    onStateChanged: (ToshiakiPostSelectionState) -> Unit,
    onDismiss: () -> Unit,
    onSearch: () -> Unit,
    onOverwrite: () -> Unit,
    onAppend: () -> Unit,
    onCopy: () -> Unit
) {
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (state.mode == ToshiakiPostSelectionMode.WEB) "Google検索" else "レス欄に…") },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (state.mode != ToshiakiPostSelectionMode.WEB) {
                        val ownWords = remember(state.candidates) { com.valoser.futacha.shared.classic.classicOwnWordsSelection(state.candidates) }
                        TextButton(
                            enabled = ownWords.isNotEmpty() && state.selected != ownWords,
                            modifier = Modifier.testTag("compat-post-selection-own-words"),
                            onClick = { onStateChanged(state.copy(selected = ownWords)) }
                        ) { Text("レス相手選択") }
                    }
                    TextButton(
                        enabled = state.selected.size < state.candidates.size,
                        onClick = { onStateChanged(state.copy(selected = state.candidates.indices.toSet())) }
                    ) { Text("全選択") }
                    TextButton(
                        enabled = state.selected.isNotEmpty(),
                        onClick = { onStateChanged(state.copy(selected = emptySet())) }
                    ) { Text("全解除") }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(state.candidates.size) { index ->
                        val item = state.candidates[index]
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable {
                                val selected = state.selected.toMutableSet()
                                if (!selected.add(index)) selected.remove(index)
                                onStateChanged(state.copy(selected = selected))
                            }.padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = index in state.selected,
                                onCheckedChange = {
                                    val selected = state.selected.toMutableSet()
                                    if (it) selected.add(index) else selected.remove(index)
                                    onStateChanged(state.copy(selected = selected))
                                }
                            )
                            if (state.mode == ToshiakiPostSelectionMode.WEB) {
                                Text(item.value, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            } else {
                                Column {
                                    Text(item.label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(item.value, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (state.mode == ToshiakiPostSelectionMode.WEB) {
                TextButton(onClick = onSearch) { Text("検索する") }
            } else {
                Row {
                    TextButton(enabled = state.selected.isNotEmpty(), onClick = onCopy) { Text("コピー") }
                    TextButton(enabled = state.selected.isNotEmpty(), onClick = onAppend) { Text("追加") }
                    TextButton(enabled = state.selected.isNotEmpty(), onClick = onOverwrite) { Text("上書き") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}
