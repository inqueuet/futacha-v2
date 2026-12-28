@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.classic.isCompatTypedThreadReference
import com.valoser.futacha.shared.classic.classicTypedThreadReferenceEditValue
import com.valoser.futacha.shared.classic.CLASSIC_THREAD_IDENTITY_EDIT_LIMIT
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.classicCatalogManagementDisplayValue
import com.valoser.futacha.shared.classic.classicCatalogRefuseDisplayText
import com.valoser.futacha.shared.classic.cleanCompatThreadReferenceWord
import com.valoser.futacha.shared.classic.classicThreadReferenceDisplayValue
import com.valoser.futacha.shared.classic.isCompatThreadRefuseForbidden
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.classicImageNgBoardLabel
import com.valoser.futacha.shared.classic.classicImageNgDisplayTitle
import com.valoser.futacha.shared.classic.classicImageNgFirstUrl
import com.valoser.futacha.shared.classic.CLASSIC_NG_REGEX_MAX_CHARS
import com.valoser.futacha.shared.classic.classicNgRegexInputError
import com.valoser.futacha.shared.classic.classicNgRuleDisplayWord
import com.valoser.futacha.shared.text.normalizeCompatSearchText
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import com.valoser.futacha.shared.ui.PlainTextClipboard
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.util.fieldEdit
import com.valoser.futacha.shared.util.searchWordEdit

@Composable
internal fun ToshiakiNgRuleListWindow(
    /** The host's result notice, drawn in this window: behind it nobody saw that a word was refused. */
    notice: String?,
    addOpenRef: StateRef<Boolean>,
    addValidationMessageRef: StateRef<String?>,
    barContent: Color,
    confirmDeleteAllRef: StateRef<Boolean>,
    editGlobalScopeRef: StateRef<Boolean>,
    editIsRegexRef: StateRef<Boolean>,
    editMemoRef: StateRef<String>,
    editValidationMessageRef: StateRef<String?>,
    editValueRef: StateRef<String>,
    editingRuleRef: StateRef<ClassicNgRule?>,
    filteredRules: List<ClassicNgRule>,
    globalScopeRef: StateRef<Boolean>,
    imageReferenceBoardName: String?,
    isCatalogRefuseReference: Boolean,
    isImageReference: Boolean,
    isReference: Boolean,
    isThreadWordReference: Boolean,
    isWordReference: Boolean,
    moreOpenRef: StateRef<Boolean>,
    newIsRegexRef: StateRef<Boolean>,
    newValueRef: StateRef<String>,
    offerLocalScope: Boolean,
    onAdd: ((String, Boolean, Boolean) -> Unit)?,
    onDelete: (ClassicNgRule) -> Unit,
    onDismiss: () -> Unit,
    onEdit: ((ClassicNgRule, String, Boolean, String, Boolean) -> Unit)?,
    onPhashThresholdChange: ((Int, saved: () -> Unit) -> Unit)?,
    pendingReferenceDeleteRuleRef: StateRef<ClassicNgRule?>,
    phashThreshold: Int?,
    referenceKind: ClassicNgKind?,
    referenceTag: String?,
    rules: List<ClassicNgRule>,
    searchColors: ToshiakiSearchBarColors,
    searchOpenRef: StateRef<Boolean>,
    searchQueryRef: StateRef<String>,
    thresholdDraftRef: StateRef<Int>,
    thresholdOpenRef: StateRef<Boolean>,
    thresholdSavedMessageRef: StateRef<Boolean>,
    title: String,
    isCatalogWordReference: Boolean,
) {
    var addOpen by addOpenRef
    var addValidationMessage by addValidationMessageRef
    var confirmDeleteAll by confirmDeleteAllRef
    var editGlobalScope by editGlobalScopeRef
    var editIsRegex by editIsRegexRef
    var editMemo by editMemoRef
    var editValidationMessage by editValidationMessageRef
    var editValue by editValueRef
    var editingRule by editingRuleRef
    var globalScope by globalScopeRef
    var moreOpen by moreOpenRef
    var newIsRegex by newIsRegexRef
    var newValue by newValueRef
    var pendingReferenceDeleteRule by pendingReferenceDeleteRuleRef
    var searchOpen by searchOpenRef
    var searchQuery by searchQueryRef
    var thresholdDraft by thresholdDraftRef
    var thresholdOpen by thresholdOpenRef
    var thresholdSavedMessage by thresholdSavedMessageRef
    FutachaAppLockAwareWindow { Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            if (searchOpen) {
                                TextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = searchWordEdit(it, 200) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (referenceTag != null) {
                                                Modifier.testTag("$referenceTag-search")
                                            } else Modifier
                                        ),
                                    singleLine = true,
                                    placeholder = { Text("検索") },
                                    colors = TextFieldDefaults.colors(
                                        focusedContainerColor = Color.Transparent,
                                        unfocusedContainerColor = Color.Transparent,
                                        focusedTextColor = searchColors.content,
                                        unfocusedTextColor = searchColors.content,
                                        cursorColor = LocalCompatibilityPalette.current.inputCursor,
                                        focusedPlaceholderColor = searchColors.hint,
                                        unfocusedPlaceholderColor = searchColors.hint,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent
                                    )
                                )
                            } else {
                                Text(
                                    when (referenceKind) {
                                        ClassicNgKind.CATALOG_EXTRACT -> "スレッド監視 ${rules.size}個"
                                        ClassicNgKind.CATALOG_IGNORE -> "ＮＧワード ${rules.size}個"
                                        ClassicNgKind.CATALOG_REFUSE -> "ＮＧスレッド ${rules.size}個"
                                        ClassicNgKind.THREAD_REFUSE -> "ＮＧヘッダー ${rules.size}個"
                                        ClassicNgKind.THREAD_IGNORE -> "ＮＧワード ${rules.size}個"
                                        else -> if (isImageReference) "ＮＧ画像 ${rules.size}個" else title
                                    }
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                            }
                        },
                        actions = {
                            IconButton(
                                onClick = {
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                },
                                modifier = Modifier.testTag("compat-rule-management-search")
                            ) {
                                Icon(Icons.Filled.Search, contentDescription = "検索")
                            }
                            if (onAdd != null) {
                                IconButton(onClick = {
                                    newValue = ""
                                    newIsRegex = false
                                    globalScope = !offerLocalScope
                                    addValidationMessage = null
                                    addOpen = true
                                }) {
                                    Icon(Icons.Filled.Add, contentDescription = "新規追加")
                                }
                            }
                            Box {
                                IconButton(
                                    onClick = { moreOpen = true },
                                    modifier = Modifier.testTag("compat-rule-management-overflow")
                                ) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = "その他")
                                }
                                DropdownMenu(
                                    expanded = moreOpen,
                                    onDismissRequest = { moreOpen = false },
                                    shape = RoundedCornerShape(2.dp),
                                    containerColor = toshiakiPopupSurface(LocalCompatibilityPalette.current),
                                    tonalElevation = 0.dp,
                                    shadowElevation = 8.dp
                                ) {
                                    if (phashThreshold != null && onPhashThresholdChange != null) {
                                        DropdownMenuItem(
                                            text = { Text("類似判定のしきい値") },
                                            colors = toshiakiMenuItemColors(),
                                            onClick = {
                                                moreOpen = false
                                                thresholdDraft = phashThreshold
                                                thresholdOpen = true
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        enabled = isReference || rules.isNotEmpty(),
                                        text = { Text("全て削除") },
                                        colors = toshiakiMenuItemColors(),
                                        onClick = { moreOpen = false; confirmDeleteAll = true }
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = if (searchOpen) searchColors.container else LocalCompatibilityPalette.current.chrome,
                            titleContentColor = barContent,
                            navigationIconContentColor = barContent,
                            actionIconContentColor = barContent
                        )
                    )
                }
            ) { contentPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    LaunchedEffect(thresholdSavedMessage) {
                        if (thresholdSavedMessage) {
                            delay(3_000)
                            thresholdSavedMessage = false
                        }
                    }
                    if (thresholdSavedMessage) {
                        Text(
                            "保存しました。次回リロードまたはNG on/off後に反映されます",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 13.sp
                        )
                    }
                    if (filteredRules.isEmpty() && !isReference) {
                        Text(
                            if (rules.isEmpty()) "登録はありません" else "一致するNGはありません",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            uniqueItems(filteredRules, key = ClassicNgRule::id) { rule ->
                                val isImageRule = isImageReference || rule.imageUrl != null
                                val openEditor = {
                                    if (onEdit != null) {
                                        editValue = when {
                                            isCatalogWordReference -> classicCatalogManagementDisplayValue(rule)
                                            isThreadWordReference -> classicThreadReferenceDisplayValue(rule)
                                            else -> rule.normalizedValue
                                        }
                                        editMemo = rule.memo
                                        editIsRegex = rule.isRegex
                                        editGlobalScope = rule.scopeKey == "*"
                                        editValidationMessage = null
                                        editingRule = rule
                                    }
                                }
                                if (isCatalogRefuseReference) {
                                    Text(
                                        text = classicCatalogRefuseDisplayText(rule),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 60.dp)
                                            .clickable { pendingReferenceDeleteRule = rule }
                                            .then(
                                                referenceTag?.let {
                                                    Modifier.testTag("$it-row-${rule.id}")
                                                } ?: Modifier
                                            )
                                            .padding(20.dp),
                                        color = LocalCompatibilityPalette.current.text,
                                        fontSize = 16.sp
                                    )
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(if (isImageRule) 68.dp else 60.dp)
                                            .then(
                                                if (isWordReference) {
                                                    Modifier.clickable(onClick = openEditor)
                                                } else if (isImageReference) {
                                                    Modifier.clickable(onClick = openEditor)
                                                } else {
                                                    Modifier.combinedClickable(
                                                        onClick = openEditor,
                                                        onLongClick = { onDelete(rule) }
                                                    )
                                                }
                                            )
                                            .then(
                                                if (isWordReference && referenceTag != null) {
                                                    Modifier.testTag("$referenceTag-row-${rule.id}")
                                                } else {
                                                    Modifier.padding(horizontal = if (isImageReference) 8.dp else 10.dp)
                                                }
                                            )
                                            .then(
                                                if (isImageReference && referenceTag != null) {
                                                    Modifier.testTag("$referenceTag-row-${rule.id}")
                                                } else Modifier
                                            ),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                    if (isWordReference) {
                                        Box(
                                            modifier = Modifier.size(60.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (rule.scopeKey == "*") {
                                                ToshiakiAllBoardsReferenceIcon(
                                                    tint = LocalCompatibilityPalette.current.text,
                                                    contentDescription = if (isThreadWordReference) {
                                                        "全てのスレッド"
                                                    } else {
                                                        "全ての板"
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    if (isImageRule) {
                                        AsyncImage(
                                            model = classicImageNgFirstUrl(rule),
                                            imageLoader = LocalFutachaImageLoader.current,
                                            contentDescription = "NG画像",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(56.dp)
                                        )
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .then(
                                                if (isWordReference) Modifier.padding(start = 10.dp)
                                                else Modifier
                                            )
                                    ) {
                                        Text(
                                            text = if (isImageRule) {
                                                if (isImageReference) {
                                                    classicImageNgDisplayTitle(rule)
                                                } else {
                                                    rule.memo.takeIf(String::isNotBlank)
                                                        ?: classicImageNgFirstUrl(rule)
                                                            .substringAfterLast('/')
                                                            .substringBefore('?')
                                                            .takeIf(String::isNotBlank)
                                                        ?: rule.normalizedValue
                                                }
                                            } else if (isCatalogWordReference) {
                                                classicNgRuleDisplayWord(classicCatalogManagementDisplayValue(rule), rule.isRegex)
                                            } else if (isThreadWordReference) {
                                                classicNgRuleDisplayWord(classicThreadReferenceDisplayValue(rule), rule.isRegex)
                                            } else {
                                                rule.normalizedValue
                                            },
                                            fontSize = if (isWordReference) 22.sp else if (isImageRule) 15.sp else 16.sp,
                                            maxLines = if (isWordReference || isImageRule) 1 else 2,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (isWordReference || isImageReference) {
                                                LocalCompatibilityPalette.current.text
                                            } else {
                                                Color.Unspecified
                                            },
                                            modifier = if (isWordReference && referenceTag != null) {
                                                Modifier.testTag("$referenceTag-word-${rule.id}")
                                            } else Modifier
                                        )
                                        // The rule stays in the list, and says so when it hides nothing any more.
                                        rememberClassicNgRuleProblem(rule)?.let { problem ->
                                            Text(problem, fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.testTag("compat-ng-rule-problem"))
                                        }
                                        if (!isWordReference) {
                                            if (isImageReference) {
                                                Text(
                                                    text = classicImageNgBoardLabel(
                                                        rule,
                                                        imageReferenceBoardName.orEmpty()
                                                    ),
                                                    fontSize = 12.sp,
                                                    color = LocalCompatibilityPalette.current.text,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = formatCompatImageNgCreatedAt(rule.createdAtEpochMillis),
                                                    fontSize = 12.sp,
                                                    color = LocalCompatibilityPalette.current.text,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            } else {
                                                Text(
                                                    text = buildString {
                                                        append(if (rule.scopeKey == "*") "全ての板" else "この板のみ")
                                                        append(" ・ ")
                                                        append(formatCompatNgCreatedAt(rule.createdAtEpochMillis))
                                                    },
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    }
                                    if (!isWordReference && !isImageReference) HorizontalDivider()
                                }
                            }
                        }
                    }
                }
            }
        }
        notice?.let {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    it,
                    modifier = Modifier.background(Color(0xFF646464), RoundedCornerShape(22.dp)).padding(12.dp)
                        .testTag("compat-ng-window-notice")
                        .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
                    color = Color.White
                )
            }
        }
    } }
}

/** Why [rule] is not used ([classicNgRuleProblem]); the pattern is tried off the main thread. */
@Composable
private fun rememberClassicNgRuleProblem(rule: ClassicNgRule): String? {
    if (!rule.isRegex) return null
    val result by androidx.compose.runtime.produceState<Pair<ClassicNgRule, String?>?>(null, rule) {
        value = rule to kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
            com.valoser.futacha.shared.classic.classicNgRuleProblem(rule)
        }
    }
    return result?.takeIf { it.first == rule }?.second
}

@Composable
internal fun ToshiakiNgRuleAddDialogHost(
    addOpenRef: StateRef<Boolean>,
    addScopeLabel: String?,
    addValidationMessageRef: StateRef<String?>,
    globalScopeRef: StateRef<Boolean>,
    isThreadWordReference: Boolean,
    isWordReference: Boolean,
    newIsRegexRef: StateRef<Boolean>,
    newValueRef: StateRef<String>,
    offerLocalScope: Boolean,
    offerRegex: Boolean,
    onAdd: ((String, Boolean, Boolean) -> Unit)?,
    referenceKind: ClassicNgKind?,
    referenceTag: String?,
    referenceWordMaxLength: Int,
    submitReferenceAdd: () -> Unit,
    isCatalogWordReference: Boolean,
) {
    var addOpen by addOpenRef
    var addValidationMessage by addValidationMessageRef
    var globalScope by globalScopeRef
    var newIsRegex by newIsRegexRef
    var newValue by newValueRef
    if (addOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { addOpen = false },
            title = {
                Text(
                    when (referenceKind) {
                        ClassicNgKind.CATALOG_EXTRACT -> "監視ワード"
                        ClassicNgKind.CATALOG_IGNORE -> "ＮＧワード"
                        ClassicNgKind.THREAD_REFUSE -> "ＮＧヘッダー"
                        ClassicNgKind.THREAD_IGNORE -> "ＮＧワード"
                        else -> "新規追加"
                    }
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (isWordReference) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("単語", fontSize = 18.sp, modifier = Modifier.padding(10.dp))
                            TextField(
                                value = newValue,
                                onValueChange = {
                                    newValue = fieldEdit(newValue, it, if (offerRegex && newIsRegex) CLASSIC_NG_REGEX_MAX_CHARS else referenceWordMaxLength)
                                    addValidationMessage = null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .then(
                                        referenceTag?.let {
                                            Modifier.testTag("$it-add-word")
                                        } ?: Modifier
                                    ),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = {
                                    submitReferenceAdd()
                                })
                            )
                        }
                    } else {
                        TextField(
                            value = newValue,
                            onValueChange = { newValue = fieldEdit(newValue, it, 200) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("登録値") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                onAdd?.invoke(newValue, globalScope, false)
                                newValue = ""
                                addOpen = false
                            })
                        )
                    }
                    if (offerRegex && isWordReference) {
                        ToshiakiNgRegexCheckRow(
                            checked = newIsRegex,
                            tag = referenceTag?.let { "$it-add-regex" },
                            onCheckedChange = { checked ->
                                // A word past the word's limit is never cut: regex stays on and the person is told.
                                if (!checked && newValue.length > referenceWordMaxLength) {
                                    addValidationMessage = "単語は${referenceWordMaxLength}文字までです"
                                } else {
                                    newIsRegex = checked
                                    addValidationMessage = null
                                }
                            }
                        )
                    }
                    if (addScopeLabel != null && offerLocalScope) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = if (isThreadWordReference) !globalScope else globalScope,
                                onCheckedChange = {
                                    globalScope = if (isThreadWordReference) !it else it
                                }
                            )
                            Text(
                                when {
                                    isCatalogWordReference -> "全ての板"
                                    isThreadWordReference -> "このスレッドのみ"
                                    else -> addScopeLabel
                                }.orEmpty()
                            )
                        }
                    }
                    if (isWordReference) {
                        addValidationMessage?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 10.dp))
                        }
                        Text(
                            if (isThreadWordReference) {
                                "・リロード後に反映されます\n" +
                                    "・読み込みが長くなります\n" +
                                    "・多いほど時間が掛かります\n" +
                                    "・登録数に注意して下さい"
                            } else {
                                "・大文字と小文字を区別しません\n" +
                                    "・全角と半角を区別しません\n" +
                                    (if (offerRegex) "・正規表現では上の2つを区別します\n" else "") +
                                    "・リロード後に反映されます\n" +
                                    "・多いほど時間が掛かります\n" +
                                    "・登録数に注意して下さい"
                            },
                            fontSize = 14.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = isWordReference || newValue.isNotBlank(),
                    onClick = {
                        if (isWordReference) {
                            submitReferenceAdd()
                        } else {
                            onAdd?.invoke(newValue, globalScope, false)
                            newValue = ""
                            addValidationMessage = null
                            addOpen = false
                        }
                    }
                ) { Text(if (isWordReference) "追加する" else "追加") }
            },
            dismissButton = {
                TextButton(onClick = {
                    newValue = ""
                    newIsRegex = false
                    globalScope = !offerLocalScope
                    addValidationMessage = null
                    addOpen = false
                }) { Text("キャンセル") }
            }
        ) }
    }
}

@Composable
internal fun ToshiakiNgRuleThresholdDialogHost(
    onPhashThresholdChange: ((Int, saved: () -> Unit) -> Unit)?,
    phashThreshold: Int?,
    thresholdDraftRef: StateRef<Int>,
    thresholdOpenRef: StateRef<Boolean>,
    thresholdSavedMessageRef: StateRef<Boolean>,
) {
    var thresholdDraft by thresholdDraftRef
    var thresholdOpen by thresholdOpenRef
    var thresholdSavedMessage by thresholdSavedMessageRef
    if (thresholdOpen && phashThreshold != null && onPhashThresholdChange != null) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { thresholdOpen = false },
            title = { Text("類似判定のしきい値") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("しきい値", fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Text(
                            thresholdDraft.toString(),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 24.dp)
                        )
                    }
                    Slider(
                        value = thresholdDraft.toFloat(),
                        onValueChange = {
                            thresholdDraft = it.roundToInt().coerceIn(
                                ClassicImagePhash.MIN_THRESHOLD,
                                ClassicImagePhash.MAX_THRESHOLD
                            )
                        },
                        valueRange = 0f..16f,
                        steps = 15,
                        modifier = Modifier.testTag("compat-image-ng-threshold-slider")
                    )
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text("ⓘ 64bit pHashのハミング距離です。", fontSize = 13.sp)
                            Text("小さいほど厳しく、大きいほど緩く判定します。", fontSize = 13.sp)
                            ClassicImagePhash.thresholdGuideRows.forEach { (range, description) ->
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    Text(range, modifier = Modifier.width(58.dp), fontSize = 13.sp)
                                    Text(description, fontSize = 13.sp)
                                }
                            }
                            Text("※ 画像の種類によって目安は変わります。", fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // Said once it is stored; a failure is told by the host's notice instead.
                    onPhashThresholdChange(thresholdDraft) { thresholdSavedMessage = true }
                    thresholdOpen = false
                }) { Text("保存") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        thresholdDraft = ClassicImagePhash.DEFAULT_THRESHOLD
                    }) { Text("初期値に戻す") }
                    TextButton(onClick = { thresholdOpen = false }) { Text("キャンセル") }
                }
            }
        ) }
    }
}

@Composable
internal fun ToshiakiNgRuleEditDialogHost(
    addScopeLabel: String?,
    clipboard: PlainTextClipboard,
    editGlobalScopeRef: StateRef<Boolean>,
    editIsRegexRef: StateRef<Boolean>,
    editMemoRef: StateRef<String>,
    editValidationMessageRef: StateRef<String?>,
    editValueRef: StateRef<String>,
    editingRuleRef: StateRef<ClassicNgRule?>,
    hasReferenceDuplicateFn: (String, Boolean, String?, Boolean) -> Boolean,
    isImageReference: Boolean,
    isThreadWordReference: Boolean,
    isWordReference: Boolean,
    offerLocalScope: Boolean,
    offerRegex: Boolean,
    onDelete: (ClassicNgRule) -> Unit,
    onEdit: ((ClassicNgRule, String, Boolean, String, Boolean) -> Unit)?,
    openUrl: (String) -> Unit,
    referenceKind: ClassicNgKind?,
    referenceTag: String?,
    referenceWordMaxLength: Int,
    rules: List<ClassicNgRule>,
    isCatalogWordReference: Boolean,
) {
    var editGlobalScope by editGlobalScopeRef
    var editIsRegex by editIsRegexRef
    var editMemo by editMemoRef
    var editValidationMessage by editValidationMessageRef
    var editValue by editValueRef
    var editingRule by editingRuleRef
    fun hasReferenceDuplicate(value: String, global: Boolean, editingId: String? = null, isRegex: Boolean = false): Boolean = hasReferenceDuplicateFn(value, global, editingId, isRegex)
    editingRule?.let { rule ->
        val typedReference = isThreadWordReference && isCompatTypedThreadReference(rule.kind)
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { editingRule = null },
            title = {
                Text(
                    when (referenceKind) {
                        ClassicNgKind.CATALOG_EXTRACT -> "監視ワード"
                        ClassicNgKind.CATALOG_IGNORE -> "ＮＧワード"
                        ClassicNgKind.THREAD_REFUSE -> "ＮＧヘッダー"
                        ClassicNgKind.THREAD_IGNORE -> "ＮＧワード"
                        else -> if (isImageReference) "NG画像" else "NGを編集"
                    }
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (isImageReference) {
                        AsyncImage(
                            model = classicImageNgFirstUrl(rule),
                            imageLoader = LocalFutachaImageLoader.current,
                            contentDescription = "編集するNG画像",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(96.dp)
                                .align(Alignment.CenterHorizontally)
                                .testTag("compat-image-ng-edit-thumb")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("メモ", fontSize = 16.sp, modifier = Modifier.width(48.dp))
                            TextField(
                                value = editMemo,
                                onValueChange = { editMemo = fieldEdit(editMemo, it, MAX_COMPAT_NG_MEMO_CHARS) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("compat-image-ng-edit-memo"),
                                minLines = 1,
                                maxLines = 4,
                                singleLine = false
                            )
                        }
                    } else if (isWordReference) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("単語", fontSize = 18.sp, modifier = Modifier.padding(10.dp))
                            TextField(
                                value = editValue,
                                onValueChange = {
                                    editValue = fieldEdit(editValue, it, 
                                        when {
                                            typedReference -> CLASSIC_THREAD_IDENTITY_EDIT_LIMIT
                                            offerRegex && editIsRegex -> CLASSIC_NG_REGEX_MAX_CHARS
                                            else -> referenceWordMaxLength
                                        }
                                    )
                                    editValidationMessage = null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .then(
                                        referenceTag?.let {
                                            Modifier.testTag("$it-edit-word")
                                        } ?: Modifier
                                    ),
                                singleLine = true
                            )
                        }
                    } else {
                        TextField(
                            value = editValue,
                            onValueChange = { editValue = fieldEdit(editValue, it, 200) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("登録値") }
                        )
                    }
                    if (offerRegex && isWordReference && !typedReference) {
                        ToshiakiNgRegexCheckRow(
                            checked = editIsRegex,
                            tag = referenceTag?.let { "$it-edit-regex" },
                            onCheckedChange = { checked ->
                                // A word past the word's limit is never cut: regex stays on and the person is told.
                                if (!checked && editValue.length > referenceWordMaxLength) {
                                    editValidationMessage = "単語は${referenceWordMaxLength}文字までです"
                                } else {
                                    editIsRegex = checked
                                    editValidationMessage = null
                                }
                            }
                        )
                    }
                    if (isWordReference) {
                        editValidationMessage?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 10.dp))
                        }
                    }
                    if (rule.imageUrl != null && !isImageReference) {
                        TextField(
                            value = editMemo,
                            onValueChange = { editMemo = fieldEdit(editMemo, it, MAX_COMPAT_NG_MEMO_CHARS) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("メモ") }
                        )
                    }
                    if (offerLocalScope) Row(
                        modifier = if (isWordReference) {
                            Modifier.fillMaxWidth().padding(10.dp)
                        } else if (isImageReference) {
                            Modifier.fillMaxWidth()
                        } else Modifier,
                        horizontalArrangement = if (isWordReference) {
                            Arrangement.End
                        } else if (isImageReference) {
                            Arrangement.End
                        } else Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = if (isThreadWordReference || isImageReference) {
                                !editGlobalScope
                            } else {
                                editGlobalScope
                            },
                            onCheckedChange = {
                                editGlobalScope = if (isThreadWordReference || isImageReference) !it else it
                            },
                            modifier = if (isImageReference) {
                                Modifier.testTag("compat-image-ng-edit-local-only")
                            } else Modifier
                        )
                        Text(
                            when {
                                isCatalogWordReference -> "全ての板"
                                isThreadWordReference -> "このスレッドのみ"
                                isImageReference -> "この板のみ"
                                else -> addScopeLabel ?: "全体に適用"
                            }
                        )
                    }
                    rule.imageUrl?.takeUnless { isImageReference }?.let { imageUrl ->
                        Row {
                            TextButton(onClick = { clipboard.setText(imageUrl) }) {
                                Text("URLをコピー")
                            }
                            TextButton(onClick = { openUrl(imageUrl) }) {
                                Text("ブラウザで開く")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val regex = offerRegex && editIsRegex && isWordReference && !typedReference
                    if (regex) {
                        val cleaned = editValue.trim().cutText(CLASSIC_NG_REGEX_MAX_CHARS)
                        val unchanged = rule.isRegex && cleaned == rule.normalizedValue &&
                            editGlobalScope == (rule.scopeKey == "*")
                        editValidationMessage = when {
                            cleaned.isBlank() -> "単語を入力して下さい"
                            classicNgRegexInputError(cleaned) != null -> classicNgRegexInputError(cleaned)
                            unchanged || hasReferenceDuplicate(cleaned, editGlobalScope, rule.id, isRegex = true) ->
                                "既に登録されているか、または変更がありません"
                            else -> null
                        }
                        if (editValidationMessage == null) {
                            onEdit?.invoke(rule, cleaned, editGlobalScope, editMemo, true)
                            editingRule = null
                        }
                        return@TextButton
                    }
                    val typedValue = if (typedReference) classicTypedThreadReferenceEditValue(rule.kind, editValue) else null
                    val normalizedEditValue = if (typedReference) typedValue else normalizeCompatSearchText(
                        if (isThreadWordReference) cleanCompatThreadReferenceWord(editValue) else editValue
                    )
                    val originalDisplayValue = if (isThreadWordReference) {
                        classicThreadReferenceDisplayValue(rule)
                    } else {
                        rule.normalizedValue
                    }
                    val unchanged = !rule.isRegex &&
                        normalizedEditValue == (if (typedReference) rule.normalizedValue else normalizeCompatSearchText(originalDisplayValue)) &&
                        editGlobalScope == (rule.scopeKey == "*")
                    val duplicate = if (typedReference) rules.any {
                        it.id != rule.id && it.kind == rule.kind && it.normalizedValue == typedValue &&
                            (it.scopeKey == "*") == editGlobalScope
                    } else hasReferenceDuplicate(editValue, editGlobalScope, rule.id)
                    if (typedReference && typedValue == null) {
                        editValidationMessage = if (rule.kind == ClassicNgKind.THREAD_POST_NO) "レス番号を入力してください" else "IDまたはIPを入力してください"
                    } else if (isWordReference && editValue.isBlank()) {
                        editValidationMessage = "単語を入力して下さい"
                    } else if (
                        !typedReference && referenceKind == ClassicNgKind.THREAD_REFUSE &&
                        isCompatThreadRefuseForbidden(editValue)
                    ) {
                        editValidationMessage = "登録できない単語です"
                    } else if (
                        isWordReference &&
                        (unchanged || duplicate)
                    ) {
                        editValidationMessage = "既に登録されているか、または変更がありません"
                    } else {
                        onEdit?.invoke(rule, editValue, editGlobalScope, editMemo, false)
                        editValidationMessage = null
                        editingRule = null
                    }
                }) { Text(if (isWordReference || isImageReference) "更新する" else "保存") }
            },
            dismissButton = {
                Row {
                    if (isWordReference || isImageReference) {
                        TextButton(onClick = {
                            onDelete(rule)
                            editValidationMessage = null
                            editingRule = null
                        }) { Text("削除") }
                    }
                    TextButton(onClick = {
                        editValidationMessage = null
                        editingRule = null
                    }) { Text("キャンセル") }
                }
            }
        ) }
    }
}
