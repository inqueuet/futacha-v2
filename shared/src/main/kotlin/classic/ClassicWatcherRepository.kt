package com.valoser.futacha.shared.classic

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import com.valoser.futacha.shared.text.normalizeCompatWatchText

const val CLASSIC_WATCH_RULES_KEY = "compat.watcher.rules"
const val CLASSIC_WATCH_ENABLED_KEY = "compat.watcher.enabled"
const val CLASSIC_WATCH_WIFI_KEY = "compat.watcher.wifiOnly"
const val CLASSIC_WATCH_EXTERNAL_KEY = "compat.watcher.external"
const val CLASSIC_WATCH_NOTIFY_KEY = "compat.watcher.notify"
private const val RESULT_PREFIX = "compat.watcher.result."
internal const val MAX_COMPAT_WATCH_RESULTS = 500
internal const val CLASSIC_WATCH_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000
/** Joins the words one thread matched into [ClassicWatchResult.keyword]. */
internal const val CLASSIC_WATCH_KEYWORD_SEPARATOR = " / "
private val watcherJson = Json { ignoreUnknownKeys = true }
private val watcherMutex = Mutex()

@Serializable
data class ClassicWatchRule(val word: String, val boardKey: String? = null, val enabled: Boolean = true)

@Serializable
data class ClassicWatchResult(
    val history: ClassicHistoryEntry,
    val keyword: String,
    val insertedAtEpochMillis: Long,
    val active: Boolean = true,
    val checkedAtEpochMillis: Long = 0,
    /**
     * When the person deleted this result (L97). The row is kept, hidden from [ClassicWatcherRepository.load], so a
     * later patrol that still finds the thread in the catalog neither lists nor notifies it again. It is forgotten
     * [CLASSIC_WATCH_RETENTION_MILLIS] after the deletion, or sooner when a new result needs its slot.
     */
    val dismissedAtEpochMillis: Long? = null,
    /** Opaque identity of a provider row, independent of its thread/keyword; never stored as an internal patrol result. */
    @Transient val externalEntryKey: String? = null
)

internal const val MAX_COMPAT_WATCH_RULES = 500
internal const val MAX_COMPAT_WATCH_RULE_WORD_CHARS = 100

fun classicWatchRules(preferences: Map<String, String>): List<ClassicWatchRule> {
    val encoded = preferences[CLASSIC_WATCH_RULES_KEY]
    return if (encoded == null) {
        legacyCompatWatchRules(parseCompatWatchWords(preferences[CLASSIC_WATCH_WORDS_PREFERENCE_KEY]))
    } else runCatching { watcherJson.decodeFromString<List<ClassicWatchRule>>(encoded) }.getOrDefault(emptyList())
}

/**
 * The one set of limits for stored rules: at most [MAX_COMPAT_WATCH_RULES]
 * rules of 1..[MAX_COMPAT_WATCH_RULE_WORD_CHARS] characters whose compact JSON
 * fits one preference value. Saving, keyword-backup restore and the legacy
 * word-list conversion all use it, so whatever was saved or exported restores.
 * Returns the value to store.
 */
fun encodeValidCompatWatchRules(rules: List<ClassicWatchRule>): String {
    require(rules.size <= MAX_COMPAT_WATCH_RULES) { "キーワードは${MAX_COMPAT_WATCH_RULES}件までです" }
    require(rules.all { it.word.isNotBlank() && it.word.length <= MAX_COMPAT_WATCH_RULE_WORD_CHARS }) {
        "キーワードは1〜${MAX_COMPAT_WATCH_RULE_WORD_CHARS}文字で入力してください"
    }
    val encoded = watcherJson.encodeToString(rules)
    require(isValidCompatPreference(CLASSIC_WATCH_RULES_KEY, encoded)) {
        "キーワードの合計が長すぎます。キーワードを減らしてください"
    }
    return encoded
}

/**
 * Words from the pre-rules list (an older version or a words-only keyword
 * backup, which allow far more text) become the leading rules that can still
 * be saved, so editing, reordering or deleting one never fails on the rest.
 */
private fun legacyCompatWatchRules(words: List<String>): List<ClassicWatchRule> {
    val rules = mutableListOf<ClassicWatchRule>()
    var encodedChars = 2 // []
    for (word in words) {
        if (rules.size >= MAX_COMPAT_WATCH_RULES) break
        if (word.isBlank() || word.length > MAX_COMPAT_WATCH_RULE_WORD_CHARS) continue
        val rule = ClassicWatchRule(word)
        val ruleChars = watcherJson.encodeToString(rule).length + if (rules.isEmpty()) 0 else 1
        if (encodedChars + ruleChars > MAX_COMPAT_PREFERENCE_VALUE_CHARS) break
        encodedChars += ruleChars
        rules += rule
    }
    return rules
}

/**
 * Board-scoped rules after a board's key was corrected from [fromBoardKey] to
 * [toBoardKey] (G-16/P4-2); null when nothing refers to the old key, the value
 * cannot be read, or the moved rules would no longer fit one stored value.
 * A rule already present for the corrected board is kept once.
 */
fun remapCompatWatchRulesBoardKey(encoded: String, fromBoardKey: String, toBoardKey: String): String? {
    val rules = runCatching { watcherJson.decodeFromString<List<ClassicWatchRule>>(encoded) }.getOrNull()
        ?: return null
    if (rules.none { it.boardKey == fromBoardKey }) return null
    val moved = rules.map { rule -> if (rule.boardKey == fromBoardKey) rule.copy(boardKey = toBoardKey) else rule }
        .distinct()
    return runCatching { encodeValidCompatWatchRules(moved) }.getOrNull()
}

fun classicWatchWordsForBoard(preferences: Map<String, String>, boardKey: String): List<String> =
    classicWatchRules(preferences).filter { it.enabled && (it.boardKey == null || it.boardKey == boardKey) }
        .map { it.word }.filter { it.isNotBlank() }.distinct()

fun classicWatchEnabled(preferences: Map<String, String>): Boolean =
    preferences[CLASSIC_WATCH_ENABLED_KEY] != "OFF" && classicWatchRules(preferences).any { it.enabled && it.word.isNotBlank() }

/**
 * True when the としあき background work has something to do and every enabled part of it is Wi-Fi only:
 * the work then waits for an unmetered network instead of waking on mobile data only to skip.
 */
fun classicBackgroundNeedsOnlyUnmetered(preferences: Map<String, String>): Boolean {
    val policies = listOf(
        parseCompatForegroundNetworkPolicy(preferences["compat.background.backgroundThreadUpdateCheck"]),
        parseCompatForegroundNetworkPolicy(preferences["compat.background.backgroundThreadExistCheck"])
    ).filter { it != ClassicForegroundNetworkPolicy.NONE }
    val watch = classicWatchEnabled(preferences)
    if (policies.isEmpty() && !watch) return false
    val watchWifiOnly = !watch || preferences[CLASSIC_WATCH_WIFI_KEY] == "ON"
    return policies.all { it == ClassicForegroundNetworkPolicy.WIFI_ONLY } && watchWifiOnly
}

fun classicWatchAllowed(preferences: Map<String, String>, wifi: Boolean): Boolean =
    classicWatchEnabled(preferences) && (preferences[CLASSIC_WATCH_WIFI_KEY] != "ON" || wifi)

/** A row's 7-day retention runs from its first detection, or from its deletion once deleted. */
private val ClassicWatchResult.retainedSinceEpochMillis: Long get() = dismissedAtEpochMillis ?: insertedAtEpochMillis

private fun classicWatchKeywordWords(keyword: String): Set<String> = keyword.split(CLASSIC_WATCH_KEYWORD_SEPARATOR)
    .map(::normalizeCompatWatchText).filter(String::isNotBlank).toSet()

/**
 * Whether a thread the person deleted comes back: only when it now matches a word its deleted result did not
 * (a keyword added or enabled since). The words it was deleted with never bring it back.
 */
private fun matchesWordNotDismissed(matchKeyword: String, dismissed: ClassicWatchResult): Boolean =
    !classicWatchKeywordWords(dismissed.keyword).containsAll(classicWatchKeywordWords(matchKeyword))

/**
 * Fixed slots bound preference growth. Results never alias or delete browsing history.
 *
 * Deleting a result (one or all) keeps its row as a hidden, dated record instead of removing it (L97), so the next
 * patrol does not bring back a thread the person already dismissed while it is still in the catalog; new threads
 * matching the same words still appear. The records share the result slots, give way first when a new result needs
 * a slot (so the visible list keeps the same 500-row room as before), and expire 7 days after the deletion.
 */
class ClassicWatcherRepository(private val store: ClassicStore) {
    suspend fun saveRules(rules: List<ClassicWatchRule>) {
        store.savePreference(CLASSIC_WATCH_RULES_KEY, encodeValidCompatWatchRules(rules))
    }

    private suspend fun slots(): Map<String, ClassicWatchResult> = decodeSlots(store.preferences.first())

    private fun decodeSlots(preferences: Map<String, String>): Map<String, ClassicWatchResult> = preferences
        .filterKeys { it.startsWith(RESULT_PREFIX) }
        .mapNotNull { (key, value) -> runCatching {
            key to watcherJson.decodeFromString<ClassicWatchResult>(value)
        }.getOrNull() }.toMap()

    /**
     * Live results after dropping expired ones. Expired rows, and blank rows left
     * by older versions, are added to [removals] (null = delete the row) so the
     * caller writes everything in one change.
     */
    private suspend fun pruneInto(now: Long, removals: MutableMap<String, String?>): Map<String, ClassicWatchResult> {
        val preferences = store.preferences.first()
        preferences.filter { (key, value) -> key.startsWith(RESULT_PREFIX) && value.isBlank() }
            .keys.forEach { removals[it] = null }
        val all = decodeSlots(preferences)
        val expired = all.filterValues { now - it.retainedSinceEpochMillis > CLASSIC_WATCH_RETENTION_MILLIS }
        expired.keys.forEach { removals[it] = null }
        return all - expired.keys
    }

    suspend fun load(now: Long): List<ClassicWatchResult> = watcherMutex.withLock {
        val removals = mutableMapOf<String, String?>()
        val live = pruneInto(now, removals)
        if (removals.isNotEmpty()) store.savePreferences(removals)
        live.values.filter { it.dismissedAtEpochMillis == null }
            .sortedByDescending { it.history.contentUpdatedAtEpochMillis }
    }

    /** Returns true for a newly detected URL, independently of whether it has been read. */
    suspend fun record(match: ClassicWatchMatch): Boolean =
        match.history.canonicalUrl in recordAll(listOf(match))

    /**
     * Records every match of one catalog with a single preference write, applying
     * the same rules as recording them one by one. Returns the newly detected URLs.
     */
    suspend fun recordAll(matches: List<ClassicWatchMatch>): Set<String> = watcherMutex.withLock {
        if (matches.isEmpty()) return@withLock emptySet()
        val writes = mutableMapOf<String, String?>()
        val live = pruneInto(matches.minOf { it.history.contentUpdatedAtEpochMillis }, writes).toMutableMap()
        val newUrls = linkedSetOf<String>()
        matches.forEach { match ->
            val now = match.history.contentUpdatedAtEpochMillis
            val previous = live.entries.firstOrNull { it.value.history.canonicalUrl == match.history.canonicalUrl }
            if (previous != null && previous.value.history.contentUpdatedAtEpochMillis > now) return@forEach
            // A thread the person deleted stays out, unless it now matches a word it was not deleted with.
            if (previous?.value?.dismissedAtEpochMillis != null && !matchesWordNotDismissed(match.keyword, previous.value)) {
                return@forEach
            }
            val shown = previous?.value?.takeIf { it.dismissedAtEpochMillis == null }
            val slot = previous?.key ?: freeSlot(live)
            val result = ClassicWatchResult(
                history = match.history.copy(title = match.history.title.take(1000), scrollAnchor = ScrollAnchor()),
                keyword = match.keyword.take(1000),
                insertedAtEpochMillis = shown?.insertedAtEpochMillis ?: now,
                checkedAtEpochMillis = now
            )
            live[slot] = result
            writes[slot] = watcherJson.encodeToString(result)
            if (shown == null) newUrls += match.history.canonicalUrl
        }
        if (writes.isNotEmpty()) store.savePreferences(writes)
        newUrls
    }

    /**
     * A slot for a new result: a free one, else the oldest deleted thread's record, else the oldest result.
     * Records of deletions give way before any shown result, so remembering them never costs a result its place.
     */
    private fun freeSlot(live: Map<String, ClassicWatchResult>): String =
        (0 until MAX_COMPAT_WATCH_RESULTS).map { "$RESULT_PREFIX$it" }.firstOrNull { it !in live }
            ?: live.entries.filter { it.value.dismissedAtEpochMillis != null }
                .minByOrNull { it.value.dismissedAtEpochMillis ?: 0L }?.key
            ?: live.minBy { it.value.insertedAtEpochMillis }.key

    /** Hides the result of [url] and remembers it was deleted, so later patrols do not record it again (L97). */
    suspend fun delete(url: String, now: Long = Clock.System.now().toEpochMilliseconds()) = watcherMutex.withLock {
        dismiss(slots().filterValues { it.history.canonicalUrl == url }, now)
    }

    /** "すべて削除": every shown result is hidden and remembered the same way as a single deletion. */
    suspend fun deleteAll(now: Long = Clock.System.now().toEpochMilliseconds()) = watcherMutex.withLock {
        dismiss(slots(), now)
    }

    private suspend fun dismiss(rows: Map<String, ClassicWatchResult>, now: Long) {
        val writes = rows.filterValues { it.dismissedAtEpochMillis == null }
            .mapValues { (_, result) -> watcherJson.encodeToString(result.copy(dismissedAtEpochMillis = now)) }
        if (writes.isNotEmpty()) store.savePreferences(writes)
    }

    suspend fun markGone(checked: ClassicWatchResult) = markChecked(checked, true, checked.history.contentUpdatedAtEpochMillis)

    suspend fun markChecked(checked: ClassicWatchResult, gone: Boolean, now: Long) =
        markCheckedAll(mapOf(checked to gone), now)

    /**
     * Stores several probe outcomes in one write. Each applies only while the
     * stored result still equals the checked one, so deleted results are not
     * resurrected and a later catalog refresh is not overwritten.
     */
    suspend fun markCheckedAll(outcomes: Map<ClassicWatchResult, Boolean>, now: Long) = watcherMutex.withLock {
        if (outcomes.isEmpty()) return@withLock
        val writes = slots().entries.mapNotNull { (slot, current) ->
            val gone = outcomes[current] ?: return@mapNotNull null
            slot to watcherJson.encodeToString(current.copy(active = !gone, checkedAtEpochMillis = now))
        }.toMap()
        if (writes.isNotEmpty()) store.savePreferences(writes)
    }
}
