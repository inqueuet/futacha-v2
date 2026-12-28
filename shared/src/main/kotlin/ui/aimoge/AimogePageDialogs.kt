package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.network.aimoge.AIMOGE_AI_SUMMARY_LABEL
import com.valoser.futacha.shared.network.aimoge.AimogeChessPosition
import com.valoser.futacha.shared.network.aimoge.AimogePage
import com.valoser.futacha.shared.network.aimoge.aimogeArchiveStorageLabel
import com.valoser.futacha.shared.network.aimoge.decodeAimogeState
import com.valoser.futacha.shared.network.aimoge.fetchAimogeArchiveStorage
import com.valoser.futacha.shared.network.aimoge.fetchAimogeBoardStats
import com.valoser.futacha.shared.network.aimoge.fetchAimogeBoardTerms
import com.valoser.futacha.shared.network.aimoge.fetchAimogeBoards
import com.valoser.futacha.shared.network.aimoge.fetchAimogeOnlineUsers
import com.valoser.futacha.shared.network.aimoge.fetchAimogeThreadState
import com.valoser.futacha.shared.network.aimoge.parseAimogeArchiveStorage
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val AIMOGE_BOARD_INFO_TITLE = "板の規約と人数"

/** What a window's one read came to. */
private sealed interface PageRead<out T> {
    data object Reading : PageRead<Nothing>
    data class Done<T>(val value: T) : PageRead<T>
    data class Failed(val reason: String) : PageRead<Nothing>
}

/** Reads once as it is shown and again for each 「再読み込み」, which stops the read before it. */
@Composable
private fun <T> PageOf(key: Any, failure: String, read: suspend () -> T, content: @Composable (T) -> Unit) {
    var asked by remember(key) { mutableIntStateOf(0) }
    var state by remember(key) { mutableStateOf<PageRead<T>>(PageRead.Reading) }
    val latestRead by rememberUpdatedState(read)
    LaunchedEffect(key, asked) {
        state = PageRead.Reading
        state = runSuspendCatchingPreservingCancellation { withContext(Dispatchers.Default) { latestRead() } }
            .fold({ PageRead.Done(it) }, { PageRead.Failed(it.message?.takeIf(String::isNotBlank) ?: failure) })
    }
    when (val now = state) {
        PageRead.Reading -> Spinner()
        is PageRead.Done -> content(now.value)
        is PageRead.Failed -> Column {
            Text(now.reason)
            TextButton(onClick = { asked++ }) { Text("再読み込み") }
        }
    }
}

/** The window a line under an あいもげ post opens ([AimogePage]), the same in the four modes. */
@Composable
internal fun AimogePageDialog(page: AimogePage, onDismiss: () -> Unit) = FutachaAppLockAwareWindow {
    AlertDialog(
        modifier = Modifier.testTag("aimoge-page"),
        onDismissRequest = onDismiss,
        title = { Text(when (page) { is AimogePage.AiSummary -> AIMOGE_AI_SUMMARY_LABEL; is AimogePage.Chess -> if (page.whiteToMove) "白の番" else "黒の番" }) },
        text = {
            when (page) {
                is AimogePage.AiSummary -> Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    PageOf(page, "要約を読み込めませんでした", { decodeAimogeState(fetchAimogeThreadState(page.boardSlug, page.threadId)) }) { state ->
                        Column {
                            state.aiTitle?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp)) }
                            Text(state.aiSummary?.text?.trim()?.takeIf { it.isNotEmpty() } ?: "要約はありません", modifier = Modifier.testTag("aimoge-ai-summary"))
                            Text("あいもげのAIが書いた物です。間違いがあるかもしれません。", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
                is AimogePage.Chess -> ChessBoard(page.squares)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
    )
}

private val chessGlyphs = mapOf('k' to "♚", 'q' to "♛", 'r' to "♜", 'b' to "♝", 'n' to "♞", 'p' to "♟")
private val chessNames = mapOf('k' to "キング", 'q' to "クイーン", 'r' to "ルーク", 'b' to "ビショップ", 'n' to "ナイト", 'p' to "ポーン")

/** The board from white's side. The filled glyphs stand for both sides, told apart by their colour, as on a real board. */
@Composable
private fun ChessBoard(squares: String) = Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("aimoge-chess-board")) {
    // The glyph fills its square whatever the person's text size is.
    val density = LocalDensity.current
    for (row in 0..8) Row(Modifier.fillMaxWidth()) {
        for (column in 0..8) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).aspectRatio(1f), contentAlignment = Alignment.Center) {
            val size = with(density) { (maxWidth * 0.7f).toSp() }
            if (row == 8 || column == 0) {
                // The edge: the ranks beside the board, the files under it.
                val edge = if (row == 8 && column == 0) "" else if (row == 8) ('a' + column - 1).toString() else (8 - row).toString()
                Text(edge, fontSize = size * 0.6f, modifier = Modifier.clearAndSetSemantics { })
            } else {
                val piece = squares[row * 8 + column - 1]
                val name = "${'a' + column - 1}${8 - row} " +
                    (if (piece == AimogeChessPosition.EMPTY) "空き" else (if (piece.isUpperCase()) "白の" else "黒の") + chessNames.getValue(piece.lowercaseChar()))
                Box(
                    Modifier.matchParentSize().background(if ((row + column) % 2 == 1) Color(0xFFC29F68) else Color(0xFF94693C))
                        .clearAndSetSemantics { contentDescription = name },
                    contentAlignment = Alignment.Center
                ) {
                    // The text form of the pawn: some fonts draw the bare one as a picture in its own colours.
                    chessGlyphs[piece.lowercaseChar()]?.let {
                        Text("$it\uFE0E", fontSize = size, lineHeight = size, color = if (piece.isUpperCase()) Color.White else Color.Black)
                    }
                }
            }
        }
    }
}

@Serializable
private data class BoardTermsDto(val termsMarkdown: String? = null)

@Serializable
private data class OnlineUsersDto(val count: Int? = null, val windowSec: Double = 0.0)

@Serializable
private data class BoardCountsDto(val lastHour: Long? = null, val last24Hours: Long? = null)

@Serializable
private data class BoardStatsDto(val slug: String = "", val posts: BoardCountsDto = BoardCountsDto(), val threads: BoardCountsDto = BoardCountsDto())

@Serializable
private data class BoardStatsListDto(val boards: List<BoardStatsDto> = emptyList())

@Serializable
private data class BoardNameDto(val slug: String = "", val boardName: String? = null)

@Serializable
private data class BoardNamesDto(val boards: List<BoardNameDto> = emptyList())

private val boardInfoJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }

/** あいもげの板を選ぶと、その板の規約と、直近に見ていた人数を出す（読むだけ。押した時だけ読みに行く）。 */
@Composable
internal fun AimogeBoardInfoDialog(onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf<BoardNameDto?>(null) }
    val openUrl = rememberUrlLauncher()
    val board = chosen
    FutachaAppLockAwareWindow {
        AlertDialog(
            modifier = Modifier.testTag("aimoge-board-info"),
            onDismissRequest = { if (board == null) onDismiss() else chosen = null },
            title = { Text(board?.let { it.boardName ?: it.slug } ?: AIMOGE_BOARD_INFO_TITLE) },
            text = {
                if (board == null) PageOf("boards", "板を読み込めませんでした", {
                    boardInfoJson.decodeFromString(BoardNamesDto.serializer(), fetchAimogeBoards()).boards.filter { it.slug.isNotBlank() }.distinctBy { it.slug }
                }) { boards ->
                    LazyColumn(Modifier.heightIn(max = 480.dp).testTag("aimoge-board-info-list")) {
                        uniqueItems(boards, key = { it.slug }) { row ->
                            Text(row.boardName ?: row.slug, Modifier.fillMaxWidth().clickable { chosen = row }.padding(vertical = 12.dp).testTag("aimoge-board-info-${row.slug}"))
                        }
                    }
                } else Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    PageOf("users-${board.slug}", "人数を読み込めませんでした", {
                        boardInfoJson.decodeFromString(OnlineUsersDto.serializer(), fetchAimogeOnlineUsers(board.slug))
                    }) { Text(aimogeOnlineUsersLabel(it.count, it.windowSec), modifier = Modifier.testTag("aimoge-online-users")) }
                    PageOf("stats-${board.slug}", "書き込みの数を読み込めませんでした", {
                        boardInfoJson.decodeFromString(BoardStatsListDto.serializer(), fetchAimogeBoardStats()).boards.firstOrNull { it.slug == board.slug }
                    }) { stats -> Text(aimogeBoardStatsLabel(stats?.posts?.lastHour, stats?.posts?.last24Hours, stats?.threads?.last24Hours), modifier = Modifier.testTag("aimoge-board-stats")) }
                    PageOf("storage-${board.slug}", "過去ログの容量を読み込めませんでした", { parseAimogeArchiveStorage(fetchAimogeArchiveStorage(board.slug)) }) {
                        Text(aimogeArchiveStorageLabel(it), modifier = Modifier.testTag("aimoge-archive-storage"))
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    PageOf("terms-${board.slug}", "規約を読み込めませんでした", {
                        aimogeAnnouncementText(boardInfoJson.decodeFromString(BoardTermsDto.serializer(), fetchAimogeBoardTerms(board.slug)).termsMarkdown.orEmpty())
                    }) { terms -> if (terms.text.isBlank()) Text("規約はありません") else AnnouncementBody(terms, openUrl) }
                }
            },
            confirmButton = { TextButton(onClick = { if (board == null) onDismiss() else chosen = null }) { Text(if (board == null) "閉じる" else "戻る") } }
        )
    }
}

internal fun aimogeBoardStatsLabel(postsLastHour: Long?, postsLastDay: Long?, threadsLastDay: Long?): String =
    if (postsLastHour == null || postsLastDay == null || threadsLastDay == null) "書き込みの数は分かりません"
    else "書き込み：直近1時間に${postsLastHour}件、24時間に${postsLastDay}件（スレ立て${threadsLastDay}件）"

internal fun aimogeOnlineUsersLabel(count: Int?, windowSeconds: Double): String {
    val minutes = (windowSeconds / 60).toInt()
    return if (count == null) "人数は分かりません" else (if (minutes > 0) "直近${minutes}分に" else "") + "見ていた人：およそ${count}人"
}
