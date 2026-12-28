package com.valoser.futacha.shared.ui.aimoge

import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.FUTABOARD_BOARDS
import com.valoser.futacha.shared.site.aimogeBoardShapeOf
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.futaboardBoardNameOf
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.repo.aimoge.loadAimogeBoardsShared
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardRepository
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.AimogeBoardIcons
import com.valoser.futacha.shared.util.launchAlwaysCleaning

/** The reason shown when an あいもげ board URL is entered while あいもげ is off. */
const val AIMOGE_BOARD_URL_DISABLED_MESSAGE = "あいもげの板は、この版では使えません"

private val aimogeAggregateRegex = Regex("^https?://(www\\.)?nijiurachan\\.net(/(b|mix))?/?([?#].*)?$", RegexOption.IGNORE_CASE)

internal const val AIMOGE_R18_CONFIRM_TEXT =
    "R18のスレを立てられる板です。成人向けの内容が表示されることがあります。追加しますか？"

private val futaboardTopRegex = Regex("^https?://board\\.futakuro\\.com/?(index\\.html?)?([?#].*)?$", RegexOption.IGNORE_CASE)

/** What an entered board URL is, seen from the sites that name their own boards: あいもげ and ふたボード. */
sealed interface AimogeBoardUrlInput {
    /** Not an address of these sites: the mode's Futaba checks decide. */
    data object NotAimoge : AimogeBoardUrlInput
    /** Top / overall / mix URL of [site]: choose individual boards before registering any. */
    data class SelectBoards(val site: BoardSite) : AimogeBoardUrlInput
    /** An あいもげ address that cannot be added while あいもげ is off. */
    data class Refused(val message: String) : AimogeBoardUrlInput
    /** A board in its canonical form: `https://nijiurachan.net/b/{slug}/`, `https://board.futakuro.com/{slug}/`. */
    data class Board(val url: String, val slug: String) : AimogeBoardUrlInput
}

private val catalogSuffix = Regex("/catalog/?$", RegexOption.IGNORE_CASE)

/**
 * The canonical あいもげ board address of what the user typed in 「板を追加」, without reading the flag: a board,
 * thread or catalog address, with or without the trailing `/`, over http or https. Anything else is null.
 */
fun aimogeBoardUrlOfInput(raw: String): String? {
    var text = raw.trim()
    if (text.isEmpty() || text.length > 2_000) return null
    if (text.startsWith("http://", ignoreCase = true)) text = "https://" + text.substring(7)
    text = text.substringBefore('#').substringBefore('?')
    text = text.replace(catalogSuffix, "/")
    return aimogeBoardShapeOf(text)
}

/** The ふたボード board of a typed board, thread or page address, or null. */
private fun futaboardBoardUrlOfInput(raw: String): String? {
    val url = raw.trim().takeIf(::isFutaboardUrl) ?: return null
    val board = canonicalizeThreadUrl(url)?.canonicalBoardUrl ?: canonicalizeBoardUrl(url) ?: return null
    return board.takeIf { futaboardBoardNameOf(it) != null }
}

/** The entered [raw] URL as a board of ふたボード or あいもげ, the refusal while あいもげ is off, or [AimogeBoardUrlInput.NotAimoge]. */
fun classifyAimogeBoardUrlInput(raw: String): AimogeBoardUrlInput {
    if (futaboardTopRegex.matches(raw.trim())) return AimogeBoardUrlInput.SelectBoards(BoardSite.FUTABOARD)
    futaboardBoardUrlOfInput(raw)?.let { return AimogeBoardUrlInput.Board(it, it.removeSuffix("/").substringAfterLast('/')) }
    val url = aimogeBoardUrlOfInput(raw) ?: return if (aimogeAggregateRegex.matches(raw.trim())) {
        if (AimogeAvailability.sitesEnabled) AimogeBoardUrlInput.SelectBoards(BoardSite.AIMOGE)
        else AimogeBoardUrlInput.Refused(AIMOGE_BOARD_URL_DISABLED_MESSAGE)
    } else AimogeBoardUrlInput.NotAimoge
    if (!AimogeAvailability.sitesEnabled) return AimogeBoardUrlInput.Refused(AIMOGE_BOARD_URL_DISABLED_MESSAGE)
    return AimogeBoardUrlInput.Board(url, url.removeSuffix("/").substringAfterLast('/'))
}

/**
 * A board's age rating as `/boards` says it. [Unconfirmed] when the list could not be read or does not hold the board:
 * it is asked about like an R18 board (re-audit: both read as "not R18", so it was added without a word).
 */
enum class AimogeAgeRating { R18, AllAges, Unconfirmed }

/** A board read from `/boards`: its name and its age rating. */
data class AimogeBoardLookup(val url: String, val name: String, val rating: AimogeAgeRating) {
    /** Whether the person is asked before it is added: R18, or a rating that could not be confirmed (one rule for every add). */
    val asksFirst: Boolean get() = when (rating) {
        AimogeAgeRating.AllAges -> false
        AimogeAgeRating.R18, AimogeAgeRating.Unconfirmed -> true
    }
}

/** The board [url] in the board list [list], compared in the canonical shape on both sides (a slash more or less). */
fun findAimogeBoard(list: List<AimogeBoardInfo>, url: String): AimogeBoardLookup {
    val slug = url.removeSuffix("/").substringAfterLast('/')
    val wanted = aimogeBoardShapeOf(url) ?: url
    val info = list.firstOrNull { (aimogeBoardShapeOf(it.url) ?: it.url) == wanted }
        ?: return AimogeBoardLookup(url, slug, AimogeAgeRating.Unconfirmed)
    return AimogeBoardLookup(url, info.name.ifBlank { slug }, if (info.r18) AimogeAgeRating.R18 else AimogeAgeRating.AllAges)
}

/**
 * The name and age rating of the board [url] (canonical) from `/boards`; the slug and [AimogeAgeRating.Unconfirmed]
 * when the list cannot be read or does not hold the board. The icons in the list are kept, as the list dialog did.
 * A board of ふたボード is named at once, with nothing read: the site has no age rating to ask about.
 */
suspend fun lookupAimogeBoard(
    url: String,
    loadBoards: (suspend () -> List<AimogeBoardInfo>)? = null,
    store: ClassicStore? = null
): AimogeBoardLookup {
    futaboardBoardNameOf(url)?.let { return AimogeBoardLookup(url, it, AimogeAgeRating.AllAges) }
    val list = try {
        loadBoards?.invoke() ?: loadAimogeBoardsShared()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        return AimogeBoardLookup(url, url.removeSuffix("/").substringAfterLast('/'), AimogeAgeRating.Unconfirmed)
    }
    val _ = runSuspendCatchingPreservingCancellation { AimogeBoardIcons.learnAndSave(store, list) }
    return findAimogeBoard(list, url)
}

/**
 * Adds a board of あいもげ or ふたボード entered as a URL: reads its name from `/boards` (the slug when that fails), asks once for an
 * R18 board, then calls `onAdd(name, url)`. [typedName] (ふたちゃ・としあき(仮)'s name field) wins when not blank.
 */
@Stable
class AimogeBoardUrlAdder internal constructor(
    private val scope: CoroutineScope,
    private val loadBoards: (suspend () -> List<AimogeBoardInfo>)?,
    private val store: ClassicStore?
) {
    var busy by mutableStateOf(false)
        private set
    internal var askR18 by mutableStateOf<AimogeBoardLookup?>(null)
    internal var onAdd: (String, String) -> Unit = { _, _ -> }
    /** The site whose board list is open, or null. */
    internal var selectingBoards by mutableStateOf<BoardSite?>(null)

    fun selectBoards(site: BoardSite) {
        if (!busy) selectingBoards = site
    }

    fun start(url: String, typedName: String? = null) {
        if (busy) return
        busy = true
        scope.launchAlwaysCleaning(cleanUp = { busy = false }) {
            val found = lookupAimogeBoard(url, loadBoards, store)
            val named = typedName?.trim()?.takeIf(String::isNotEmpty)?.let { found.copy(name = it) } ?: found
            if (named.asksFirst) askR18 = named else onAdd(named.name, named.url)
        }
    }
}

/** ふたボード's boards as the list shows them: its two main boards checked, the support board not. */
private val futaboardChoices: suspend () -> List<AimogeBoardInfo> = {
    FUTABOARD_BOARDS.map { AimogeBoardInfo(slug = it.slug, name = it.name, url = it.url, defaultEnabled = it.slug != "sup") }
}

@Composable
fun rememberAimogeBoardUrlAdder(
    onAdd: (name: String, url: String) -> Unit,
    loadBoards: (suspend () -> List<AimogeBoardInfo>)? = null,
    store: ClassicStore? = null,
    registeredUrls: Set<String> = emptySet(),
    onAddBoards: ((List<AimogeBoardInfo>) -> Unit)? = null
): AimogeBoardUrlAdder {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onAdd)
    val adder = remember(loadBoards, store) { AimogeBoardUrlAdder(scope, loadBoards, store) }
    adder.onAdd = { name, url -> latest(name, url) }
    adder.selectingBoards?.let { site -> AimogeAddBoardsDialog(
        site = site,
        registeredUrls = registeredUrls,
        onAdd = { boards ->
            adder.selectingBoards = null
            if (onAddBoards != null) onAddBoards(boards) else boards.forEach { latest(it.name, it.url) }
        },
        onDismiss = { adder.selectingBoards = null },
        loadBoards = if (site == BoardSite.FUTABOARD) futaboardChoices else loadBoards,
        store = store
    ) }
    adder.askR18?.let { board ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { adder.askR18 = null },
            title = { Text(if (board.rating == AimogeAgeRating.R18) "R18の板" else "板の区分を確認できませんでした") },
            text = { Text(aimogeAddConfirmText(board)) },
            confirmButton = {
                TextButton(
                    onClick = { adder.askR18 = null; latest(board.name, board.url) },
                    modifier = Modifier.testTag("aimoge-r18-confirm")
                ) { Text("追加する") }
            },
            dismissButton = {
                TextButton(onClick = { adder.askR18 = null }, modifier = Modifier.testTag("aimoge-r18-cancel")) { Text("キャンセル") }
            }
        ) }
    }
    return adder
}

/**
 * The picker's own repository makes its HTTP client lazily on the first request; that request runs on the IO
 * dispatcher so the client is never built on the main thread (audit 2026-11-11 L4).
 */
internal suspend fun loadAimogeBoardsOffMain(repository: AimogeBoardRepository): List<AimogeBoardInfo> =
    kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.io) { repository.boards() }

/** The question before adding [board]: R18, or a rating that could not be confirmed. */
internal fun aimogeAddConfirmText(board: AimogeBoardLookup): String = when (board.rating) {
    AimogeAgeRating.R18, AimogeAgeRating.AllAges -> AIMOGE_R18_CONFIRM_TEXT + "\n\n" + board.name
    AimogeAgeRating.Unconfirmed -> AIMOGE_UNCONFIRMED_RATING_TEXT + "\n\n" + board.name
}

/** Asked when `/boards` could not say whether the board is R18. */
internal const val AIMOGE_UNCONFIRMED_RATING_TEXT =
    "あいもげの板の一覧から、この板が成人向けかどうかを確認できませんでした。成人向けの内容が表示されることがあります。追加しますか？"
