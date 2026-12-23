package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.lazy.uniqueKeyedItems
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.RestorePage
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarGlyph
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicToolbarMaster
import com.valoser.futacha.shared.classic.classicToolbarMenuItems
import com.valoser.futacha.shared.classic.classicToolbarOffersHidden
import com.valoser.futacha.shared.classic.classicToolbarStateLabel
import com.valoser.futacha.shared.classic.classicToolbarGlyph
import com.valoser.futacha.shared.classic.classicToolbarShowsOverflow
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.util.ScrollableToolbarRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.util.movedByKey
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToshiakiToolbarEditorScreen(
    surface: ClassicToolbarSurface,
    store: ClassicStore,
    /** The items as the calling mode names them (ふたちゃ's post toolbar names "discard" "閉じる"). */
    master: List<com.valoser.futacha.shared.classic.ClassicToolbarMasterItem> = classicToolbarMaster(surface),
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val palette = LocalCompatibilityPalette.current
    val listState = rememberLazyListState()
    val masterByKey = remember(master) { master.associateBy { it.key } }
    var items by remember(surface) { mutableStateOf<List<ClassicToolbarItem>>(emptyList()) }
    var loaded by remember(surface) { mutableStateOf(false) }
    val operationErrors = com.valoser.futacha.shared.ui.rememberScreenMessage(surface)
    var operationError by operationErrors.state
    // Phase 14 stage 4 (11-4): the drag (follow, auto-scroll at the list's edges) is Reorderable's; the order is saved
    // once, when the finger is lifted, as before.
    var dragging by remember { mutableStateOf(false) }
    var pendingPersist by remember(surface) { mutableStateOf<Job?>(null) }
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        items = items.movedByKey(from.key, to.key) { it.key }
    }

    fun persist(next: List<ClassicToolbarItem>) {
        val normalized = next.mapIndexed { index, item -> item.copy(position = index) }
        items = normalized
        val previous = pendingPersist
        pendingPersist = lastingWork.asScope.launchCompatScreenAction("CompatToolbar", {
            operationErrors.tell("ツールバーを保存できませんでした")
        }) {
            previous?.join()
            store.saveToolbar(surface, normalized)
            operationErrors.clear()
        }
    }

    fun moveItemBy(key: String, delta: Int): Boolean {
        if (dragging) return false
        val from = items.indexOfFirst { it.key == key }
        val to = from + delta
        if (from < 0 || to !in items.indices) return false
        persist(items.toMutableList().apply { add(to, removeAt(from)) })
        return true
    }

    // Leaves once: a second back while the last write ends is taken here and ignored (L57: each press launched its
    // own leave, so two quick presses went back two screens).
    var leaving by remember { mutableStateOf(false) }
    fun leaveAfterSaving() {
        if (leaving) return
        leaving = true
        val lastWrite = pendingPersist
        scope.launch {
            lastWrite?.join()
            // A write that failed is told here once (the screen stays); the next back leaves.
            if (operationError != null && lastWrite != null) {
                pendingPersist = null
                leaving = false
            } else onBack()
        }
    }

    LaunchedEffect(surface) {
        com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            store.loadToolbar(surface)
        }.onSuccess {
            items = it
            loaded = true
        }.onFailure {
            operationError = "ツールバーを読み込めませんでした"
            com.valoser.futacha.shared.util.Logger.e("CompatToolbar", "Toolbar load failed", it)
        }
    }

    BackHandler(enabled = true) { leaveAfterSaving() }

    Scaffold(
        containerColor = palette.background,
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                title = { Text("ツールバー編集") },
                navigationIcon = {
                    IconButton(onClick = { leaveAfterSaving() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = palette.chrome,
                    titleContentColor = palette.chromeContent,
                    navigationIconContentColor = palette.chromeContent
                )
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            operationError?.let { Text(it, modifier = Modifier.padding(16.dp)) }
            if (!loaded) {
                if (operationError == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("読み込み中…") }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("compat-toolbar-editor-list")
                ) {
                    uniqueKeyedItems(items, key = { it.key }) { _, rowKey, item ->
                      ReorderableItem(reorderState, key = rowKey) { isDragged ->
                       Column {
                        Row(
                            // reference app's catalog/thread/viewer toolbar
                            // editor uses a 60dp list item (including the
                            // 20dp left inset and 50dp drag handle).
                            modifier = Modifier.fillMaxWidth().height(60.dp)
                                .testTag("compat-toolbar-editor-row-${item.key}")
                                .graphicsLayer {
                                    alpha = if (isDragged) 0.1f else 1f
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f).fillMaxHeight()
                                    .toggleable(
                                        value = item.active,
                                        role = Role.Checkbox,
                                        onValueChange = { checked ->
                                            persist(items.map { candidate ->
                                                if (candidate.key == item.key) candidate.copy(active = checked, hidden = false) else candidate
                                            })
                                        }
                                    )
                                    .testTag("compat-toolbar-toggle-${item.key}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Spacer(
                                    Modifier.width(20.dp)
                                        .testTag("compat-toolbar-editor-left-inset-${item.key}")
                                )
                                Checkbox(
                                    checked = item.active,
                                    onCheckedChange = null,
                                    modifier = Modifier.testTag("compat-toolbar-checkbox-${item.key}")
                                )
                                ToshiakiToolbarArtworkIcon(
                                    // ToolbarData always previews the bypass-on
                                    // artwork in the editor; the live toolbar
                                    // swaps it according to the current setting.
                                    artwork = toshiakiToolbarArtwork(
                                        surface,
                                        item.key,
                                        selected = item.key == "bypass"
                                    ),
                                    contentDescription = null,
                                    tint = palette.text,
                                    preserveResourceColors = false,
                                    modifier = Modifier.size(30.dp).testTag("compat-toolbar-editor-icon-${item.key}")
                                )
                                Text(
                                    masterByKey[item.key]?.label ?: item.key,
                                    modifier = Modifier.weight(1f),
                                    fontSize = 14.sp,
                                    maxLines = 1
                                )
                            }
                            if (classicToolbarOffersHidden(surface) && !item.active) {
                                // reference app 18-20's third state: a command off the
                                // toolbar can also leave the その他 menu.
                                TextButton(
                                    onClick = {
                                        persist(items.map { candidate ->
                                            if (candidate.key == item.key) candidate.copy(hidden = !candidate.hidden) else candidate
                                        })
                                    },
                                    modifier = Modifier.testTag("compat-toolbar-state-${item.key}")
                                ) {
                                    Text(classicToolbarStateLabel(item), fontSize = 12.sp, color = palette.text, maxLines = 1)
                                }
                            }
                            Icon(
                                Icons.Filled.DragHandle,
                                contentDescription = "${masterByKey[item.key]?.label ?: item.key}を並び替え",
                                tint = palette.text.copy(alpha = 0.62f),
                                modifier = Modifier.size(50.dp).testTag("compat-toolbar-handle-${item.key}")
                                    // TalkBack (owner 2026-12-09): 上へ/下へ, one row at a time, saved as a finished drag is.
                                    .semantics {
                                        customActions = listOf(
                                            CustomAccessibilityAction("上へ") { moveItemBy(item.key, -1) },
                                            CustomAccessibilityAction("下へ") { moveItemBy(item.key, 1) }
                                        )
                                    }
                                    .draggableHandle(
                                        onDragStarted = { dragging = true },
                                        onDragStopped = {
                                            dragging = false
                                            persist(items)
                                        }
                                    )
                            )
                        }
                        HorizontalDivider()
                       }
                      }
                    }
                }
                ToshiakiToolbarPreviewRow(
                    surface = surface,
                    items = classicToolbarMenuItems(items),
                    master = masterByKey,
                    showMore = false,
                    active = false,
                    palette = palette
                )
                ToshiakiToolbarPreviewRow(
                    surface = surface,
                    items = items.filter(ClassicToolbarItem::active),
                    master = masterByKey,
                    showMore = classicToolbarShowsOverflow(surface, items),
                    active = true,
                    palette = palette
                )
            }
        }
    }
}

@Composable
private fun ToshiakiToolbarPreviewRow(
    surface: ClassicToolbarSurface,
    items: List<ClassicToolbarItem>,
    master: Map<String, com.valoser.futacha.shared.classic.ClassicToolbarMasterItem>,
    showMore: Boolean,
    active: Boolean,
    palette: ToshiakiPalette
) {
    if (items.isEmpty() && !showMore) return
    ScrollableToolbarRow(
        itemCount = items.size + if (showMore) 1 else 0,
        modifier = Modifier.fillMaxWidth().height(40.dp)
            .background(palette.chrome.copy(alpha = 0.14f))
            .testTag(if (active) "compat-toolbar-preview-active" else "compat-toolbar-preview-inactive"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { item ->
            Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                ToshiakiToolbarArtworkIcon(
                    artwork = toshiakiToolbarArtwork(
                        surface,
                        item.key,
                        selected = item.key == "bypass"
                    ),
                    contentDescription = master[item.key]?.label,
                    tint = palette.text.copy(alpha = if (active) 1f else 0.5f),
                    modifier = Modifier.size(24.dp)
                        .testTag("compat-toolbar-preview-${if (active) "active" else "inactive"}-${item.key}")
                )
            }
        }
        if (showMore) {
            Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                ToshiakiToolbarArtworkIcon(
                    artwork = toshiakiToolbarArtwork(surface, "other"),
                    contentDescription = "その他",
                    tint = palette.text,
                    modifier = Modifier.size(24.dp).testTag("compat-toolbar-preview-active-more")
                )
            }
        }
    }
}

internal fun toshiakiToolbarIcon(key: String): ImageVector = when (classicToolbarGlyph(key)) {
    ClassicToolbarGlyph.EDIT -> Icons.Filled.Edit
    ClassicToolbarGlyph.SEND -> Icons.AutoMirrored.Filled.Send
    ClassicToolbarGlyph.REFRESH -> Icons.Filled.Refresh
    ClassicToolbarGlyph.SEARCH -> Icons.Filled.Search
    ClassicToolbarGlyph.SORT -> Icons.AutoMirrored.Filled.Sort
    ClassicToolbarGlyph.BOARD -> Icons.Filled.Book
    ClassicToolbarGlyph.TABS -> Icons.Filled.ViewCarousel
    ClassicToolbarGlyph.PRIVACY -> Icons.Filled.Security
    ClassicToolbarGlyph.NETWORK -> Icons.Filled.Speed
    ClassicToolbarGlyph.CHECK_UPDATES -> Icons.Filled.Sync
    ClassicToolbarGlyph.UNDO -> ToshiakiReferenceCatalogUndoIcon
    ClassicToolbarGlyph.HISTORY -> ToshiakiReferenceCatalogDroppedIcon
    ClassicToolbarGlyph.FILTER -> Icons.Filled.FilterList
    ClassicToolbarGlyph.NG_TOGGLE -> Icons.Filled.Block
    ClassicToolbarGlyph.DRAWER -> Icons.Filled.Menu
    ClassicToolbarGlyph.TOP -> Icons.Filled.VerticalAlignTop
    ClassicToolbarGlyph.PAGE_UP -> Icons.Filled.KeyboardArrowUp
    ClassicToolbarGlyph.PAGE_DOWN -> Icons.Filled.KeyboardArrowDown
    ClassicToolbarGlyph.BOTTOM -> Icons.Filled.VerticalAlignBottom
    ClassicToolbarGlyph.GALLERY -> Icons.Filled.GridView
    ClassicToolbarGlyph.BACK_TO_POST -> Icons.Filled.Image
    ClassicToolbarGlyph.SCROLL -> ToshiakiReferenceThreadScrollIcon
    ClassicToolbarGlyph.SCREEN -> ToshiakiReferenceViewerScreenIcon
    ClassicToolbarGlyph.CLOSE -> Icons.Filled.Close
    ClassicToolbarGlyph.AUTO_SCROLL -> Icons.Filled.PlayArrow
    ClassicToolbarGlyph.PREVIOUS -> Icons.AutoMirrored.Filled.KeyboardArrowLeft
    ClassicToolbarGlyph.NEXT -> Icons.AutoMirrored.Filled.KeyboardArrowRight
    ClassicToolbarGlyph.SHARE -> Icons.Filled.Share
    ClassicToolbarGlyph.DOWNLOAD -> Icons.Filled.Download
    ClassicToolbarGlyph.ATTACH -> Icons.Filled.Image
    ClassicToolbarGlyph.UPLOAD -> Icons.Filled.CloudUpload
    ClassicToolbarGlyph.INFO -> Icons.Filled.Info
    ClassicToolbarGlyph.VOICE_INPUT -> Icons.Filled.Mic
    ClassicToolbarGlyph.DEVICE_INFO -> Icons.Filled.PhoneAndroid
    // Not the reload-undo arrow: the thread toolbar carries both (18-20 restore-closed).
    ClassicToolbarGlyph.RESTORE_CLOSED -> Icons.Filled.RestorePage
    ClassicToolbarGlyph.MORE -> Icons.Filled.MoreVert
}
