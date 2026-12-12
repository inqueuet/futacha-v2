package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.ui.util.ScrollableToolbarRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.CatalogNavEntryId
import com.valoser.futacha.shared.ui.theme.LocalFutachaChromeColors
import com.valoser.futacha.shared.ui.board.rememberImeClauseHighlight
import com.valoser.futacha.shared.ui.board.rememberSyncedTextInput
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogTopBar(
    board: BoardSummary?,
    mode: CatalogMode,
    searchQueryState: State<String>,
    isSearchActive: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSearchActiveChange: (Boolean) -> Unit,
    onNavigationClick: () -> Unit,
    onModeSelected: (CatalogMode) -> Unit,
    onMenuAction: (CatalogMenuAction) -> Unit,
    // ふたちゃ's コンパクトヘッダー also thins the catalog bar to 48dp (may 1449174385).
    compact: Boolean = false
) {
    val chromeColors = LocalFutachaChromeColors.current
    var isMenuExpanded by remember { mutableStateOf(false) }
    val searchQuery by searchQueryState
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            focusRequester.requestFocus()
        } else {
            focusManager.clearFocus()
        }
    }

    TopAppBar(
        expandedHeight = if (compact && !isSearchActive) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
        navigationIcon = {
            IconButton(onClick = {
                onNavigationClick()
            }) {
                Icon(
                    imageVector = Icons.Outlined.Menu,
                    contentDescription = "履歴を開く"
                )
            }
        },
        title = {
            if (isSearchActive) {
                CatalogSearchTextField(
                    query = searchQuery,
                    onQueryChange = onSearchQueryChange,
                    focusRequester = focusRequester,
                    modifier = Modifier.fillMaxWidth()
                )
            } else if (compact) {
                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("catalog-top-bar-compact")
                ) {
                    Text(
                        text = board?.name ?: "カタログ",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = chromeColors.onBar,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = board?.name ?: "カタログ",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = chromeColors.onBar,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        actions = {
            if (isSearchActive) {
                IconButton(
                    onClick = {
                        if (searchQuery.isNotEmpty()) {
                            onSearchQueryChange("")
                        } else {
                            onSearchActiveChange(false)
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "検索を閉じる"
                    )
                }
            } else {
                IconButton(onClick = {
                    onSearchActiveChange(true)
                }) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "検索"
                    )
                }
                Box {
                    IconButton(onClick = {
                        isMenuExpanded = true
                    }) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = "メニュー"
                        )
                    }
                    DropdownMenu(
                        expanded = isMenuExpanded,
                        onDismissRequest = { isMenuExpanded = false },
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp,
                        shadowElevation = 8.dp
                    ) {
                        com.valoser.futacha.shared.ui.media.DeviceImageEditorMenuItem { isMenuExpanded = false }
                        com.valoser.futacha.shared.ui.media.DeviceVideoEditorMenuItem { isMenuExpanded = false }
                        CatalogMenuAction.entries.forEach { action ->
                            DropdownMenuItem(
                                text = { Text(action.label) },
                                onClick = {
                                    isMenuExpanded = false
                                    onMenuAction(action)
                                }
                            )
                        }
                    }
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = chromeColors.topBar,
            titleContentColor = chromeColors.onBar,
            navigationIconContentColor = chromeColors.onBar,
            actionIconContentColor = chromeColors.onBar
        )
    )
}

@Composable
internal fun CatalogNavigationBar(
    menuEntries: List<CatalogNavEntryConfig>,
    onNavigate: (CatalogNavEntryId) -> Unit,
    modifier: Modifier = Modifier,
    isRefreshing: Boolean = false,
    // ふたちゃ's コンパクトヘッダー: a 56dp bar whose items keep a small one-line label (icons alone were
    // hard to tell apart) and a 48dp-or-larger touch target (may 1449174385).
    compact: Boolean = false
) {
    val chromeColors = LocalFutachaChromeColors.current
    val visibleEntries = remember(menuEntries) {
        resolveCatalogNavBarEntries(menuEntries)
    }
    ScrollableToolbarRow(itemCount = visibleEntries.size, modifier = modifier, minItemWidth = 48.dp) {
        NavigationBar(
            modifier = Modifier.fillMaxWidth().then(
                if (compact) Modifier.height(56.dp + navigationBarBottomInset()).testTag("catalog-nav-compact") else Modifier
            ),
            containerColor = chromeColors.bottomBar,
            contentColor = chromeColors.onBar,
            windowInsets = NavigationBarDefaults.windowInsets
        ) {
            visibleEntries.forEach { entry ->
                val meta = entry.id.toMeta()
                CatalogNavActionItem(
                    enabled = !(isRefreshing && entry.id == CatalogNavEntryId.RefreshCatalog),
                    onClick = {
                        onNavigate(entry.id)
                    },
                    icon = {
                        if (isRefreshing && entry.id == CatalogNavEntryId.RefreshCatalog) {
                            CircularProgressIndicator(
                                // NavigationBar icons occupy a 24dp box. Keep the
                                // in-progress replacement in that same box so the
                                // refresh item does not visibly shrink mid-update.
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                                color = chromeColors.onBar
                            )
                        } else {
                            Icon(
                                imageVector = meta.icon,
                                contentDescription = meta.label
                            )
                        }
                    },
                    label = {
                        Text(
                            text = if (isRefreshing && entry.id == CatalogNavEntryId.RefreshCatalog) {
                                "更新中"
                            } else {
                                meta.label
                            },
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = if (compact) {
                                MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 0.sp)
                            } else {
                                MaterialTheme.typography.labelSmall
                            },
                            modifier = if (compact) Modifier.testTag("catalog-nav-compact-label") else Modifier
                        )
                    },
                    contentColor = chromeColors.onBar
                )
            }
        }
    }
}

/**
 * One action of the catalog's bottom bar. Owner 2026-12-09 (standard parts): these were NavigationBarItems that are
 * never selected, which TalkBack read as unselected tabs; they are buttons. The look is NavigationBarItem's: the icon
 * in its 64x32dp pill (the press ripple is drawn there), the label 4dp below, the pair centred in the item.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.CatalogNavActionItem(
    enabled: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
    label: @Composable () -> Unit,
    contentColor: Color
) {
    val interactions = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val color = if (enabled) contentColor else contentColor.copy(alpha = 0.38f)
    Column(
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = interactions,
                indication = null,
                enabled = enabled,
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onClick
            ),
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides color) {
            Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 32.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .indication(interactions, androidx.compose.material3.ripple(color = contentColor)),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) { icon() }
            Box(Modifier.padding(top = 4.dp)) { label() }
        }
    }
}

@Composable
private fun navigationBarBottomInset(): androidx.compose.ui.unit.Dp {
    val density = androidx.compose.ui.platform.LocalDensity.current
    return with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
}

@Composable
private fun CatalogSearchTextField(
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val chromeColors = LocalFutachaChromeColors.current
    val focusManager = LocalFocusManager.current
    val queryInputState = rememberSyncedTextInput(
        text = query,
        onTextChange = onQueryChange
    )
    TextField(
        state = queryInputState.state,
        inputTransformation = queryInputState.inputTransformation,
        outputTransformation = rememberImeClauseHighlight(queryInputState.state),
        modifier = modifier
            .padding(end = 8.dp)
            .focusRequester(focusRequester),
        lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
        placeholder = { Text("スレタイ検索") },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null
            )
        },
        trailingIcon = null,
        keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Search),
        onKeyboardAction = { focusManager.clearFocus() },
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = chromeColors.onBar.copy(alpha = 0.14f),
            unfocusedContainerColor = chromeColors.onBar.copy(alpha = 0.1f),
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedTextColor = chromeColors.onBar,
            unfocusedTextColor = chromeColors.onBar,
            cursorColor = chromeColors.onBar,
            focusedPlaceholderColor = chromeColors.onBar,
            unfocusedPlaceholderColor = chromeColors.onBar,
            focusedLeadingIconColor = chromeColors.onBar,
            unfocusedLeadingIconColor = chromeColors.onBar,
            focusedTrailingIconColor = chromeColors.onBar,
            unfocusedTrailingIconColor = chromeColors.onBar
        )
    )
}
