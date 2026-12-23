package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.decodeStored
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import com.valoser.futacha.shared.site.aimogeBoardOnlyShapeOf
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.storeCanonicalThreadOf
import com.valoser.futacha.shared.mode.ExperienceProfile

/**
 * Portable, deliberately bounded representation of the compatibility profile's
 * user settings.  Thread bodies and media are not included: those are caches,
 * not settings, and must never be overwritten by a settings restore.
 */
@Serializable
data class ClassicToolbarBackup(
    val surface: String,
    val items: List<ClassicToolbarBackupItem>
)

@Serializable
data class ClassicToolbarBackupItem(
    val key: String,
    val position: Int,
    val active: Boolean,
    val hidden: Boolean = false
)

@Serializable
data class ClassicSettingsBackup(
    val schemaVersion: Int = CURRENT_COMPAT_SETTINGS_BACKUP_VERSION,
    val exportedAtEpochMillis: Long,
    val boards: List<ClassicBoard> = emptyList(),
    val tabs: List<ClassicTab> = emptyList(),
    val history: List<ClassicHistoryEntry> = emptyList(),
    val catalogPreferences: List<ClassicCatalogPreference> = emptyList(),
    val preferences: Map<String, String> = emptyMap(),
    val ngRules: List<ClassicNgRule> = emptyList(),
    /**
     * The selected tab and the selectors, the one part a restore replaces rather than adds to. Null keeps the current
     * state: a partial (watch/NG-only) restore, a file written with null, and a file without the field. Absent never
     * means the initial state: a file holding only its export time used to reset the selection.
     */
    val workspace: ClassicWorkspaceRecord? = null,
    val toolbars: List<ClassicToolbarBackup> = emptyList(),
    /** Each mode's marks and order on the backed-up tabs (plan B10). Absent from older files, which restore without marks. */
    val tabViews: List<ClassicSharedTabView> = emptyList(),
    /**
     * The あいもげ boards and what hangs on them (AM-B5), kept apart so an older version skips them and restores the Futaba
     * part as before. Never written when empty, so a Futaba-only file is byte for byte what it was. In memory the lists
     * above hold everything: [encodeCompatSettingsBackup] splits, [decodeCompatSettingsBackup] joins.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val siteBoards: ClassicSiteBoardsBackup? = null,
    /**
     * The addresses of the threads the thread rules of a watch/NG file name (that file has no tabs): see
     * [ClassicWatchNgBackup.ngRuleThreads]. Never written when empty, so other files are byte for byte what they were.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val ngRuleThreads: List<String> = emptyList()
)

/** See [ClassicSettingsBackup.siteBoards]. */
@Serializable
data class ClassicSiteBoardsBackup(
    val boards: List<ClassicBoard> = emptyList(),
    val tabs: List<ClassicTab> = emptyList(),
    val history: List<ClassicHistoryEntry> = emptyList(),
    val tabViews: List<ClassicSharedTabView> = emptyList(),
    val ngRules: List<ClassicNgRule> = emptyList()
)

/** [this] with the あいもげ boards, their tabs, history, tab marks and board / thread NG rules moved to [ClassicSettingsBackup.siteBoards]. */
internal fun ClassicSettingsBackup.withSiteBoardsSplit(): ClassicSettingsBackup {
    val joined = withSiteBoardsJoined()
    val siteBoardKeys = joined.boards.filter { aimogeBoardOnlyShapeOf(it.canonicalUrl) != null }.mapTo(HashSet(), ClassicBoard::key)
    if (siteBoardKeys.isEmpty()) return joined
    val siteTabs = joined.tabs.filter { it.boardKey in siteBoardKeys }
    val siteHistory = joined.history.filter { it.boardKey in siteBoardKeys }
    val siteTabKeys = siteTabs.mapTo(HashSet(), ClassicTab::key)
    val siteScopes = siteBoardKeys + siteTabKeys + (siteTabs.map { it.canonicalUrl } + siteHistory.map { it.canonicalUrl })
        .mapNotNull { runCatching { compatTabKey(it) }.getOrNull() }
    fun isSiteRule(rule: ClassicNgRule) = rule.scopeKey in siteScopes
    return joined.copy(
        boards = joined.boards.filter { it.key !in siteBoardKeys },
        tabs = joined.tabs.filter { it.key !in siteTabKeys },
        history = joined.history.filter { it.boardKey !in siteBoardKeys },
        tabViews = joined.tabViews.filter { it.tabKey !in siteTabKeys },
        ngRules = joined.ngRules.filterNot(::isSiteRule),
        siteBoards = ClassicSiteBoardsBackup(
            boards = joined.boards.filter { it.key in siteBoardKeys },
            tabs = siteTabs,
            history = siteHistory,
            tabViews = joined.tabViews.filter { it.tabKey in siteTabKeys },
            ngRules = joined.ngRules.filter(::isSiteRule)
        )
    )
}

/** [this] with [ClassicSettingsBackup.siteBoards] put back into the lists (the shape the stores restore from). */
internal fun ClassicSettingsBackup.withSiteBoardsJoined(): ClassicSettingsBackup {
    val site = siteBoards ?: return this
    return copy(
        boards = boards + site.boards,
        tabs = tabs + site.tabs,
        history = history + site.history,
        tabViews = tabViews + site.tabViews,
        ngRules = ngRules + site.ngRules,
        siteBoards = null
    )
}

/** A restore refused whole, with words for the person: nothing of the file went in. */
class ClassicRestoreRefusedException(message: String) : IllegalStateException(message)

@Serializable
data class ClassicSettingsBackupImportReport(
    val boardsImported: Int,
    val tabsImported: Int,
    val historyImported: Int,
    val preferencesImported: Int,
    val ngRulesImported: Int,
    val toolbarsImported: Int,
    /** What the file had and the store did not take, told with the result; no default, so every store counts it. */
    val leftOut: ClassicRestoreLeftOut,
)

/** Rows of a restored file that did not go in (a board that is not here, a limit), by kind. */
@Serializable
data class ClassicRestoreLeftOut(
    val tabs: Int,
    val history: Int,
    val boardSettings: Int,
    val ngRules: Int,
    val toolbars: Int,
) {
    /** The words for the person, or null when everything went in. */
    fun told(): String? = listOfNotNull(
        "タブ${tabs}件".takeIf { tabs > 0 },
        "履歴${history}件".takeIf { history > 0 },
        "板ごとの設定${boardSettings}件".takeIf { boardSettings > 0 },
        "NG${ngRules}件".takeIf { ngRules > 0 },
        "ツールバー${toolbars}件".takeIf { toolbars > 0 },
    ).takeIf { it.isNotEmpty() }?.joinToString("、", prefix = "入れなかった物：", postfix = "（今の板一覧に無い板の物か、入る数を超えた物）")
}

/** A backup file that cannot be made, with words for the person. Nothing was written, so it is no write error. */
class ClassicBackupNotMadeException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** One backup file, and the stored rows that no restore would take and so are not in it. */
class SettingsBackupFile(val payload: String, val unrestorableRows: Int) {
    override fun toString(): String = "SettingsBackupFile(${payload.length} chars, unrestorable=$unrestorableRows)"
}

/**
 * How many restored tabs or history entries ([restoredKeys]) are still stored
 * ([keptKeys]) after the normal limits ran. The tab trim keeps the newest by
 * the time each tab was opened, so restored tabs older than the device's own
 * may be trimmed first (P4-4); the report counts what was actually kept.
 */
fun countCompatRestoredKept(restoredKeys: Collection<String>, keptKeys: Set<String>): Int =
    restoredKeys.toSet().count { it in keptKeys }

/** Human-editable companion file for watch words and NG rules only. */
@Serializable
data class ClassicWatchNgBackup(
    val schemaVersion: Int = CURRENT_COMPAT_SETTINGS_BACKUP_VERSION,
    val exportedAtEpochMillis: Long,
    val watchWords: List<String> = emptyList(),
    val ngRules: List<ClassicNgRule> = emptyList(),
    val watchRules: List<ClassicWatchRule>? = null,
    /**
     * The addresses of the threads the thread rules name (their tabs are not in this file). A destination with the
     * thread's board keeps those rules for when the thread is opened there; before, they were dropped. Never written
     * when empty, so a file without thread rules is byte for byte what it was.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val ngRuleThreads: List<String> = emptyList()
)

/**
 * The tab trim never removes favourites or the active tab, so a profile can
 * legitimately hold more than [CLASSIC_SHARED_TAB_LIMIT_DEFAULT] tabs (P4-3). A backup
 * accepts as many as Android reads back (MAX_COMPAT_TAB_READ_ROWS); the byte
 * limit below still bounds the file.
 */
const val MAX_COMPAT_BACKUP_TABS = 1_000
const val MAX_COMPAT_BACKUP_TAB_VIEWS = MAX_COMPAT_BACKUP_TABS * 4
const val CURRENT_COMPAT_SETTINGS_BACKUP_VERSION = 1
/**
 * Room for as many NG rules as can be stored ([MAX_COMPAT_NG_RULES]) of an ordinary length: with 2 MiB, a person with
 * many rules could not make the file at all. A version before this refuses a file over 2 MiB, which it could never make.
 */
const val MAX_COMPAT_SETTINGS_BACKUP_BYTES = 8 * 1024 * 1024
const val CLASSIC_SETTINGS_BACKUP_FILE_NAME = "futacha-compat-settings.json"
const val CLASSIC_WATCH_NG_BACKUP_FILE_NAME = "futacha-compat-watch-ng.json"
const val CLASSIC_WATCH_WORDS_PREFERENCE_KEY = "compat.catalog.監視ワード"

/**
 * Settings that only make sense on the device that wrote them: save folders (a document
 * tree URI, a bookmark or an absolute path) and cache locations. Restoring them on another
 * device or OS overwrote the folder chosen there with one that cannot be opened, so saving,
 * MHT and the saved box failed. Exports leave them out and a restore never applies them,
 * even from an older backup that still carries them.
 */
val CLASSIC_BACKUP_DEVICE_PREFERENCE_KEYS = setOf(
    "compat.storage.dummyDownloadDir",
    "compat.storage.dummyDrawingDir",
    "compat.storage.dummyImageCacheLocation",
    "compat.storage.dummyCatalogImageCacheLocation"
)

/**
 * Post delete keys are passwords for deleting the user's own posts. A backup
 * file can be copied or shared, so exports leave them out; restoring an older
 * backup that still contains one keeps working.
 *
 * Unsent Futaber drafts are the user's unfinished post text; a settings file
 * that gets shared must not carry them, and a restore must not bring back
 * stale ones. The same holds for ふたったー風's own drafts (which also name the
 * attachments kept on this device) and its own delete key: neither is written,
 * and neither comes back from a file written before they were left out.
 *
 * The start lock's failed-attempt counter and remaining cool-down belong to
 * this device and must not be restored from (or leak into) a backup: restoring
 * one would lock the app, and leaving it out of an export would be no loss.
 */
/** ふたったー風's delete key and drafts (FtutterKeys.DELETE_KEY / DRAFTS; spelled out here so compat/ needs no UI). */
private const val CLASSIC_BACKUP_FTUTTER_DELETE_KEY = "compat.ftutter.deleteKey"
private const val CLASSIC_BACKUP_FTUTTER_DRAFTS = "compat.ftutter.drafts"
/** ふたばー風's "ペーストボード" (FutaberPreferenceKeys.PASTEBOARD): its pictures are files of this device, as the drafts'. */
private const val CLASSIC_BACKUP_FUTABER_PASTEBOARD = "compat.futaber.pasteboard"

val CLASSIC_BACKUP_EXCLUDED_PREFERENCE_KEYS = setOf(
    "compat.common.commonPostDeleteKey",
    "compat.lastDeleteKey",
    "compat.futaber.drafts",
    CLASSIC_BACKUP_FUTABER_PASTEBOARD,
    CLASSIC_BACKUP_FTUTTER_DELETE_KEY,
    CLASSIC_BACKUP_FTUTTER_DRAFTS,
    "compat.appLock.attempts"
) + CLASSIC_BACKUP_DEVICE_PREFERENCE_KEYS

private const val CLASSIC_CLOSED_TAB_HISTORY_PREFIX = "compat.closedTabHistory."

/** Where としあき(仮) keeps the history to delete once the close [close] is final, in parts; this device's only, in no backup. */
internal fun classicClosedTabHistoryKey(close: String, part: Int): String = "$CLASSIC_CLOSED_TAB_HISTORY_PREFIX$close.$part"

/** The close a [classicClosedTabHistoryKey] names; null for any other key. */
internal fun classicClosedTabHistoryCloseOf(key: String): String? =
    if (key.startsWith(CLASSIC_CLOSED_TAB_HISTORY_PREFIX)) key.removePrefix(CLASSIC_CLOSED_TAB_HISTORY_PREFIX).substringBefore('.') else null

fun classicBackupExportPreferences(preferences: Map<String, String>): Map<String, String> =
    preferences.filterKeys { it !in CLASSIC_BACKUP_EXCLUDED_PREFERENCE_KEYS && !isClassicUnreadableAsideKey(it) && classicClosedTabHistoryCloseOf(it) == null }

/**
 * ふたばー風's tab strip and ふたったー風's tab bar / protection / opening thread
 * (FutaberPreferenceKeys.TABS, FtutterKeys.TABS / PROTECTED / OPENING). The
 * tab-close reconciliation treats every thread that leaves these lists as
 * closed in all modes, so restoring an older list would close the tabs the user
 * has open now (audit M3, 2026-11-09). The shared tabs themselves are still
 * restored from the backup's own tab list.
 */
val CLASSIC_BACKUP_MODE_TAB_LIST_KEYS = setOf(
    "compat.futaber.tabs",
    "compat.ftutter.tabs",
    "compat.ftutter.protected",
    "compat.ftutter.opening"
)

/** Keys a restore must not apply even when an (older) backup file contains them. */
private val CLASSIC_BACKUP_UNRESTORABLE_PREFERENCE_KEYS =
    CLASSIC_BACKUP_DEVICE_PREFERENCE_KEYS + "compat.futaber.drafts" + "compat.appLock.attempts" +
        // Restoring a lower limit would trim tabs the person has open now without asking (plan Q3).
        CLASSIC_SHARED_TAB_LIMIT_KEY +
        CLASSIC_BACKUP_FTUTTER_DELETE_KEY + CLASSIC_BACKUP_FTUTTER_DRAFTS + CLASSIC_BACKUP_FUTABER_PASTEBOARD +
        CLASSIC_BACKUP_MODE_TAB_LIST_KEYS

fun classicBackupRestorePreferences(preferences: Map<String, String>): Map<String, String> =
    preferences.filterKeys { it !in CLASSIC_BACKUP_UNRESTORABLE_PREFERENCE_KEYS && !isClassicUnreadableAsideKey(it) && classicClosedTabHistoryCloseOf(it) == null }

private val classicSettingsBackupJson = Json {
    encodeDefaults = true
    // Backups written by a newer app version may carry fields this version
    // does not know yet; the bounded validation below still applies.
    ignoreUnknownKeys = true
    explicitNulls = true
}

fun encodeCompatSettingsBackup(backup: ClassicSettingsBackup): String {
    // The limits and the duplicate checks see the Futaba part and the あいもげ part together (AM-B5).
    val joined = backup.withSiteBoardsJoined()
    requireMakeable(joined)
    val encoded = classicSettingsBackupJson.encodeToString(ClassicSettingsBackup.serializer(), joined.withSiteBoardsSplit())
    val fits = encoded.encodeToByteArray().size <= MAX_COMPAT_SETTINGS_BACKUP_BYTES
    // The marks are the only part added by plan B10: they must never make a backup that used to fit fail.
    if (!fits && joined.tabViews.isNotEmpty()) return encodeCompatSettingsBackup(joined.copy(tabViews = emptyList()))
    if (!fits) throw ClassicBackupNotMadeException(BACKUP_TOO_LARGE_NOTICE)
    return encoded
}

private const val BACKUP_TOO_LARGE_NOTICE = "バックアップの内容が多すぎるため、保存できませんでした"

/** [validateCompatSettingsBackup] for a file being made: what stops it is told as that, never as a write error. */
private fun requireMakeable(backup: ClassicSettingsBackup) {
    runCatching { validateCompatSettingsBackup(backup) }.onFailure { failure ->
        throw ClassicBackupNotMadeException("保存できない内容があります：${failure.message.orEmpty()}", failure)
    }
}

fun decodeCompatSettingsBackup(raw: String): ClassicSettingsBackup {
    require(raw.encodeToByteArray().size <= MAX_COMPAT_SETTINGS_BACKUP_BYTES) {
        "バックアップファイルが大きすぎます"
    }
    require("watchWords" !in classicSettingsBackupJson.parseToJsonElement(raw).jsonObject) {
        "監視ワード・NGのファイルです。対応する復元メニューを利用してください"
    }
    requireSettingsBackupContent(classicSettingsBackupJson.parseToJsonElement(raw).jsonObject)
    // Backups written by older versions carry the image hash cache as
    // preferences, often thousands of them; drop it before the size check so
    // such files can still be restored.
    val decoded = classicSettingsBackupJson.decodeStored(ClassicSettingsBackup.serializer(), raw)
        .withSiteBoardsJoined()
        .let { backup ->
            backup.copy(
                preferences = classicBackupRestorePreferences(backup.preferences)
                    .filterKeys { !isCompatImagePhashCacheKey(it) }
            )
        }
    validateCompatSettingsBackup(decoded)
    requireRestorableRows(decoded, decoded.boards.associate { it.key to it.canonicalUrl }::get)
    return decoded
}

/** What is wrong with a row of a file (a history row or a tab), or null when it holds together. */
private fun restoreRowProblem(
    canonicalUrl: String,
    originalUrl: String,
    boardKey: String,
    boardName: String,
    threadNo: String,
    title: String,
    thumbnailUrl: String?,
    counts: List<Int>,
    times: List<Long>,
    boardUrlOf: (String) -> String?,
): String? {
    val thread = storeCanonicalThreadOf(canonicalUrl)
    return when {
        thread == null || thread.canonicalUrl != canonicalUrl -> "スレのURL"
        storeCanonicalThreadOf(originalUrl)?.canonicalUrl != canonicalUrl -> "元のURL"
        threadNo != thread.threadId -> "スレ番号"
        boardUrlOf(boardKey)?.let { it != thread.canonicalBoardUrl } == true -> "板"
        counts.any { it < 0 } -> "数"
        times.any { it < 0 } -> "時刻"
        boardKey.length !in 1..MAX_RESTORE_ROW_KEY_CHARS || boardName.length > MAX_RESTORE_ROW_TEXT_CHARS ||
            title.length > MAX_RESTORE_ROW_TEXT_CHARS || (thumbnailUrl?.length ?: 0) > MAX_RESTORE_ROW_URL_CHARS -> "長さ"
        else -> null
    }
}

private const val MAX_RESTORE_ROW_KEY_CHARS = 200
private const val MAX_RESTORE_ROW_TEXT_CHARS = MAX_COMPAT_PREFERENCE_VALUE_CHARS
private const val MAX_RESTORE_ROW_URL_CHARS = 8_192

/**
 * Every history row and tab of a file holds together before anything is written: its thread address is a thread's
 * canonical one (Futaba, or あいもげ), the original address leads to the same thread, the number is that thread's, the board
 * is that thread's board (when [boardUrlOf] knows the key), a tab's key is its thread's, and no count or time is
 * negative. One that does not refuses the whole file (a part is never taken). An export leaves such a stored row out
 * ([withoutUnrestorableRows]): an older one neither stops the backup from being saved nor the file from being restored.
 */
fun requireRestorableRows(backup: ClassicSettingsBackup, boardUrlOf: (String) -> String?) {
    val badHistory = backup.history.mapNotNull { row -> historyRowProblem(row, boardUrlOf) }
    require(badHistory.isEmpty()) { "バックアップの履歴に読めない行があります（${badHistory.size}件：${badHistory.distinct().joinToString("、")}）" }
    val badTabs = backup.tabs.mapNotNull { tab -> tabRowProblem(tab, boardUrlOf) }
    require(badTabs.isEmpty()) { "バックアップのタブに読めない行があります（${badTabs.size}件：${badTabs.distinct().joinToString("、")}）" }
}

private fun historyRowProblem(row: ClassicHistoryEntry, boardUrlOf: (String) -> String?): String? =
    restoreRowProblem(row.canonicalUrl, row.originalUrl, row.boardKey, row.boardName, row.threadNo, row.title, row.thumbnailUrl,
        listOf(row.replyCount), listOf(row.contentUpdatedAtEpochMillis, row.lastVisitedEpochMillis), boardUrlOf)

private fun tabRowProblem(tab: ClassicTab, boardUrlOf: (String) -> String?): String? =
    if (tab.key != compatTabKey(tab.canonicalUrl)) "タブのキー" else
        restoreRowProblem(tab.canonicalUrl, tab.originalUrl, tab.boardKey, tab.boardName, tab.threadNo, tab.title, tab.thumbnailUrl,
            listOf(tab.replyCount, tab.checkedReplyCount), listOf(tab.insertedAtEpochMillis, tab.contentUpdatedAtEpochMillis), boardUrlOf)

/** [this] without the stored rows [requireRestorableRows] would refuse the whole file for, and how many they were. */
fun ClassicSettingsBackup.withoutUnrestorableRows(): Pair<ClassicSettingsBackup, Int> {
    val boardUrlOf = boards.associate { it.key to it.canonicalUrl }::get
    val goodHistory = history.filter { historyRowProblem(it, boardUrlOf) == null }
    val goodTabs = tabs.filter { tabRowProblem(it, boardUrlOf) == null }
    val left = (history.size - goodHistory.size) + (tabs.size - goodTabs.size)
    if (left == 0) return this to 0
    return copy(history = goodHistory, tabs = goodTabs, tabViews = classicBackupTabViews(tabViews, goodTabs)) to left
}

fun encodeCompatWatchNgBackup(backup: ClassicSettingsBackup): String {
    requireMakeable(backup)
    val words = backup.preferences[CLASSIC_WATCH_WORDS_PREFERENCE_KEY]
        .orEmpty()
        .lineSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .toList()
    if (words.size > 10_000) throw ClassicBackupNotMadeException("監視ワードが多すぎるため、保存できませんでした")
    val encoded = classicSettingsBackupJson.encodeToString(
        ClassicWatchNgBackup.serializer(),
        ClassicWatchNgBackup(
            exportedAtEpochMillis = backup.exportedAtEpochMillis,
            watchWords = words,
            ngRules = backup.ngRules,
            // Stored and unreadable is refused here, before the file is written: it was exported as an empty list, which
            // the restore then took as "no rules".
            watchRules = if (CLASSIC_WATCH_RULES_KEY in backup.preferences) {
                when (val stored = readStoredWatchRules(backup.preferences)) {
                    is StoredWatchRules.Read -> stored.rules
                    StoredWatchRules.Unreadable -> throw ClassicBackupNotMadeException(UNREADABLE_WATCH_RULES_NOTICE)
                }
            } else null,
            ngRuleThreads = backup.ngRuleThreads
        )
    )
    if (encoded.encodeToByteArray().size > MAX_COMPAT_SETTINGS_BACKUP_BYTES) throw ClassicBackupNotMadeException(BACKUP_TOO_LARGE_NOTICE)
    return encoded
}

fun decodeCompatWatchNgBackup(raw: String): ClassicSettingsBackup {
    require(raw.encodeToByteArray().size <= MAX_COMPAT_SETTINGS_BACKUP_BYTES) {
        "バックアップファイルが大きすぎます"
    }
    require("watchWords" in classicSettingsBackupJson.parseToJsonElement(raw).jsonObject) {
        "監視ワード・NGのバックアップではありません"
    }
    val decoded = classicSettingsBackupJson.decodeStored(ClassicWatchNgBackup.serializer(), raw)
    require(decoded.schemaVersion == CURRENT_COMPAT_SETTINGS_BACKUP_VERSION) {
        "対応していないバックアップ形式です"
    }
    require(decoded.watchWords.size <= 10_000) { "監視ワードが多すぎます" }
    decoded.watchWords.forEach { word ->
        require(word.length <= MAX_COMPAT_PREFERENCE_VALUE_CHARS) { "監視ワードが長すぎます" }
    }
    require(decoded.ngRules.size <= MAX_COMPAT_NG_RULES) { "NG項目が多すぎます" }
    decoded.ngRules.forEach(::requireValidCompatNgRule)
    require(decoded.ngRuleThreads.size <= MAX_COMPAT_NG_RULES) { "NGのスレが多すぎます" }
    require(decoded.ngRuleThreads.all { storeCanonicalThreadOf(it)?.canonicalUrl == it }) { "NGのスレのURLが不正です" }
    val normalizedWatchWords = decoded.watchWords
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .joinToString("\n")
    require(normalizedWatchWords.length <= MAX_COMPAT_PREFERENCE_VALUE_CHARS) {
        "監視ワードが多すぎます"
    }
    return ClassicSettingsBackup(
        exportedAtEpochMillis = decoded.exportedAtEpochMillis,
        preferences = mapOf(
            CLASSIC_WATCH_WORDS_PREFERENCE_KEY to normalizedWatchWords
        ) + (decoded.watchRules?.let { rules ->
            // Same compact encoding and limits as saving: the backup file's
            // verbose form (defaults and nulls written out) must not count.
            mapOf(CLASSIC_WATCH_RULES_KEY to encodeValidCompatWatchRules(rules))
        } ?: emptyMap()),
        ngRules = decoded.ngRules,
        workspace = null,
        ngRuleThreads = decoded.ngRuleThreads
    )
}

/** The tab keys of [threads] whose board is one of [boardKeys]: the thread rules for them are kept. */
fun classicNgRuleThreadTabKeys(threads: List<String>, boardKeys: Set<String>): Set<String> =
    threads.mapNotNullTo(HashSet()) { url ->
        storeCanonicalThreadOf(url)?.takeIf { it.canonicalUrl == url && compatBoardKey(it.canonicalBoardUrl) in boardKeys }
            ?.let { compatTabKey(it.canonicalUrl) }
    }

/**
 * The parts of a settings file a restore takes something from. A file with none of them (an export time alone, say)
 * restores nothing and is refused, instead of being restored as "no change" or as the initial state.
 */
internal val SETTINGS_BACKUP_CONTENT_KEYS = listOf(
    "boards", "tabs", "history", "catalogPreferences", "preferences", "ngRules", "workspace", "toolbars", "tabViews", "siteBoards",
)

/**
 * The fields of the workspace every version of the file writes (with explicit nulls). A workspace missing one is an
 * incomplete file, not a selection to apply. A field added later is not required here (older files lack it).
 */
internal val SETTINGS_BACKUP_WORKSPACE_KEYS = listOf(
    "activeTabKey", "catalogHostBoardKey", "mainSelectorOpen", "catalogSelectorOpen", "threadSelectorOpen",
    "selectorPresentation", "generation",
)

private fun requireSettingsBackupContent(file: JsonObject) {
    require(SETTINGS_BACKUP_CONTENT_KEYS.any { it in file }) { "バックアップに復元できる内容がありません" }
    when (val workspace = file["workspace"]) {
        null, JsonNull -> Unit
        is JsonObject -> require(SETTINGS_BACKUP_WORKSPACE_KEYS.all { it in workspace }) { "バックアップのタブの選択の記録が不完全です" }
        else -> throw IllegalArgumentException("バックアップのタブの選択の記録が不正です")
    }
}

/** The two backup files the person saves on their own: settings, and watch words with NG. */
enum class SettingsBackupPart { SETTINGS, WATCH_AND_NG }

/**
 * The file of [part], taken out of [all] (the store's data, not yet encoded) before any size is checked: only the
 * part's own size counts. Both used to be split from the whole store encoded once under the size limit, so a large
 * part of the other file (watch results, say) stopped both, and dropped the tab marks first.
 */
fun encodeSettingsBackupPart(all: ClassicSettingsBackup, part: SettingsBackupPart): SettingsBackupFile {
    val (restorable, left) = all.withoutUnrestorableRows()
    return when (part) {
        SettingsBackupPart.SETTINGS -> SettingsBackupFile(encodeCompatSettingsBackup(restorable.settingsOnly()), left)
        // The file of the words holds no tab and no history row, so none is missing from it.
        SettingsBackupPart.WATCH_AND_NG -> SettingsBackupFile(encodeCompatWatchNgBackup(restorable.watchAndNgOnly()), 0)
    }
}

/**
 * Keep the two user-facing backup rows physically independent.  The settings
 * file deliberately excludes watch/NG data so it can be restored without
 * replacing a hand-maintained keyword list.
 */
fun ClassicSettingsBackup.settingsOnly(): ClassicSettingsBackup = copy(
    preferences = preferences.filterKeys {
        it != CLASSIC_WATCH_WORDS_PREFERENCE_KEY && it != CLASSIC_WATCH_RULES_KEY &&
            !it.startsWith("compat.watcher.result.") && !it.startsWith(WATCH_WORD_MATCH_RESULT_PREFIX) &&
            !isCompatImagePhashCacheKey(it)
    },
    ngRules = emptyList()
)

/**
 * A compact, editable keyword file. Board/tab records are intentionally not
 * included: importing words must never add or overwrite navigation state.
 * Board-scoped rules are accepted when the same board already exists on the
 * destination device, just like the legacy keyword.cfg import.
 */
fun ClassicSettingsBackup.watchAndNgOnly(): ClassicSettingsBackup = ClassicSettingsBackup(
    schemaVersion = schemaVersion,
    exportedAtEpochMillis = exportedAtEpochMillis,
    preferences = preferences.filterKeys { it == CLASSIC_WATCH_WORDS_PREFERENCE_KEY || it == CLASSIC_WATCH_RULES_KEY },
    ngRules = ngRules,
    workspace = null,
    // No tab goes with the file: the address of each thread a rule names does, so the rule finds its thread again.
    ngRuleThreads = ngRules.mapNotNull { rule -> tabs.firstOrNull { it.key == rule.scopeKey }?.canonicalUrl }.distinct()
)

fun validateCompatSettingsBackup(backup: ClassicSettingsBackup) {
    require(backup.schemaVersion == CURRENT_COMPAT_SETTINGS_BACKUP_VERSION) {
        "対応していないバックアップ形式です"
    }
    // The same limit as the board lists themselves (D-B1): with 100 here, a person with 101 boards could not save a
    // backup at all.
    require(backup.boards.size <= com.valoser.futacha.shared.model.MAX_REGISTERED_BOARDS) { "板の登録数が上限を超えています" }
    require(backup.tabs.size <= MAX_COMPAT_BACKUP_TABS) { "タブの登録数が上限を超えています" }
    require(backup.history.size <= 200) { "履歴の登録数が上限を超えています" }
    require(backup.ngRuleThreads.size <= MAX_COMPAT_NG_RULES) { "NGのスレが多すぎます" }
    require(backup.ngRuleThreads.all { storeCanonicalThreadOf(it)?.canonicalUrl == it }) { "NGのスレのURLが不正です" }
    require(backup.preferences.size <= 4096) { "設定項目が多すぎます" }
    require(backup.ngRules.size <= MAX_COMPAT_NG_RULES) { "NG項目が多すぎます" }
    require(backup.toolbars.size <= ClassicToolbarSurface.entries.size) { "ツールバー項目が多すぎます" }
    require(backup.tabViews.size <= MAX_COMPAT_BACKUP_TAB_VIEWS) { "タブの印が多すぎます" }
    require(backup.tabViews.all { it.tabKey.length in 1..500 && it.profile.length in 1..32 }) { "タブの印が不正です" }
    require(backup.boards.map { it.key }.distinct().size == backup.boards.size) { "板キーが重複しています" }
    require(backup.boards.map { it.canonicalUrl }.distinct().size == backup.boards.size) { "板URLが重複しています" }
    require(backup.tabs.map { it.key }.distinct().size == backup.tabs.size) { "タブキーが重複しています" }
    require(backup.history.map { it.canonicalUrl }.distinct().size == backup.history.size) { "履歴URLが重複しています" }
    backup.boards.forEach { board ->
        require(board.key.length in 1..200)
        require(board.name.length <= 200)
        require(board.canonicalUrl.length <= 500)
        require(board.originalUrl.length <= 500)
    }
    backup.preferences.forEach { (key, value) ->
        requireValidCompatPreference(key, value)
    }
    backup.ngRules.forEach(::requireValidCompatNgRule)
    backup.toolbars.forEach { toolbar ->
        require(toolbar.surface in ClassicToolbarSurface.entries.map { it.name })
        require(toolbar.items.size <= 64)
        require(toolbar.items.map { it.key }.distinct().size == toolbar.items.size)
    }
}

/** The marks a backup carries: only on the tabs it carries, each mode in its own order. */
fun classicBackupTabViews(views: List<ClassicSharedTabView>, tabs: List<ClassicTab>): List<ClassicSharedTabView> {
    val keys = tabs.mapTo(HashSet(), ClassicTab::key)
    return views.filter { it.tabKey in keys }
        .distinctBy { it.profile to it.tabKey }
        .sortedWith(compareBy(ClassicSharedTabView::profile, ClassicSharedTabView::ordinal))
}

/**
 * The marks after a restore (plan B10). The tabs of a restore are added to the ones open now, so the marks are too: what
 * each mode has now stays where it is and the backup's marks follow in their own order. A mark is only a decoration of
 * a tab, so one that cannot apply (no such tab, a mode this version does not know) is dropped and fails nothing.
 */
fun classicMergedBackupTabViews(
    current: List<ClassicSharedTabView>,
    restored: List<ClassicSharedTabView>,
    tabKeys: Set<String>
): List<ClassicSharedTabView> {
    val profiles = ExperienceProfile.entries.mapTo(HashSet(), ExperienceProfile::persistedValue)
    val incoming = restored.filter { it.tabKey in tabKeys && it.profile in profiles }
    if (incoming.isEmpty()) return current
    val touched = incoming.mapTo(LinkedHashSet(), ClassicSharedTabView::profile)
    val rebuilt = touched.flatMap { profile ->
        val mine = current.filter { it.profile == profile }.sortedBy(ClassicSharedTabView::ordinal)
        val present = mine.mapTo(HashSet(), ClassicSharedTabView::tabKey)
        val added = incoming.filter { it.profile == profile && it.tabKey !in present }
            .sortedBy(ClassicSharedTabView::ordinal)
            .distinctBy(ClassicSharedTabView::tabKey)
        (mine + added).mapIndexed { index, view -> view.copy(ordinal = index) }
    }
    return current.filter { it.profile !in touched } + rebuilt
}
