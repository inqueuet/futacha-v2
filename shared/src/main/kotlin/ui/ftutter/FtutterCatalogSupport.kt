package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.ui.futaber.futaberCatalogTitleKeys
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterCanonicalThreadUrl
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterThreadIdFromUrl
import com.valoser.futacha.shared.classic.ftutter.ftutterBoardBaseUrl

/**
 * 原作の並び順7種。すべてふたばのサーバー側の並び（`mode=cat&sort=…`）で、アプリでは並べ替えない。
 * 保存値（`previousOrderMode`／`defaultOrderMode`）は原作と同じ番号。
 */
internal enum class FtutterOrder(val stored: Int, val label: String, val mode: CatalogMode) {
    CATALOG(0, "カタ", CatalogMode.Catalog),
    NEW(1, "新順", CatalogMode.New),
    OLD(2, "古順", CatalogMode.Old),
    MANY(3, "多順", CatalogMode.Many),
    FEW(4, "少順", CatalogMode.Few),
    MOMENTUM(5, "勢順", CatalogMode.Momentum),
    SOUDANE(6, "そ順", CatalogMode.So);

    /** M53：設定の並び順のダイアログでの名前（原作は「カタ」でなく「カタログ」）。 */
    val dialogLabel: String get() = if (this == CATALOG) "カタログ" else label

    companion object {
        /** 設定の「デフォルトの並び順」の7番目＝「前回の並び順を保存する」。 */
        const val PREVIOUS = 7
        fun fromStored(value: Int?): FtutterOrder? = entries.firstOrNull { it.stored == value }
    }
}

/** 原作の「数字の位置」（`numOnThumb`）。 */
internal enum class FtutterNumberPosition { ABOVE, OVERLAY, BELOW, UNDER_TITLE, HIDDEN }

/** 画質の設定（`catalogHighRes` ほか）：0低画質、1 Wi-Fi時に高画質、2高画質。 */
internal enum class FtutterHighRes { LOW, WIFI, HIGH }

internal data class FtutterCatalogSettings(
    val columnsPortrait: Int = 5,
    val columnsLandscape: Int = 8,
    val maxThreadCount: Int = 500,
    val sameHeight: Boolean = true,
    val defaultOrder: Int = FtutterOrder.PREVIOUS,
    val previousOrder: FtutterOrder = FtutterOrder.CATALOG,
    val highRes: FtutterHighRes = FtutterHighRes.WIFI,
    val maxThumbHeight: Double = 1.2,
    val minThumbHeight: Double = 0.8,
    val useZoom: Boolean = true,
    val numberPosition: FtutterNumberPosition = FtutterNumberPosition.OVERLAY,
    val kitaShorten: Boolean = true,
    val titleLines: Int = 2,
    val limitTitleLetters: Boolean = false,
    val maxTitleLetters: Int = 4,
    val pullTop: Boolean = true,
    val pullBottom: Boolean = true,
    val showTab: Boolean = false,
    val privacy: Boolean = false,
    val scrollbar: FtutterScrollbarSettings = FtutterScrollbarSettings(true, false, false, 8)
) {
    /** 起動時の並び：「前回の並び順を保存する」なら前回の値、それ以外はその並び。 */
    val startOrder: FtutterOrder
        get() = if (defaultOrder == FtutterOrder.PREVIOUS) previousOrder else FtutterOrder.fromStored(defaultOrder) ?: previousOrder
}

internal fun parseFtutterCatalogSettings(p: Map<String, String>) = FtutterCatalogSettings(
    scrollbar = parseFtutterScrollbar(p, catalog = true),
    columnsPortrait = p.ftutterInt(FtutterKeys.CATALOG_ROW, 5, 1..20),
    columnsLandscape = p.ftutterInt(FtutterKeys.CATALOG_ROW_LANDSCAPE, 8, 1..20),
    maxThreadCount = p.ftutterInt(FtutterKeys.MAX_CATALOG_THREAD_COUNT, 500, 50..2000),
    sameHeight = p.ftutterBool(FtutterKeys.SAME_HEIGHT_GRID, true),
    defaultOrder = p.ftutterInt(FtutterKeys.DEFAULT_ORDER_MODE, FtutterOrder.PREVIOUS, 0..FtutterOrder.PREVIOUS),
    previousOrder = FtutterOrder.fromStored(p[FtutterKeys.PREVIOUS_ORDER_MODE]?.trim()?.toIntOrNull()) ?: FtutterOrder.CATALOG,
    highRes = FtutterHighRes.entries[p.ftutterInt(FtutterKeys.CATALOG_HIGH_RES, 1, 0..2)],
    maxThumbHeight = p.ftutterDouble(FtutterKeys.MAX_THUMB_HEIGHT, 1.2, 1.0..5.0),
    minThumbHeight = p.ftutterDouble(FtutterKeys.MIN_THUMB_HEIGHT, 0.8, 0.0..1.0),
    useZoom = p.ftutterBool(FtutterKeys.USE_ZOOM, true),
    numberPosition = FtutterNumberPosition.entries[p.ftutterInt(FtutterKeys.NUMBER_ON_THUMB, 1, 0..4)],
    kitaShorten = p.ftutterBool(FtutterKeys.KITA_SHORTEN, true),
    titleLines = p.ftutterInt(FtutterKeys.MAX_TITLE_LINES, 2, 0..10),
    limitTitleLetters = p.ftutterBool(FtutterKeys.LIMIT_TITLE_LETTERS, false),
    maxTitleLetters = p.ftutterInt(FtutterKeys.MAX_TITLE_LETTERS, 4, 0..20),
    pullTop = p.ftutterBool(FtutterKeys.CATALOG_PULL_TOP, true),
    pullBottom = p.ftutterBool(FtutterKeys.CATALOG_PULL_BOTTOM, true),
    showTab = p.ftutterBool(FtutterKeys.SHOW_TAB, false),
    privacy = p.ftutterBool(FtutterKeys.IS_PRIVACY, false)
)

private const val FTUTTER_KITA_IMG = "ｷﾀ━━━━━━(ﾟ∀ﾟ)━━━━━━ !!!!!"

private const val FTUTTER_KITA_DEFAULT = "ｷﾀ━━━(ﾟ∀ﾟ)━━━!!"

private const val FTUTTER_KITA_SHORT = "ｷﾀ━(ﾟ∀ﾟ)━!"

/** img/b かどうか（原作は板URL `https://img.2chan.net/b/` との比較）。 */
internal fun ftutterIsImgB(boardUrl: String): Boolean {
    val lower = boardUrl.lowercase().substringAfter("://")
    return lower.startsWith("img.2chan.net/b/") || lower == "img.2chan.net/b"
}

/**
 * カタログに出す題名。原作どおり、文字数制限（既定OFF）で切ってから、板ごとの既定題名と完全に一致する時だけ「ｷﾀ…」を短くする。
 * 題名が無いスレは「(無題)」ではなく空にする（原作は空のまま）。
 */
internal fun ftutterCatalogTitle(rawTitle: String?, boardUrl: String, settings: FtutterCatalogSettings): String {
    var title = rawTitle?.trim().orEmpty()
    if (title.startsWith("No.") && title.drop(3).all(Char::isDigit)) title = ""
    if (settings.limitTitleLetters) title = title.cutText(settings.maxTitleLetters)
    if (settings.kitaShorten) {
        val kita = if (ftutterIsImgB(boardUrl)) FTUTTER_KITA_IMG else FTUTTER_KITA_DEFAULT
        if (title == kita) title = FTUTTER_KITA_SHORT
    }
    return title
}

/**
 * 原作の「行高を揃える」OFF（石積み表示）の画像の縦横比：幅÷高さを [1/最大高さ比, 1/最小高さ比] に収める。
 * 寸法が分からない時は 1。最小高さ比が0の時は上限なし。
 */
internal fun ftutterThumbAspectRatio(width: Int?, height: Int?, settings: FtutterCatalogSettings): Float {
    if (width == null || height == null || width <= 0 || height <= 0) return 1f
    val ratio = width.toFloat() / height
    val low = (1.0 / settings.maxThumbHeight).toFloat()
    val high = if (settings.minThumbHeight <= 0.0) Float.MAX_VALUE else (1.0 / settings.minThumbHeight).toFloat()
    return ratio.coerceIn(low, high)
}

/** 非表示にしたスレのURL（原作の `hihyouji`）。https にそろえ、重複を除く。 */
internal fun parseFtutterHiddenThreads(raw: String?): List<String> = readFtutterHiddenThreads(raw).items

/**
 * The hidden threads and whether every line read: a line that is no thread's address is left out (not whole), so the next
 * change keeps the stored list aside. A thread's address is a Futaba thread (any host, `…/res/<n>.htm`) or an あいもげ
 * thread, whether あいもげ is on or not (a thread of a site that is off is still a thread). Only blanks were left out before:
 * "not a URL" read whole and took a row of the list for good.
 */
internal fun readFtutterHiddenThreads(raw: String?): com.valoser.futacha.shared.classic.StoredListRead<String> {
    val lines = decodeFtutterList(raw).orEmpty().filter { it.isNotBlank() }
    val decoded = lines.map(::ftutterCanonicalThreadUrl).filter(::isFtutterThreadAddress)
    return com.valoser.futacha.shared.classic.storedListRead(lines.size, decoded, decoded.distinct())
}

private val FTUTTER_FUTABA_THREAD_ADDRESS = Regex("""https://[^\p{IsWhite_Space}/]+/(?:[^\p{IsWhite_Space}]*/)?res/\p{Nd}+\.html?""", RegexOption.IGNORE_CASE)

/** A thread's address as the hidden list keeps it (already https): a Futaba thread on any host, or an あいもげ thread. */
internal fun isFtutterThreadAddress(url: String): Boolean =
    FTUTTER_FUTABA_THREAD_ADDRESS.matches(url) || com.valoser.futacha.shared.site.aimogeThreadShapeOf(url) != null

/** The sorts that list every thread of the board (a count limit aside). Momentum and そうだね are not known to. */
private val FTUTTER_WHOLE_BOARD_MODES = setOf(
    com.valoser.futacha.shared.model.CatalogMode.Catalog, com.valoser.futacha.shared.model.CatalogMode.New,
    com.valoser.futacha.shared.model.CatalogMode.Old, com.valoser.futacha.shared.model.CatalogMode.Many,
    com.valoser.futacha.shared.model.CatalogMode.Few
)

/**
 * The hidden records of this board that the loaded catalog does not list: the threads to ask the server about. None when the
 * catalog could not have listed every thread: read in part ([page]'s warning), a sort not known to list the whole board, or
 * as many threads as were asked for ([requestedCount], the rest may be alive past it).
 */
internal fun ftutterHiddenGoneCandidates(
    hidden: List<String>,
    boardUrl: String,
    page: com.valoser.futacha.shared.model.CatalogPageContent,
    mode: com.valoser.futacha.shared.model.CatalogMode,
    requestedCount: Int,
    loaded: List<CatalogItem>
): List<String> {
    val warning = page.parseWarning
    if (warning.isTruncated || warning.skippedItemCount > 0 || mode !in FTUTTER_WHOLE_BOARD_MODES) return emptyList()
    if (page.items.size >= com.valoser.futacha.shared.classic.classicCatalogFetchSettings(requestedCount).approximateThreadCount) return emptyList()
    val prefix = ftutterCanonicalThreadUrl(ftutterBoardBaseUrl(boardUrl))
    val listed = (page.items + loaded).mapTo(HashSet()) { ftutterCanonicalThreadUrl(it.threadUrl) }
    return hidden.filter { it.startsWith(prefix) && it !in listed }
}

/**
 * 落ちたスレの非表示の記録を消す（原作）。消すのはサーバーが「無い」と答えたスレだけ：カタログに無いだけでは消さない
 * （読めなかったセル、件数の外、並び順の違いでもカタログに無い。原作は全部消していた）。
 */
internal fun ftutterPruneHiddenThreads(hidden: List<String>, gone: com.valoser.futacha.shared.classic.ConfirmedGoneThreads): List<String> =
    hidden.filterNot { it in gone }

/** 保存されている非表示の一覧[stored]から、[gone]のスレを除いた値。変わらなければ null（書かない）。 */
internal fun ftutterPrunedHiddenValue(stored: String?, gone: com.valoser.futacha.shared.classic.ConfirmedGoneThreads): com.valoser.futacha.shared.classic.StoredRewrite? {
    val read = readFtutterHiddenThreads(stored)
    val pruned = ftutterPruneHiddenThreads(read.items, gone)
    return if (pruned.size == read.items.size) null else com.valoser.futacha.shared.classic.StoredRewrite.from(read, encodeFtutterList(pruned))
}

/** At most this many hidden threads are asked about per catalog load, within [FTUTTER_HIDDEN_PROBE_TIMEOUT_MILLIS]. */
internal const val FTUTTER_HIDDEN_PROBE_MAX = 16
internal const val FTUTTER_HIDDEN_PROBE_TIMEOUT_MILLIS = 10_000L

/**
 * NAV-02：ブラウザで開く・コピーするカタログのURL。ふたばは原作どおり `…/futaba.php?mode=cat`、
 * あいもげは板のページ（`https://nijiurachan.net/b/{slug}/`。`futaba.php` はあいもげに無い）。
 */
internal fun ftutterCatalogWebUrl(boardUrl: String): String =
    com.valoser.futacha.shared.site.canonicalizeSiteBoardUrl(boardUrl)
        ?.takeIf { it.site == com.valoser.futacha.shared.site.BoardSite.AIMOGE }?.canonicalUrl
        ?: (ftutterBoardBaseUrl(boardUrl) + "futaba.php?mode=cat")

/** NAV-02：「URLから開く」・本文のリンクのURLが板（カタログ）だけを指すか。あいもげのスレ（`/thread/{uuid}`）はスレ。 */
internal fun ftutterUrlOpensCatalog(url: String): Boolean =
    !url.contains("/res/") && ftutterThreadIdFromUrl(url) == null

/** 外から来たスレURL（ディープリンク・通知・ウォッチ）の行き先。 */
internal sealed interface FtutterThreadLink {
    data object Unparsed : FtutterThreadLink
    data object UnknownBoard : FtutterThreadLink
    data class Open(val board: BoardSummary, val threadId: String) : FtutterThreadLink
}

/**
 * NAV-02：外から来たスレURLを、ふたちゃ・としあき(仮)と同じサイト対応の解釈（ふたばはそのまま、あいもげは
 * `/b/{slug}/thread/{uuid}`）で読み、登録した板から探す。
 */
internal fun ftutterResolveThreadLink(raw: String, boards: List<BoardSummary>): FtutterThreadLink {
    val parsed = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(raw) ?: return FtutterThreadLink.Unparsed
    val target = boards.firstOrNull { com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(it.url) == parsed.canonicalBoardUrl }
        ?: return FtutterThreadLink.UnknownBoard
    return FtutterThreadLink.Open(target, parsed.threadNo)
}

/** 外から来た板URLの解釈の結果（7-2 B：[FtutterApp]の`LaunchedEffect`から出した）。 */
internal sealed interface FtutterBoardLink {
    data object Unparsed : FtutterBoardLink
    data object UnknownBoard : FtutterBoardLink
    data class Open(val board: BoardSummary) : FtutterBoardLink
}

/** 外から来た板URLを正規化し、登録した板から同じURLの板を探す。 */
internal fun ftutterResolveBoardLink(raw: String, boards: List<BoardSummary>): FtutterBoardLink {
    val canonical = com.valoser.futacha.shared.site.canonicalizeBoardUrl(raw) ?: return FtutterBoardLink.Unparsed
    val target = boards.firstOrNull { com.valoser.futacha.shared.site.canonicalizeBoardUrl(it.url) == canonical }
        ?: return FtutterBoardLink.UnknownBoard
    return FtutterBoardLink.Open(target)
}

/** NAV-02：開いているタブ（[opening]）の共有タブの鍵。あいもげのスレも、共有のタブの間引きから守る。 */
internal fun ftutterHeldTabKey(opening: String): String? =
    com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(opening)
        ?.let { com.valoser.futacha.shared.site.compatTabKey(it.canonicalUrl) }

/**
 * 画面に出すスレ。原作の順（検索→非表示→NG題名→NG正規表現→ピックアップ→上限）のうち、この段階では検索・非表示・上限。
 * 検索は原作（大文字小文字・全角半角・かなの種類を区別する単純な部分一致）と違い、ふたちゃの方針で正規化して比べる
 * （第5次調査§3の推奨。原作との差として記録）。
 */
internal fun ftutterVisibleCatalog(
    items: List<CatalogItem>,
    query: String,
    hidden: Set<String>,
    maxCount: Int
): List<CatalogItem> = ftutterVisibleCatalog(FtutterCatalogSearchIndex.of(items), query, hidden, maxCount)

/**
 * 検索・非表示の判定に使う、カタログごとに1回だけ作るもの（監査M10：以前は1文字打つたびに、全スレの重複を除き、題名を正規化し、
 * URLを正規化していた）。[items]は重複を除いたもので、[titleKeys]・[canonicalUrls]は同じ位置。
 */
internal class FtutterCatalogSearchIndex private constructor(
    val source: List<CatalogItem>,
    val items: List<CatalogItem>,
    val titleKeys: List<String>,
    val canonicalUrls: List<String>
) {
    companion object {
        fun of(items: List<CatalogItem>): FtutterCatalogSearchIndex {
            val distinct = items.distinctBy { it.threadUrl }
            return FtutterCatalogSearchIndex(items, distinct, futaberCatalogTitleKeys(distinct), distinct.map { ftutterCanonicalThreadUrl(it.threadUrl) })
        }
    }
}

internal fun ftutterVisibleCatalog(
    index: FtutterCatalogSearchIndex,
    query: String,
    hidden: Set<String>,
    maxCount: Int
): List<CatalogItem> {
    val needle = if (query.isBlank()) "" else com.valoser.futacha.shared.model.normalizeCatalogSearchText(query)
    val out = ArrayList<CatalogItem>()
    for (i in index.items.indices) {
        if (out.size >= maxCount) break
        if (needle.isNotEmpty() && !index.titleKeys[i].contains(needle)) continue
        if (index.canonicalUrls[i] in hidden) continue
        out += index.items[i]
    }
    return out
}

/** カタログの数字：レス数と未読数。 */
internal data class FtutterCatalogNumbers(val replies: Int, val unread: Int?)

/**
 * 原作の数字（Catalog.dart Thumbnail）：履歴にあるスレは max(読み込み済みのレス数−1, カタログのレス数)、無ければカタログのレス数。
 * 未読はそれから「ここまで読んだ」の件数を引いた値で、履歴にある時だけ・0以下なら出さない。
 * 履歴の件数（[ThreadHistoryEntry.replyCount]）はOPを含む投稿数、カタログのレス数はOPを含まない。
 */
internal fun ftutterCatalogNumbers(item: CatalogItem, history: ThreadHistoryEntry?, readCount: Int?): FtutterCatalogNumbers {
    if (history == null) return FtutterCatalogNumbers(item.replyCount, null)
    val replies = maxOf(history.replyCount - 1, item.replyCount)
    val unread = readCount?.let { replies - it }?.takeIf { it > 0 }
    return FtutterCatalogNumbers(replies, unread)
}

/** 履歴をスレの番号と板で引けるようにする。 */
internal fun ftutterHistoryIndex(history: List<ThreadHistoryEntry>, board: BoardSummary): Map<String, ThreadHistoryEntry> {
    val base = ftutterBoardBaseUrl(board.url).lowercase().substringAfter("://")
    return history.filter { entry ->
        entry.boardId == board.id || ftutterBoardBaseUrl(entry.boardUrl).lowercase().substringAfter("://") == base ||
            entry.boardUrl.lowercase().substringAfter("://").startsWith(base)
    }.associateBy { it.threadId }
}

/**
 * スレごとの「ここまで読んだ」の件数（返信の数＝OPを除く）。保存は `compat.ftutter.seen` に1行1件
 * 「スレURL<TAB>件数」。スレッド画面（第3段階）が書く。
 */
internal fun parseFtutterReadCounts(raw: String?): Map<String, Int> =
    decodeFtutterList(raw).orEmpty().mapNotNull { line ->
        val url = line.substringBefore('\t').trim()
        val count = line.substringAfter('\t', "").trim().toIntOrNull()
        if (url.isEmpty() || count == null || count < 0) null else ftutterCanonicalThreadUrl(url) to count
    }.toMap()

internal fun encodeFtutterReadCounts(counts: Map<String, Int>): String =
    encodeFtutterList(counts.entries.map { "${it.key}\t${it.value}" })

/** 既読の記録（件数・「ここまで読んだ」の境界）を1つの保存値に収める字数（保存値の上限2万字の内側）。 */
internal const val FTUTTER_READ_RECORD_MAX_CHARS = 18_000

/**
 * 既読の記録を1つの保存値に収める（L129）。以前は最近の200件で切ったので、履歴の保存数（最大1000）より手前で古いタブの
 * 未読数・境界が黙って消え、取り込んだ400件も次の書き込みで200件に減った。字数で切り、[keepFirst]（今のタブ・保護した
 * スレ）を先に残し、残りは並び（新しい順）のまま入る所まで。並びは変えない。
 */
internal fun <T> ftutterTrimReadRecords(
    records: List<T>, url: (T) -> String, line: (T) -> String, keepFirst: Set<String>,
    maxChars: Int = FTUTTER_READ_RECORD_MAX_CHARS
): List<T> {
    var length = -1
    val kept = HashSet<Int>()
    for (index in records.indices.sortedBy { if (url(records[it]) in keepFirst) 0 else 1 }) {
        val next = length + 1 + line(records[index]).length
        if (next > maxChars) continue
        length = next
        kept += index
    }
    return records.filterIndexed { index, _ -> index in kept }
}

internal fun ftutterTrimReadCounts(counts: Map<String, Int>, keepFirst: Set<String>): Map<String, Int> =
    ftutterTrimReadRecords(counts.entries.toList(), { it.key }, { "${it.key}\t${it.value}" }, keepFirst)
        .associate { it.key to it.value }

/** 原作のタブにあるスレのセルの枠（内側へ寄せる幅と枠の太さ、dp）。タブに無いセルは枠なし。 */
internal data class FtutterCatalogTabFrame(val inset: Float, val width: Float)

internal fun ftutterCatalogTabFrame(inTab: Boolean): FtutterCatalogTabFrame? =
    if (inTab) FtutterCatalogTabFrame(inset = 1.5f, width = 1f) else null

/** The MIX grid's columns: the catalog's 縦・横の列数. */
internal fun ftutterMixGridColumns(preferences: Map<String, String>): com.valoser.futacha.shared.ui.board.mix.MixGridColumns =
    parseFtutterCatalogSettings(preferences).let { com.valoser.futacha.shared.ui.board.mix.MixGridColumns(it.columnsPortrait, it.columnsLandscape) }
