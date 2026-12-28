@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.isSuccess
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.readBoundedHttpResponseBytes
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.util.fieldEdit

/** The reference starts empty and asks the user to enter Futaba's top URL. */
internal const val TOSHIAKI_DEFAULT_BOARD_MENU_URL = ""
internal const val TOSHIAKI_LEGACY_DEFAULT_BOARD_MENU_URL = "https://www.2chan.net/bbsmenu.html"
internal const val TOSHIAKI_REFERENCE_BOARD_UPDATE_URL = "https://www.2chan.net/"
internal const val TOSHIAKI_BOARD_MENU_URL_KEY = "compat.boardUpdateUrl"
private const val TOSHIAKI_BOARD_MENU_MAX_HTML_BYTES = 10 * 1024 * 1024
private const val TOSHIAKI_BOARD_MENU_MAX_DISCOVERED_BOARDS = 512
private const val TOSHIAKI_BOARD_MENU_MAX_TITLE_CHARS = 256
private const val TOSHIAKI_BOARD_MENU_URL_MAX_CHARS = 8_192

private val TOSHIAKI_BOARD_ANCHOR_REGEX = Regex(
    """<a(?![A-Za-z0-9_])[^>]*(?<![A-Za-z0-9_])href[${REGEX_SPACE}]*=[${REGEX_SPACE}]*[\"']([^\"']+)[\"'][^>]*>(.*?)</a[${REGEX_SPACE}]*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)
private val TOSHIAKI_HTML_TAG_REGEX = Regex("<[^>]*>")
private val TOSHIAKI_WHITESPACE_REGEX = Regex("[${REGEX_SPACE}]+")

internal data class ToshiakiBoardMenuUpdate(
    val addedOrUpdated: Int,
    val discovered: Int
)

internal fun normalizeCompatBoardUpdateUrl(rawValue: String): String =
    if (rawValue == "debug" || rawValue == "E&E") TOSHIAKI_REFERENCE_BOARD_UPDATE_URL else rawValue

internal fun isCompatBoardUpdateUrlAccepted(value: String): Boolean = value.contains("www.2chan.net")

/** Parses the legacy bbsmenu format used by reference app. */
internal fun parseCompatBoardMenu(
    html: String,
    existingBoards: List<ClassicBoard>
): List<ClassicBoard> {
    val normalizedHtml = html
        .replace("\r", "")
        .replace("guro2-enter.html", "futaba.htm")
        .replace("51enter.htm", "futaba.htm")
        .replace("oe/futaba", "oe/")
        .replace("junbi/futaba", "junbi/")
    val priorityBoards = LinkedHashMap<String, String>()
    val regularBoards = LinkedHashMap<String, String>()
    val seenUrls = hashSetOf<String>()
    for (match in TOSHIAKI_BOARD_ANCHOR_REGEX.eachMatch(normalizedHtml)) {
        if (seenUrls.size >= TOSHIAKI_BOARD_MENU_MAX_DISCOVERED_BOARDS) break
        val rawHref = decodeCompatHtmlEntities(match.groupValues[1]).trim()
        if (rawHref.contains("ipv6", ignoreCase = true)) continue
        if (!rawHref.contains("futaba.htm", ignoreCase = true) &&
            !rawHref.contains("futaba.php", ignoreCase = true)
        ) continue
        val absoluteHref = when {
            rawHref.startsWith("//") -> "https:$rawHref"
            rawHref.startsWith("/") -> "https://www.2chan.net$rawHref"
            rawHref.startsWith("http://", ignoreCase = true) ||
                rawHref.startsWith("https://", ignoreCase = true) -> rawHref
            else -> continue
        }
        val canonical = canonicalizeBoardUrl(absoluteHref) ?: continue
        val title = decodeCompatHtmlEntities(match.groupValues[2])
            .replace(TOSHIAKI_HTML_TAG_REGEX, " ")
            .replace(TOSHIAKI_WHITESPACE_REGEX, " ")
            .trim()
            .ifBlank { canonical.substringAfter("//").trimEnd('/').substringAfterLast('/') }
            .cutText(TOSHIAKI_BOARD_MENU_MAX_TITLE_CHARS)
        if (seenUrls.add(canonical)) {
            // BoardUpdateAsyncTask inserts every generic "二次元裏" row
            // immediately, queues the other rows, then inserts img/dat before
            // flushing that queue. Preserve that user-visible new-board order.
            if (title == "二次元裏") {
                priorityBoards[canonical] = title
            } else {
                regularBoards[canonical] = title
            }
        }
    }

    if (normalizedHtml.contains("www.2chan.net/hinan/futaba.htm") &&
        seenUrls.size < TOSHIAKI_BOARD_MENU_MAX_DISCOVERED_BOARDS
    ) {
        if (seenUrls.add("https://www.2chan.net/hinan/")) {
            regularBoards["https://www.2chan.net/hinan/"] = "避難所"
        }
    }

    val discovered = LinkedHashMap<String, String>()
    fun appendBoard(canonical: String, title: String) {
        if (discovered.size < TOSHIAKI_BOARD_MENU_MAX_DISCOVERED_BOARDS &&
            !discovered.containsKey(canonical)
        ) {
            discovered[canonical] = title
        }
    }
    priorityBoards.forEach { (canonical, title) -> appendBoard(canonical, title) }
    // These two boards are explicitly inserted before the queued ordinary
    // rows even when the public menu omits them.
    appendBoard("https://img.2chan.net/b/", "二次元裏img")
    appendBoard("https://dat.2chan.net/b/", "二次元裏dat")
    regularBoards.forEach { (canonical, title) -> appendBoard(canonical, title) }

    val existingByUrl = existingBoards.associateBy { it.canonicalUrl }
    var nextSortOrder = (existingBoards.maxOfOrNull(ClassicBoard::sortOrder) ?: -1) + 1
    return discovered.entries.map { (canonical, title) ->
        val existing = existingByUrl[canonical]
        existing ?: ClassicBoard(
            key = compatBoardKey(canonical),
            name = if (title == "二次元裏") {
                when (canonical) {
                    "https://dec.2chan.net/b/" -> "二次元裏dec"
                    "https://jun.2chan.net/jun/" -> "二次元裏jun"
                    "https://may.2chan.net/b/" -> "二次元裏may"
                    else -> title
                }
            } else {
                title
            },
            canonicalUrl = canonical,
            originalUrl = canonical,
            sortOrder = nextSortOrder++
        )
    }
}

private fun decodeCompatHtmlEntities(value: String): String = value
    .replace("&amp;", "&", ignoreCase = true)
    .replace("&lt;", "<", ignoreCase = true)
    .replace("&gt;", ">", ignoreCase = true)
    .replace("&quot;", "\"", ignoreCase = true)
    .replace("&#39;", "'", ignoreCase = true)
    .replace("&nbsp;", " ", ignoreCase = true)

@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun updateCompatBoardsFromMenu(
    httpClient: FutachaHttp,
    store: ClassicStore,
    existingBoards: List<ClassicBoard>
): Result<ToshiakiBoardMenuUpdate> = runSuspendCatchingPreservingCancellation {
    val boards = fetchDefaultCompatBoardsFromMenu(httpClient, existingBoards).getOrThrow()
    // Decided against the boards as they are now: [existingBoards] is a snapshot from before the
    // request, and writing its (re-listed) boards back reverted a rename or reorder made while
    // the menu was loading, and re-added a board deleted meanwhile.
    val toAdd = planCompatBoardMenuUpsert(
        discovered = boards,
        staleExisting = existingBoards,
        latest = store.boards.first()
    )
    if (toAdd.isNotEmpty()) store.upsertBoards(toAdd)
    ToshiakiBoardMenuUpdate(
        addedOrUpdated = toAdd.size,
        discovered = boards.size
    )
}

/**
 * Only boards that are new both to the snapshot the menu was parsed against and to the store now
 * are written, after the boards the user has now (a board in [staleExisting] but missing from
 * [latest] was deleted during the request and stays deleted).
 */
internal fun planCompatBoardMenuUpsert(
    discovered: List<ClassicBoard>,
    staleExisting: List<ClassicBoard>,
    latest: List<ClassicBoard>
): List<ClassicBoard> {
    val staleUrls = staleExisting.mapTo(hashSetOf(), ClassicBoard::canonicalUrl)
    val latestUrls = latest.mapTo(hashSetOf(), ClassicBoard::canonicalUrl)
    var nextSortOrder = (latest.maxOfOrNull(ClassicBoard::sortOrder) ?: -1) + 1
    return discovered
        .filter { board -> board.canonicalUrl !in staleUrls && board.canonicalUrl !in latestUrls }
        .take((com.valoser.futacha.shared.model.MAX_REGISTERED_BOARDS - latest.size).coerceAtLeast(0))
        .map { board -> board.copy(sortOrder = nextSortOrder++) }
}

internal suspend fun fetchDefaultCompatBoardsFromMenu(
    httpClient: FutachaHttp,
    existingBoards: List<ClassicBoard>
): Result<List<ClassicBoard>> = fetchCompatBoardsFromMenu(
    httpClient = httpClient,
    menuUrl = TOSHIAKI_LEGACY_DEFAULT_BOARD_MENU_URL,
    existingBoards = existingBoards
)

internal suspend fun fetchCompatBoardsFromMenu(
    httpClient: FutachaHttp,
    menuUrl: String,
    existingBoards: List<ClassicBoard>
): Result<List<ClassicBoard>> = runSuspendCatchingPreservingCancellation {
    val boardMenu = withContext(AppDispatchers.io) {
        // Streamed so the bounded reader applies before the body is buffered.
        val (bytes, contentType) = httpClient.get(menuUrl, listOf(
            HttpHeaders.Accept to "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
            HttpHeaders.AcceptLanguage to "ja-JP,ja;q=0.9",
        )) { response ->
            check(response.isSuccess) { "Http ${response.status} Error" }
            val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            require(contentLength == null || contentLength <= TOSHIAKI_BOARD_MENU_MAX_HTML_BYTES) {
                "板一覧本文が大きすぎます"
            }
            readBoundedHttpResponseBytes(response, BodyStatuses.SuccessOnly, TOSHIAKI_BOARD_MENU_MAX_HTML_BYTES) to
                response.headers[HttpHeaders.ContentType]
        }
        withContext(AppDispatchers.parsing) {
            TextEncoding.decodeToString(bytes, contentType)
        }
    }
    val boards = withContext(AppDispatchers.parsing) {
        parseCompatBoardMenu(boardMenu, existingBoards)
    }
    check(boards.isNotEmpty()) { "板一覧を解析できませんでした" }
    boards
}

@Composable
internal fun ToshiakiBoardUpdateDialog(
    initialUrl: String,
    onDismiss: () -> Unit,
    onExecute: (String) -> Unit
) {
    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("板一覧の取得") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("ふたばちゃんねるアドレス")
                TextField(
                    value = url,
                    onValueChange = { url = fieldEdit(url, it, TOSHIAKI_BOARD_MENU_URL_MAX_CHARS) },
                    modifier = Modifier.fillMaxWidth().testTag("compat-board-update-url"),
                    singleLine = true,
                    placeholder = { Text("https://") }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onExecute(normalizeCompatBoardUpdateUrl(url))
                }
            ) { Text("更新する") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

/**
 * What 板一覧の更新 says when it fails. A timeout is 「通信タイムアウト」: Ktor's "... timeout has expired" and, since
 * 10-9, OkHttp's own "Read timed out" / "Connect timed out" / "failed to connect ... after Nms" (audit 2).
 */
internal fun toshiakiBoardMenuUpdateFailureNotice(failure: Throwable): String =
    failure.message
        ?.takeIf { it.isNotBlank() }
        ?.let { message ->
            if (message.contains("timeout", ignoreCase = true) || message.contains("timed out", ignoreCase = true) ||
                failure is java.net.SocketTimeoutException) {
                "通信タイムアウト"
            } else {
                message
            }
        }
        ?: "通信エラー"
