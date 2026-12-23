package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.ui.board.formatSize
import kotlin.io.encoding.Base64
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.io.encoding.ExperimentalEncodingApi

/** What the saved box needs to show and handle its MHT files. */
internal data class FutaberMhtBox(
    /** False where files cannot be kept (no file system), so the section is left out. */
    val available: Boolean = false,
    val entries: List<FutaberMhtEntry> = emptyList(),
    /** Set while a file is being read or taken in; the buttons wait. */
    val busyMessage: String? = null,
    val onOpen: (FutaberMhtEntry) -> Unit = {},
    val onShare: (FutaberMhtEntry) -> Unit = {},
    val onDelete: (FutaberMhtEntry) -> Unit = {},
    val onImport: () -> Unit = {},
    /** The picture of a row that is shown ([FutaberMhtLibrary.thumbnail]); the rows hold none. */
    val thumbnailOf: suspend (FutaberMhtEntry) -> ByteArray? = { null }
)

/** "154KB 1項目の合計", as the original app words it; a note replaces it while something is being done (S21, L-B10). */
internal fun futaberMhtSummary(entries: List<FutaberMhtEntry>, busyMessage: String?): String =
    com.valoser.futacha.shared.ui.futaber.futaberMhtTotalLine(entries.sumOf { it.sizeBytes }, entries.size, busyMessage)

/** Right of a row's second line: when it was saved, and how big the file is. */
internal fun futaberMhtDetail(entry: FutaberMhtEntry): String =
    (if (entry.headerRead) "" else "情報を読めませんでした  ") +
    (if (entry.savedAtMillis > 0) com.valoser.futacha.shared.ui.futaber.futaberPanelDate(entry.savedAtMillis) + "  " else "") + formatSize(entry.sizeBytes)

/** What is said once a file was taken in; one without its end is there, and its original should be kept. */
internal fun futaberMhtImportedNotice(imported: FutaberMhtImported): String =
    if (imported.isCutShort) "MHTファイルを追加しましたが、ファイルが途中で切れているため、画像などが欠けている可能性があります。元のファイルは消さないでください"
    else "MHTファイルを追加しました"

/**
 * The thumbnail kept in the file's header, as an address the image loader can show, or null when there is none. It is read
 * ([load]) when a row is shown and the address is kept for a while ([FutaberMhtThumbnailUriCache]), so that a recomposition
 * or a scroll does not read and encode every row's picture again. A suspend function on a background thread: neither the
 * reading nor the encoding ever runs while a screen is drawn.
 */
internal suspend fun futaberMhtThumbnailUri(
    entry: FutaberMhtEntry,
    cache: FutaberMhtThumbnailUriCache = futaberMhtThumbnailUriCache,
    load: suspend (FutaberMhtEntry) -> ByteArray?,
): String? = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { cache.uriOf(entry, load) }

/** [futaberMhtThumbnailUri] for a row: null until it is made, off the main thread; made again when the file is another one. */
@androidx.compose.runtime.Composable
internal fun rememberFutaberMhtThumbnailUri(entry: FutaberMhtEntry, load: suspend (FutaberMhtEntry) -> ByteArray?): String? {
    val latestLoad = androidx.compose.runtime.rememberUpdatedState(load)
    return androidx.compose.runtime.produceState<String?>(null, entry.relativePath, entry.version) {
        value = futaberMhtThumbnailUri(entry) { latestLoad.value(it) }
    }.value
}

/** All the addresses kept together: some 75 thumbnails of the largest size this app writes (40 KB), hundreds of usual ones. */
internal const val FUTABER_MHT_THUMBNAIL_URI_CACHE_CHARS = 4 * 1024 * 1024

/** Encodes thumbnail bytes as a data address (the work the cache saves). */
@OptIn(ExperimentalEncodingApi::class)
internal fun futaberMhtEncodeThumbnailUri(bytes: ByteArray): String {
    val mime = FutaberMhtLibrary.mimeOf("", bytes)
    return "data:$mime;base64," + Base64.Default.encode(bytes)
}

/**
 * A least-recently-used memory cache of the data addresses made from the thumbnails: the only pictures of the list that are
 * held, and never more than [maxChars] of them together however many files there are (a byte a character), whatever the size
 * of each. A key is the file and which file of that name it is ([FutaberMhtEntry.version]), so a file saved again or
 * deleted and replaced never gets an old picture. Safe to call from any thread: the map is only touched under a short spin
 * lock, and the reading and the encoding are done outside it.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class FutaberMhtThumbnailUriCache(
    private val maxChars: Int = FUTABER_MHT_THUMBNAIL_URI_CACHE_CHARS,
    private val encode: (ByteArray) -> String = ::futaberMhtEncodeThumbnailUri
) {
    private data class Key(val relativePath: String, val version: String)

    private val lock = AtomicInt(0)
    private val map = LinkedHashMap<Key, String>()
    private var chars = 0L

    private inline fun <T> locked(block: () -> T): T {
        while (!lock.compareAndSet(0, 1)) { /* spin: the guarded work is a few map operations */ }
        try {
            return block()
        } finally {
            lock.store(0)
        }
    }

    /** The data address of the entry's thumbnail, or null when [load] gives none. */
    suspend fun uriOf(entry: FutaberMhtEntry, load: suspend (FutaberMhtEntry) -> ByteArray?): String? {
        val key = Key(entry.relativePath, entry.version)
        locked { map.remove(key)?.also { map[key] = it } }?.let { return it } // most recently used goes last
        val uri = encode(load(entry) ?: return null)
        locked {
            map.put(key, uri)?.let { chars -= it.length }
            chars += uri.length
            while (chars > maxChars) {
                val eldest = map.keys.iterator().next()
                map.remove(eldest)?.let { chars -= it.length }
            }
        }
        return uri
    }

    internal fun sizeForTest(): Int = locked { map.size }

    internal fun charsForTest(): Long = locked { chars }
}

private val futaberMhtThumbnailUriCache = FutaberMhtThumbnailUriCache()

/** The id prefix of the stand-in board made for a file whose board is not registered. */
internal const val FUTABER_MHT_STANDIN_BOARD_PREFIX = "mht:"

/**
 * Whether [board] is a stand-in made by [futaberBoardForMht] (the file's board is not one of the registered boards). A stand-in only
 * labels the page: a reply or a new thread cannot be posted to it, since the board is not known to the app.
 */
internal fun futaberMhtBoardIsStandIn(board: BoardSummary): Boolean = board.id.startsWith(FUTABER_MHT_STANDIN_BOARD_PREFIX)

/** True when something may be posted to the board of an opened file: the board is a registered one, not a stand-in. */
internal fun futaberMhtCanPost(board: BoardSummary): Boolean = !futaberMhtBoardIsStandIn(board)

/**
 * The board an opened MHT file belongs to: a registered board with the same key or address, else a stand-in
 * made from what the file says (so a file from another device or tool can still be read). Nothing is
 * registered by this; the stand-in only labels the page.
 */
internal fun futaberBoardForMht(thread: FutaberMhtThread, boards: List<BoardSummary>): BoardSummary {
    fun normalize(url: String) = url.trim().substringAfter("://").trimEnd('/').lowercase()
    thread.boardKey?.let { key -> boards.firstOrNull { futaberCompatBoardKey(it) == key }?.let { return it } }
    // An id is given out again after its board is deleted: it counts only for a file that says no address.
    com.valoser.futacha.shared.network.registeredBoardOf(thread.boardKey.orEmpty(), "", thread.boardUrl.orEmpty(), boards)?.let { return it }
    thread.boardUrl?.let { url -> boards.firstOrNull { normalize(it.url) == normalize(url) }?.let { return it } }
    // The address comes from the file: only a Futaba host's address is used for the stand-in, so a file cannot name another host as its board.
    val url = (thread.boardUrl ?: thread.threadUrl?.substringBefore("/res/")?.plus("/"))
        ?.takeIf { FutaberMhtLibrary.isOfficialMediaUrl(it) } ?: "https://invalid.local/"
    return BoardSummary(
        id = FUTABER_MHT_STANDIN_BOARD_PREFIX + normalize(url),
        name = thread.boardName ?: normalize(url).substringBefore('/'),
        category = "",
        url = url,
        description = ""
    )
}

/**
 * Deletes [mht] then [saved] one after another in one job and returns how many could not be deleted
 * (the saved box's 「すべて削除」, audit B2). A cancellation stops it.
 */
internal suspend fun <M, S> futaberClearSavedBox(
    mht: List<M>,
    saved: List<S>,
    deleteMht: suspend (M) -> Result<Unit>,
    deleteSaved: suspend (S) -> Result<Unit>
): Int {
    var failed = 0
    for (entry in mht) if (deleteMht(entry).isFailure) failed++
    for (thread in saved) if (deleteSaved(thread).isFailure) failed++
    return failed
}
