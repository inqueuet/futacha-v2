@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.Job
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.snapshots.SnapshotStateMap
import coil3.ImageLoader
import com.valoser.futacha.shared.util.StateRef
@Composable
internal fun ToshiakiGalleryScaffold(
    allMediaKeys: MutableSet<String>,
    apngMarkerCache: ToshiakiApngMarkerCache,
    apngMarkers: SnapshotStateMap<String, Boolean>,
    batchSaveFormatDialogRef: StateRef<Boolean>,
    batchSaveJobRef: StateRef<Job?>,
    contextPostRef: StateRef<ClassicPostSnapshot?>,
    galleryOverflowLabels: List<String>,
    gridState: LazyGridState,
    httpClient: FutachaHttp?,
    imageLoader: ImageLoader,
    landscapeColumns: Int,
    onBack: () -> Unit,
    onOpenCommonSettings: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenViewer: (Int, String?) -> Unit,
    overflowOpenRef: StateRef<Boolean>,
    portraitColumns: Int,
    postsRef: StateRef<List<ClassicPostSnapshot>>,
    postsLoadedRef: StateRef<Boolean>,
    saveModeRef: StateRef<Boolean>,
    savingMediaKeyRef: StateRef<String?>,
    selectedMediaKeysRef: StateRef<Set<String>>,
    threadPrivacyAlpha: Float,
    threadPrivacyEnabled: Boolean,
    thumbnailFallbackPostNosRef: StateRef<Set<String>>,
    thumbnailReloadTokensRef: StateRef<Map<String, Long>>,
) {
    var batchSaveFormatDialog by batchSaveFormatDialogRef
    var batchSaveJob by batchSaveJobRef
    var contextPost by contextPostRef
    var overflowOpen by overflowOpenRef
    var posts by postsRef
    var postsLoaded by postsLoadedRef
    var saveMode by saveModeRef
    var savingMediaKey by savingMediaKeyRef
    var selectedMediaKeys by selectedMediaKeysRef
    var thumbnailFallbackPostNos by thumbnailFallbackPostNosRef
    var thumbnailReloadTokens by thumbnailReloadTokensRef
    Scaffold(
        containerColor = SecondaryBackground,
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                title = {
                    Column(Modifier.padding(start = 16.dp)) {
                        Text("画像一覧")
                        Text(
                            if (saveMode) "${selectedMediaKeys.size}/${allMediaKeys.size}件選択" else "${posts.size}枚",
                            fontSize = 12.sp
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (saveMode) {
                            saveMode = false
                            selectedMediaKeys = emptySet()
                        } else onBack()
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") }
                },
                actions = {
                    if (saveMode) {
                        TextButton(onClick = {
                            selectedMediaKeys = if (toshiakiGalleryAllSelected(selectedMediaKeys, allMediaKeys)) {
                                emptySet()
                            } else {
                                allMediaKeys
                            }
                        }) {
                            Text(
                                if (toshiakiGalleryAllSelected(selectedMediaKeys, allMediaKeys)) "全解除" else "全選択",
                                color = SecondaryChromeContent
                            )
                        }
                        IconButton(
                            enabled = selectedMediaKeys.isNotEmpty() && batchSaveJob == null,
                            onClick = { batchSaveFormatDialog = true }
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = "選択したメディアを保存")
                        }
                        IconButton(onClick = {
                            saveMode = false
                            selectedMediaKeys = emptySet()
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = "選択を終了")
                        }
                    } else {
                        IconButton(
                            onClick = { saveMode = true },
                            modifier = Modifier.semantics { stateDescription = "OFF" }
                        ) {
                            Icon(
                                Icons.Filled.Download,
                                contentDescription = "一括保存",
                                tint = SecondaryChromeContent.copy(alpha = 0.62f)
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "その他") }
                        DropdownMenu(
                            expanded = overflowOpen,
                            onDismissRequest = { overflowOpen = false },
                            shape = RoundedCornerShape(2.dp),
                            containerColor = toshiakiPopupSurface(LocalCompatibilityPalette.current),
                            tonalElevation = 0.dp,
                            shadowElevation = 8.dp
                        ) {
                            DropdownMenuItem(text = { Text(galleryOverflowLabels[0]) }, colors = toshiakiMenuItemColors(), onClick = {
                                overflowOpen = false
                                onOpenSettings()
                            })
                            DropdownMenuItem(text = { Text(galleryOverflowLabels[1]) }, colors = toshiakiMenuItemColors(), onClick = {
                                overflowOpen = false
                                onOpenCommonSettings()
                            })
                            DropdownMenuItem(text = { Text(galleryOverflowLabels[2]) }, colors = toshiakiMenuItemColors(), onClick = {
                                overflowOpen = false
                                onOpenHelp()
                            })
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = SecondaryTeal,
                    titleContentColor = SecondaryChromeContent,
                    navigationIconContentColor = SecondaryChromeContent,
                    actionIconContentColor = SecondaryChromeContent
                )
            )
        },
        bottomBar = {}
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val columns = if (maxWidth > maxHeight) landscapeColumns else portraitColumns
            if (posts.isEmpty()) {
                Box(Modifier.fillMaxSize().testTag("compat-gallery-empty"), contentAlignment = Alignment.Center) {
                    if (postsLoaded) Text("画像はありません") else CircularProgressIndicator()
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier.fillMaxSize()
                ) {
                // A thread may expose the same media URL from more than one
                // post.  The URL remains the selection identity, but the
                // rendered item key must include its snapshot position so a
                // malformed/duplicated fixture cannot crash LazyGrid.
                itemsIndexed(posts, key = { index, post -> "${toshiakiMediaIdentity(post)}:$index" }) { index, post ->
                    val mediaIdentity = toshiakiMediaIdentity(post)
                    // Per-item values only: the cell skips unless its own
                    // marker, selection, fallback or reload token changes.
                    ToshiakiGalleryCell(
                        post = post,
                        mediaIdentity = mediaIdentity,
                        saveMode = saveMode,
                        selected = mediaIdentity in selectedMediaKeys,
                        apngMarker = apngMarkers[mediaIdentity],
                        useOriginalPreview = mediaIdentity in thumbnailFallbackPostNos,
                        reloadToken = thumbnailReloadTokens[mediaIdentity],
                        saving = savingMediaKey == mediaIdentity,
                        httpClient = httpClient,
                        apngMarkerCache = apngMarkerCache,
                        imageLoader = imageLoader,
                        privacyEnabled = threadPrivacyEnabled,
                        privacyAlpha = threadPrivacyAlpha,
                        onClick = {
                            when (toshiakiGalleryTapAction(saveMode)) {
                                ToshiakiGalleryTapAction.SELECT_MEDIA -> {
                                    selectedMediaKeys = if (mediaIdentity in selectedMediaKeys) {
                                        selectedMediaKeys - mediaIdentity
                                    } else {
                                        selectedMediaKeys + mediaIdentity
                                    }
                                }
                                ToshiakiGalleryTapAction.OPEN_VIEWER -> onOpenViewer(index, mediaIdentity)
                            }
                        },
                        onLongClick = { contextPost = post },
                        onApngResolved = { apngMarkers[mediaIdentity] = it },
                        onPreviewFailed = {
                            thumbnailFallbackPostNos = thumbnailFallbackPostNos + mediaIdentity
                        }
                    )
                }
                }
            }
        }
    }
}
