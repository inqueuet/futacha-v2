package com.valoser.futacha.shared.ui.board.mix

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.mix.MixEntry
import com.valoser.futacha.shared.model.normalizeCatalogSearchText
import com.valoser.futacha.shared.model.normalizeCatalogNgText
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCommonNgApplyEnabled
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCommonNgFtutterRules
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.ui.futaber.futaberSharedNgMatcher
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import com.valoser.futacha.shared.text.normalizeCompatSearchText
/** Runs all title/thread NG work, including regex preparation, away from the UI. */
internal suspend fun calculateMixCatalogProjection(
    entries: List<MixEntry>,
    rules: List<ClassicNgRule>,
    words: List<String>,
    preferences: Map<String, String>,
    policy: MixModePolicy,
    catalogWordNgEnabled: Boolean = true,
    projectEntries: suspend (List<MixEntry>) -> List<MixEntry> = { it },
    dispatcher: CoroutineDispatcher = AppDispatchers.parsing,
    resolvedTitles: Map<String, String> = emptyMap()
): List<MixEntry> = withContext(dispatcher) {
    val context = currentCoroutineContext()
    val checkpoint = { context.ensureActive() }
    val titled = entries.map { entry -> checkpoint(); mixEntryWithHeadTitle(entry, resolvedTitles) }
    val projected = projectEntries(titled)
    checkpoint()
    if (!mixCatalogNgEnabled(preferences, policy)) return@withContext projected
    val commonOn = toshiakiCommonNgApplyEnabled(preferences)
    fun normalizeWord(text: String): String = when (policy) {
        MixModePolicy.FUTACHA -> normalizeCatalogNgText(text)
        MixModePolicy.COMPAT -> normalizeCompatSearchText(text)
        else -> normalizeCatalogSearchText(text)
    }
    val effectiveWords = when (policy) {
        MixModePolicy.FUTACHA, MixModePolicy.FUTABER -> words
        MixModePolicy.COMPAT -> words.takeIf { commonOn }.orEmpty()
        // This mode's adapter already applies its own NG and the common-word switch.
        MixModePolicy.FTUTTER -> emptyList()
    }.map(::normalizeWord).filter(String::isNotEmpty)
    val extraRules = if (policy == MixModePolicy.COMPAT && commonOn)
        toshiakiCommonNgFtutterRules(preferences[FtutterKeys.NG_LIST]) else emptyList()
    val byRules = mixEntriesWithoutNg(projected, rules + extraRules, catalogWordNgEnabled, checkpoint)
    val matchers = HashMap<String, com.valoser.futacha.shared.ui.ftutter.FtutterNgMatcher?>()
    byRules.filter { entry ->
        checkpoint()
        val title = entry.item.title.orEmpty()
        val normalized = if (effectiveWords.isEmpty()) "" else normalizeWord(title)
        val matcher = if (policy == MixModePolicy.FUTABER) matchers.getOrPut(entry.key.boardUrl) {
            futaberSharedNgMatcher(preferences[FtutterKeys.NG_LIST], commonOn, entry.board.url)
        } else null
        effectiveWords.none(normalized::contains) && matcher?.hidesTitle(title, checkpoint) != true
    }.also { checkpoint() }
}

/** Read each mode's existing sensitivity with the same legacy-key handling as its normal catalog. */
internal fun mixImageNgThreshold(preferences: Map<String, String>, policy: MixModePolicy): Int {
    val raw = preferences.classicPreferenceValue("thread", "threadImageNgPhashThreshold",
        *if (policy == MixModePolicy.COMPAT) arrayOf("画像NG類似度閾値") else emptyArray())
    return when (policy) {
        MixModePolicy.COMPAT -> raw?.filter(Char::isDigit)?.toIntOrNull()
            ?.coerceIn(ClassicImagePhash.MIN_THRESHOLD, ClassicImagePhash.MAX_THRESHOLD)
        MixModePolicy.FUTACHA, MixModePolicy.FUTABER -> raw?.toIntOrNull()
        MixModePolicy.FTUTTER -> null
    } ?: ClassicImagePhash.DEFAULT_THRESHOLD
}

internal fun mixCatalogNgEnabled(preferences: Map<String, String>, policy: MixModePolicy): Boolean =
    policy != MixModePolicy.COMPAT || preferences["compat.catalog.NG機能"] != "OFF"

/**
 * Search matching for the まとめカタログ, the same in every mode: folds case, full-width ASCII,
 * half-width katakana and katakana/hiragana, so a word typed either way finds the title.
 */
@Suppress("UNUSED_PARAMETER")
internal fun normalizeMixSearchText(text: String, policy: MixModePolicy): String =
    normalizeCatalogSearchText(normalizeCompatSearchText(text))

/**
 * The まとめカタログ's thread search: keeps the rows whose title holds every space-separated word.
 * A blank query keeps everything.
 */
internal fun filterMixEntriesByQuery(
    entries: List<MixEntry>,
    query: String,
    policy: MixModePolicy,
    resolvedTitles: Map<String, String> = emptyMap()
): List<MixEntry> {
    val words = mixSearchWords(query, policy)
    if (words.isEmpty()) return entries
    return MixSearchIndex.of(entries, resolvedTitles) { normalizeMixSearchText(it, policy) }.filter(words)
}

/** The search's words: the query cut at spaces and normalized like the titles. Only the query, so cheap. */
internal fun mixSearchWords(query: String, policy: MixModePolicy): List<String> =
    query.split(' ', '　').map { normalizeMixSearchText(it, policy) }.filter(String::isNotEmpty)

/** The rows' titles normalized once, so each typed query only compares (up to 800 rows of long titles). */
internal class MixSearchIndex private constructor(val entries: List<MixEntry>, private val titles: List<String>) {
    fun filter(words: List<String>, checkActive: () -> Unit = {}): List<MixEntry> {
        if (words.isEmpty()) return entries
        return entries.filterIndexed { i, _ ->
            if (i % CHECK_EVERY == 0) checkActive()
            words.all(titles[i]::contains)
        }
    }

    companion object {
        private const val CHECK_EVERY = 64

        fun of(
            entries: List<MixEntry>,
            resolvedTitles: Map<String, String>,
            checkActive: () -> Unit = {},
            normalize: (String) -> String,
        ): MixSearchIndex = MixSearchIndex(entries, entries.mapIndexed { i, entry ->
            if (i % CHECK_EVERY == 0) checkActive()
            normalize(resolvedTitles[entry.key.asString()]?.takeIf { it.isNotBlank() } ?: entry.item.title.orEmpty())
        })
    }
}

/**
 * The rows the search keeps. The titles are normalized on the parsing threads when the rows change, each query is
 * compared there too, and a newer query or newer rows cancel the older work: only the latest result is shown. Until
 * the newest one is ready, the last result stays (before, every keystroke normalized every title on the main thread).
 */
@androidx.compose.runtime.Composable
internal fun rememberMixSearch(
    entries: List<MixEntry>,
    query: String,
    policy: MixModePolicy,
    resolvedTitles: Map<String, String>,
    normalizeTitle: (String) -> String = { normalizeMixSearchText(it, policy) },
): List<MixEntry> {
    val words = androidx.compose.runtime.remember(query, policy) { mixSearchWords(query, policy) }
    val latestNormalizeTitle = androidx.compose.runtime.rememberUpdatedState(normalizeTitle)
    val index by androidx.compose.runtime.produceState<MixSearchIndex?>(null, entries, policy, resolvedTitles) {
        value = withContext(AppDispatchers.parsing) {
            val context = currentCoroutineContext()
            val normalize = latestNormalizeTitle.value
            MixSearchIndex.of(entries, resolvedTitles, { context.ensureActive() }, normalize)
        }
    }
    val found by androidx.compose.runtime.produceState(entries, entries, words, index) {
        if (words.isEmpty()) {
            value = entries
            return@produceState
        }
        val ready = index?.takeIf { it.entries === entries } ?: return@produceState
        value = withContext(AppDispatchers.parsing) {
            val context = currentCoroutineContext()
            ready.filter(words) { context.ensureActive() }
        }
    }
    return if (words.isEmpty()) entries else found
}
