package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.util.CuttableSavedText
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.network.offersOtherArchives
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.network.extractArchiveSearchScope
import com.valoser.futacha.shared.network.searchInqueuetArchiveThreads
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.util.searchWordEdit
import com.valoser.futacha.shared.util.AppDispatchers

private enum class ToshiakiArchiveSearchMode { OR, AND }
private val toshiakiArchiveWhitespaceRegex = Regex("[${REGEX_SPACE}]+")
private val toshiakiArchiveServerRegex = Regex("[a-z0-9-]+")
private val toshiakiArchiveBoardRegex = Regex("[a-z0-9_-]+")
private val toshiakiArchiveThreadIdRegex = Regex("[0-9]+")

internal fun parseCompatArchiveSearchHistory(raw: String?): List<String> =
    raw.orEmpty().lineSequence().map(String::trim).filter(String::isNotBlank).distinct().take(20).toList()

internal fun serializeCompatArchiveSearchHistory(values: List<String>): String =
    values.map(String::trim).filter(String::isNotBlank).distinct().take(20).joinToString("\n")

internal fun filterCompatArchiveSearchItems(
    items: List<ArchiveSearchItem>,
    query: String,
    mode: String,
    remoteTermsByThread: Map<String, Set<String>> = emptyMap()
): List<ArchiveSearchItem> {
    val terms = query.trim().split(toshiakiArchiveWhitespaceRegex).filter { it.isNotBlank() }
    if (terms.isEmpty()) return items
    fun matches(item: ArchiveSearchItem, term: String): Boolean {
        return item.title.orEmpty().contains(term, ignoreCase = true) ||
            item.threadId.contains(term, ignoreCase = true)
    }
    return items.filter { item ->
        val remoteTerms = remoteTermsByThread[item.threadId].orEmpty()
        fun matchesTerm(term: String): Boolean = term in remoteTerms || matches(item, term)
        if (mode == ToshiakiArchiveSearchMode.AND.name) terms.all(::matchesTerm)
        else terms.any(::matchesTerm)
    }
}

/** The key of a found thread, the same for an archive's row and this device's history row of it. */
internal fun toshiakiArchiveRowKey(item: ArchiveSearchItem): String = "${item.server.lowercase()}/${item.board.lowercase()}/${item.threadId}"

/**
 * The merged rows, and which of them this device's history has ([onDevice], by [toshiakiArchiveRowKey]). It is kept
 * apart from the shown status: a thread both in an archive and in the history is shown with the archive's row, and
 * before it lost its history mark (the status said only the archive's text), so changing the words of an あいもげ
 * search hid a thread this device has.
 */
internal data class ToshiakiArchiveRows(val items: List<ArchiveSearchItem>, val onDevice: Set<String>) {
    companion object { val None = ToshiakiArchiveRows(emptyList(), emptySet()) }
}

internal fun mergeCompatArchiveSearchItems(
    remote: List<ArchiveSearchItem>,
    localHistory: List<ClassicHistoryEntry>,
    scope: ArchiveSearchScope?
): ToshiakiArchiveRows {
    val local = localHistory.mapNotNull { entry ->
        val entryScope = com.valoser.futacha.shared.network.extractPastSearchScope(entry.originalUrl) ?: return@mapNotNull null
        if (scope != null && entryScope != scope) return@mapNotNull null
        ArchiveSearchItem(
            threadId = entry.threadNo,
            server = entryScope.server,
            board = entryScope.board,
            title = entry.title,
            htmlUrl = entry.originalUrl,
            thumbUrl = entry.thumbnailUrl,
            replyCount = entry.replyCount,
            status = "端末履歴"
        )
    }
    val merged = ArrayList<ArchiveSearchItem>(remote.size + local.size)
    val seen = mutableSetOf<String>()
    (remote + local).forEach { item ->
        if (seen.add(toshiakiArchiveRowKey(item))) merged += item
    }
    return ToshiakiArchiveRows(merged, local.mapTo(HashSet(), ::toshiakiArchiveRowKey))
}

/**
 * What the archive search's rows come from: the fetched rows, the words in the field, AND or OR, the words searched,
 * and the words each あいもげ thread was found by. Equal inputs give equal rows (lists compare as the same list first).
 */
internal data class ToshiakiArchiveSearchInputs(
    val fetched: List<ArchiveSearchItem>,
    /** The keys of the fetched rows this device's history has ([ToshiakiArchiveRows.onDevice]). */
    val onDevice: Set<String>,
    val query: String,
    val mode: String,
    val searchedQuery: String,
    val remoteTermsByThread: Map<String, Set<String>>,
    val aimoge: Boolean,
) {
    private val searchedWordsInTheField: Boolean get() = query == searchedQuery

    /** The rows to show; a whole pass over the fetched rows, so it runs off the main thread. */
    fun archiveSearchRows(): List<ArchiveSearchItem> {
        // あいもげ's rows were found for the searched words; other words show only this device's history.
        val source = if (!aimoge || searchedWordsInTheField) fetched else fetched.filter { toshiakiArchiveRowKey(it) in onDevice }
        return filterCompatArchiveSearchItems(source, query, mode, remoteTermsByThread.takeIf { searchedWordsInTheField }.orEmpty())
    }
}

/** Rows worked out for [inputs]. */
internal class ToshiakiArchiveSearchShown(val inputs: ToshiakiArchiveSearchInputs, val rows: List<ArchiveSearchItem>) {
    /**
     * The rows to show for [current]: these when they are for it; while the rows for new words in the field are being
     * worked out, these as well when they came from the same fetched rows (the list follows the typing a frame late
     * instead of blinking); none when the fetched rows changed (a new search's rows are not the old one's).
     */
    fun rowsFor(current: ToshiakiArchiveSearchInputs): List<ArchiveSearchItem>? = when {
        inputs == current -> rows
        inputs.fetched === current.fetched && inputs.remoteTermsByThread === current.remoteTermsByThread -> rows
        else -> null
    }
}

/** Converts a trusted archive search result back to the original Futaba thread URL. */
internal fun buildCompatArchiveSourceThreadUrl(item: ArchiveSearchItem): String? {
    val server = item.server.trim().lowercase()
    val board = item.board.trim().trim('/').lowercase()
    val threadId = item.threadId.trim()
    // あいもげ's archive gives its own thread address (https://nijiurachan.net/b/{slug}/thread/{uuid}).
    if (server == "aimoge") return item.htmlUrl.takeIf { com.valoser.futacha.shared.site.aimogeBoardShapeOf(it) != null && "/thread/" in it }
    if (!server.matches(toshiakiArchiveServerRegex)) return null
    if (!board.matches(toshiakiArchiveBoardRegex)) return null
    if (!threadId.matches(toshiakiArchiveThreadIdRegex)) return null
    return "https://$server.2chan.net/$board/res/$threadId.htm"
}

@Composable
internal fun ToshiakiArchiveSearchDialog(
    httpClient: FutachaHttp?,
    archiveScope: ArchiveSearchScope?,
    archiveBaseUrl: String? = null,
    localHistory: List<ClassicHistoryEntry> = emptyList(),
    initialSearchHistory: List<String> = emptyList(),
    noticeHidden: Boolean = true,
    onSearchHistoryChanged: (List<String>) -> Unit = {},
    onNoticeHidden: () -> Unit = {},
    onDismiss: () -> Unit,
    onSelected: (ArchiveSearchItem) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val archiveSearchJson = remember { Json { ignoreUnknownKeys = true } }
    var query by rememberSaveable(stateSaver = CuttableSavedText) { mutableStateOf("") }
    var mode by remember { mutableStateOf(ToshiakiArchiveSearchMode.OR) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var sourceFailures by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchedResults by remember { mutableStateOf(ToshiakiArchiveRows.None) }
    var searchHistory by remember { mutableStateOf(initialSearchHistory.distinct().take(20)) }
    var queryFocused by remember { mutableStateOf(false) }
    var noticeVisible by remember { mutableStateOf(!noticeHidden) }
    var hideNoticeNextTime by rememberSaveable { mutableStateOf(false) }

    var searchedQuery by remember { mutableStateOf("") }
    var remoteTermsByThread by remember { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    // The rows for the words in the field are worked out off the main thread, once per change of what they come from
    // (not on each recomposition: a focus or a suggestion change filtered the whole list again).
    val inputs = ToshiakiArchiveSearchInputs(fetchedResults.items, fetchedResults.onDevice, query.trim(), mode.name, searchedQuery, remoteTermsByThread, archiveScope?.aimogeSlug != null)
    var shown by remember { mutableStateOf<ToshiakiArchiveSearchShown?>(null) }
    LaunchedEffect(inputs) {
        val rows = withContext(AppDispatchers.parsing) { inputs.archiveSearchRows() }
        shown = ToshiakiArchiveSearchShown(inputs, rows)
    }
    val results = shown?.rowsFor(inputs)

    fun search(includeAllSources: Boolean = false) {
        if (loading) return
        val normalized = query.trim()
        if (normalized.isBlank()) {
            error = "検索語を入力してください"
            fetchedResults = ToshiakiArchiveRows.None
            return
        }
        val client = httpClient
        if (client == null && localHistory.isEmpty()) {
            error = "過去ログ検索を初期化できませんでした"
            return
        }
        loading = true
        error = null
        sourceFailures = emptyList()
        coroutineScope.launch {
            try {
                val aimogeMatches = if (client != null && archiveScope?.aimogeSlug != null) {
                    val terms = normalized.split(toshiakiArchiveWhitespaceRegex).filter(String::isNotBlank).distinct()
                    searchCompatAimogeTerms(terms) { term ->
                        searchInqueuetArchiveThreads(client, archiveSearchJson, term, archiveScope,
                            onSourceFailure = { failure -> sourceFailures = (sourceFailures + failure).distinct() })
                    }
                } else null
                val fetched = aimogeMatches?.rows ?: if (client == null) emptyList() else searchInqueuetArchiveThreads(
                    httpClient = client,
                    archiveSearchJson = archiveSearchJson,
                    query = normalized,
                    includeAllSources = includeAllSources,
                    scope = archiveScope,
                    archiveBaseUrl = archiveBaseUrl,
                    onSourceFailure = { failure -> sourceFailures = (sourceFailures + failure).distinct() }
                )
                val merged = withContext(AppDispatchers.parsing) { mergeCompatArchiveSearchItems(fetched, localHistory, archiveScope) }
                if (aimogeMatches?.failure != null) {
                    sourceFailures += "一部の検索に失敗しました。結果をすべて確認できませんでした"
                }
                searchedQuery = normalized
                remoteTermsByThread = aimogeMatches?.termsByThread.orEmpty()
                fetchedResults = merged
                searchHistory = listOf(normalized) + searchHistory.filterNot { it.equals(normalized, true) }.take(19)
                onSearchHistoryChanged(searchHistory)
            } catch (cancellation: CancellationException) {
                // A timeout inside the search is reported like any failure.
                val timeout = cancellation.toshiakiTimeoutFailureOrThrow("過去ログ検索がタイムアウトしました")
                error = timeout.message
                remoteTermsByThread = emptyMap()
                fetchedResults = withContext(AppDispatchers.parsing) { mergeCompatArchiveSearchItems(emptyList(), localHistory, archiveScope) }
            } catch (failure: Throwable) {
                error = failure.message ?: "過去ログ検索に失敗しました"
                remoteTermsByThread = emptyMap()
                fetchedResults = withContext(AppDispatchers.parsing) { mergeCompatArchiveSearchItems(emptyList(), localHistory, archiveScope) }
            } finally {
                loading = false
            }
        }
    }

    if (noticeVisible) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("過去ログ検索の注意") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "対応板は限られています。",
                        "保存時刻や反映時間は保証されません。",
                        "見つからない場合は未保存の可能性があります。",
                        "端末に残る履歴も検索結果へ統合します。"
                    ).forEach { Text("・$it") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = hideNoticeNextTime,
                            onCheckedChange = { hideNoticeNextTime = it }
                        )
                        Text("次回から表示しない")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (hideNoticeNextTime) onNoticeHidden()
                    noticeVisible = false
                }) { Text("検索へ進む") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
        ) }
        return
    }

    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("過去スレ検索") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (archiveScope.offersOtherArchives()) TextButton(enabled = !loading && query.isNotBlank(), onClick = { search(true) }) { Text("他の保存先も検索") }
                TextField(
                    value = query,
                    onValueChange = { query = searchWordEdit(it, 200); error = null },
                    singleLine = true,
                    label = { Text("スレタイまたはスレNo.") },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = ""; error = null }) {
                                Icon(Icons.Filled.Clear, contentDescription = "入力を消去")
                            }
                        }
                    },
                    supportingText = {
                        if (queryFocused && query.isNotBlank() && searchHistory.any { it.startsWith(query.trim(), true) }) {
                            Text("候補をタップすると検索します")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().onFocusChanged { queryFocused = it.isFocused },
                    enabled = !loading
                )
                if (queryFocused && query.isNotBlank()) {
                    val suggestions = searchHistory.filter { it.startsWith(query.trim(), true) }.take(8)
                    if (suggestions.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
                            uniqueItems(suggestions, key = { "suggestion-$it" }) { suggestion ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = { query = suggestion; search() },
                                        modifier = Modifier.weight(1f),
                                        enabled = !loading
                                    ) { Text(suggestion, modifier = Modifier.fillMaxWidth()) }
                                    IconButton(
                                        onClick = {
                                            searchHistory = searchHistory.filterNot { it == suggestion }
                                            onSearchHistoryChanged(searchHistory)
                                        },
                                        enabled = !loading
                                    ) { Icon(Icons.Filled.Clear, contentDescription = "履歴から削除") }
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("検索条件")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = mode == ToshiakiArchiveSearchMode.OR,
                            onClick = { mode = ToshiakiArchiveSearchMode.OR },
                            enabled = !loading,
                            modifier = Modifier.toshiakiControlLabel("OR")
                        )
                        Text("OR", Modifier.toshiakiLabelReadByControl())
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = mode == ToshiakiArchiveSearchMode.AND,
                            onClick = { mode = ToshiakiArchiveSearchMode.AND },
                            enabled = !loading,
                            modifier = Modifier.toshiakiControlLabel("AND")
                        )
                        Text("AND", Modifier.toshiakiLabelReadByControl())
                    }
                    TextButton(onClick = { search() }, enabled = !loading) { Text("検索") }
                }
                if (!loading && sourceFailures.isNotEmpty()) {
                    Text(sourceFailures.joinToString("\n"), color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("archive-search-source-failures"))
                }
                if (!loading) error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                when {
                    loading -> Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.padding(2.dp))
                        Text("検索中…")
                    }
                    !results.isNullOrEmpty() -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(results, key = { index, item -> "${item.server}/${item.board}/${item.threadId}:$index" }) { _, item ->
                            TextButton(
                                onClick = { onSelected(item) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(item.title.orEmpty().ifBlank { "No.${item.threadId}" })
                                    Text(
                                        "${item.server}/${item.board} No.${item.threadId} (${item.replyCount}レス)",
                                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                    results != null && error == null && sourceFailures.isEmpty() && searchedQuery.isNotEmpty() &&
                        query.trim() == searchedQuery -> Text("一致する過去スレが見つかりません")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
    ) }
}
