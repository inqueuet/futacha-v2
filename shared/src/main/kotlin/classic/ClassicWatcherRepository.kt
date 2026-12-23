package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.util.finishOnceAsked
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.OffMainOnly

import com.valoser.futacha.shared.util.cutText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import com.valoser.futacha.shared.util.inTurn
import kotlinx.coroutines.withContext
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
/**
 * ふたちゃ's watch-word matches for the watch's list (WatchList): kept by a [ClassicWatcherRepository] of their own, under
 * this prefix, in at most [MAX_WATCH_WORD_MATCH_RESULTS] slots. Only the list reads them; no mode's screen does.
 */
const val WATCH_WORD_MATCH_RESULT_PREFIX = "compat.watchword.result."
internal const val MAX_WATCH_WORD_MATCH_RESULTS = 100
internal const val CLASSIC_WATCH_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000
/** Joins the words one thread matched into [ClassicWatchResult.keyword]. */
internal const val CLASSIC_WATCH_KEYWORD_SEPARATOR = " / "
private val watcherJson = Json { ignoreUnknownKeys = true }
/** The patrol results' read-change-writes, one at a time on a queue, never holding a lock over the store (LockIoArchitectureTest). */
private val watcherTurns = com.valoser.futacha.shared.util.WorkQueue("patrol-results", maxRequests = 64)

@Serializable
data class ClassicWatchRule(val word: String, val boardKey: String? = null, val enabled: Boolean = true)

@Serializable
data class ClassicWatchResult(
    val history: ClassicHistoryEntry,
    val keyword: String,
    val insertedAtEpochMillis: Long,
    val active: Boolean = true,
    /** When the site last answered whether the thread is there (or a catalog showed it). */
    val checkedAtEpochMillis: Long = 0,
    /** When it was last asked and did not answer: that is no check ([checkedAtEpochMillis] stays), only its turn taken. */
    val triedAtEpochMillis: Long = 0,
    /**
     * The words it was found with as [watchWordKeys] gives them: complete, each word apart. Null in a row an older
     * version wrote, which kept them only as [keyword] (joined, and cut at 1,000 characters).
     */
    val matchedWordKeys: List<String>? = null,
    /**
     * When the person deleted this result (L97). The row is kept, hidden from [ClassicWatcherRepository.load], so a
     * later patrol that still finds the thread in the catalog neither lists nor notifies it again. It is forgotten
     * [CLASSIC_WATCH_RETENTION_MILLIS] after the deletion, or sooner when a new result needs its slot.
     */
    val dismissedAtEpochMillis: Long? = null,
    /**
     * Found by a patrol that notifies, and not told yet: being listed and being told are two things. A post that did not
     * happen (refused, no id, the process ended) is made by the next patrol that finds the thread again.
     */
    val owesNotice: Boolean = false,
    /** Opaque identity of a provider row, independent of its thread/keyword; never stored as an internal patrol result. */
    @Transient val externalEntryKey: String? = null
)

/**
 * A patrol result as a list showed it: its address and when it was found. Deletes take this, never an address alone,
 * so what a delete removes is what the person saw (a result found again since is another one).
 */
data class FoundPatrolResult(val url: String, val foundAtMillis: Long)

/** What a delete of this shown result names. */
val ClassicWatchResult.found: FoundPatrolResult get() = FoundPatrolResult(history.canonicalUrl, insertedAtEpochMillis)

internal const val MAX_COMPAT_WATCH_RULES = 500

/** How many times an edit of the rules reads again after another change came between its read and its write. */
private const val WATCH_RULES_EDIT_TRIES = 3
internal const val MAX_COMPAT_WATCH_RULE_WORD_CHARS = 100

/**
 * The watch rules as stored: read (none stored is the older word list, possibly empty), or stored and unreadable.
 * Unreadable is not "no rules": what writes or exports the rules ([ClassicWatcherRepository.editRules],
 * [encodeCompatWatchNgBackup]) refuses it, so a broken value is never replaced by, or exported as, an empty list.
 */
sealed interface StoredWatchRules {
    data class Read(val rules: List<ClassicWatchRule>) : StoredWatchRules
    data object Unreadable : StoredWatchRules
}

const val UNREADABLE_WATCH_RULES_NOTICE =
    "保存されている監視ワードが読めないため、変更も書き出しもしません。監視ワード・NGのバックアップから戻してください。"

fun readStoredWatchRules(preferences: Map<String, String>): StoredWatchRules {
    val encoded = preferences[CLASSIC_WATCH_RULES_KEY]
        ?: return StoredWatchRules.Read(legacyCompatWatchRules(parseCompatWatchWords(preferences[CLASSIC_WATCH_WORDS_PREFERENCE_KEY])))
    return runCatching { watcherJson.decodeFromString<List<ClassicWatchRule>>(encoded) }
        .fold(onSuccess = StoredWatchRules::Read, onFailure = { StoredWatchRules.Unreadable })
}

/**
 * The rules to show and to patrol with: unreadable rules watch nothing. Never the start of a change or an export
 * (those read [readStoredWatchRules]); `WatchRulesWriteArchitectureTest` fails a write built from this.
 */
fun watchRulesToShow(preferences: Map<String, String>): List<ClassicWatchRule> =
    when (val stored = readStoredWatchRules(preferences)) {
        is StoredWatchRules.Read -> stored.rules
        StoredWatchRules.Unreadable -> emptyList()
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
    watchRulesToShow(preferences).filter { it.enabled && (it.boardKey == null || it.boardKey == boardKey) }
        .map { it.word }.filter { it.isNotBlank() }.distinct()

fun classicWatchEnabled(preferences: Map<String, String>): Boolean =
    preferences[CLASSIC_WATCH_ENABLED_KEY] != "OFF" && watchRulesToShow(preferences).any { it.enabled && it.word.isNotBlank() }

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

/** Which shown result a full set keeps: the later found, then the greater address (a fixed order for ties). */
private val keepOrder: Comparator<ClassicWatchResult> =
    compareBy<ClassicWatchResult> { it.insertedAtEpochMillis }.thenBy { it.history.canonicalUrl }

/** A row's 7-day retention runs from its first detection, or from its deletion once deleted. */
private val ClassicWatchResult.retainedSinceEpochMillis: Long get() = dismissedAtEpochMillis ?: insertedAtEpochMillis

/**
 * The keys of [words] a result keeps and a delete compares by: each word normalized and hashed on its own, so the set is
 * complete whatever the words' length (a stored value stays within its limit: 500 words are 500 short keys) and a word
 * holding the separator is one word.
 */
internal fun watchWordKeys(words: Collection<String>): List<String> =
    words.map(::normalizeCompatWatchText).filter(String::isNotBlank)
        .map { com.valoser.futacha.shared.site.stableCompatHash(it) }.distinct().sorted()

/** The length an older row's joined words were cut at: one this long may have lost words. */
private const val OLDER_KEYWORD_CUT_CHARS = 999

/**
 * Whether a thread the person deleted comes back: only when it now matches a word its deleted result did not
 * (a keyword added or enabled since). The words it was deleted with never bring it back. An older row's words are read
 * from its joined text; one cut at 1,000 characters may have lost words, so it never comes back by a guess.
 */
private fun matchesWordNotDismissed(match: ClassicWatchMatch, dismissed: ClassicWatchResult): Boolean {
    val dismissedKeys = dismissed.matchedWordKeys
        ?: if (dismissed.keyword.length >= OLDER_KEYWORD_CUT_CHARS) return false
        else watchWordKeys(dismissed.keyword.split(CLASSIC_WATCH_KEYWORD_SEPARATOR))
    return !dismissedKeys.containsAll(watchWordKeys(match.words))
}

/**
 * What a run that records patrol results has to do with their notices. "This run tells none" and "the person switched
 * them off" were one `false`: a patrol by hand forgot the notice an earlier one still owed.
 */
enum class PatrolNotices {
    /** Notifies: a new result owes a notice until [ClassicWatcherRepository.noticeGiven]. */
    TELLS,

    /** The person's switch is off: what was owed is forgotten. */
    SWITCHED_OFF,

    /** Tells none itself (a patrol by hand, a list opened): what is owed stays owed. */
    NOT_THIS_RUN
}

/**
 * Fixed slots bound preference growth. Results never alias or delete browsing history.
 *
 * Deleting a result (one or all) keeps its row as a hidden, dated record instead of removing it (L97), so the next
 * patrol does not bring back a thread the person already dismissed while it is still in the catalog; new threads
 * matching the same words still appear. The records share the result slots, give way first when a new result needs
 * a slot (so the visible list keeps the same 500-row room as before), and expire 7 days after the deletion.
 */
class ClassicWatcherRepository(
    private val store: ClassicStore,
    /** Where the results are kept: the patrol's (the default), or [WATCH_WORD_MATCH_RESULT_PREFIX] ([watchWordMatches]). */
    private val resultPrefix: String = RESULT_PREFIX,
    private val maxResults: Int = MAX_COMPAT_WATCH_RESULTS,
    /** Where the rows are decoded, off the caller's thread; a test gives its own to keep its clock. */
    private val backgroundDispatcher: kotlinx.coroutines.CoroutineDispatcher = AppDispatchers.parsing,
    /** The device's time: a stored time after it was written before the clock was set back, and is no newer than now. */
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** Replaces the rules with [rules] whatever was stored: for a restore and for tests. A person's edit is [editRules]. */
    suspend fun saveRules(rules: List<ClassicWatchRule>): Unit = finishOnceAsked {
        store.savePreference(CLASSIC_WATCH_RULES_KEY, encodeValidCompatWatchRules(rules))
    }

    /**
     * Applies [change] to the rules stored at the moment of writing, written only while they are still those (checked
     * in the write's transaction; a change in between reads again). Unreadable stored rules are refused with
     * [UNREADABLE_WATCH_RULES_NOTICE]: a change never replaces them with a list built from none.
     */
    suspend fun editRules(change: suspend (List<ClassicWatchRule>) -> List<ClassicWatchRule>): Unit = finishOnceAsked {
        repeat(WATCH_RULES_EDIT_TRIES) {
            val preferences = store.preferences.first()
            val rules = when (val stored = readStoredWatchRules(preferences)) {
                is StoredWatchRules.Read -> stored.rules
                StoredWatchRules.Unreadable -> error(UNREADABLE_WATCH_RULES_NOTICE)
            }
            val expected = listOf(CLASSIC_WATCH_RULES_KEY, CLASSIC_WATCH_WORDS_PREFERENCE_KEY).associateWith { preferences[it] }
            val encoded = encodeValidCompatWatchRules(change(rules))
            if (store.savePreferencesIfUnchanged(expected, mapOf(CLASSIC_WATCH_RULES_KEY to encoded))) return@finishOnceAsked
        }
        error("監視ワードが同時に変わったため、変更しませんでした。もう一度操作してください。")
    }

    /**
     * An edit by position in the rules the person saw ([shown]): made only while the stored rules are still those, so
     * a position never names another rule; unreadable stored rules are refused by [editRules].
     */
    suspend fun editShown(shown: List<ClassicWatchRule>, change: (MutableList<ClassicWatchRule>) -> Unit) = finishOnceAsked {
        editRules { stored ->
            check(stored == shown) { "監視ワードが表示の後に変わりました。もう一度操作してください。" }
            stored.toMutableList().also(change)
        }
    }

    private suspend fun slots(): Map<String, ClassicWatchResult> = decodedSlots(store.preferences.first())

    /** [decodeSlots] off the caller's thread: up to the result cap of rows decoded, and callers run on the main one. */
    private suspend fun decodedSlots(preferences: Map<String, String>): Map<String, ClassicWatchResult> =
        withContext(backgroundDispatcher) { decodeSlots(preferences) }

    /** [unreadableSlots] off the caller's thread. */
    private suspend fun unreadableSlotsOffMain(preferences: Map<String, String>): Set<String> =
        withContext(backgroundDispatcher) { unreadableSlots(preferences) }

    @OffMainOnly
    private fun decodeSlots(preferences: Map<String, String>): Map<String, ClassicWatchResult> = preferences
        .filterKeys { it.startsWith(resultPrefix) }
        .mapNotNull { (key, value) -> runCatching {
            key to watcherJson.decodeFromString<ClassicWatchResult>(value)
        }.getOrNull() }.toMap()

    /**
     * The slots holding a value that does not read as a result: taken, not free. A new result never goes into one
     * (it is not ours to replace by a guess), and a delete never answers "removed" while one of them may be the result
     * asked for.
     */
    @OffMainOnly
    private fun unreadableSlots(preferences: Map<String, String>): Set<String> {
        val readable = decodeSlots(preferences).keys
        return preferences.filter { (key, value) -> key.startsWith(resultPrefix) && value.isNotBlank() && key !in readable }.keys
    }

    /**
     * Live results after dropping expired ones. Expired rows, and blank rows left
     * by older versions, are added to [removals] (null = delete the row) so the
     * caller writes everything in one change.
     */
    private suspend fun pruneInto(now: Long, removals: MutableMap<String, String?>): Map<String, ClassicWatchResult> {
        val preferences = store.preferences.first()
        preferences.filter { (key, value) -> key.startsWith(resultPrefix) && value.isBlank() }
            .keys.forEach { removals[it] = null }
        val all = decodedSlots(preferences)
        val expired = all.filterValues { now - it.retainedSinceEpochMillis > CLASSIC_WATCH_RETENTION_MILLIS }
        expired.keys.forEach { removals[it] = null }
        return all - expired.keys
    }

    /**
     * The shown results (not deleted, not past [CLASSIC_WATCH_RETENTION_MILLIS] at [now]) on every change of the store,
     * and again each time a shown one passes its retention, newest first as [load] gives them; read only, so an expired
     * row is left for the next [load] or write to remove. Before, the retention was applied only when the rows changed:
     * with nothing else changing, a result 8 days old stayed in the watch's list.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeShown(now: () -> Long): kotlinx.coroutines.flow.Flow<List<ClassicWatchResult>> = store.preferences
        .map { preferences -> preferences.filterKeys { it.startsWith(resultPrefix) } }
        .distinctUntilChanged()
        .map { rows -> decodeSlots(rows).values.filter { it.dismissedAtEpochMillis == null } }
        .transformLatest { rows ->
            while (true) {
                val at = now()
                val shown = rows.filter { at - it.retainedSinceEpochMillis <= CLASSIC_WATCH_RETENTION_MILLIS }
                emit(shown.sortedByDescending { it.history.contentUpdatedAtEpochMillis })
                // The first moment one of them is past its retention: the list is given again then, with nothing written.
                val nextExpiry = shown.minOfOrNull { it.retainedSinceEpochMillis + CLASSIC_WATCH_RETENTION_MILLIS + 1 } ?: break
                kotlinx.coroutines.delay((nextExpiry - now()).coerceAtLeast(1L))
            }
        }
        .distinctUntilChanged()
        // The rows are decoded, filtered and sorted off the collector's thread (a screen collects on the main one).
        .flowOn(backgroundDispatcher)

    suspend fun load(now: Long): List<ClassicWatchResult> = watcherTurns.inTurn {
        val removals = mutableMapOf<String, String?>()
        val live = pruneInto(now, removals)
        if (removals.isNotEmpty()) store.savePreferences(removals)
        live.values.filter { it.dismissedAtEpochMillis == null }
            .sortedByDescending { it.history.contentUpdatedAtEpochMillis }
    }

    /** Returns true for a newly detected URL, independently of whether it has been read. */
    suspend fun record(match: ClassicWatchMatch): Boolean = finishOnceAsked { match.history.canonicalUrl in recordAll(listOf(match)) }

    /**
     * Records every match of one catalog with a single preference write, applying
     * the same rules as recording them one by one. Returns the newly detected URLs.
     */
    suspend fun recordAll(matches: List<ClassicWatchMatch>, notices: PatrolNotices = PatrolNotices.NOT_THIS_RUN): Set<String> = finishOnceAsked {
        watcherTurns.inTurn {
        if (matches.isEmpty()) return@inTurn emptySet()
        val writes = mutableMapOf<String, String?>()
        val live = pruneInto(matches.minOf { it.history.contentUpdatedAtEpochMillis }, writes).toMutableMap()
        val unreadable = unreadableSlotsOffMain(store.preferences.first())
        val newUrls = linkedSetOf<String>()
        val clockNow = clock()
        matches.forEach { match ->
            val now = match.history.contentUpdatedAtEpochMillis
            val previous = live.entries.firstOrNull { it.value.history.canonicalUrl == match.history.canonicalUrl }
            // (A time still to come was stored before the clock was set back: it keeps nothing out.)
            if (previous != null && previous.value.history.contentUpdatedAtEpochMillis.let { it > now && it <= maxOf(now, clockNow) }) return@forEach
            // A thread the person deleted stays out, unless it now matches a word it was not deleted with.
            if (previous?.value?.dismissedAtEpochMillis != null && !matchesWordNotDismissed(match, previous.value)) {
                return@forEach
            }
            val shown = previous?.value?.takeIf { it.dismissedAtEpochMillis == null }
            val result = ClassicWatchResult(
                history = match.history.copy(title = match.history.title.cutText(1000), scrollAnchor = ScrollAnchor()),
                // Only to show: what a delete compares by is matchedWordKeys, never cut.
                keyword = match.keyword.cutText(1000),
                matchedWordKeys = watchWordKeys(match.words),
                insertedAtEpochMillis = shown?.insertedAtEpochMillis ?: now,
                // A gone-check newer than this catalog stays: a catalog read before it never makes the thread alive again.
                active = previous?.value?.takeIf { it.checkedAtEpochMillis > now && it.checkedAtEpochMillis <= clockNow }?.active ?: true,
                checkedAtEpochMillis = maxOf(now, previous?.value?.checkedAtEpochMillis?.takeIf { it <= clockNow } ?: now),
                owesNotice = when (notices) {
                    PatrolNotices.TELLS -> shown?.owesNotice ?: true
                    PatrolNotices.SWITCHED_OFF -> false
                    PatrolNotices.NOT_THIS_RUN -> shown?.owesNotice ?: false
                }
            )
            val slot = previous?.key ?: slotFor(result, live, unreadable) ?: return@forEach
            live[slot] = result
            writes[slot] = watcherJson.encodeToString(result)
            if (shown == null) newUrls += match.history.canonicalUrl
        }
        if (writes.isNotEmpty()) store.savePreferences(writes)
        // New is what this write keeps shown: a result a later one of the same write took the slot of was never stored.
        val kept = live.values.filter { it.dismissedAtEpochMillis == null }.mapTo(HashSet()) { it.history.canonicalUrl }
        newUrls.filterTo(linkedSetOf()) { it in kept }
    }
    }

    /** Which of [urls] are shown and not told yet ([ClassicWatchResult.owesNotice]). */
    suspend fun owingNotice(urls: Set<String>): Set<String> =
        slots().values.filter { it.owesNotice && it.dismissedAtEpochMillis == null && it.history.canonicalUrl in urls }
            .mapTo(HashSet()) { it.history.canonicalUrl }

    /** The notice of [urls] was given, or is not wanted: no later patrol gives it. */
    suspend fun noticeGiven(urls: Set<String>): Unit = finishOnceAsked {
        watcherTurns.inTurn {
            val writes = slots().filterValues { it.owesNotice && it.history.canonicalUrl in urls }
                .mapValues { (_, result) -> watcherJson.encodeToString(result.copy(owesNotice = false)) }
            if (writes.isNotEmpty()) store.savePreferences(writes)
        }
    }

    /**
     * A slot for a new [result], or null when it is not kept: a free one (never one holding an unreadable value), else the
     * oldest deleted thread's record (records of deletions give way before any shown result, so remembering them never
     * costs a result its place), else the weakest shown result when [result] outranks it. Shown results rank by when
     * they were found, then by address ([keepOrder]): which ones a full set keeps does not depend on the order of one
     * catalog's matches, and the same slot is not taken again and again by results of one moment.
     */
    private fun slotFor(result: ClassicWatchResult, live: Map<String, ClassicWatchResult>, unreadable: Set<String>): String? {
        (0 until maxResults).map { "$resultPrefix$it" }.firstOrNull { it !in live && it !in unreadable }?.let { return it }
        live.entries.filter { it.value.dismissedAtEpochMillis != null }
            .minByOrNull { it.value.dismissedAtEpochMillis ?: 0L }?.let { return it.key }
        val weakest = live.entries.minWithOrNull(compareBy(keepOrder) { it.value }) ?: return null
        return weakest.key.takeIf { keepOrder.compare(result, weakest.value) > 0 }
    }

    /**
     * Hides the result [found] names (its address and when it was found, [ClassicWatchResult.insertedAtEpochMillis]) and
     * remembers it was deleted, so later patrols do not record it again (L97); no other: the address found again since
     * (a newer result, after the list was shown) stays. True when no other result of the address is shown after it
     * (the one asked for is hidden now, was before, or is gone); false when a newer one stays. A failure throws.
     *
     * There is no delete by address alone and no "delete everything": a delete is made from what was shown, so a list
     * left open cannot remove a result found after it (before, the address alone hid the newer result too, and
     * "すべて削除" hid results the person had not seen).
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun deleteFound(found: FoundPatrolResult, now: Long): Boolean = finishOnceAsked {
        watcherTurns.inTurn {
        val preferences = store.preferences.first()
        val rows = decodedSlots(preferences).filterValues { it.history.canonicalUrl == found.url }
        val asked = rows.filterValues { it.insertedAtEpochMillis == found.foundAtMillis }
        dismiss(asked, now)
        // Not found among the readable rows while some row cannot be read: that one may be it, so it is not "removed".
        if (asked.isEmpty() && unreadableSlotsOffMain(preferences).isNotEmpty()) return@inTurn false
        rows.values.none { it.dismissedAtEpochMillis == null && it.insertedAtEpochMillis != found.foundAtMillis }
    }
    }

    /** "すべて削除" of a shown list: each result of [found] is hidden as [deleteFound] hides one, in one write. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun deleteEachFound(found: Collection<FoundPatrolResult>, now: Long) = finishOnceAsked {
        watcherTurns.inTurn {
        val asked = found.toSet()
        dismiss(slots().filterValues { FoundPatrolResult(it.history.canonicalUrl, it.insertedAtEpochMillis) in asked }, now)
    }
    }

    private suspend fun dismiss(rows: Map<String, ClassicWatchResult>, now: Long) {
        val writes = rows.filterValues { it.dismissedAtEpochMillis == null }
            .mapValues { (_, result) -> watcherJson.encodeToString(result.copy(dismissedAtEpochMillis = now)) }
        if (writes.isNotEmpty()) store.savePreferences(writes)
    }

    suspend fun markGone(checked: ClassicWatchResult) = finishOnceAsked {
        markChecked(checked, true, checked.history.contentUpdatedAtEpochMillis)
    }

    suspend fun markChecked(checked: ClassicWatchResult, gone: Boolean, now: Long) = finishOnceAsked { markCheckedAll(mapOf(checked to if (gone) ThreadPresence.GONE else ThreadPresence.ALIVE), now) }

    /**
     * Stores several probe outcomes in one write. Each applies only while the
     * stored result still equals the checked one, so deleted results are not
     * resurrected and a later catalog refresh is not overwritten.
     */
    suspend fun markCheckedAll(outcomes: Map<ClassicWatchResult, ThreadPresence>, now: Long) = finishOnceAsked {
        watcherTurns.inTurn {
        if (outcomes.isEmpty()) return@inTurn
        val writes = slots().entries.mapNotNull { (slot, current) ->
            val marked = when (outcomes[current] ?: return@mapNotNull null) {
                ThreadPresence.GONE -> current.copy(active = false, checkedAtEpochMillis = now)
                ThreadPresence.ALIVE -> current.copy(active = true, checkedAtEpochMillis = now)
                ThreadPresence.UNKNOWN -> current.copy(triedAtEpochMillis = now)
            }
            slot to watcherJson.encodeToString(marked)
        }.toMap()
        if (writes.isNotEmpty()) store.savePreferences(writes)
    }
    }
}

/** ふたちゃ's watch-word matches for the watch's list, kept as the patrol keeps its results ([WATCH_WORD_MATCH_RESULT_PREFIX]). */
fun watchWordMatches(store: ClassicStore): ClassicWatcherRepository =
    ClassicWatcherRepository(store, WATCH_WORD_MATCH_RESULT_PREFIX, MAX_WATCH_WORD_MATCH_RESULTS)
