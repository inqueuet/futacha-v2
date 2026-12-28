package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.text.REGEX_SPACE
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.isSuccess
import com.valoser.futacha.shared.util.readResponseBody
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.board.boards.buildAddBoardValidationState
import com.valoser.futacha.shared.ui.futaber.futaberDefaultBoardName
import com.valoser.futacha.shared.site.futaboardBoardNameOf
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.ftutter.ftutterBoardBaseUrl

/** 板の追加ダイアログの入力の種類。 */
internal sealed interface FtutterBoardInput {
    /** The top page of a site that names its own boards (あいもげ, ふたボード): its board list. */
    data class SiteBoards(val site: com.valoser.futacha.shared.site.BoardSite) : FtutterBoardInput
    /** 掲示板全体（`www.2chan.net` のトップ・bbsmenu）：一括追加。 */
    data object AllBoards : FtutterBoardInput
    data class OneBoard(val url: String) : FtutterBoardInput
    data class Invalid(val message: String) : FtutterBoardInput
}

private val FTUTTER_ALL_BOARDS_URL =
    Regex("""^https?://www\.2chan\.net((/)|(/bbsmenu\.html)|(/index2\.html)|(/i\.htm))?$""", RegexOption.IGNORE_CASE)

/** 原作の判定（ItaAddDialog）：掲示板全体のURLなら一括追加、`http` で始まり `.2chan.net/` を含めば1板、それ以外は形式エラー。 */
internal fun classifyFtutterBoardInput(raw: String, existing: List<BoardSummary>): FtutterBoardInput {
    val input = raw.trim()
    if (FTUTTER_ALL_BOARDS_URL.matches(input)) return FtutterBoardInput.AllBoards
    // あいもげの板（AM-B5、あいもげが有効な時だけ）：正規の形の板のアドレスで足す。
    when (val aimoge = com.valoser.futacha.shared.ui.aimoge.classifyAimogeBoardUrlInput(input)) {
        com.valoser.futacha.shared.ui.aimoge.AimogeBoardUrlInput.NotAimoge -> Unit
        is com.valoser.futacha.shared.ui.aimoge.AimogeBoardUrlInput.SelectBoards -> return FtutterBoardInput.SiteBoards(aimoge.site)
        is com.valoser.futacha.shared.ui.aimoge.AimogeBoardUrlInput.Refused ->
            return FtutterBoardInput.Invalid(aimoge.message)
        is com.valoser.futacha.shared.ui.aimoge.AimogeBoardUrlInput.Board ->
            return if (existing.any { com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf(it.url) == aimoge.url }) {
                FtutterBoardInput.Invalid("この板は登録済みです")
            } else FtutterBoardInput.OneBoard(aimoge.url)
    }
    if (!input.startsWith("http", ignoreCase = true) || !input.contains(".2chan.net/", ignoreCase = true)) {
        return FtutterBoardInput.Invalid("URLの形式が正しくありません")
    }
    // 原作は正規化前の文字列で重複を判定し、同じ板を二重に登録しうる。ここでは正規化したURLで判定する。
    // 板名は原作どおり入力させず、ページから取る。共有の検証からは URL の形と重複だけを使う。
    val state = buildAddBoardValidationState(name = "-", url = input, existingBoards = existing)
    if (!state.isValidUrl) return FtutterBoardInput.Invalid("URLの形式が正しくありません")
    if (state.isDuplicateUrl) return FtutterBoardInput.Invalid("この板は登録済みです")
    // 他のモードと同じ正規化（`…/板/futaba.php`）で保存する。原作どおり https にそろえる。
    val normalized = state.normalizedInputUrl
    return FtutterBoardInput.OneBoard(
        if (normalized.startsWith("http://", ignoreCase = true)) "https://" + normalized.substring(7) else normalized
    )
}

/**
 * M63：「URLから開く」に登録していない板・スレッドのURLを入れた時、足す板のURL（板の追加と同じ正規化）。
 * ふたばの板でない時は null（原作は「URLが対応していない形式です」）。
 */
internal fun ftutterOpenUrlBoard(url: String, existing: List<BoardSummary>): String? {
    val trimmed = url.trim()
    val base = if (trimmed.contains("/res/")) trimmed.substringBefore("/res/") + "/" else trimmed
    return (classifyFtutterBoardInput(base, existing) as? FtutterBoardInput.OneBoard)?.url
}

// Built once, not for each page (A21).
private val FTUTTER_BOARD_TITLE = Regex("""id[${REGEX_SPACE}]*=[${REGEX_SPACE}]*["']?tit["']?[^>]*>(.*?)<""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val FTUTTER_BOARD_TITLE_TAG = Regex("<[^>]*>")

/** 原作の板名の取り方：`#tit` の中身から「＠ふたば」を除き、「二次元裏」にはホストの先頭を添える。 */
internal fun ftutterBoardNameFromPage(html: String, boardUrl: String): String? {
    val match = FTUTTER_BOARD_TITLE.find(html)
        ?: return null
    val name = match.groupValues[1].replace(FTUTTER_BOARD_TITLE_TAG, "").trim().removeSuffix("＠ふたば").trim()
    if (name.isEmpty()) return null
    if (name == "二次元裏") {
        val host = boardUrl.substringAfter("://").substringBefore('.')
        return "二次元裏（$host）"
    }
    return name
}

/**
 * 板のページを取得して名前を得る。通信の部品が無い時（試験・デスクトップ）は URL から付けた名前。
 * ページを読めない時（404 等の失敗・通信の失敗）は null：原作は読み込みの後にその板を足さない（H10）。
 */
internal suspend fun fetchFtutterBoardName(
    httpClient: FutachaHttp?,
    boardUrl: String,
    aimogeBoards: (suspend () -> List<com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo>)? = null
): String? {
    if (com.valoser.futacha.shared.site.boardSiteOf(boardUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE) {
        return fetchFtutterAimogeBoardName(boardUrl, aimogeBoards)
    }
    futaboardBoardNameOf(boardUrl)?.let { return it }
    val fallback = futaberDefaultBoardName(boardUrl)
    val client = httpClient ?: return fallback
    return try {
        // Streamed with a size limit: get() buffered the whole page first, however large.
        val html = readResponseBody {
            client.get(ftutterBoardBaseUrl(boardUrl) + "futaba.htm") { response ->
                if (!response.isSuccess) return@get null
                val bytes = com.valoser.futacha.shared.network.readBoundedHttpResponseBytes(response, BodyStatuses.SuccessOnly, FTUTTER_BOARD_PAGE_MAX_BYTES)
                TextEncoding.decodeToString(bytes, response.headers[com.valoser.futacha.shared.network.http.HttpHeaders.ContentType])
            }
        } ?: return null
        ftutterBoardNameFromPage(html, boardUrl) ?: fallback
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }
}

/**
 * あいもげの板の名前は `/boards` から取る（ふたばの `futaba.htm` は無い）。一覧に無い板は null（足さない、H10 と同じ）。
 * 一覧を読めない時は板のスラッグを名前にする。
 */
internal suspend fun fetchFtutterAimogeBoardName(
    boardUrl: String,
    aimogeBoards: (suspend () -> List<com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo>)? = null
): String? {
    val canonical = com.valoser.futacha.shared.site.aimogeBoardOnlyShapeOf(boardUrl) ?: return null
    val slug = canonical.removeSuffix("/").substringAfterLast('/')
    val list = try {
        if (aimogeBoards != null) aimogeBoards() else com.valoser.futacha.shared.repo.aimoge.loadAimogeBoardsShared()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        return slug
    }
    return list.firstOrNull { it.url == canonical }?.name
}

/** The section heading of a board in the board list: its site's host (「nijiurachan.net」, 「board.futakuro.com」), else 「2chan.net」. */
internal fun ftutterBoardSection(board: BoardSummary): String = when (com.valoser.futacha.shared.site.boardSiteOf(board.url)) {
    com.valoser.futacha.shared.site.BoardSite.AIMOGE -> FTUTTER_AIMOGE_SECTION
    com.valoser.futacha.shared.site.BoardSite.FUTABOARD -> com.valoser.futacha.shared.site.FUTABOARD_HOST
    com.valoser.futacha.shared.site.BoardSite.FUTABA -> FTUTTER_FUTABA_SECTION
}

internal const val FTUTTER_FUTABA_SECTION = "2chan.net"
internal const val FTUTTER_AIMOGE_SECTION = "nijiurachan.net"
internal const val FTUTTER_FAVORITES_SECTION = "お気に入り"

/**
 * The section of the board list [board] is shown in. The list and its moves (上へ, 下へ, 一番上へ, 一番下へ) both take it
 * from here: the moves knew only the favourites, so one press swapped a board with one of another section, unseen.
 */
internal fun ftutterListSection(board: BoardSummary): String =
    if (board.pinned) FTUTTER_FAVORITES_SECTION else ftutterBoardSection(board)

/** 区切りの帯（原作の DividerCard：「お気に入り」「2chan.net」）。 */
@Composable
internal fun FtutterDividerCard(text: String, modifier: Modifier = Modifier) {
    val colors = LocalFtutterColors.current
    Text(
        text,
        color = colors.onDividerCard,
        fontSize = 13.sp,
        modifier = modifier.fillMaxWidth().background(colors.dividerCard).padding(horizontal = 8.dp, vertical = 2.dp)
    )
}

/**
 * 板一覧（原作の ItaSelect）。お気に入り（共有の板の「ピン留め」）を上、その他を下に分けて並べる。並びは保存順のまま。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FtutterBoardListScreen(
    boards: List<BoardSummary>,
    httpClient: FutachaHttp?,
    onOpenBoard: (BoardSummary) -> Unit,
    onOpenSettings: () -> Unit,
    onEditBoards: ((List<BoardSummary>) -> List<BoardSummary>) -> Unit,
    onSaveBoards: ((List<BoardSummary>) -> List<BoardSummary>, (Boolean) -> Unit) -> Unit,
    onBulkAdd: (suspend () -> Result<Int>)?,
    onOpenUrl: (String) -> Unit,
    onNotice: (String) -> Unit,
    boardsFromBottom: Boolean = false,
    onOpenAimogeCalendar: (() -> Unit)? = null,
    onOpenMix: (() -> Unit)? = null
) {
    val colors = LocalFtutterColors.current
    var adding by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<BoardSummary?>(null) }
    var confirmDelete by remember { mutableStateOf<BoardSummary?>(null) }
    var confirmMove by remember { mutableStateOf<Pair<BoardSummary, Boolean>?>(null) }
    val bySection = boards.groupBy(::ftutterListSection)
    val favorites = bySection[FTUTTER_FAVORITES_SECTION].orEmpty()
    val others = bySection[FTUTTER_FUTABA_SECTION].orEmpty()
    val aimogeOthers = bySection[FTUTTER_AIMOGE_SECTION].orEmpty()
    val showUrl = boards.size > 1

    Column(Modifier.fillMaxSize().testTag("ftutter-boards")) {
        FtutterTopBar(title = "ふたったー") {
            IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("ftutter-open-settings")) {
                Icon(Icons.Rounded.Settings, contentDescription = "設定", tint = colors.onToolBar)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("ftutter-board-list"),
            verticalArrangement = if (boardsFromBottom) androidx.compose.foundation.layout.Arrangement.Bottom else androidx.compose.foundation.layout.Arrangement.Top) {
            item(key = "favorites-header") { FtutterDividerCard("お気に入り") }
            uniqueItems(favorites, key = { "fav-" + it.id }) { board ->
                FtutterBoardRow(board, showUrl, onOpenBoard, onEditBoards, { menuFor = it }, { b, up -> confirmMove = b to up })
            }
            item(key = "others-header") { FtutterDividerCard("2chan.net") }
            uniqueItems(others, key = { "other-" + it.id }) { board ->
                FtutterBoardRow(board, showUrl, onOpenBoard, onEditBoards, { menuFor = it }, { b, up -> confirmMove = b to up })
            }
            if (aimogeOthers.isNotEmpty()) {
                item(key = "aimoge-header") { FtutterDividerCard(FTUTTER_AIMOGE_SECTION) }
                uniqueItems(aimogeOthers, key = { "aimoge-" + it.id }) { board ->
                    FtutterBoardRow(board, showUrl, onOpenBoard, onEditBoards, { menuFor = it }, { b, up -> confirmMove = b to up })
                }
            }
            if (onOpenMix != null) {
                item(key = "mix-catalog") {
                    Text(
                        "まとめカタログ",
                        color = colors.text,
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenMix)
                            .padding(horizontal = 16.dp, vertical = 14.dp).testTag("ftutter-mix-catalog")
                    )
                }
            }
            if (onOpenAimogeCalendar != null) {
                item(key = "aimoge-calendar") {
                    Text(
                        "あいもげのイベントカレンダー",
                        color = colors.text,
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAimogeCalendar)
                            .padding(horizontal = 16.dp, vertical = 14.dp).testTag("ftutter-aimoge-calendar")
                    )
                }
                item(key = "aimoge-announcements") {
                    val openAnnouncements = com.valoser.futacha.shared.ui.aimoge.rememberAimogeAnnouncementsOpener()
                    Text(
                        com.valoser.futacha.shared.ui.aimoge.AIMOGE_ANNOUNCEMENTS_TITLE,
                        color = colors.text,
                        modifier = Modifier.fillMaxWidth().clickable(onClick = openAnnouncements)
                            .padding(horizontal = 16.dp, vertical = 14.dp).testTag("ftutter-aimoge-announcements")
                    )
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().background(colors.toolBar).navigationBarsPadding().height(64.dp),
            contentAlignment = Alignment.Center
        ) {
            Button(
                onClick = { adding = true },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = colors.highlight),
                modifier = Modifier.testTag("ftutter-add-board")
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("板追加", modifier = Modifier.padding(start = 4.dp))
            }
        }
    }

    if (adding) {
        FtutterAddBoardDialog(
            existing = boards,
            httpClient = httpClient,
            onDismiss = { adding = false },
            onAdd = { board ->
                onSaveBoards({ latest -> if (latest.any { ftutterBoardBaseUrl(it.url) == ftutterBoardBaseUrl(board.url) }) latest else latest + board }) { saved ->
                    onNotice(if (saved) "板を追加しました" else "板を追加できませんでした")
                }
                adding = false
            },
            onBulkAdd = onBulkAdd,
            onNotice = onNotice
        )
    }
    menuFor?.let { board ->
        // 原作の長押し：題も「閉じる」も無い、黒い文字の2行。
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { menuFor = null },
            modifier = Modifier.testTag("ftutter-board-menu"),
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("ブラウザで開く", color = colors.text, fontSize = 17.sp, modifier = Modifier.fillMaxWidth()
                        .clickable { menuFor = null; onOpenUrl(ftutterBoardBaseUrl(board.url) + "futaba.htm") }
                        .padding(vertical = 14.dp).testTag("ftutter-board-open-browser"))
                    Text("削除", color = colors.text, fontSize = 17.sp, modifier = Modifier.fillMaxWidth()
                        .clickable { menuFor = null; confirmDelete = board }
                        .padding(vertical = 14.dp).testTag("ftutter-board-delete"))
                }
            },
            confirmButton = {}
        ) }
    }
    // 原作は確認なしで消す。誤操作で板を失わないよう確認を挟む（原作との差）。
    confirmDelete?.let { board ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { confirmDelete = null },
            text = { Text("「${board.name}」を削除しますか？") },
            confirmButton = {
                TextButton(onClick = {
                    onEditBoards { latest -> latest.filterNot { it.id == board.id } }
                    confirmDelete = null
                }, modifier = Modifier.testTag("ftutter-board-delete-confirm")) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("キャンセル") } }
        ) }
    }
    confirmMove?.let { (board, toTop) ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { confirmMove = null },
            text = { Text(if (toTop) "一番上へ移動しますか？" else "一番下へ移動しますか？") },
            confirmButton = {
                TextButton(onClick = {
                    onEditBoards { latest -> ftutterMoveBoardToEnd(latest, board.id, toTop) }
                    confirmMove = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { confirmMove = null }) { Text("キャンセル") } }
        ) }
    }
}

/** 1つ上・下へ（原作の swap）。一覧に出ている区分（[ftutterListSection]）の中で入れ替える。 */
internal fun ftutterMoveBoard(boards: List<BoardSummary>, id: String, up: Boolean): List<BoardSummary> {
    val index = boards.indexOfFirst { it.id == id }
    if (index < 0) return boards
    val section = ftutterListSection(boards[index])
    val step = if (up) -1 else 1
    var target = index + step
    while (target in boards.indices && ftutterListSection(boards[target]) != section) target += step
    if (target !in boards.indices) return boards
    return boards.toMutableList().apply { add(target, removeAt(index)) }
}

/** 一番上・下へ（原作の swapToTop／swapToBottom）。区分の中の端へ。 */
internal fun ftutterMoveBoardToEnd(boards: List<BoardSummary>, id: String, toTop: Boolean): List<BoardSummary> {
    val board = boards.firstOrNull { it.id == id } ?: return boards
    val rest = boards.filterNot { it.id == id }.toMutableList()
    val group = rest.withIndex().filter { ftutterListSection(it.value) == ftutterListSection(board) }.map { it.index }
    val insertAt = when {
        group.isEmpty() -> if (toTop) 0 else rest.size
        toTop -> group.first()
        else -> group.last() + 1
    }
    rest.add(insertAt, board)
    return rest
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FtutterBoardRow(
    board: BoardSummary,
    showUrl: Boolean,
    onOpenBoard: (BoardSummary) -> Unit,
    onEditBoards: ((List<BoardSummary>) -> List<BoardSummary>) -> Unit,
    onMenu: (BoardSummary) -> Unit,
    onMoveToEnd: (BoardSummary, Boolean) -> Unit
) {
    val colors = LocalFtutterColors.current
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 72.dp)
            .combinedClickable(onClick = { onOpenBoard(board) }, onLongClick = { onMenu(board) })
            .padding(vertical = 4.dp)
            .testTag("ftutter-board-row"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = { onEditBoards { latest -> latest.map { if (it.id == board.id) it.copy(pinned = !it.pinned) else it } } },
            modifier = Modifier.testTag("ftutter-board-star")
        ) {
            Icon(
                if (board.pinned) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (board.pinned) "お気に入りから外す" else "お気に入りに追加",
                tint = if (board.pinned) FtutterStarYellow else colors.text
            )
        }
        Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.Center) {
            Text(board.name, color = colors.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showUrl) {
                Text(ftutterBoardBaseUrl(board.url), color = colors.headerText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        FtutterLongPressIcon(
            onClick = { onEditBoards { latest -> ftutterMoveBoard(latest, board.id, up = true) } },
            onLongClick = { onMoveToEnd(board, true) },
            tag = "ftutter-board-up"
        ) { Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "上へ", tint = colors.text) }
        FtutterLongPressIcon(
            onClick = { onEditBoards { latest -> ftutterMoveBoard(latest, board.id, up = false) } },
            onLongClick = { onMoveToEnd(board, false) },
            tag = "ftutter-board-down"
        ) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "下へ", tint = colors.text) }
    }
}

/** タップと長押しを持つアイコン。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FtutterLongPressIcon(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier.size(48.dp).combinedClickable(onClick = onClick, onLongClick = onLongClick).testTag(tag),
        contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
internal fun FtutterAddBoardDialog(
    existing: List<BoardSummary>,
    httpClient: FutachaHttp?,
    onDismiss: () -> Unit,
    onAdd: (BoardSummary) -> Unit,
    onBulkAdd: (suspend () -> Result<Int>)?,
    onNotice: (String) -> Unit,
    loadAimogeBoards: (suspend () -> List<com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo>)? = null
) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val aimogeAdder = com.valoser.futacha.shared.ui.aimoge.rememberAimogeBoardUrlAdder(
        registeredUrls = existing.mapNotNull { com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf(it.url) }.toSet(),
        loadBoards = loadAimogeBoards,
        onAdd = { name, boardUrl ->
            onAdd(com.valoser.futacha.shared.ui.board.boards.createCustomBoardSummary(name = name, url = boardUrl, existingBoards = existing))
        }
    )
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("板追加") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TextField(
                    value = input,
                    onValueChange = { input = it; error = null },
                    placeholder = { Text("板または掲示板のURL") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { message -> { Text(message) } },
                    trailingIcon = {
                        if (input.isNotEmpty()) IconButton(onClick = { input = ""; error = null }, modifier = Modifier.testTag("ftutter-add-board-clear")) {
                            Icon(Icons.Rounded.Close, contentDescription = "消す")
                        }
                    },
                    colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, errorContainerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().testTag("ftutter-add-board-input")
                )
                if (busy || aimogeAdder.busy) CircularProgressIndicator(Modifier.padding(top = 8.dp).size(24.dp))
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && !aimogeAdder.busy,
                onClick = {
                    // M62：原作は空なら黙って閉じ、形式が違えば閉じてトーストで知らせる。
                    if (input.isBlank()) {
                        onDismiss()
                        return@TextButton
                    }
                    when (val kind = classifyFtutterBoardInput(input, existing)) {
                        is FtutterBoardInput.SiteBoards -> aimogeAdder.selectBoards(kind.site)
                        is FtutterBoardInput.Invalid -> { onNotice(kind.message); onDismiss() }
                        FtutterBoardInput.AllBoards -> {
                            val bulk = onBulkAdd
                            if (bulk == null) {
                                error = "この環境では板一覧を取得できません"
                            } else {
                                busy = true
                                scope.launchAlwaysCleaning(cleanUp = { busy = false }) {
                                    val result = bulk()
                                    busy = false
                                    result.onSuccess { onNotice("追加しました"); onDismiss() }
                                        .onFailure { error = "板一覧を取得できませんでした" }
                                }
                            }
                        }
                        is FtutterBoardInput.OneBoard -> {
                            if (isFutaboardUrl(kind.url) || com.valoser.futacha.shared.site.aimogeBoardOnlyShapeOf(kind.url) == kind.url) {
                                aimogeAdder.start(kind.url)
                                return@TextButton
                            }
                            busy = true
                            scope.launchAlwaysCleaning(cleanUp = { busy = false }) {
                                val name = fetchFtutterBoardName(httpClient, kind.url)
                                busy = false
                                // 原作は板のページを読めない時（存在しない板など）は何も足さずに閉じる（H10）。
                                if (name == null) {
                                    onDismiss()
                                    return@launchAlwaysCleaning
                                }
                                onAdd(
                                    com.valoser.futacha.shared.ui.board.boards.createCustomBoardSummary(
                                        name = name,
                                        url = kind.url,
                                        existingBoards = existing
                                    )
                                )
                            }
                        }
                    }
                },
                modifier = Modifier.testTag("ftutter-add-board-ok")
            ) { Text("OK") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

/** The board's front page is only read for its name; a larger answer is refused. */
private const val FTUTTER_BOARD_PAGE_MAX_BYTES = 2 * 1024 * 1024
