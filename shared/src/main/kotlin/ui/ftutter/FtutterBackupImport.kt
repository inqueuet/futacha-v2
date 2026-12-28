package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.replaceEach
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.parser.HtmlEntityDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.ftutterHistoryLimit
import com.valoser.futacha.shared.classic.ftutter.parseFtutterProtected
import com.valoser.futacha.shared.classic.ftutter.parseFtutterTabs
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterCanonicalThreadUrl
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterBoardForUrl
import com.valoser.futacha.shared.classic.ftutter.ftutterThreadIdFromUrl

/**
 * 原作のバックアップ（`.ftt`）の取り込み（docs/ftutter-mode-research-round6-2026-10-13.md §7）。
 *
 * `.ftt` は原作の設定XML（Android の SharedPreferences）を、AES（CTR）＋PKCS#7 で暗号化したもの。原作は復元の時に設定XMLを丸ごと
 * 上書きしてアプリを終了するが、ここでは中身を読み、このモードの保存形式へ読み替えて、今の設定に足す（読み取り専用の取り込み）。
 */
internal sealed interface FtutterPrefValue {
    data class Text(val value: String) : FtutterPrefValue
    data class Bool(val value: Boolean) : FtutterPrefValue
    data class Number(val value: String) : FtutterPrefValue
    data class Texts(val values: List<String>) : FtutterPrefValue
    /** A list this app cannot read (the older Base64 form, or broken): counted and told, never taken as "no list". */
    data object UnreadableList : FtutterPrefValue
    /** A name the file holds twice with different values: neither is taken for the right one; counted and told. */
    data object Conflicting : FtutterPrefValue
}

private const val LIST_PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIGxpc3Qu"
private const val DOUBLE_PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBEb3VibGUu"
private val looseJson = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * `.ftt` を復号して設定XMLの文字列にする。鍵が違う・壊れたファイル・設定XMLでない時は null。
 * 全体を復号する前に、末尾のブロック（PKCS#7の詰め物）と先頭のブロック（XMLの`<`で始まる）だけを復号して確かめ、
 * 明らかに違うファイル（選択はどの種類のファイルもできるので、無関係な大きなファイルも来る）は全体を復号しない。重いのでメインスレッドの外で呼ぶ。
 */
internal fun ftutterDecryptBackup(
    bytes: ByteArray,
    key: ByteArray = FtutterBackupCipher.key,
    iv: ByteArray = FtutterBackupCipher.iv,
    /** True: [bytes] are decrypted where they are (the caller does not use them again), so the file is held once. */
    consumeInput: Boolean = false,
    ensureActive: () -> Unit = {},
): String? {
    if (bytes.isEmpty() || bytes.size % 16 != 0) return null
    val aes = FtutterAes(key)
    if (ftutterStripPkcs7(aes.ctrBlock(bytes, iv, bytes.size / 16 - 1)) == null) return null
    if (!ftutterLooksLikeXmlStart(aes.ctrBlock(bytes, iv, 0))) return null
    // Asked before anything of the file's size is made: the text takes up to twice the file (two bytes a character),
    // and a copy to decrypt into once more when the input must stay. Throws NotEnoughMemoryException.
    com.valoser.futacha.shared.util.HeapHeadroom.require(bytes.size.toLong() * (if (consumeInput) 2 else 3))
    val plain = if (consumeInput) bytes else bytes.copyOf()
    aes.ctrInPlace(plain, iv, ensureActive)
    val length = ftutterPkcs7Length(plain) ?: return null
    ensureActive()
    // Checked in small pieces, then made into text once (no buffer of characters as big as the file in between).
    if (!isWellFormedUtf8(plain, length, ensureActive)) return null
    val text = plain.decodeToString(0, length)
    return text.takeIf { it.contains("<map") }
}

/** Whether `bytes[0, length)` is UTF-8 that decodes without a replacement, read through a small buffer. */
private fun isWellFormedUtf8(bytes: ByteArray, length: Int, ensureActive: () -> Unit): Boolean {
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    val input = java.nio.ByteBuffer.wrap(bytes, 0, length)
    val output = java.nio.CharBuffer.allocate(UTF8_CHECK_CHARS)
    while (true) {
        ensureActive()
        val result = decoder.decode(input, output, true)
        if (result.isError) return false
        output.clear()
        if (result.isUnderflow) break
    }
    while (true) {
        val result = decoder.flush(output)
        if (result.isError) return false
        output.clear()
        if (result.isUnderflow) return true
    }
}

private const val UTF8_CHECK_CHARS = 64 * 1024

/** 復号した先頭が設定XMLらしいか（UTF-8のBOMと空白の後が`<`）。原作の設定XMLは`<?xml`で始まる。 */
internal fun ftutterLooksLikeXmlStart(head: ByteArray): Boolean {
    var at = 0
    if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) at = 3
    while (at < head.size) {
        when (head[at].toInt().toChar()) {
            ' ', '\t', '\r', '\n' -> at++
            '<' -> return true
            else -> return false
        }
    }
    // 先頭のブロックが空白だけ（詰め物を含む短いファイル）は、全体を読んで決める。
    return true
}

private val PREF_ELEMENT = Regex(
    "<(string|boolean|long|int|float|double)[${REGEX_SPACE}]+name=\"([^\"]*)\"(?:[${REGEX_SPACE}]+value=\"([^\"]*)\")?[${REGEX_SPACE}]*(?:/>|>(.*?)</\\1>)",
    RegexOption.DOT_MATCHES_ALL
)

// XML が文字参照で書ける制御文字は、タブ・改行・復帰の 3 つだけ（10進・16進、前の 0 は付いてよい）。
private val XML_WHITESPACE_REF = Regex("&#(?:0*(9|10|13)|[xX]0*([9aAdD]));")

/**
 * 設定XMLの文字を戻す。2026-12-10、持ち主の答え（「正しい方にしよう」）：`&#10;` などは XML の読み取り器と同じく
 * 改行・タブ・復帰にする。ほかの参照は [HtmlEntityDecoder]（レスの本文用で、制御文字は戻さない）に任せる。
 * 先に戻すので、`&amp;#10;` は `&#10;` という文字のまま残る。
 */
private fun decodePreferenceXmlText(raw: String): String = HtmlEntityDecoder.decode(
    XML_WHITESPACE_REF.replaceEach(raw) { ref ->
        val code = ref.groupValues[1].ifEmpty { null }?.toInt() ?: ref.groupValues[2].toInt(16)
        code.toChar().toString()
    }
)

/**
 * 設定XMLを読む。キーは`flutter.`を外したもの。原作のリストは接頭辞＋JSON、実数は別の接頭辞の文字列。
 *
 * The original reads only the `flutter.` names, so one of them is never replaced by an entry of the same name without the
 * prefix (another library's). One name twice with different values is [FtutterPrefValue.Conflicting].
 */
internal fun parseFtutterPreferencesXml(xml: String, ensureActive: () -> Unit = {}): Map<String, FtutterPrefValue> {
    val result = LinkedHashMap<String, FtutterPrefValue>()
    val prefixed = HashSet<String>()
    PREF_ELEMENT.eachMatch(xml).forEach { match ->
        ensureActive()
        val (tag, rawName, attrValue, body) = match.destructured
        val fullName = decodePreferenceXmlText(rawName)
        val name = fullName.removePrefix("flutter.")
        val value: FtutterPrefValue = when (tag) {
            "boolean" -> FtutterPrefValue.Bool(attrValue == "true")
            "long", "int", "float", "double" -> FtutterPrefValue.Number(attrValue)
            else -> {
                val text = decodePreferenceXmlText(body)
                when {
                    text.startsWith("$LIST_PREFIX!") -> runCatching {
                        looseJson.parseToJsonElement(text.removePrefix("$LIST_PREFIX!")).jsonArray
                            .map { (it as? JsonPrimitive)?.content.orEmpty() }
                    }.fold({ FtutterPrefValue.Texts(it) }, { FtutterPrefValue.UnreadableList })
                    text.startsWith(LIST_PREFIX) -> FtutterPrefValue.UnreadableList // 古い形式（Base64のリスト）は読まない。
                    text.startsWith(DOUBLE_PREFIX) -> FtutterPrefValue.Number(text.removePrefix(DOUBLE_PREFIX))
                    else -> FtutterPrefValue.Text(text)
                }
            }
        }
        val own = fullName != name
        val before = result[name]
        when {
            before == null || own && name !in prefixed -> result[name] = value
            !own && name in prefixed -> Unit
            before != value -> result[name] = FtutterPrefValue.Conflicting
        }
        if (own) { val _ = prefixed.add(name) }
    }
    return result
}

/** そのまま同じ名前で入れられる設定（このモードの`compat.ftutter.<原作の名前>`）。 */
internal val FTUTTER_BACKUP_SAME_NAME_SETTINGS: List<String> = listOf(
    FtutterKeys.MAIN_COLOR, FtutterKeys.THEME_MODE, FtutterKeys.CATALOG_FONT_SIZE, FtutterKeys.CATALOG_NUMBER_FONT_SIZE,
    FtutterKeys.RESU_HEADER_FONT_SIZE, FtutterKeys.RESU_CONTENT_FONT_SIZE, FtutterKeys.PRIVACY_CATALOG, FtutterKeys.PRIVACY_CATALOG_ZOOM,
    FtutterKeys.PRIVACY_THREAD, FtutterKeys.PRIVACY_THREAD_ZOOM, FtutterKeys.PRIVACY_TAB_DRAWER, FtutterKeys.DISABLE_STRETCH_ANIMATION,
    FtutterKeys.CATALOG_ROW, FtutterKeys.CATALOG_ROW_LANDSCAPE, FtutterKeys.MAX_CATALOG_THREAD_COUNT, FtutterKeys.SAME_HEIGHT_GRID,
    FtutterKeys.DEFAULT_ORDER_MODE, FtutterKeys.PREVIOUS_ORDER_MODE, FtutterKeys.CATALOG_HIGH_RES, FtutterKeys.MAX_THUMB_HEIGHT,
    FtutterKeys.MIN_THUMB_HEIGHT, FtutterKeys.USE_ZOOM, FtutterKeys.NUMBER_ON_THUMB, FtutterKeys.KITA_SHORTEN, FtutterKeys.MAX_TITLE_LINES,
    FtutterKeys.LIMIT_TITLE_LETTERS, FtutterKeys.MAX_TITLE_LETTERS, FtutterKeys.CATALOG_SCROLLBAR, FtutterKeys.CATALOG_SCROLLBAR_THICKNESS,
    FtutterKeys.CATALOG_SCROLLBAR_ALWAYS, FtutterKeys.CATALOG_SCROLLBAR_LEFT, FtutterKeys.CATALOG_PULL_TOP, FtutterKeys.CATALOG_PULL_BOTTOM,
    FtutterKeys.CATALOG_ICON_WIDTH, FtutterKeys.CATALOG_ICON_HEIGHT, FtutterKeys.CATALOG_TOOLBAR_LEFT, FtutterKeys.CATALOG_TOOLBAR_RIGHT,
    FtutterKeys.SHOW_DELETED, FtutterKeys.DELETED_CHAIN, FtutterKeys.QUOTE_SHORTEN, FtutterKeys.PADDING_TOP, FtutterKeys.PADDING_LEFT,
    FtutterKeys.PADDING_RIGHT, FtutterKeys.PADDING_BOTTOM, FtutterKeys.PADDING_HEADER_TEXT, FtutterKeys.PADDING_TEXT_FILE,
    FtutterKeys.OP_IMAGE_HIGH_RES, FtutterKeys.OP_IMAGE_MAX_HEIGHT, FtutterKeys.RES_IMAGE_HIGH_RES, FtutterKeys.RES_IMAGE_POSITION,
    FtutterKeys.RES_IMAGE_MAX_HEIGHT, FtutterKeys.RES_IMAGE_MAX_WIDTH, FtutterKeys.RES_IMAGE_FIXED_WIDTH, FtutterKeys.APU_AUTO_LOAD,
    FtutterKeys.APU_THUMB_SIZE, FtutterKeys.THREAD_SCROLLBAR, FtutterKeys.THREAD_SCROLLBAR_THICKNESS, FtutterKeys.THREAD_SCROLLBAR_ALWAYS,
    FtutterKeys.THREAD_SCROLLBAR_LEFT, FtutterKeys.THREAD_PULL_TOP, FtutterKeys.THREAD_PULL_BOTTOM, FtutterKeys.SHOW_NEW_COUNT,
    FtutterKeys.SHOW_REPLY_COUNT, FtutterKeys.POPULAR_REPLIES, FtutterKeys.POPULAR_SOUDANE, FtutterKeys.HISTORY_LIMIT,
    FtutterKeys.THREAD_ICON_WIDTH, FtutterKeys.THREAD_ICON_HEIGHT, FtutterKeys.THREAD_TOOLBAR_LEFT, FtutterKeys.THREAD_TOOLBAR_RIGHT,
    FtutterKeys.TAB_ON_TOP, FtutterKeys.TAB_HEIGHT, FtutterKeys.TAB_WIDTH, FtutterKeys.MOVE_TAB_BY_SWIPE,
    FtutterKeys.REFRESH_ON_TAB_MOVE_CATALOG, FtutterKeys.REFRESH_ON_TAB_MOVE_THREAD, FtutterKeys.DISABLE_TAB_DRAG, FtutterKeys.BACK_WHEN_NO_TAB,
    FtutterKeys.DRAWER_SIDE, FtutterKeys.DRAWER_OPEN_BY_DRAG, FtutterKeys.TAB_DISMISS_DIRECTION, FtutterKeys.DRAWER_BUTTON_TOP_LEFT,
    FtutterKeys.DRAWER_CONTENT, FtutterKeys.SHOW_TAB, FtutterKeys.IS_TREE, FtutterKeys.IS_PRIVACY,
    FtutterKeys.CONNECT_ALL_IMAGES, FtutterKeys.EXCLUDE_DELETED_IMAGES, FtutterKeys.VIDEO_AUTO_PLAY, FtutterKeys.VIDEO_LOOP,
    FtutterKeys.GALLERY_TAB_SIZE, FtutterKeys.USE_MEM_SIZE, FtutterKeys.MEM_SIZE, FtutterKeys.SHOW_GALLERY_TAB, FtutterKeys.GALLERY_COLUMNS,
    FtutterKeys.SAVE_HTML_THUMB, FtutterKeys.SAVE_HTML_FILE, FtutterKeys.SAVE_HTML_APU, FtutterKeys.SAVE_HTML_ZIP,
    FtutterKeys.NG_CHAIN, FtutterKeys.CONFIRM_BEFORE_POST, FtutterKeys.USE_GESTURE, FtutterKeys.BACK_BY_PREVIOUS_CATALOG,
    FtutterKeys.BACK_BY_PREVIOUS_THREAD, FtutterKeys.USE_TABLET, FtutterKeys.TABLET_MIN_WIDTH, FtutterKeys.TABLET_ROW_PORTRAIT,
    FtutterKeys.TABLET_ROW_LANDSCAPE, FtutterKeys.THREAD_ON_LEFT, FtutterKeys.DIVIDE_PERCENTAGE, FtutterKeys.DELETE_KEY,
    FtutterKeys.USE_CUSTOM_TAB, FtutterKeys.GESTURE_SENSITIVITY,
    FtutterKeys.IMAGE_SEARCH_ASCII2D, FtutterKeys.ALBUM_NAME, FtutterKeys.DISABLE_ALBUM_NAME
) + FTUTTER_GESTURE_DEFAULTS.keys.map(FtutterKeys::gesture)

/** 色の個別設定：原作は`<名前>ColorOverride`（既定なし）と`<名前>Color`（既定あり）。 */
private val OVERRIDE_COLORS = listOf(
    "background", "text", "toolBar", "onToolBar", "onToolBarActive", "popUp", "highlight", "dividerCard", "onDividerCard",
    "inTab", "gesture", "scrollBar", "indicator", "outline", "kidoku", "midoku", "onMidoku", "headerText"
)
private val PLAIN_COLORS = listOf("resuSuu", "onResuSuu", "pickUp", "onPickUp", "kakikomi", "henshin")

/** 原作のツールバー・メニューの並びは、ボタンの表示名を`"…"`で囲んで保存している。 */
private fun <T> mapLabels(values: List<String>, entries: List<T>, label: (T) -> String, stored: (T) -> String): List<String> =
    values.map { raw -> raw.trim().removeSurrounding("\"") }.map { name -> entries.firstOrNull { label(it) == name }?.let(stored) ?: name }

/** The tabs of a backup: the file's own only, never the tabs open when it was picked. */
internal data class FtutterImportedTabs(
    val urls: List<String>,
    val protected: Set<String>,
    /** The tab the file had open, when it is one of [urls]. */
    val opening: String?,
)

/** Rows of a backup that could not be read or placed: told before the import and after it, never dropped in silence. */
internal data class FtutterImportSkipped(
    val boards: Int,
    val threads: Int,
    val drafts: Int,
    /** NG rows that do not read (those that read and cannot be used are [FtutterBackupPlan.rejectedNg]). */
    val ng: Int,
    /** Values of a form this app cannot read, or of another form than the setting has. */
    val lists: Int,
    /** Names the file holds twice with different values. */
    val conflicts: Int,
) {
    val notice: String?
        get() = listOfNotNull(
            "板 ${boards}件".takeIf { boards > 0 },
            "履歴 ${threads}件".takeIf { threads > 0 },
            "下書き ${drafts}件".takeIf { drafts > 0 },
            "NG・ピックアップ ${ng}件".takeIf { ng > 0 },
            "読めない形式の一覧 ${lists}件".takeIf { lists > 0 },
            "同じ名前で値が違う設定 ${conflicts}件".takeIf { conflicts > 0 },
        ).takeIf { it.isNotEmpty() }?.joinToString("、", prefix = "読み取れない、または板が分からないため取り込まないもの：")
}

/**
 * 取り込む内容。
 *
 * It holds what the FILE holds. What was stored when the file was picked is used only for the counts the confirmation
 * shows: the person may close a tab, delete a board or take a star off before confirming, and a row of theirs carried in
 * the plan would come back. Boards and tabs are therefore fields of their own and are not in [preferences].
 */
internal data class FtutterBackupPlan(
    val preferences: Map<String, String>,
    /** The file's boards; pinned only where the file has them as a favorite. */
    val importedBoards: List<BoardSummary>,
    val importedTabs: FtutterImportedTabs,
    /** The board the file had open, by its address: its id is the one it has once the boards are stored. */
    val openBoardUrl: String?,
    val skipped: FtutterImportSkipped,
    val addedBoards: Int,
    val history: List<ThreadHistoryEntry>,
    /** The counts the file itself has, by thread: those stored now are met only when the import is written. */
    val importedReadCounts: Map<String, Int>,
    val marks: List<Pair<String, String>>,
    val ngCount: Int,
    val settingCount: Int,
    /** 取り込まないNG（正規表現が作れない・照合に時間がかかりすぎる等。手で登録する時と同じ検査）。 */
    val rejectedNg: Int = 0,
    /** 追加のファイル選択やアクセス許可が必要なもの。取り込み前に知らせる。 */
    val limitations: List<String> = emptyList(),
    /** Header only; import into the shared cookie jar without logging its contents. */
    val cookieHeader: String? = null,
    /** Source drafts remain separate so confirmation-time edits are merged again when saved. */
    val importedDrafts: Map<String, FtutterDraft> = emptyMap(),
    /** Drafts of the file under a name another of its drafts already has, with another text ([FtutterDraftImport.conflicting]). */
    val draftConflicts: Int = 0,
    val draftImport: FtutterDraftImport? = null,
    /** 取り込むタブの内訳（L132）。上限で閉じる数も確認の時に出す。 */
    val tabCounts: FtutterImportTabCounts? = null,
    /**
     * Settings the import adds to: written from what is stored when they are written, never from [preferences] (which
     * was merged with the settings as they were when the file was picked, for the confirmation's counts).
     */
    val additions: Map<String, FtutterImportAddition> = emptyMap(),
) {
    override fun toString(): String = summary

    val summary: String
        get() = buildList {
            add("設定 ${settingCount}項目")
            add("板 ${addedBoards}件")
            add("履歴 ${history.size}件")
            tabCounts?.let { add(it.summary) }
            add("NG・ピックアップ ${ngCount}件")
            if (rejectedNg > 0) add("使えないNG ${rejectedNg}件は取り込みません")
            if (marks.isNotEmpty()) add("マーク ${marks.size}件")
            draftImport?.let { add(it.summary) }
            skipped.notice?.let(::add)
            val cookieCount = com.valoser.futacha.shared.repository.parseWebViewCookieHeader(cookieHeader).size
            if (cookieCount > 0) add("Cookie ${cookieCount}件（全モード共有・ふたば全体。既存Cookieと同名のものは取り込みません）")
        }.joinToString("、") + if (limitations.isEmpty()) "" else "\n引き継ぎの制限：${limitations.joinToString("、")}"
}

private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content
private fun JsonObject.str(name: String): String? = this[name].text()?.takeIf { it != "null" }
private fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)?.intOrNull
private fun JsonObject.bool(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

/**
 * `.ftt` の板を今の板一覧へ足す（[FtutterBackupPlan.importedBoards]、取り込みの確定の時）。原作で★の板は、今ある同じ板にも★を付ける。
 * 今の板は消さず、並びも変えない。
 */
internal fun ftutterMergeBackupBoards(current: List<BoardSummary>, imported: List<BoardSummary>): List<BoardSummary> {
    val favorites = imported.filter { it.pinned }.map { it.url }
    val merged = current.mapTo(ArrayList()) { board ->
        if (favorites.any { ftutterBoardForUrl(listOf(board), it) != null }) board.copy(pinned = true) else board
    }
    val ids = merged.mapTo(HashSet()) { it.id }
    imported.forEach { candidate ->
        if (ftutterBoardForUrl(merged, candidate.url) != null) return@forEach
        // A board is its address: an id another board took since the file was read is not this board's.
        val id = generateSequence(1) { it + 1 }.map { if (it == 1) candidate.id else "${candidate.id}-$it" }.first { it !in ids }
        ids += id
        merged += if (id == candidate.id) candidate else candidate.copy(id = id)
    }
    return merged
}

/**
 * The file's history rows under the ids the boards have as stored now ([boards]). The plan's ids were given when the file
 * was read: a board added, or given its id, while the import was being confirmed left the rows under a board that does not
 * exist or is another one. Every board of a row is in the plan's boards, so only a board deleted since the merge has none.
 */
internal fun ftutterHistoryOnStoredBoards(history: List<ThreadHistoryEntry>, boards: List<BoardSummary>): List<ThreadHistoryEntry> =
    history.map { row -> ftutterBoardForUrl(boards, row.boardUrl)?.let { row.copy(boardId = it.id, boardName = it.name) } ?: row }

/**
 * 設定XMLの中身から、このモードへ入れる内容を作る。[boards]は今の板（足した後の一覧を返す）、[existingNg]は今のNG
 * （同じものは足さない）、[now]は履歴の時刻（原作の並び順を保つため、先頭ほど新しくする）。
 */
/**
 * What the import adds to one stored list: the stored value (as stored when it is written) with the imported rows after
 * it. Before, the hidden threads and the NG list were written as merged when the file was picked, so an NG added or a
 * thread unhidden while the import was being confirmed was undone.
 */
internal fun interface FtutterImportAddition {
    fun onto(stored: String?): FtutterImportAdded
}

internal class FtutterImportAdded(val read: com.valoser.futacha.shared.classic.StoredListRead<*>, val merged: String)

internal fun ftutterBackupPlan(
    prefs: Map<String, FtutterPrefValue>,
    boards: List<BoardSummary>,
    existingNg: List<FtutterNgRule>,
    existingPreferences: Map<String, String>,
    now: Long,
    ensureActive: () -> Unit = {},
    /** 今の履歴の並び（最後に開いた順のスレURL）。取り込んだ後に上限で閉じるタブを決める（L132）。 */
    existingHistoryOrder: List<String> = emptyList()
): FtutterBackupPlan {
    val out = LinkedHashMap<String, String>()
    fun scalar(value: FtutterPrefValue): String? = when (value) {
        is FtutterPrefValue.Bool -> value.value.toString()
        is FtutterPrefValue.Number -> value.value
        is FtutterPrefValue.Text -> value.value
        is FtutterPrefValue.Texts, FtutterPrefValue.UnreadableList, FtutterPrefValue.Conflicting -> null
    }
    FTUTTER_BACKUP_SAME_NAME_SETTINGS.forEach { key ->
        prefs[key.removePrefix(FtutterKeys.PREFIX)]?.let(::scalar)?.let { out[key] = it }
    }
    OVERRIDE_COLORS.forEach { name -> prefs["${name}ColorOverride"]?.let(::scalar)?.let { out[FtutterKeys.colorOverride(name)] = it } }
    PLAIN_COLORS.forEach { name -> prefs["${name}Color"]?.let(::scalar)?.let { out[FtutterKeys.colorOverride(name)] = it } }
    val otherForm = HashSet<String>()
    fun texts(name: String): List<String>? = when (val value = prefs[name]) {
        is FtutterPrefValue.Texts -> value.values
        null -> null
        // Counted by its value below.
        FtutterPrefValue.UnreadableList, FtutterPrefValue.Conflicting -> null
        is FtutterPrefValue.Bool, is FtutterPrefValue.Number, is FtutterPrefValue.Text -> null.also { otherForm += name }
    }
    texts("catTBOrderName")?.let {
        out[FtutterKeys.CATALOG_TOOLBAR_ORDER] = encodeFtutterList(mapLabels(it, FtutterCatalogTool.entries, { t -> t.label }, { t -> t.stored }))
    }
    texts("catTBOrderBool")?.let { out[FtutterKeys.CATALOG_TOOLBAR_ENABLED] = encodeFtutterList(it) }
    texts("sureTBOrderName")?.let {
        out[FtutterKeys.THREAD_TOOLBAR_ORDER] = encodeFtutterList(mapLabels(it, FtutterThreadTool.entries, { t -> t.label }, { t -> t.stored }))
    }
    texts("sureTBOrderBool")?.let { out[FtutterKeys.THREAD_TOOLBAR_ENABLED] = encodeFtutterList(it) }
    texts("resuDOrderName")?.let {
        out[FtutterKeys.POST_MENU_ORDER] = encodeFtutterList(mapLabels(it, FtutterPostMenuItem.entries, { t -> t.label }, { t -> t.stored }))
    }
    texts("resuDOrderBool")?.let { out[FtutterKeys.POST_MENU_ENABLED] = encodeFtutterList(it) }
    texts("applyPickupOrderMode")?.let { out[FtutterKeys.PICKUP_ORDER_MODES] = if (it.isEmpty()) FTUTTER_PICKUP_ORDERS_NONE else encodeFtutterList(it) }
    val settingCount = out.size
    var hasDraftAttachment = false
    var skippedBoards = 0
    var skippedThreads = 0
    var skippedDrafts = 0
    var draftConflicts = 0
    val importedDrafts = LinkedHashMap<String, FtutterDraft>()
    fun importedDraft(element: JsonElement): FtutterDraft? {
        if (element !is JsonObject && element !is kotlinx.serialization.json.JsonNull) skippedDrafts++
        if ((element as? JsonObject)?.str("upFile")?.isNotBlank() == true) hasDraftAttachment = true
        return draftOf(element)
    }
    /** Two addresses of one thread can name one draft: the first stays, and another text under the same name is counted. */
    fun keepDraft(key: String, draft: FtutterDraft) {
        val first = importedDrafts.getOrPut(key) { draft }
        if (first != draft) draftConflicts++
    }
    // 非表示：今のものに足す。
    val additions = LinkedHashMap<String, FtutterImportAddition>()
    texts("hihyouji")?.let { hidden ->
        val imported = hidden.map(::ftutterCanonicalThreadUrl)
        val merged = (parseFtutterHiddenThreads(existingPreferences[FtutterKeys.HIDDEN_THREADS]) + imported).distinct()
        out[FtutterKeys.HIDDEN_THREADS] = encodeFtutterList(merged)
        additions[FtutterKeys.HIDDEN_THREADS] = FtutterImportAddition { stored ->
            val read = readFtutterHiddenThreads(stored)
            FtutterImportAdded(read, encodeFtutterList((read.items + imported).distinct()))
        }
    }
    // NG・ピックアップ：1件ずつJSON。今のものに無いものだけ足す。手で登録する時と同じ検査（正規表現が作れるか、照合に
    // 時間がかかりすぎないか等）を通らないものは取り込まない（以前は検査なしで保存し、照合で固まり得た）。
    val importedNg = mutableListOf<FtutterNgRule>()
    var rejectedNg = 0
    // Looked up in a set: a list of thousands of rules was gone through once per rule.
    val known = existingNg.toHashSet()
    var unreadableNg = 0
    texts("NGList").orEmpty().filter { it.isNotBlank() }.forEach { row ->
        ensureActive()
        // Row by row: each row is added, there already, refused or unreadable, and the last two are told.
        val rule = readFtutterNgList(row).items.singleOrNull()
        if (rule == null) { unreadableNg++; return@forEach }
        if (!known.add(rule)) return@forEach
        if (ftutterNgValidationError(rule, emptyList()) != null) rejectedNg++ else importedNg += rule
    }
    if (importedNg.isNotEmpty()) {
        out[FtutterKeys.NG_LIST] = encodeFtutterNgList(existingNg + importedNg)
        val addedNg = importedNg.toList()
        additions[FtutterKeys.NG_LIST] = FtutterImportAddition { stored ->
            val read = readFtutterNgList(stored)
            val storedNow = read.items.toHashSet()
            FtutterImportAdded(read, encodeFtutterNgList(read.items + addedNg.filter { it !in storedNow }))
        }
    }

    // 板：未登録の板を足し、原作のお気に入りは星を付ける。
    var nextBoards = boards
    var added = 0
    val totals = linkedMapOf(
        "sureOpenCount" to FtutterKeys.STATS_OPENED, "suretateCount" to FtutterKeys.STATS_CREATED,
        "resuCount" to FtutterKeys.STATS_REPLIED, "soudaneCount" to FtutterKeys.STATS_SOUDANE
    )
    val counts = mutableMapOf<String, Long>()
    val fileBoardIds = LinkedHashSet<String>()
    val fileFavoriteIds = HashSet<String>()
    texts("itaList").orEmpty().forEach { row ->
        val ita = runCatching { looseJson.parseToJsonElement(row) as? JsonObject }.getOrNull()
        val url = ita?.str("url")
        if (ita == null || url == null) {
            skippedBoards++
            return@forEach
        }
        val name = ita.str("name").orEmpty()
        if (ftutterBoardForUrl(nextBoards, url) == null) {
            val grown = com.valoser.futacha.shared.ui.futaber.futaberAddDiscoveredBoards(nextBoards, listOf(name to url))
            if (grown.size > nextBoards.size) {
                added += grown.size - nextBoards.size
                nextBoards = if (ita.bool("favorite") == true) {
                    val newIds = grown.map { it.id }.toSet() - nextBoards.map { it.id }.toSet()
                    grown.map { if (it.id in newIds) it.copy(pinned = true) else it }
                } else grown
            }
        }
        val boardId = ftutterBoardForUrl(nextBoards, url)?.id
        if (boardId == null) skippedBoards++ else {
            fileBoardIds += boardId
            if (ita.bool("favorite") == true) fileFavoriteIds += boardId
        }
        totals.forEach { (original, target) ->
            ita.int(original)?.takeIf { it >= 0 }?.let { count ->
                counts[target] = ((counts[target] ?: 0L) + count).coerceAtMost(Int.MAX_VALUE.toLong())
            }
        }
        ita["kakikomiData"]?.let(::importedDraft)?.let { draft ->
            val board = ftutterBoardForUrl(nextBoards, url)
            if (board == null) skippedDrafts++ else keepDraft(ftutterDraftKey(FtutterPostTarget.Create(board.id), board.url), draft)
        }
    }

    counts.forEach { (key, value) -> out[key] = value.toString() }
    val openBoardUrl = (prefs["openingCatalogUrl"] as? FtutterPrefValue.Text)?.value?.let { url -> ftutterBoardForUrl(nextBoards, url)?.url }
    // 履歴・既読・保護・マーク・返信の下書き：スレッドのデータ（キー＝スレのURL）から。
    val history = mutableListOf<ThreadHistoryEntry>()
    val readCounts = parseFtutterReadCounts(existingPreferences[FtutterKeys.READ_COUNTS]).toMutableMap()
    val fileReadCounts = LinkedHashMap<String, Int>()
    val fileProtected = LinkedHashSet<String>()
    val marks = mutableListOf<Pair<String, String>>()
    val historyUrls = texts("rirekiUrlList").orEmpty()
    historyUrls.forEachIndexed { order, rawUrl ->
        ensureActive()
        val data = (prefs[rawUrl] as? FtutterPrefValue.Text)?.value?.let {
            runCatching { looseJson.parseToJsonElement(it) as? JsonObject }.getOrNull()
        }
        val url = ftutterCanonicalThreadUrl(rawUrl)
        val board = ftutterBoardForUrl(nextBoards, url)
        val threadId = ftutterThreadIdFromUrl(url)
        if (data == null || board == null || threadId == null) {
            skippedThreads++
            if (data?.get("kakikomiData")?.let(::importedDraft) != null) skippedDrafts++
            return@forEachIndexed
        }
        val posts = (data["resuList"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        history += ThreadHistoryEntry(
            threadId = threadId,
            boardId = board.id,
            title = data.str("title").orEmpty(),
            titleImageUrl = posts.firstOrNull()?.str("fileThumbUrl").orEmpty(),
            boardName = board.name,
            boardUrl = url,
            lastVisitedEpochMillis = now - order,
            replyCount = maxOf(posts.size, (data.int("resuSuu") ?: 0) + 1),
            isAutoRefreshDisabled = data.bool("sureOti") == true
        )
        data.int("kokomade")?.takeIf { it >= 0 }?.let {
            fileReadCounts[url] = maxOf(fileReadCounts[url] ?: 0, it)
            readCounts[url] = maxOf(readCounts[url] ?: 0, it)
        }
        if (data.bool("protected") == true) fileProtected += url
        posts.filter { it.int("marked") == 1 }.mapNotNull { it.int("no")?.toString() }.forEach { marks += url to it }
        data["kakikomiData"]?.let(::importedDraft)?.let { draft ->
            keepDraft(ftutterDraftKey(FtutterPostTarget.Reply(board.id, threadId), board.url), draft)
        }
    }
    if (history.isNotEmpty()) {
        // 取り込んだスレは履歴の上に並ぶので、その既読件数を先に残す（監査L14：今の記録の後ろに足していたので、今の記録が多いと
        // 上限で取り込んだ分が捨てられた）。
        val importedUrls = history.mapTo(LinkedHashSet()) { it.boardUrl }
        val ordered = readCounts.entries.sortedBy { if (it.key in importedUrls) 0 else 1 }
        // 次の書き込みと同じ規則（字数・今のタブと保護したスレを先に）で収め、取り込んだ分が次の書き込みで減らないようにする（L129）。
        out[FtutterKeys.READ_COUNTS] = encodeFtutterReadCounts(ftutterTrimReadCounts(ordered.associate { it.key to it.value },
            importedUrls + ftutterReadRecordsToKeep(existingPreferences)))
    }
    // タブ：今のタブの前に、原作のタブを（重複を除いて）入れる。取り込んだ履歴は今の履歴より上に並ぶので、履歴の保存数の
    // 上限は今のタブから隠れる（共有タブは閉じない、計画B7a）。後で黙って隠さず、ここで上限に合わせ、隠れる数を確認の文に出す（L132）。
    // 今のタブは数を見せるためだけに使う。計画が持つのはファイルのタブだけ（確認の間に閉じたタブを戻さない）。
    var tabCounts: FtutterImportTabCounts? = null
    var fileTabs = emptyList<String>()
    texts("tabs")?.map(::ftutterCanonicalThreadUrl)?.takeIf { it.isNotEmpty() }?.let { tabs ->
        val current = parseFtutterTabs(existingPreferences).urls
        val merged = (tabs + current).distinct()
        val order = (history.map { ftutterCanonicalThreadUrl(it.boardUrl) } + tabs + existingHistoryOrder + current).distinct()
        val limit = ftutterHistoryLimit(existingPreferences + out)
        val keep = listOfNotNull(existingPreferences[FtutterKeys.OPENING], (prefs["opening"] as? FtutterPrefValue.Text)?.value)
            .filter { it.isNotBlank() }.mapTo(HashSet(), ::ftutterCanonicalThreadUrl)
        val kept = ftutterLimitTabs(merged, order, parseFtutterProtected(existingPreferences) + fileProtected, limit, keep, dropMissing = false)
        val keptUrls = kept.toHashSet()
        fileTabs = tabs.distinct().filter { it in keptUrls }
        tabCounts = FtutterImportTabCounts(imported = tabs.distinct().size, current = current.size, merged = merged.size,
            closed = merged.size - kept.size, limit = limit)
    }
    val opening = (prefs["opening"] as? FtutterPrefValue.Text)?.value?.let(::ftutterCanonicalThreadUrl)?.takeIf { it in fileTabs }
    val limitations = linkedSetOf<String>()
    fun hasValue(key: String): Boolean = prefs[key]?.let {
        when (it) {
            is FtutterPrefValue.Text -> it.value.isNotBlank()
            is FtutterPrefValue.Texts -> it.values.isNotEmpty()
            else -> true
        }
    } == true
    mapOf(
        "userFontPath" to "フォントのファイル（デザイン→カスタムフォントから再選択）",
        "savePath" to "画像の保存先（保存先・キャッシュから再選択）",
        "savePathList" to "画像の保存先（保存先・キャッシュから再選択）"
    ).forEach { (key, label) -> if (hasValue(key)) limitations += label }
    // Preserve source paths as recovery information; a copied URI does not confer the source app's grant.
    listOf("userFontPath", "savePath").forEach { key -> prefs[key]?.let(::scalar)?.let { out[FtutterKeys.PREFIX + "import." + key] = it } }
    texts("savePathList")?.let { out[FtutterKeys.PREFIX + "import.savePathList"] = encodeFtutterList(it) }
    // What was chosen when importing: once the user chooses another one, the notice about the original goes away (L19).
    if (FtutterKeys.PREFIX + "import.savePath" in out || FtutterKeys.PREFIX + "import.savePathList" in out) {
        out[FTUTTER_IMPORT_SAVE_PATH_CHOSEN] = existingPreferences[FTUTTER_SHARED_DESTINATION_KEY].orEmpty()
    }
    if (FtutterKeys.PREFIX + "import.userFontPath" in out) {
        out[FTUTTER_IMPORT_FONT_CHOSEN] = existingPreferences[com.valoser.futacha.shared.ui.futaber.FUTABER_CUSTOM_FONT_PREFERENCE_KEY].orEmpty()
    }
    if (hasDraftAttachment) limitations += "下書きの添付ファイル（本文は取り込みます）"
    val draftImport = importedDrafts.takeIf { it.isNotEmpty() }?.let {
        ftutterMergeImportedDrafts(existingPreferences[FtutterKeys.DRAFTS], it, draftConflicts).also { fit -> out[FtutterKeys.DRAFTS] = fit.encoded }
    }
    return FtutterBackupPlan(
        preferences = out,
        importedBoards = nextBoards.filter { it.id in fileBoardIds }.map { it.copy(pinned = it.id in fileFavoriteIds) },
        importedTabs = FtutterImportedTabs(fileTabs, fileProtected, opening),
        openBoardUrl = openBoardUrl,
        skipped = FtutterImportSkipped(
            skippedBoards, skippedThreads, skippedDrafts, unreadableNg,
            lists = prefs.values.count { it == FtutterPrefValue.UnreadableList } + otherForm.size,
            conflicts = prefs.values.count { it == FtutterPrefValue.Conflicting }),
        addedBoards = added, history = history, importedReadCounts = fileReadCounts, marks = marks, ngCount = importedNg.size, settingCount = settingCount,
        rejectedNg = rejectedNg, limitations = limitations.toList(), cookieHeader = (prefs["cookie"] as? FtutterPrefValue.Text)?.value,
        importedDrafts = importedDrafts, draftConflicts = draftConflicts, draftImport = draftImport, tabCounts = tabCounts, additions = additions,
    )
}

/** 取り込むタブの内訳（L132）。[closed] は履歴の保存数 [limit] を超えてこのモードに出なくなる数（保護したタブは数えない）。 */
internal data class FtutterImportTabCounts(val imported: Int, val current: Int, val merged: Int, val closed: Int, val limit: Int) {
    val summary: String
        get() = buildString {
            append("タブ：取り込み ${imported}件")
            val details = listOfNotNull(
                "今のタブ ${current}件と合わせて ${merged}件".takeIf { current > 0 },
                "履歴の保存数 ${limit} を超える古いタブ ${closed}件はこのモードに表示されません".takeIf { closed > 0 }
            )
            if (details.isNotEmpty()) append("（${details.joinToString("。")}）")
        }
}

internal val FTUTTER_SHARED_DESTINATION_KEY = com.valoser.futacha.shared.classic.classicPreferenceStorageKey("storage", "dummyDownloadDir")
internal val FTUTTER_IMPORT_SAVE_PATH_CHOSEN = FtutterKeys.PREFIX + "import.savePathChosen"
internal val FTUTTER_IMPORT_FONT_CHOSEN = FtutterKeys.PREFIX + "import.userFontPathChosen"

/**
 * Whether the notice about an imported original (save location or font) still applies (L19): it does until another one
 * is chosen. An import made before the choice was recorded keeps its notice until it is dismissed.
 */
internal fun ftutterImportNoticePending(original: String?, chosenAtImport: String?, current: String?): Boolean =
    !original.isNullOrBlank() && (chosenAtImport == null || current.orEmpty() == chosenAtImport)

private fun draftOf(element: JsonElement): FtutterDraft? {
    val obj = element as? JsonObject ?: return null
    val draft = FtutterDraft(
        title = obj.str("title").orEmpty(), name = obj.str("name").orEmpty(),
        mail = obj.str("mail").orEmpty(), comment = obj.str("comment").orEmpty(),
        sourceAttachmentPath = obj.str("upFile").orEmpty()
    )
    return draft.takeIf { !it.isEmpty }
}

/**
 * The read counts an import writes: the file's own ([imported]), then every other count as stored now (re-audit L28),
 * within the import's limit. A thread in both keeps the larger (external review 12-07: a thread read further while the
 * import was being confirmed went back). Nothing of what was stored when the file was read is written: a count reset
 * since came back from it. When not all fit, the threads in [keepFirst] (the imported ones, the open tabs, the protected
 * ones) stay, as in every other write.
 */
internal fun ftutterMergeImportedReadCounts(
    imported: Map<String, Int>, stored: String?, keepFirst: Set<String>
): String {
    val merged = LinkedHashMap(imported)
    parseFtutterReadCounts(stored).forEach { (url, count) ->
        val planned = merged[url]
        if (planned == null || count > planned) merged[url] = count
    }
    return encodeFtutterReadCounts(ftutterTrimReadCounts(merged, imported.keys + keepFirst))
}
