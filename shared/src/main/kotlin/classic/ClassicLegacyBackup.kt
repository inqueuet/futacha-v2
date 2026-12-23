package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.decodeBase64Lenient
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.valoser.futacha.shared.network.url.decodeURLQueryComponent
import com.valoser.futacha.shared.site.canonicalizeBoardUrl

/**
 * Where a legacy word applies, as keyword.cfg wrote it. Every reading decides it, with no default: all boards only when
 * the file says `allboard` (or the list has no board at all), one board when the value reads as a board URL, and
 * [Unreadable] otherwise (missing, empty, or not a board), which is never all boards. Before, a value that could not
 * be read became null, the same null as `allboard`, and its rule was put on every board.
 */
sealed interface ClassicLegacyBoardScope {
    data object AllBoards : ClassicLegacyBoardScope
    data class Board(val canonicalUrl: String) : ClassicLegacyBoardScope
    data class Unreadable(val raw: String?) : ClassicLegacyBoardScope
}

/** A word from the original Android viewer's keyword.cfg export. */
data class ClassicLegacyScopedWord(
    val scope: ClassicLegacyBoardScope,
    val word: String,
    /** reference app 18-20 writes "1" as the third value of a regular-expression word. */
    val isRegex: Boolean = false
)

data class ClassicLegacyBoardRecord(
    val name: String,
    val canonicalUrl: String,
    val originalUrl: String,
    val sortOrder: Int
)

/**
 * The original reference app used Base64(JSON) and kept board-scoped catalog rules as
 * `[boardUrl, word]`. Thread rules were split into global strings and
 * board-scoped arrays. Keep this model independent of the current database so
 * it can be validated before anything is persisted.
 */
data class ClassicLegacyBackupData(
    val fileType: String,
    val boards: List<ClassicLegacyBoardRecord> = emptyList(),
    val catalogWatchWords: List<ClassicLegacyScopedWord> = emptyList(),
    val catalogNgWords: List<ClassicLegacyScopedWord> = emptyList(),
    val threadNgHeaders: List<ClassicLegacyScopedWord> = emptyList(),
    val threadNgWords: List<ClassicLegacyScopedWord> = emptyList(),
    val preferences: Map<String, String> = emptyMap(),
    /** reference app's global catalog sort, migrated into every restored board. */
    val catalogSort: ClassicCatalogSort? = null,
    /** Toolbar order/visibility stored in setting.cfg's four database snapshots. */
    val toolbars: Map<ClassicToolbarSurface, List<ClassicToolbarItem>> = emptyMap(),
    /**
     * The old app's names (a setting, or a list such as arrCatalogExtractList, once per unreadable entry) whose value
     * is not one this app allows: not taken, and told. A list that is there and unreadable is not "an empty list".
     */
    val refusedSettings: List<String> = emptyList(),
)

private const val LEGACY_KEYWORD_TYPE = "keyword"
private const val LEGACY_SETTING_TYPE = "setting"
internal const val MAX_COMPAT_LEGACY_BACKUP_BYTES = 2 * 1024 * 1024

/** Decode either the old Base64 wrapper or a plain JSON file used by tests/tools. */
fun decodeCompatLegacyBackup(raw: String): ClassicLegacyBackupData {
    val normalized = raw.trim()
    require(normalized.encodeToByteArray().size <= MAX_COMPAT_LEGACY_BACKUP_BYTES) {
        "旧版バックアップが大きすぎます"
    }
    val jsonText = if (normalized.startsWith("{")) {
        normalized
    } else {
        decodeCompatLegacyBase64(normalized)
    }
    require(jsonText.encodeToByteArray().size <= MAX_COMPAT_LEGACY_BACKUP_BYTES) {
        "旧版バックアップが大きすぎます"
    }
    val root = kotlinx.serialization.json.Json.parseToJsonElement(jsonText).jsonObject
    val fileType = root.string("strFileType") ?: root.string("type")
        ?: error("旧版バックアップの種類を判定できません")
    return when (fileType.lowercase()) {
        LEGACY_KEYWORD_TYPE -> parseLegacyKeywordBackup(root)
        LEGACY_SETTING_TYPE -> parseLegacySettingBackup(root)
        else -> error("対応していない旧版バックアップです: $fileType")
    }
}

private fun decodeCompatLegacyBase64(raw: String): String =
    decodeBase64Lenient(raw.filterNot(Char::isWhitespace))?.decodeToString() ?: error("旧版バックアップのBase64を読めません")

private fun parseLegacyKeywordBackup(root: JsonObject): ClassicLegacyBackupData {
    val refused = mutableListOf<String>()
    fun catalog(key: String): List<ClassicLegacyScopedWord> = root.array(key, refused).mapNotNull { item ->
        val pair = item as? JsonArray ?: return@mapNotNull null.also { refused += key }
        val board = legacyBoardScope(pair.stringAt(0)?.decodeLegacyComponent())
        val word = pair.stringAt(1)?.decodeLegacyComponent().orEmpty().trim()
        word.takeIf { it.isNotBlank() }?.let { ClassicLegacyScopedWord(board, it, pair.stringAt(2) == "1") }
    }

    fun thread(key: String, scopedKey: String): List<ClassicLegacyScopedWord> = buildList {
        root.array(key, refused).forEach { item ->
            if (item !is JsonPrimitive || item is JsonNull) refused += key
            item.stringValue()?.decodeLegacyComponent()?.trim()
                ?.takeIf(String::isNotBlank)
                ?.let { add(ClassicLegacyScopedWord(ClassicLegacyBoardScope.AllBoards, it)) }
        }
        root.array(scopedKey, refused).forEach { item ->
            val pair = item as? JsonArray ?: return@forEach.also { refused += scopedKey }
            val word = pair.stringAt(0)?.decodeLegacyComponent().orEmpty().trim()
            val board = legacyBoardScope(pair.stringAt(1)?.decodeLegacyComponent())
            word.takeIf(String::isNotBlank)?.let { add(ClassicLegacyScopedWord(board, it, pair.stringAt(2) == "1")) }
        }
    }

    return ClassicLegacyBackupData(
        fileType = LEGACY_KEYWORD_TYPE,
        catalogWatchWords = catalog("arrCatalogExtractList"),
        catalogNgWords = catalog("arrCatalogIgnoreList"),
        threadNgHeaders = thread("arrThreadRefuseList", "arrThreadRefuseOnlyList"),
        threadNgWords = thread("arrThreadIgnoreList", "arrThreadIgnoreOnlyList"),
        refusedSettings = refused,
    )
}

/**
 * Map the stable, non-sensitive settings that have a direct compatibility
 * equivalent. Unknown fields are intentionally ignored because old setting.cfg
 * contains database/cache paths that must not be copied blindly. In particular,
 * Android document-provider paths, the posting-cookie timestamp/expiry and the
 * source reference app version are device/session metadata rather than portable settings.
 * Board limit/favorite slots are also omitted: the final reference app never consumes the
 * board favorite in UI, while this app probes thread existence directly instead
 * of estimating it from the historical board limit.
 */
private fun parseLegacySettingBackup(root: JsonObject): ClassicLegacyBackupData {
    val refused = mutableListOf<String>()
    val boards = root.array("arrBoardList", refused).mapNotNull { item ->
        val values = item as? JsonArray ?: return@mapNotNull null.also { refused += "arrBoardList" }
        val name = values.stringAt(0)?.decodeLegacyComponent()?.trim().orEmpty()
        val originalUrl = values.stringAt(1)?.decodeLegacyComponent()
            ?.replace("http://", "https://")
            ?.trim()
            .orEmpty()
        val canonicalUrl = canonicalizeBoardUrl(originalUrl)?.takeIf { it.length <= 500 }
            ?: return@mapNotNull null.also { refused += "arrBoardList" }
        ClassicLegacyBoardRecord(
            name = name.ifBlank { canonicalUrl },
            canonicalUrl = canonicalUrl,
            originalUrl = canonicalUrl,
            // reference app's recoverBoradData resets corrupt orders above 200 to zero.
            // Negative values are equally unusable as a Compose list order.
            sortOrder = values.stringAt(4)?.toIntOrNull()
                ?.takeIf { it in 0..200 } ?: 0
        )
    }.distinctBy(ClassicLegacyBoardRecord::canonicalUrl)
    val toolbars = buildMap {
        fun decodeToolbar(arrayKey: String, surface: ClassicToolbarSurface) {
            val masterKeys = classicToolbarMaster(surface).mapTo(mutableSetOf()) { it.key }
            val decoded = root.array(arrayKey, refused).mapNotNull { item ->
                val values = item as? JsonArray ?: return@mapNotNull null.also { refused += arrayKey }
                val key = values.stringAt(0)?.trim()?.let { rawKey ->
                    if (surface == ClassicToolbarSurface.VIEWER) {
                        when (rawKey) {
                            "previous" -> "left"
                            "next" -> "right"
                            else -> rawKey
                        }
                    } else rawKey
                }?.takeIf { it in masterKeys }
                    ?: return@mapNotNull null
                val state = values.stringAt(1)?.toIntOrNull() ?: return@mapNotNull null.also { refused += arrayKey }
                val active = state == 1
                // 18-20 writes 2 for 「非表示」 on the thread toolbar.
                val hidden = state == 2 && classicToolbarOffersHidden(surface)
                // reference app maps corrupt values above 20 back to zero before updating
                // its toolbar database. Negative values are equally unusable here.
                val position = values.stringAt(2)?.toIntOrNull()
                    ?.takeIf { it in 0..20 } ?: 0
                ClassicToolbarItem(key = key, position = position, active = active, hidden = hidden)
            }
            if (decoded.isNotEmpty()) {
                put(surface, reconcileCompatToolbar(surface, decoded))
            }
        }
        decodeToolbar("arrCatalogToolbarList", ClassicToolbarSurface.CATALOG)
        decodeToolbar("arrThreadToolbarList", ClassicToolbarSurface.THREAD)
        decodeToolbar("arrViewerToolbarList", ClassicToolbarSurface.VIEWER)
        decodeToolbar("arrPostToolbarList", ClassicToolbarSurface.POST)
    }
    val preferences = buildMap {
        // Every value of the old app's file goes through its row of LEGACY_SETTINGS: a value that is not one the row
        // allows is refused and told, never made into another (digits picked out of 12.5 made 125, 10.0% made 100%).
        LEGACY_SETTINGS.forEach { setting ->
            // Absent, or null in the file: not set there, so nothing is taken and nothing refused.
            val raw = root[setting.old]?.takeIf { it !is JsonNull } ?: return@forEach
            when (val read = setting.read(raw)) {
                is LegacyRead.Taken -> put(setting.storageKey, read.value)
                LegacyRead.Refused -> refused += setting.old
            }
        }
        legacyImageSearchTargets(root, refused)?.let { targets ->
            put(classicPreferenceStorageKey("image_search", "engines"), targets)
        }
        val networkStatus = listOfNotNull(
            root.string("networkCacheServerCheckDate")?.trim()?.takeIf(String::isNotBlank),
            root.string("networkCacheServerMessage")?.trim()?.takeIf(String::isNotBlank)
        ).joinToString(" - ")
        if (networkStatus.isNotBlank()) put(classicPreferenceStorageKey("network", "cache.status"), networkStatus)
    }
    return ClassicLegacyBackupData(
        fileType = LEGACY_SETTING_TYPE,
        boards = boards,
        preferences = preferences,
        catalogSort = root["catalogSort"]?.takeIf { it !is JsonNull }?.let { raw ->
            when (raw.legacyText()?.trim()) {
                "0" -> ClassicCatalogSort.CATALOG
                "1" -> ClassicCatalogSort.NEW
                "2" -> ClassicCatalogSort.OLD
                "3" -> ClassicCatalogSort.MANY
                "4" -> ClassicCatalogSort.FEW
                else -> null.also { refused += "catalogSort" }
            }
        },
        refusedSettings = refused,
        toolbars = toolbars
    )
}

/**
 * Mirrors ImageSearchTarget.idsFromBackup() from reference app. New backups contain
 * stable IDs; old backups contain four labels plus the separate ascii2d flag.
 * A present empty ID array is meaningful and must restore an empty selection.
 */
private fun legacyImageSearchTargets(root: JsonObject, refused: MutableList<String>): String? {
    val hasSearchFields = root.containsKey("imageSearchTargets") ||
        root.containsKey("customSearchUriMulti") || root.containsKey("commonAscii2dSearch")
    if (!hasSearchFields) return null

    val orderedIds = listOf(
        "google.file", "google.url", "lens.file", "lens.url", "ascii2d.url",
        "tineye.url", "iqdb.file", "iqdb.url", "saucenao.file", "saucenao.url",
        "yandex.file", "yandex.url", "bing.url"
    )
    val directIds = (root["imageSearchTargets"] as? JsonArray)?.mapNotNull { element ->
        element.stringValue()?.trim()?.takeIf { it in orderedIds }
    }
    val selected = if (directIds != null) {
        directIds.toSet()
    } else {
        buildSet {
            // This is the compatibility default inserted by the final reference app
            // while migrating the older label-based search preferences.
            add("lens.file")
            if (root.bool("commonAscii2dSearch") == true) add("ascii2d.url")
            root.array("customSearchUriMulti", refused).mapNotNull(JsonElement::stringValue).forEach { label ->
                when (label) {
                    "TinEye Search" -> add("tineye.url")
                    "IQDB Search" -> add("iqdb.url")
                    "SauceNAO Search" -> add("saucenao.url")
                    "Yandex画像検索" -> add("yandex.url")
                }
            }
        }
    }
    return orderedIds.filter { it in selected }.joinToString("|")
}


/** The scope of one legacy value: [ClassicLegacyBoardScope.AllBoards] only for `allboard`, never for a value not read. */
internal fun legacyBoardScope(raw: String?): ClassicLegacyBoardScope = when {
    raw == null -> ClassicLegacyBoardScope.Unreadable(null)
    raw.trim().equals("allboard", ignoreCase = true) -> ClassicLegacyBoardScope.AllBoards
    else -> canonicalizeBoardUrl(raw.trim())?.let(ClassicLegacyBoardScope::Board) ?: ClassicLegacyBoardScope.Unreadable(raw)
}

private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
private fun JsonObject.bool(key: String): Boolean? = this[key]?.jsonPrimitive?.contentOrNull?.let {
    when (it.lowercase()) {
        "true", "1", "on" -> true
        "false", "0", "off" -> false
        else -> null
    }
}
/**
 * The array under [key]: absent or null is empty (not set in the old app), and anything else that is not an array is
 * refused into [refused] and read as empty. A list never comes back empty for a value that was there and unreadable
 * without saying so.
 */
private fun JsonObject.array(key: String, refused: MutableList<String>): JsonArray = when (val value = this[key]) {
    null, JsonNull -> JsonArray(emptyList())
    is JsonArray -> value
    else -> JsonArray(emptyList()).also { refused += key }
}
private fun JsonArray.stringAt(index: Int): String? = getOrNull(index)?.stringValue()
private fun JsonElement.stringValue(): String? = (this as? JsonPrimitive)?.contentOrNull
private fun String.decodeLegacyComponent(): String = runCatching { decodeURLQueryComponent() }.getOrDefault(this)

/** What one value of the old app's file became: the value to store, or refused. */
internal sealed interface LegacyRead {
    data class Taken(val value: String) : LegacyRead
    data object Refused : LegacyRead
}

/**
 * What one setting of the old app's setting.cfg may hold, and how it is stored here. Each kind takes only the forms it
 * names and refuses everything else: no digits are picked out, nothing is moved into a range, and an unknown choice is
 * never read as a default.
 */
internal sealed interface LegacySettingKind {
    /** true/false, 1/0, on/off; stored as ON/OFF. */
    data object OnOff : LegacySettingKind

    /** Digits only (or with the [suffix] this app stores), within [range]; stored with the [suffix]. */
    data class WholeNumber(val range: IntRange, val suffix: String = "") : LegacySettingKind

    /** One of [choices] (the old app's name, any case, to what is stored); a stored form is taken as itself. */
    data class OneOf(val choices: Map<String, String>) : LegacySettingKind

    /** Free text (a delete key): taken when not blank. */
    data object FreeText : LegacySettingKind
}

/** One setting of the old app's file: its name there, the key it is stored under here, and what it may hold. */
internal class LegacySetting(val old: String, val storageKey: String, val kind: LegacySettingKind) {
    fun read(raw: JsonElement): LegacyRead {
        val text = raw.legacyText()?.trim() ?: return LegacyRead.Refused
        val value = when (kind) {
            LegacySettingKind.OnOff -> when (text.lowercase()) {
                "true", "1", "on" -> "ON"
                "false", "0", "off" -> "OFF"
                else -> null
            }
            is LegacySettingKind.WholeNumber -> {
                val digits = if (kind.suffix.isNotEmpty() && text.endsWith(kind.suffix.trim())) {
                    text.removeSuffix(kind.suffix.trim()).trim()
                } else text
                digits.takeIf { it.isNotEmpty() && it.length <= 9 && it.all { c -> c in '0'..'9' } }
                    ?.toInt()?.takeIf { it in kind.range }?.let { "$it${kind.suffix}" }
            }
            is LegacySettingKind.OneOf -> kind.choices[text.lowercase()] ?: text.takeIf { it in kind.choices.values }
            LegacySettingKind.FreeText -> text.takeIf(String::isNotBlank)
        }
        return value?.let(LegacyRead::Taken) ?: LegacyRead.Refused
    }
}

private fun JsonElement.legacyText(): String? = (this as? JsonPrimitive)?.contentOrNull

/** The old app's cache choices (MB; 131072 is its "unlimited"), as the cache limits here read them. */
private val LEGACY_CACHE_SIZES = LegacySettingKind.OneOf(
    listOf("32", "64", "128", "256", "512", "1024", "2048", "131072").associateWith { it }
)

/** Counts and sizes with no tighter bound known: no negative, no fraction, nothing absurd. */
private val LEGACY_COUNT = 0..9_999

private fun setting(old: String, path: String, key: String, kind: LegacySettingKind) =
    LegacySetting(old, classicPreferenceStorageKey(path, key), kind)

private fun onOff(old: String, path: String, key: String = old) = setting(old, path, key, LegacySettingKind.OnOff)
private fun number(old: String, path: String, key: String = old, range: IntRange = LEGACY_COUNT, suffix: String = "") =
    setting(old, path, key, LegacySettingKind.WholeNumber(range, suffix))
private fun oneOf(old: String, path: String, vararg choices: Pair<String, String>) =
    setting(old, path, old, LegacySettingKind.OneOf(choices.toMap()))

/**
 * Every setting read from the old app's setting.cfg, and only through this table: the key here is the one the app
 * reads ([classicPreferenceStorageKey]; the thread cache limit is stored where the cache size is enforced, not under
 * a key only the settings screen read).
 */
internal val LEGACY_SETTINGS: List<LegacySetting> = listOf(
    oneOf("designTheme", "design", "monochrome" to "mono", "default" to "default", "mono" to "mono",
        "futaba" to "futaba", "blue" to "blue", "pink" to "pink", "black" to "black"),
    onOff("designNavigationBar", "design"),
    oneOf("designLoading", "design", "icon" to "icon", "default" to "default"),
    oneOf("designTabSelectorLocation", "design", "over" to "over", "above" to "above"),
    onOff("designTabSelectorOpened", "design"),
    onOff("controlPostConfirm", "control"),
    onOff("controlTouchScroll", "control"),
    onOff("controlTouchOpenDrawer", "control"),
    onOff("controlThreadCloseBack", "control"),
    onOff("controlViewerSwipeClose", "control"),
    // The reference's setting.cfg writes the values of its arrays.xml (none/screen; none/response/screen/thread;
    // none/menu/ng/del/add: 18-10b, 18-20 and 18-25 alike). The earlier names stay accepted.
    oneOf("controlCatalogVolumeKey", "control", "screen" to "1画面分スクロール", "scroll" to "1画面分スクロール",
        "none" to "何もしない", "nothing" to "何もしない"),
    oneOf("controlThreadVolumeKey", "control", "response" to "1レス分スクロール", "reply" to "1レス分スクロール",
        "screen" to "1画面分スクロール", "scroll" to "1画面分スクロール", "thread" to "スレッドの切り替え",
        "none" to "何もしない", "nothing" to "何もしない"),
    oneOf("controlCatalogLongTap", "control", "nothing" to "何もしない", "none" to "何もしない", "ng" to "NGスレッドに登録",
        "del" to "delを送信する", "add" to "タブに追加する", "tab" to "タブに追加する", "menu" to "選択メニュー"),
    oneOf("controlTabSelectorLongTap", "control", "nothing" to "何もしない", "none" to "何もしない", "check" to "更新の確認",
        "reload" to "再読み込み", "post" to "レスを書き込む", "close" to "スレを閉じる", "menu" to "選択メニュー"),
    oneOf("backgroundThreadExistCheck", "background", "usually" to "usually", "always" to "usually", "常に確認する" to "usually",
        "wifi" to "wifi", "wi-fi回線のみ" to "wifi", "none" to "none", "利用しない" to "none"),
    oneOf("backgroundThreadUpdateCheck", "background", "usually" to "usually", "always" to "usually", "常に確認する" to "usually",
        "wifi" to "wifi", "wi-fi回線のみ" to "wifi", "none" to "none", "利用しない" to "none"),
    setting("commonImageCache", "storage", "commonImageCache", LEGACY_CACHE_SIZES),
    setting("commonThreadCache", "storage", COMMON_THREAD_CACHE_KEY, LEGACY_CACHE_SIZES),
    setting("commonPostDeleteKey", "common", "commonPostDeleteKey", LegacySettingKind.FreeText),
    onOff("catalogFastScroll", "catalog"),
    onOff("catalogPullToRefresh", "catalog"),
    onOff("catalogThumbCrop", "catalog"),
    onOff("catalogEco", "catalog"),
    onOff("catalogMobileEco", "catalog"),
    onOff("catalogGridViewResCountOnThumb", "catalog"),
    onOff("catalogFindThreadDeleted", "catalog"),
    onOff("catalogOpenWithReload", "catalog"),
    onOff("threadPullToRefresh", "thread"),
    onOff("threadFastScroll", "thread"),
    onOff("threadNg", "thread"),
    onOff("threadHideDefaultNameAndSubject", "thread"),
    onOff("threadHeaderQuoteSimple", "thread"),
    onOff("threadAdminDeleteShow", "thread"),
    onOff("viewerWebMSwitchMp4", "viewer"),
    oneOf("viewerPreloadMode", "viewer", "wifi" to "wifi", "wi-fi回線のみ" to "wifi", "none" to "none", "off" to "none",
        "利用しない" to "none", "usually" to "usually", "always" to "usually", "常に確認する" to "usually"),
    oneOf("threadHeaderSoudaneDisplay", "thread", "show" to "通常", "show|right" to "通常(右寄せ)", "simple" to "シンプル",
        "simple|right" to "シンプル(右寄せ)", "hide" to "非表示", "none" to "非表示"),
    oneOf("threadUpsThumbMethod", "thread", "load" to "表示する", "preload" to "表示する(先読み)", "wifi" to "Wi-Fi回線のみ先読み",
        "none" to "表示しない", "hide" to "表示しない", "off" to "表示しない"),
    number("imageNgPhashThreshold", "thread", "threadImageNgPhashThreshold", range = 0..64),
    number("threadFontSize", "thread"),
    number("threadThumbSize", "thread"),
    number("threadUpsThumbSize", "thread"),
    number("threadExtractSoudaneNum", "thread"),
    number("threadExtractQuoteNum", "thread"),
    number("catalogGridViewPortraitClmNum", "catalog"),
    number("catalogGridViewLandscapeClmNum", "catalog"),
    number("catalogGridViewTitleLength", "catalog", suffix = "文字"),
    number("catalogGridViewTitleFontSize", "catalog"),
    number("catalogListViewTitleLength", "catalog", suffix = "文字"),
    number("catalogListViewTitleFontSize", "catalog"),
    number("catalogListViewLineNum", "catalog"),
    number("galleryGridViewPortraitClmNum", "viewer"),
    number("galleryGridViewLandscapeClmNum", "viewer"),
    number("catalogThreadSize", "catalog"),
    number("catalogTitleLength", "catalog"),
    number("delayFewReplies", "catalog"),
    onOff("catalogAppendDropped", "catalog"),
    onOff("catalogReloadScrollTop", "catalog"),
    oneOf("catalogViewMode", "catalog", "0" to "0", "1" to "1"),
    number("autoScrollSpeed", "thread", range = 10..1000, suffix = " ms"),
    number("autoScrollPixel", "thread", range = 1..100, suffix = " px"),
    oneOf("networkImageParallel", "network", "1" to "1", "2" to "2", "3" to "3", "4" to "4", "5" to "5", "6" to "6", "8" to "8"),
    number("commonPrivacyAlpha", "common", COMMON_PRIVACY_ALPHA_KEY, range = 0..100, suffix = "%"),
    onOff("commonPrivacy", "common"),
    onOff("catalogNg", "catalog", "NG機能"),
    // Despite the historical `Bypass` key name, both 参考アプリ set this true when the visible "通信の軽量化" switch is ON and
    // route a thread through the cache server.
    onOff("networkCacheServerBypass", "network", "cache.enabled"),
)
