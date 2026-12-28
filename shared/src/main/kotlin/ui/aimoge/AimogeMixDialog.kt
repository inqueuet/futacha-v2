@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.rememberAsyncImagePainter
import com.valoser.futacha.shared.network.aimoge.AIMOGE_SEARCH_QUERY_MAX_CHARS
import com.valoser.futacha.shared.network.aimoge.AimogeArchiveStorage
import com.valoser.futacha.shared.network.aimoge.AimogeMixAsk
import com.valoser.futacha.shared.network.aimoge.AimogeMixPage
import com.valoser.futacha.shared.network.aimoge.AimogeMixRow
import com.valoser.futacha.shared.network.aimoge.AimogeMixSort
import com.valoser.futacha.shared.network.aimoge.aimogeArchiveStorageLabel
import com.valoser.futacha.shared.network.aimoge.fetchAimogeMix
import com.valoser.futacha.shared.site.aimogeBoardOnlyShapeOf
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.InAppThreadLinks
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.rememberImageRequestWithin
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.util.fieldEdit
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

internal const val AIMOGE_MIX_TITLE = "板をまとめて見る"

/** An あいもげ board the person registered. */
internal data class AimogeRegisteredBoard(val slug: String, val name: String)

/** The あいもげ boards among registered ones, each once, in their order. */
internal fun aimogeRegisteredBoards(boards: List<Pair<String, String>>): List<AimogeRegisteredBoard> = boards.mapNotNull { (url, name) ->
    aimogeBoardOnlyShapeOf(url)?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { AimogeRegisteredBoard(it, name.ifBlank { it }) }
}.distinctBy { it.slug }

/** The registered あいもげ boards under every mode's root; null where nobody says. Read only by the window that shows them. */
internal val LocalAimogeRegisteredBoards = staticCompositionLocalOf<Flow<List<AimogeRegisteredBoard>>?> { null }

private enum class MixTab(val label: String) { CATALOG("カタログ"), SEARCH("検索"), ARCHIVE("過去ログ") }

/**
 * 登録したあいもげの板をまとめて、今のスレ、書き込みの検索、過去ログを出す（読むだけ）。登録していない板は出さない。
 * What is asked is one value ([AimogeMixAsk]); a newer one stops the read before it, and a page that fails leaves the rows
 * already read with the reason under them.
 */
@Composable
internal fun AimogeMixDialog(
    onDismiss: () -> Unit,
    onOpened: () -> Unit,
    fetch: suspend (slugs: List<String>, ask: AimogeMixAsk, page: Int) -> AimogeMixPage = ::fetchAimogeMix,
    newSeed: () -> Long = { kotlin.random.Random.nextLong(0, Int.MAX_VALUE.toLong()) }
) {
    val flow = LocalAimogeRegisteredBoards.current
    val registered = flow?.collectAsStateWithLifecycle(null)?.value
    var left by remember { mutableStateOf(emptySet<String>()) }
    var tab by remember { mutableStateOf(MixTab.CATALOG) }
    var sort by remember { mutableStateOf(AimogeMixSort.BUMP) }
    var seed by remember { mutableStateOf<Long?>(null) }
    var words by remember { mutableStateOf("") }
    var opOnly by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<AimogeMixAsk?>(AimogeMixAsk.Catalog(AimogeMixSort.BUMP)) }
    var picked by remember { mutableStateOf<AimogeMixRow?>(null) }

    fun ask(forTab: MixTab) {
        val query = words.trim()
        asked = when (forTab) {
            MixTab.CATALOG -> AimogeMixAsk.Catalog(sort, seed)
            MixTab.SEARCH -> if (query.isNotEmpty()) AimogeMixAsk.Search(query, opOnly) else null
            MixTab.ARCHIVE -> AimogeMixAsk.Archive(query, opOnly)
        }
    }

    val open: (AimogeMixRow) -> Unit = { row -> if (InAppThreadLinks.open(row.threadUrl)) onOpened() }
    FutachaAppLockAwareWindow {
        AlertDialog(
            modifier = Modifier.testTag("aimoge-mix"),
            onDismissRequest = onDismiss,
            title = { Text(AIMOGE_MIX_TITLE) },
            text = {
                if (flow == null || registered?.isEmpty() == true) Text("あいもげの板を登録すると使えます。")
                else if (registered == null) Spinner()
                else {
                    val chosen = registered.filter { it.slug !in left }
                    val pages = rememberMixPages(chosen.map { it.slug }, asked, fetch)
                    val shown = pages?.let { rememberAimogeMixShown(it.rows) }
                    // One list, the controls too: on a low window a list under them would get no height.
                    LazyColumn(Modifier.heightIn(max = 560.dp).testTag("aimoge-mix-list")) {
                        item(key = "tabs") { Chips { MixTab.entries.forEach { one ->
                            FilterChip(selected = tab == one, onClick = { tab = one; ask(one) }, label = { Text(one.label) }, modifier = Modifier.testTag("aimoge-mix-tab-${one.name}"))
                        } } }
                        if (registered.size > 1) item(key = "boards") { Chips { registered.forEach { board ->
                            FilterChip(selected = board.slug !in left, modifier = Modifier.testTag("aimoge-mix-board-${board.slug}"), label = { Text(board.name) },
                                onClick = { left = if (board.slug in left) left - board.slug else left + board.slug })
                        } } }
                        if (tab == MixTab.CATALOG) item(key = "sorts") { Chips { AimogeMixSort.entries.forEach { one ->
                            FilterChip(selected = sort == one, label = { Text(one.label) }, modifier = Modifier.testTag("aimoge-mix-sort-${one.name}"), onClick = {
                                sort = one
                                // A new order at each press; the pages of one order share its seed.
                                seed = if (one == AimogeMixSort.RANDOM) newSeed() else null
                                ask(MixTab.CATALOG)
                            })
                        } } } else item(key = "words") {
                            MixWords(tab, words, { words = it }, opOnly, { opOnly = it }) { ask(tab) }
                        }
                        if (chosen.isEmpty()) item(key = "none") { Text("板を1つ以上選んでください", modifier = Modifier.padding(top = 8.dp)) }
                        else if (pages != null && shown != null) mixRows(pages, shown, chosen.associate { it.slug to it.name }) { row -> if (row.archived) picked = row else open(row) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
        )
    }
    picked?.let { row -> ArchivedRowDialog(row, onOpen = { picked = null; open(row) }) { picked = null } }
}

@Composable
private fun Chips(content: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }

@Composable
private fun MixWords(tab: MixTab, words: String, onWords: (String) -> Unit, opOnly: Boolean, onOpOnly: (Boolean) -> Unit, onSearch: () -> Unit) = Column {
    OutlinedTextField(
        value = words, onValueChange = { onWords(fieldEdit(words, it, AIMOGE_SEARCH_QUERY_MAX_CHARS)) }, singleLine = true,
        label = { Text(if (tab == MixTab.SEARCH) "書き込みを探す" else "過去ログを探す（空なら新しい順）") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        modifier = Modifier.fillMaxWidth().testTag("aimoge-mix-words")
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).toggleable(value = opOnly, role = Role.Checkbox, onValueChange = onOpOnly).testTag("aimoge-mix-op-only"), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = opOnly, onCheckedChange = null, modifier = Modifier.padding(8.dp))
            Text("スレ文だけ")
        }
        TextButton(modifier = Modifier.testTag("aimoge-mix-search"), enabled = tab == MixTab.ARCHIVE || words.isNotBlank(), onClick = onSearch) { Text("探す") }
    }
}

/** What was read so far of one [ask], page after page. */
@Stable
private class MixPages(val ask: AimogeMixAsk) {
    var presses by mutableIntStateOf(0)
    var rows by mutableStateOf(emptyList<AimogeMixRow>())
    var storage by mutableStateOf<AimogeArchiveStorage?>(null)
    var next by mutableStateOf<Int?>(1)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
}

/** Reads the first page of [ask] at once and the next at each press; another ask or other boards stop it and start anew. */
@Composable
private fun rememberMixPages(slugs: List<String>, ask: AimogeMixAsk?, fetch: suspend (List<String>, AimogeMixAsk, Int) -> AimogeMixPage): MixPages? {
    if (ask == null || slugs.isEmpty()) return null
    val pages = remember(slugs, ask) { MixPages(ask) }
    LaunchedEffect(pages, pages.presses) {
        val page = pages.next ?: return@LaunchedEffect
        pages.loading = true
        pages.error = null
        runSuspendCatchingPreservingCancellation { fetch(slugs, ask, page) }
            .onSuccess {
                // A thread that moved to a later page between two reads is shown once.
                pages.rows = (pages.rows + it.rows).distinctBy(AimogeMixRow::key)
                pages.storage = it.storage ?: pages.storage
                pages.next = if (it.hasNext) page + 1 else null
            }
            .onFailure { pages.error = it.message?.takeIf(String::isNotBlank) ?: "読み込めませんでした" }
        pages.loading = false
    }
    return pages
}

private fun LazyListScope.mixRows(pages: MixPages, shown: AimogeMixShown, names: Map<String, String>, onPick: (AimogeMixRow) -> Unit) {
    if (pages.ask is AimogeMixAsk.Archive) pages.storage?.let { room ->
        item(key = "storage") { Text(aimogeArchiveStorageLabel(room), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("aimoge-mix-storage")) }
    }
    val rows = when (shown) {
        is AimogeMixShown.Rows -> shown.rows
        is AimogeMixShown.Judging -> shown.before
        AimogeMixShown.Failed -> emptyList()
    }
    uniqueItems(rows, key = { it.key }) { row -> MixRow(row, names[row.slug] ?: row.slug) { onPick(row) } }
    item(key = "end") {
        Column {
            pages.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (shown == AimogeMixShown.Failed) Text("NGの設定を確かめられなかったので、出していません", color = MaterialTheme.colorScheme.error)
            if (shown is AimogeMixShown.Rows && shown.hidden > 0) {
                Text("NGで隠しています：${shown.hidden}件", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("aimoge-mix-hidden"))
            }
            when {
                pages.loading || shown is AimogeMixShown.Judging -> Spinner()
                pages.error != null -> TextButton(onClick = { pages.presses++ }) { Text("再読み込み") }
                pages.next != null -> TextButton(modifier = Modifier.testTag("aimoge-mix-more"), onClick = { pages.presses++ }) { Text("続きを読む") }
                pages.rows.isEmpty() -> Text(if (pages.ask.query.isEmpty()) "スレはありません" else "見つかりませんでした")
                // The site gives at most this many and no further page.
                pages.ask is AimogeMixAsk.Search && pages.rows.size >= 100 -> Text("新しい100件までです", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun MixRow(row: AimogeMixRow, boardName: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp).testTag("aimoge-mix-row-${row.key}"), verticalAlignment = Alignment.CenterVertically
) {
    row.thumbnailUrl?.let { url ->
        Image(
            painter = rememberAsyncImagePainter(model = rememberImageRequestWithin(url, 48.dp, crop = true), imageLoader = LocalFutachaImageLoader.current),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.padding(end = 8.dp).size(48.dp)
        )
    }
    Column(Modifier.weight(1f)) {
        Text(row.text.ifEmpty { "(本文なし)" }, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull(boardName, row.postSeq?.let { if (it == 0) "スレ文" else "No.$it" }, row.replyCount?.let { "${it}レス" }, row.archivedAt?.let { "${it.mixLabel()}に落ちた" }).joinToString(" ・ "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun Instant.mixLabel(): String {
    val at = toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${at.year}/${two(at.month.ordinal + 1)}/${two(at.day)} ${two(at.hour)}:${two(at.minute)}"
}

/** What can be done with an archived thread. The two files are downloads of the site itself, so the browser takes them. */
@Composable
private fun ArchivedRowDialog(row: AimogeMixRow, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val openUrl = rememberUrlLauncher()
    FutachaAppLockAwareWindow {
        AlertDialog(
            modifier = Modifier.testTag("aimoge-mix-archived"),
            onDismissRequest = onDismiss,
            title = { Text("過去ログ") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(row.text)
                    row.expiresAt?.let { Text("保存の期限：${it.mixLabel()}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
                    Text("HTMLと画像（zip）は、あいもげのサーバーからブラウザで受け取ります。", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(modifier = Modifier.testTag("aimoge-mix-open"), onClick = onOpen) { Text("スレを開く") }
                    TextButton(modifier = Modifier.testTag("aimoge-mix-html"), onClick = { openUrl(row.htmlUrl) }) { Text("HTMLを保存") }
                    TextButton(modifier = Modifier.testTag("aimoge-mix-pictures"), onClick = { openUrl(row.picturesUrl) }) { Text("画像をまとめて保存") }
                    TextButton(onClick = onDismiss) { Text("閉じる") }
                }
            }
        )
    }
}
