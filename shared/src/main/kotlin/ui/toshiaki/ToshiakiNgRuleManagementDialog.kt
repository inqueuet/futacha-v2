@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.cutText
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.hasCompatCatalogManagementDuplicate
import com.valoser.futacha.shared.classic.cleanCompatThreadReferenceWord
import com.valoser.futacha.shared.classic.hasCompatThreadReferenceDuplicate
import com.valoser.futacha.shared.classic.isCompatThreadRefuseForbidden
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicNgRuleSearchIndex
import com.valoser.futacha.shared.classic.CLASSIC_NG_REGEX_LABEL
import com.valoser.futacha.shared.classic.CLASSIC_NG_REGEX_MAX_CHARS
import com.valoser.futacha.shared.classic.classicNgRegexInputError
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant
import com.valoser.futacha.shared.util.StateRef

@Composable
fun ToshiakiNgRuleManagementDialog(
    /** What the host has to say (a refused or failed change), drawn in this window; null while there is nothing. */
    notice: String?,
    title: String,
    rules: List<ClassicNgRule>,
    imageReferenceBoardName: String? = null,
    phashThreshold: Int? = null,
    onPhashThresholdChange: ((Int, saved: () -> Unit) -> Unit)? = null,
    onDelete: (ClassicNgRule) -> Unit,
    onDeleteAll: (List<ClassicNgRule>) -> Unit,
    addScopeLabel: String? = null,
    referenceKind: ClassicNgKind? = null,
    onAdd: ((value: String, globalScope: Boolean, isRegex: Boolean) -> Unit)? = null,
    onEdit: ((rule: ClassicNgRule, value: String, globalScope: Boolean, memo: String, isRegex: Boolean) -> Unit)? = null,
    /** 参考アプリ 18-20: the word dialogs offer a 「正規表現」 check (off by default). */
    offerRegex: Boolean = false,
    /**
     * False hides the scope checkboxes of the add and edit dialogs: a new rule is always for every board / thread, and an
     * edited rule keeps its scope (a host that cannot keep rules per thread). True (the default) is the usual dialog.
     */
    offerLocalScope: Boolean = true,
    onDismiss: () -> Unit
) {
    val isImageReference = imageReferenceBoardName != null
    val isReference = referenceKind != null || isImageReference
    val isCatalogWordReference = referenceKind == ClassicNgKind.CATALOG_EXTRACT ||
        referenceKind == ClassicNgKind.CATALOG_IGNORE
    val isCatalogRefuseReference = referenceKind == ClassicNgKind.CATALOG_REFUSE
    val isThreadWordReference = referenceKind == ClassicNgKind.THREAD_REFUSE ||
        referenceKind == ClassicNgKind.THREAD_IGNORE
    val isWordReference = isCatalogWordReference || isThreadWordReference
    val referenceWordMaxLength = if (isThreadWordReference) 20 else 10
    val referenceTag = when (referenceKind) {
        ClassicNgKind.CATALOG_EXTRACT -> "compat-catalog-extract"
        ClassicNgKind.CATALOG_IGNORE -> "compat-catalog-ignore"
        ClassicNgKind.CATALOG_REFUSE -> "compat-catalog-refuse"
        ClassicNgKind.THREAD_REFUSE -> "compat-thread-refuse"
        ClassicNgKind.THREAD_IGNORE -> "compat-thread-ignore"
        else -> if (isImageReference) "compat-image-ng" else null
    }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var newValue by remember { mutableStateOf("") }
    var newIsRegex by remember { mutableStateOf(false) }
    var editIsRegex by remember { mutableStateOf(false) }
    var globalScope by remember { mutableStateOf(!offerLocalScope) }
    var searchQuery by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var thresholdOpen by remember { mutableStateOf(false) }
    var thresholdDraft by remember(phashThreshold) {
        mutableIntStateOf(phashThreshold ?: ClassicImagePhash.DEFAULT_THRESHOLD)
    }
    var thresholdSavedMessage by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }
    var addValidationMessage by remember { mutableStateOf<String?>(null) }
    var editingRule by remember { mutableStateOf<ClassicNgRule?>(null) }
    var pendingReferenceDeleteRule by remember { mutableStateOf<ClassicNgRule?>(null) }
    var editValue by remember { mutableStateOf("") }
    var editMemo by remember { mutableStateOf("") }
    var editGlobalScope by remember { mutableStateOf(false) }
    var editValidationMessage by remember { mutableStateOf<String?>(null) }
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val openUrl = rememberUrlLauncher()
    // Normalized search fields are derived once per rule list, and the query is applied shortly
    // after typing stops, so a key stroke no longer re-normalizes every rule on the main thread.
    val ruleSearchIndex = remember(rules, isImageReference, isThreadWordReference) {
        ClassicNgRuleSearchIndex(rules, isImageReference, isThreadWordReference)
    }
    var appliedSearchQuery by remember { mutableStateOf(searchQuery) }
    LaunchedEffect(searchQuery) {
        if (searchQuery.isNotBlank() && appliedSearchQuery.isNotBlank()) delay(150)
        appliedSearchQuery = searchQuery
    }
    val filteredRules = remember(ruleSearchIndex, appliedSearchQuery) {
        ruleSearchIndex.filter(appliedSearchQuery)
    }
    // A regular expression is the same rule only as the very same text (18-20's isSameWord); a plain word is never
    // a duplicate of a regular expression.
    val plainRules = remember(rules) { rules.filterNot(ClassicNgRule::isRegex) }
    fun hasReferenceDuplicate(value: String, global: Boolean, editingId: String? = null, isRegex: Boolean = false): Boolean = when {
        isRegex -> rules.any {
            it.id != editingId && it.isRegex && it.normalizedValue == value &&
                (isCatalogWordReference || (it.scopeKey == "*") == global)
        }
        isCatalogWordReference -> hasCompatCatalogManagementDuplicate(plainRules, value, editingId)
        isThreadWordReference -> hasCompatThreadReferenceDuplicate(
            rules = plainRules,
            kind = referenceKind,
            value = value,
            globalScope = global,
            excludingRuleId = editingId,
            editing = editingId != null
        )
        else -> false
    }
    fun submitReferenceAdd() {
        val regex = offerRegex && newIsRegex
        val cleaned = when {
            regex -> newValue.trim().cutText(CLASSIC_NG_REGEX_MAX_CHARS)
            isThreadWordReference -> cleanCompatThreadReferenceWord(newValue)
            else -> newValue
        }
        when {
            cleaned.isBlank() -> addValidationMessage = "単語を入力して下さい"
            regex && classicNgRegexInputError(cleaned) != null -> addValidationMessage = classicNgRegexInputError(cleaned)
            !regex && referenceKind == ClassicNgKind.THREAD_REFUSE && isCompatThreadRefuseForbidden(cleaned) ->
                addValidationMessage = "登録できない単語です"
            hasReferenceDuplicate(cleaned, globalScope, isRegex = regex) -> {
                addOpen = false
                searchOpen = true
                searchQuery = cleaned
            }
            else -> {
                onAdd?.invoke(cleaned, globalScope, regex)
                newValue = ""
                newIsRegex = false
                addValidationMessage = null
                addOpen = false
            }
        }
    }
    // While searching, the bar uses the readable search surface like the thread
    // and catalog search bars: white text/hint on the light chromes is < 4.5:1.
    val searchColors = toshiakiSearchBarColors(LocalCompatibilityPalette.current)
    val barContent = if (searchOpen) searchColors.content else Color.White
    ToshiakiNgRuleListWindow(
        notice = notice,
        addOpenRef = StateRef({ addOpen }, { addOpen = it }),
        addValidationMessageRef = StateRef({ addValidationMessage }, { addValidationMessage = it }),
        barContent = barContent,
        confirmDeleteAllRef = StateRef({ confirmDeleteAll }, { confirmDeleteAll = it }),
        editGlobalScopeRef = StateRef({ editGlobalScope }, { editGlobalScope = it }),
        editIsRegexRef = StateRef({ editIsRegex }, { editIsRegex = it }),
        editMemoRef = StateRef({ editMemo }, { editMemo = it }),
        editValidationMessageRef = StateRef({ editValidationMessage }, { editValidationMessage = it }),
        editValueRef = StateRef({ editValue }, { editValue = it }),
        editingRuleRef = StateRef({ editingRule }, { editingRule = it }),
        filteredRules = filteredRules,
        globalScopeRef = StateRef({ globalScope }, { globalScope = it }),
        imageReferenceBoardName = imageReferenceBoardName,
        isCatalogRefuseReference = isCatalogRefuseReference,
        isImageReference = isImageReference,
        isReference = isReference,
        isThreadWordReference = isThreadWordReference,
        isWordReference = isWordReference,
        moreOpenRef = StateRef({ moreOpen }, { moreOpen = it }),
        newIsRegexRef = StateRef({ newIsRegex }, { newIsRegex = it }),
        newValueRef = StateRef({ newValue }, { newValue = it }),
        offerLocalScope = offerLocalScope,
        onAdd = onAdd,
        onDelete = onDelete,
        onDismiss = onDismiss,
        onEdit = onEdit,
        onPhashThresholdChange = onPhashThresholdChange,
        pendingReferenceDeleteRuleRef = StateRef({ pendingReferenceDeleteRule }, { pendingReferenceDeleteRule = it }),
        phashThreshold = phashThreshold,
        referenceKind = referenceKind,
        referenceTag = referenceTag,
        rules = rules,
        searchColors = searchColors,
        searchOpenRef = StateRef({ searchOpen }, { searchOpen = it }),
        searchQueryRef = StateRef({ searchQuery }, { searchQuery = it }),
        thresholdDraftRef = StateRef({ thresholdDraft }, { thresholdDraft = it }),
        thresholdOpenRef = StateRef({ thresholdOpen }, { thresholdOpen = it }),
        thresholdSavedMessageRef = StateRef({ thresholdSavedMessage }, { thresholdSavedMessage = it }),
        title = title,
        isCatalogWordReference = isCatalogWordReference,
    )
    ToshiakiNgRuleAddDialogHost(
        addOpenRef = StateRef({ addOpen }, { addOpen = it }),
        addScopeLabel = addScopeLabel,
        addValidationMessageRef = StateRef({ addValidationMessage }, { addValidationMessage = it }),
        globalScopeRef = StateRef({ globalScope }, { globalScope = it }),
        isThreadWordReference = isThreadWordReference,
        isWordReference = isWordReference,
        newIsRegexRef = StateRef({ newIsRegex }, { newIsRegex = it }),
        newValueRef = StateRef({ newValue }, { newValue = it }),
        offerLocalScope = offerLocalScope,
        offerRegex = offerRegex,
        onAdd = onAdd,
        referenceKind = referenceKind,
        referenceTag = referenceTag,
        referenceWordMaxLength = referenceWordMaxLength,
        submitReferenceAdd = { submitReferenceAdd() },
        isCatalogWordReference = isCatalogWordReference,
    )
    if (confirmDeleteAll) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text(if (isReference) "全て削除" else "NGを全削除") },
            text = {
                Text(
                    if (isImageReference) "登録済みのNG画像を全て削除します。よろしいですか？"
                    else if (isReference) "本当によろしいですか？"
                    else "${rules.size}件のNGルールを削除します。元に戻せません。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAll = false
                    onDeleteAll(rules)
                }) {
                    Text(
                        if (isReference) "削除する" else "削除",
                        color = if (isReference) Color.Unspecified else Color.Red
                    )
                }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text("キャンセル") } }
        ) }
    }
    pendingReferenceDeleteRule?.let { rule ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { pendingReferenceDeleteRule = null },
            title = { Text("登録の削除") },
            text = { Text("本当によろしいですか？") },
            confirmButton = {
                TextButton(onClick = {
                    pendingReferenceDeleteRule = null
                    onDelete(rule)
                }) { Text("削除する") }
            },
            dismissButton = {
                TextButton(onClick = { pendingReferenceDeleteRule = null }) { Text("キャンセル") }
            }
        ) }
    }
    ToshiakiNgRuleThresholdDialogHost(
        onPhashThresholdChange = onPhashThresholdChange,
        phashThreshold = phashThreshold,
        thresholdDraftRef = StateRef({ thresholdDraft }, { thresholdDraft = it }),
        thresholdOpenRef = StateRef({ thresholdOpen }, { thresholdOpen = it }),
        thresholdSavedMessageRef = StateRef({ thresholdSavedMessage }, { thresholdSavedMessage = it }),
    )
    ToshiakiNgRuleEditDialogHost(
        addScopeLabel = addScopeLabel,
        clipboard = clipboard,
        editGlobalScopeRef = StateRef({ editGlobalScope }, { editGlobalScope = it }),
        editIsRegexRef = StateRef({ editIsRegex }, { editIsRegex = it }),
        editMemoRef = StateRef({ editMemo }, { editMemo = it }),
        editValidationMessageRef = StateRef({ editValidationMessage }, { editValidationMessage = it }),
        editValueRef = StateRef({ editValue }, { editValue = it }),
        editingRuleRef = StateRef({ editingRule }, { editingRule = it }),
        hasReferenceDuplicateFn = { value, global, editingId, isRegex -> hasReferenceDuplicate(value, global, editingId, isRegex) },
        isImageReference = isImageReference,
        isThreadWordReference = isThreadWordReference,
        isWordReference = isWordReference,
        offerLocalScope = offerLocalScope,
        offerRegex = offerRegex,
        onDelete = onDelete,
        onEdit = onEdit,
        openUrl = openUrl,
        referenceKind = referenceKind,
        referenceTag = referenceTag,
        referenceWordMaxLength = referenceWordMaxLength,
        rules = rules,
        isCatalogWordReference = isCatalogWordReference,
    )
}

@Composable
internal fun ToshiakiCatalogRuleScopeDialog(
    kind: ClassicNgKind,
    onDismiss: () -> Unit,
    onSelect: (allBoards: Boolean) -> Unit
) {
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(kind.toshiakiCatalogRuleLabel()) },
        text = { Text("このルールを適用する範囲を選択してください。") },
        confirmButton = {
            Row {
                TextButton(onClick = { onSelect(false) }) { Text("この板のみ") }
                TextButton(onClick = { onSelect(true) }) { Text("全板") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

/** The 「正規表現」 check of the word dialogs (参考アプリ 18-20). */
@Composable
internal fun ToshiakiNgRegexCheckRow(checked: Boolean, tag: String?, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = tag?.let { Modifier.testTag(it) } ?: Modifier
        )
        Text(CLASSIC_NG_REGEX_LABEL)
    }
}

@Composable
internal fun ToshiakiAllBoardsReferenceIcon(
    tint: Color,
    contentDescription: String = "全ての板"
) {
    Canvas(
        modifier = Modifier
            .size(40.dp)
            .semantics { this.contentDescription = contentDescription }
    ) {
        val strokeWidth = size.minDimension * 0.055f
        val corner = size.minDimension * 0.07f
        drawRoundRect(
            color = tint.copy(alpha = 0.45f),
            topLeft = Offset(size.width * 0.05f, size.height * 0.03f),
            size = Size(size.width * 0.72f, size.height * 0.76f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner),
            style = Stroke(width = strokeWidth)
        )
        drawRoundRect(
            color = tint.copy(alpha = 0.72f),
            topLeft = Offset(size.width * 0.12f, size.height * 0.10f),
            size = Size(size.width * 0.72f, size.height * 0.76f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner),
            style = Stroke(width = strokeWidth)
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(size.width * 0.20f, size.height * 0.18f),
            size = Size(size.width * 0.72f, size.height * 0.76f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner)
        )
        val bookmark = Path().apply {
            moveTo(size.width * 0.58f, size.height * 0.18f)
            lineTo(size.width * 0.78f, size.height * 0.18f)
            lineTo(size.width * 0.78f, size.height * 0.57f)
            lineTo(size.width * 0.68f, size.height * 0.49f)
            lineTo(size.width * 0.58f, size.height * 0.57f)
            close()
        }
        drawPath(bookmark, color = Color.White)
    }
}

internal fun formatCompatImageNgCreatedAt(epochMillis: Long): String {
    if (epochMillis <= 0L) return "-"
    val local = Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    return local.format(DateText.SLASH_DATE_MINUTE)
}

internal fun formatCompatNgCreatedAt(epochMillis: Long): String {
    val local = Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    return local.format(DateText.SLASH_DATE)
}
