package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import com.valoser.futacha.shared.util.cutText
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiNgRuleManagementDialog
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageNgRegistrationDialog
import com.valoser.futacha.shared.ui.toshiaki.fetchCompatImagePhash
import com.valoser.futacha.shared.ui.toshiaki.fetchTrimmedPictureHashes
import com.valoser.futacha.shared.ui.toshiaki.isCompatVideoMediaUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.time.Clock

@Composable
internal fun FutachaImageNgRegistration(features: FutachaSharedFeatures, boardKey: String,
    source: ClassicImageNgSource, imageUrl: String, initialMemo: String, onDismiss: () -> Unit,
    /**
     * Run before a "この板のみ" rule is written, for a host whose boards the shared store may not know yet (ふたばー風
     * shares its boards here). Its failure ends the registration with its message. Null (the default) as before.
     */
    prepareBoardScope: (suspend () -> Unit)? = null,
    resolveMissingImageUrl: (suspend () -> String?)? = null,
    previewImageUrl: String = imageUrl) {
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val scope = rememberCoroutineScope()
    val imageLoader = if (source == ClassicImageNgSource.CATALOG)
        com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader.current
    else com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader.current
    val errors = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var error by errors.state
    var busy by remember { mutableStateOf(false) }
    if (!busy) FutachaAppLockAwareWindow { ToshiakiImageNgRegistrationDialog(previewImageUrl, initialMemo, onDismiss) { memo, localOnly ->
        busy = true
        lastingWork.launchAlwaysCleaning(cleanUp = { busy = false }) {
            try {
                registerFutachaImageNgRule(features.store, source, boardKey, previewImageUrl, memo, localOnly,
                    fetchHash = {
                        fetchCompatImagePhash(requireNotNull(features.httpClient) { "通信機能を利用できません" }, imageUrl,
                            // The catalog's thumbnail stands in for a missing original; any source's stands for a video.
                            fallbackImageUrl = previewImageUrl.takeIf { source == ClassicImageNgSource.CATALOG || isCompatVideoMediaUrl(imageUrl) },
                            cachedImageLoader = imageLoader,
                            resolveMissingUrl = resolveMissingImageUrl).getOrThrow()
                    },
                    prepareBoardScope = prepareBoardScope,
                    fetchTrimmed = { hash ->
                        features.httpClient?.let { fetchTrimmedPictureHashes(it, hash, listOf(imageUrl, previewImageUrl), imageLoader) }.orEmpty()
                    })
                onDismiss()
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                // A time-out is a kind of cancellation, but this registration was not cancelled: it is said (re-audit L34:
                // the dialog came back without a word).
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                errors.tell("画像の取得が時間切れになりました。通信を確認してもう一度お試しください")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { errors.tell(failure.message ?: "画像を登録できませんでした") }
        }
    } }
    if (busy) FutachaAppLockAwareWindow {
        AlertDialog(onDismissRequest = {}, text = { Text("画像の類似判定を準備しています…") }, confirmButton = {})
    }
    error?.let { text -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { error = null }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { error = null }) { Text("閉じる") } }) } }
}

/**
 * Writes the image NG rule of [imageUrl]: for every board ("*") or, with [localOnly], for [boardKey]. Throws with the
 * message shown to the user when it cannot be written.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun registerFutachaImageNgRule(
    store: ClassicStore,
    source: ClassicImageNgSource,
    boardKey: String,
    imageUrl: String,
    memo: String,
    localOnly: Boolean,
    fetchHash: suspend () -> String,
    prepareBoardScope: (suspend () -> Unit)? = null,
    /** The hashes of the trimmed forms of the picture whose hash is given (`fetchTrimmedPictureHashes`). */
    fetchTrimmed: suspend (String) -> List<String> = { emptyList() }
) {
    val kind = if (source == ClassicImageNgSource.CATALOG) ClassicNgKind.CATALOG_IMAGE_PHASH else ClassicNgKind.THREAD_IMAGE_PHASH
    val targetScope = if (localOnly) boardKey else "*"
    // The board must be in the shared store before a board-only rule is written; waited for here, before the picture
    // is fetched, so a failure is reported as such and nothing is fetched or written.
    if (localOnly) prepareBoardScope?.invoke()
    val hash = fetchHash()
    // A catalog picture's own cell is hidden at once: its hash is stored under the catalog's cache key (the same URL the
    // catalog hashes) before the rule is written, so the catalog finds it without fetching the picture again.
    if (source == ClassicImageNgSource.CATALOG && imageUrl.isNotBlank()) {
        // A cache: without it the catalog computes the hash again.
        val _ = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            store.saveImagePhashes(mapOf(com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey(imageUrl) to hash))
        }
    }
    val trimmed = fetchTrimmed(hash)
    check(store.upsertNgRule(ClassicNgRule(classicNgRuleId(kind, targetScope, hash), kind,
        targetScope, hash, Clock.System.now().toEpochMilliseconds(), imageUrl, memo.cutText(300), trimmedHashes = trimmed))) {
        "適用先が削除されたため登録できませんでした"
    }
}

/**
 * The scope a new rule of the detailed NG dialog is written under: every board / thread ("*"), else the board (catalog and
 * image rules) or the thread. With [textGlobalOnly] a thread's text rule is always for every thread.
 */
internal fun futachaNgRuleAddScope(global: Boolean, image: Boolean, boardKey: String, tabKey: String?, textGlobalOnly: Boolean): String =
    when {
        global || textGlobalOnly -> "*"
        image || tabKey == null -> boardKey
        else -> tabKey
    }

/** The scope an edited rule is written under; with [textGlobalOnly] a rule that is not made global keeps its own scope. */
internal fun futachaNgRuleEditScope(
    current: String, global: Boolean, image: Boolean, boardKey: String, tabKey: String?, textGlobalOnly: Boolean
): String = if (textGlobalOnly && !global) current else futachaNgRuleAddScope(global, image, boardKey, tabKey, false)

@Composable
internal fun FutachaNgManagementDialog(
    features: FutachaSharedFeatures,
    boardKey: String,
    tabKey: String?,
    boardName: String,
    onDismiss: () -> Unit,
    /**
     * True for a host that keeps no tab of its own (ふたばー風): the thread's text rules are made for every thread only
     * ("このスレッドのみ" is not offered, an edit keeps the rule's scope), and image rules keep "この板のみ". [tabKey] is
     * then only used to list the rules other modes made for this thread. False (the default) is the usual dialog.
     */
    threadTextRulesGlobalOnly: Boolean = false
) {
    val rules by features.store.ngRules.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf<ClassicNgKind?>(null) }
    val messages = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var message by messages.state
    val choices = if (tabKey == null) listOf("NGスレッド" to ClassicNgKind.CATALOG_REFUSE, "NGワード" to ClassicNgKind.CATALOG_IGNORE,
        "NG画像" to ClassicNgKind.CATALOG_IMAGE, "監視ワード" to ClassicNgKind.CATALOG_EXTRACT)
    else listOf("NGヘッダー" to ClassicNgKind.THREAD_REFUSE, "NGワード" to ClassicNgKind.THREAD_IGNORE, "NG画像" to ClassicNgKind.THREAD_IMAGE)
    // An NG rule a person adds, edits or deletes is written on lasting work: closing the dialog never stops it half way.
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    fun perform(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) { lastingWork.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { messages.tell(failure.message ?: "NG設定を保存できませんでした") }
    } }
    val selectedKind = kind
    if (selectedKind == null) FutachaAppLockAwareWindow {
        AlertDialog(onDismissRequest = onDismiss, title = { Text("NG・監視の詳細管理") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) { choices.forEach { (label, value) -> TextButton(onClick = { kind = value }) { Text(label) } } }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } })
    } else FutachaAppLockAwareWindow {
        val image = selectedKind in setOf(ClassicNgKind.CATALOG_IMAGE, ClassicNgKind.THREAD_IMAGE)
        val kinds = when {
            image -> classicImageNgKinds(if (tabKey == null) ClassicImageNgSource.CATALOG else ClassicImageNgSource.THREAD)
            tabKey == null -> classicCatalogManagementKinds(selectedKind)
            else -> classicThreadReferenceKinds(selectedKind)
        }
        val textGlobalOnly = threadTextRulesGlobalOnly && tabKey != null && !image
        val threshold = features.value("thread", "threadImageNgPhashThreshold", "画像NG類似度閾値")?.toIntOrNull() ?: ClassicImagePhash.DEFAULT_THRESHOLD
        ToshiakiNgRuleManagementDialog(
            notice = null, // told in a window of its own, over this one
            title = choices.first { it.second == selectedKind }.first,
            rules = rules.filter { it.kind in kinds && (it.scopeKey == "*" || it.scopeKey == boardKey || it.scopeKey == tabKey) },
            referenceKind = if (image) null else selectedKind,
            imageReferenceBoardName = if (image) boardName else null,
            phashThreshold = if (image) threshold else null,
            onPhashThresholdChange = if (image) { value, saved -> perform {
                features.store.savePreference(classicPreferenceStorageKey("thread", "threadImageNgPhashThreshold"), value.toString())
                saved()
            } } else null,
            addScopeLabel = if (tabKey == null) "全ての板" else "全てのスレッド",
            onAdd = if (image || selectedKind == ClassicNgKind.CATALOG_REFUSE) null else { value, global, _ -> perform {
                val normalized = value.trim()
                require(normalized.isNotEmpty()) { "入力してください" }
                val targetScope = futachaNgRuleAddScope(global, image, boardKey, tabKey, textGlobalOnly)
                check(features.store.upsertNgRule(ClassicNgRule(classicNgRuleId(selectedKind, targetScope, normalized),
                    selectedKind, targetScope, normalized, Clock.System.now().toEpochMilliseconds()))) { "対象の板またはスレッドがありません" }
            } },
            onEdit = { rule, value, global, memo, _ -> perform {
                // Preserve the stable identity while changing value/scope, as the shared store expects.
                val editedScope = futachaNgRuleEditScope(rule.scopeKey, global, image, boardKey, tabKey, textGlobalOnly)
                check(features.store.upsertNgRule(rule.copy(scopeKey = editedScope, normalizedValue = value,
                    trimmedHashes = rule.trimmedHashesFor(value), memo = memo))) { "対象の板またはスレッドがありません" }
            } },
            onDelete = { rule -> perform { features.store.deleteNgRule(rule.id) } },
            onDeleteAll = { selected -> perform { features.store.deleteNgRules(selected.map { it.id }) } },
            offerLocalScope = !textGlobalOnly,
            onDismiss = { kind = null }
        )
    }
    message?.let { text -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { message = null }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { message = null }) { Text("閉じる") } }) } }
}
