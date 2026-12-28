@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import com.valoser.futacha.shared.ui.util.ScrollableToolbarRow
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicOtherMenuItem
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.classicToolbarMenuItems
import com.valoser.futacha.shared.model.CatalogMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay


@Composable
internal fun ToshiakiCatalogSearchTopBar(
    query: String,
    resultCount: Int,
    onQueryChanged: (String) -> Unit,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val palette = LocalCompatibilityPalette.current
    val searchColors = toshiakiSearchBarColors(palette)
    LaunchedEffect(focusRequester) {
        delay(150)
        focusRequester.requestFocus()
        keyboardController?.show()
    }
    ToshiakiSearchBarFrame { TopAppBar(
        expandedHeight = 56.dp,
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChanged,
                singleLine = true,
                placeholder = { Text("検索文字", fontSize = 20.sp) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (query.isNotBlank()) Text("${resultCount}件", fontSize = 12.sp)
                            IconButton(
                                onClick = { onQueryChanged("") },
                                modifier = Modifier.testTag("compat-catalog-search-clear")
                            ) { Icon(Icons.Filled.Close, contentDescription = "入力を消去") }
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 15.dp, end = 8.dp)
                    .focusRequester(focusRequester),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = searchColors.content,
                    unfocusedTextColor = searchColors.content,
                    cursorColor = palette.inputCursor,
                    focusedPlaceholderColor = searchColors.hint,
                    unfocusedPlaceholderColor = searchColors.hint,
                    focusedTrailingIconColor = searchColors.content,
                    unfocusedTrailingIconColor = searchColors.content
                )
            )
        },
        navigationIcon = {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "検索を閉じる") }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = searchColors.container,
            navigationIconContentColor = searchColors.content,
            titleContentColor = searchColors.content
        )
    ) }
}

@Composable
internal fun ToshiakiCatalogSortDialog(
    selected: ClassicCatalogSort,
    onDismiss: () -> Unit,
    onSelected: (ClassicCatalogSort) -> Unit,
    /** Rows after the six orders (そ順・監視); none by default. */
    extraModes: List<ToshiakiCatalogExtraMode> = emptyList(),
    onExtraSelected: (ToshiakiCatalogExtraMode) -> Unit = {},
    viewedFirstEnabled: Boolean = false,
    onToggleViewedFirst: (() -> Unit)? = null,
    /** 「隔離」：隔離されたスレの一覧を開く。null なら出さない。 */
    onIsolated: (() -> Unit)? = null
) {
    val palette = LocalCompatibilityPalette.current
    ToshiakiBottomPopup(
        alignment = Alignment.BottomCenter,
        onDismiss = onDismiss
    ) {
        if (onToggleViewedFirst != null) TextButton(onClick = onToggleViewedFirst,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("compat-catalog-viewed-first")) {
            Text("更新時に閲覧スレを先頭へ：" + if (viewedFirstEnabled) "ON" else "OFF", color = toshiakiPopupContent(palette))
        }
        ClassicCatalogSort.entries.forEach { sort ->
            TextButton(
                onClick = { onSelected(sort) },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(
                    sort.displayLabel,
                    modifier = Modifier.fillMaxWidth(),
                    color = toshiakiPopupContent(palette)
                )
            }
        }
        extraModes.forEach { mode ->
            TextButton(
                onClick = { onExtraSelected(mode) },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("compat-catalog-sort-extra-${mode.storedValue}")
            ) {
                Text(
                    mode.label,
                    modifier = Modifier.fillMaxWidth(),
                    color = toshiakiPopupContent(palette)
                )
            }
        }
        if (onIsolated != null) TextButton(
            onClick = onIsolated,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("compat-catalog-sort-isolated")
        ) {
            Text(TOSHIAKI_ISOLATED_LIST_LABEL, modifier = Modifier.fillMaxWidth(), color = toshiakiPopupContent(palette))
        }
    }
}

internal val ClassicCatalogSort.displayLabel: String
    get() = when (this) {
        ClassicCatalogSort.CATALOG -> "カタログ"
        ClassicCatalogSort.NEW -> "新しい順"
        ClassicCatalogSort.OLD -> "古い順"
        ClassicCatalogSort.MANY -> "多い順"
        ClassicCatalogSort.FEW -> "少ない順"
        ClassicCatalogSort.LIVELY -> "勢い順"
    }

internal fun ClassicCatalogSort.toCatalogMode(): CatalogMode = when (this) {
    ClassicCatalogSort.CATALOG -> CatalogMode.Catalog
    ClassicCatalogSort.NEW -> CatalogMode.New
    ClassicCatalogSort.OLD -> CatalogMode.Old
    ClassicCatalogSort.MANY -> CatalogMode.Many
    ClassicCatalogSort.FEW -> CatalogMode.Few
    ClassicCatalogSort.LIVELY -> CatalogMode.Momentum
}

internal data class ToshiakiToolbarCommand(
    val key: String,
    val icon: ToshiakiToolbarArtwork,
    val label: String,
    val selected: Boolean = false,
    val showUpdateBadge: Boolean = false,
    /** Drawn dimmed but still tappable, to say why nothing happens (18-20 restore-closed). */
    val dimmed: Boolean = false,
    val onClick: (() -> Unit)? = null
)

@Composable
internal fun ToshiakiToolbar(
    surface: ClassicToolbarSurface? = null,
    commands: List<ToshiakiToolbarCommand>,
    items: List<ClassicToolbarItem>? = null,
    onOther: (() -> Unit)? = null,
    refreshingCommandKeys: Set<String> = emptySet(),
    iconSize: Dp = 24.dp
) {
    val byKey = commands.associateBy(ToshiakiToolbarCommand::key)
    val visibleCommands = items
        ?.filter(ClassicToolbarItem::active)
        ?.sortedBy(ClassicToolbarItem::position)
        ?.mapNotNull { byKey[it.key] }
        ?: commands
    val renderedCommands = if (onOther != null) {
        visibleCommands + ToshiakiToolbarCommand(
            "other",
            toshiakiToolbarArtwork(surface ?: ClassicToolbarSurface.CATALOG, "other"),
            "その他",
            onClick = onOther
        )
    } else {
        visibleCommands
    }
    Column(
        modifier = Modifier.fillMaxWidth().background(ToshiakiTeal).navigationBarsPadding()
            .testTag("compat-main-bottom-bar")
    ) {
        // Thread and catalog bars alike (M47, M76): defaults fit, "その他" stays pinned at the right edge.
        if (onOther != null) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(40.dp)) {
                val itemWidth = compactThreadToolbarItemWidth(maxWidth.value, renderedCommands.size).dp
                Row(Modifier.fillMaxSize()) {
                    ScrollableToolbarRow(itemCount = visibleCommands.size,
                        minItemWidth = TOSHIAKI_THREAD_TOOLBAR_MIN_ITEM_WIDTH_DP.dp,
                        modifier = Modifier.weight(1f).fillMaxHeight()) {
                        visibleCommands.forEach { command ->
                            ToshiakiToolbarButton(command, refreshingCommandKeys, iconSize,
                                Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                    // Keep the menu available even when a saved all-on toolbar needs to scroll.
                    ToshiakiToolbarButton(renderedCommands.last(), refreshingCommandKeys, iconSize,
                        Modifier.width(itemWidth).fillMaxHeight())
                }
            }
        } else {
            ScrollableToolbarRow(itemCount = renderedCommands.size, modifier = Modifier.fillMaxWidth().height(40.dp)) {
                renderedCommands.forEach { command ->
                    ToshiakiToolbarButton(command, refreshingCommandKeys, iconSize, Modifier.weight(1f).fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun ToshiakiToolbarButton(
    command: ToshiakiToolbarCommand,
    refreshingCommandKeys: Set<String>,
    iconSize: Dp,
    modifier: Modifier
) {
    val refreshing = command.key in refreshingCommandKeys
    // A clear white flash while pressed, like the original (aimg seq31); the teal ripple was hard to see.
    val pressSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    Box(
        modifier = modifier.testTag("compat-toolbar-command-${command.key}")
            .background(if (pressed) Color.White.copy(alpha = 0.45f) else Color.Transparent)
            .clickable(interactionSource = pressSource, indication = null,
                enabled = command.onClick != null && !refreshing, role = Role.Button,
                onClickLabel = command.label, onClick = command.onClick ?: {})
            .semantics { if (command.showUpdateBadge) stateDescription = "更新あり" },
        contentAlignment = Alignment.Center
    ) {
        if (refreshing) {
            CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = "更新中" },
                color = Color.White, strokeWidth = 2.dp)
        } else {
            ToshiakiToolbarArtworkIcon(artwork = command.icon, contentDescription = command.label,
                tint = when {
                    command.onClick == null || command.dimmed -> Color.White.copy(alpha = 0.38f)
                    command.selected -> Color(0xFFFFEB3B)
                    else -> Color.White
                }, modifier = Modifier.size(iconSize).testTag("compat-toolbar-icon-${command.key}"))
        }
    }
}

@Composable
private fun ToshiakiToolbarOverflowDialog(
    commands: List<ToshiakiToolbarCommand>,
    items: List<ClassicToolbarItem>,
    onDismiss: () -> Unit
) {
    val commandsByKey = commands.associateBy(ToshiakiToolbarCommand::key)
    val inactive = classicToolbarMenuItems(items.sortedBy(ClassicToolbarItem::position))
        .mapNotNull { commandsByKey[it.key] }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("その他") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (inactive.isEmpty()) Text("ツールバー外の操作はありません")
                inactive.forEach { command ->
                    TextButton(
                        enabled = command.onClick != null,
                        onClick = {
                            onDismiss()
                            command.onClick?.invoke()
                        }
                    ) {
                        ToshiakiToolbarArtworkIcon(
                            artwork = command.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(command.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
    ) }
}

@Composable
internal fun ToshiakiHierarchicalOtherMenuDialog(
    route: ClassicOtherMenuRoute,
    items: List<ClassicOtherMenuItem>,
    onDismiss: () -> Unit,
    onItem: (ClassicOtherMenuItem) -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    val visibleItems = if (route == ClassicOtherMenuRoute.CATALOG_ROOT || route == ClassicOtherMenuRoute.THREAD_ROOT) {
        items.filter(ClassicOtherMenuItem::enabled)
    } else {
        items
    }
    ToshiakiBottomPopup(onDismiss = onDismiss) {
        if (route == ClassicOtherMenuRoute.CATALOG_ROOT || route == ClassicOtherMenuRoute.THREAD_ROOT) {
            com.valoser.futacha.shared.ui.media.DeviceImageEditorMenuItem(onDismiss)
            com.valoser.futacha.shared.ui.media.DeviceVideoEditorMenuItem(onDismiss)
        }
        visibleItems.forEach { item ->
            TextButton(
                enabled = item.enabled,
                onClick = { onItem(item) },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(
                    text = buildString {
                        append(item.label)
                        if (item.childRoute != null) append("  ›")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    color = toshiakiPopupContent(palette)
                )
            }
        }
    }
}

/**
 * [commands] as one list that stays the same object while what is drawn of them is the same: built again on each
 * recomposition, the new list (a `List`, compared by identity) made every part it is passed to recompose with it, and
 * how many times depended on whether a load finished in the same frame as the step before it. A tap runs the action of
 * the latest list, so nothing it reads is stale.
 */
@Composable
internal fun rememberSteadyToolbarCommands(commands: List<ToshiakiToolbarCommand>): List<ToshiakiToolbarCommand> {
    val latest = androidx.compose.runtime.rememberUpdatedState(commands)
    val drawn = commands.map { it.copy(onClick = null) to (it.onClick != null) }
    return androidx.compose.runtime.remember(drawn) {
        commands.map { command ->
            if (command.onClick == null) command
            else command.copy(onClick = { latest.value.firstOrNull { it.key == command.key }?.onClick?.invoke() })
        }
    }
}
