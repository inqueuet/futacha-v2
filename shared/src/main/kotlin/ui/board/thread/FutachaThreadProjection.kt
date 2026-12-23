package com.valoser.futacha.shared.ui.board.thread

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.*
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.ui.SameInstance
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
internal data class FutachaThreadProjection(
    val tabKey: String,
    val boardKey: String,
    val extraction: ClassicExtractionKind? = null
)
internal val LocalFutachaThreadProjection = staticCompositionLocalOf<FutachaThreadProjection?> { null }

/** The preferences a thread projection depends on; other keys must not restart it. */
internal data class FutachaThreadProjectionSettings(
    val ngEnabled: Boolean,
    val saidaneThreshold: Int,
    val quoteThreshold: Int
) {
    companion object {
        fun from(preferences: Map<String, String>) = FutachaThreadProjectionSettings(
            ngEnabled = preferences.classicPreferenceValue("thread", "threadNg", "NG機能") != "OFF",
            saidaneThreshold = preferences.classicPreferenceValue("thread", "threadExtractSoudaneNum", "そうだねが多いレス")?.toIntOrNull() ?: 3,
            quoteThreshold = preferences.classicPreferenceValue("thread", "threadExtractQuoteNum", "返信が多いレス")?.toIntOrNull() ?: 3
        )
    }
}

internal fun projectFutachaThread(
    source: ThreadPage,
    normallyFiltered: ThreadPage,
    context: FutachaThreadProjection,
    rules: List<ClassicNgRule>,
    preferences: Map<String, String>,
    phashHidden: Set<String> = emptySet(),
    modernNgHidden: Set<String> = emptySet()
): ThreadPage = projectFutachaThread(
    source, normallyFiltered, context, rules, FutachaThreadProjectionSettings.from(preferences), phashHidden, modernNgHidden
)

internal fun projectFutachaThread(
    source: ThreadPage,
    normallyFiltered: ThreadPage,
    context: FutachaThreadProjection,
    rules: List<ClassicNgRule>,
    settings: FutachaThreadProjectionSettings,
    phashHidden: Set<String> = emptySet(),
    modernNgHidden: Set<String> = emptySet()
): ThreadPage {
    if (isFutachaProjectionPassThrough(context, rules, settings, phashHidden)) {
        return normallyFiltered
    }
    val snapshots = source.toCompatThreadSnapshot(context.tabKey, 0).posts
    val index = buildCompatThreadNgRuleIndex(rules, context.tabKey, context.boardKey)
    val hidden = snapshots.filter { it.postNo in phashHidden || it.matchesCompatThreadNg(index) }
        .mapTo(mutableSetOf(), ClassicPostSnapshot::postNo).apply { addAll(modernNgHidden) }
    val selected = context.extraction?.let { kind ->
        if (kind == ClassicExtractionKind.NG) hidden else extractCompatPosts(
            snapshots, kind, context.tabKey, rules, context.boardKey,
            saidaneThreshold = settings.saidaneThreshold,
            quoteThreshold = settings.quoteThreshold
        ).mapTo(mutableSetOf(), ClassicPostSnapshot::postNo)
    }
    val candidates = if (selected != null) source else normallyFiltered
    val ngEnabled = settings.ngEnabled
    return candidates.copy(posts = candidates.posts.filter { post ->
        (selected == null || post.id in selected) &&
            (context.extraction == ClassicExtractionKind.NG || !ngEnabled || post.id !in hidden)
    })
}

/** True when [projectFutachaThread] returns the normally filtered page as is (nothing to hide or extract). */
internal fun isFutachaProjectionPassThrough(
    context: FutachaThreadProjection,
    rules: List<ClassicNgRule>,
    settings: FutachaThreadProjectionSettings,
    phashHidden: Set<String>
): Boolean = context.extraction == null && (!settings.ngEnabled || (rules.isEmpty() && phashHidden.isEmpty()))

/**
 * Whether the modern (header/word) NG ids are read by [projectFutachaThread]: they only count when NG is
 * enabled, or when the NG extraction itself is shown.
 */
internal fun futachaProjectionUsesModernNg(
    context: FutachaThreadProjection,
    settings: FutachaThreadProjectionSettings
): Boolean = settings.ngEnabled || context.extraction == ClassicExtractionKind.NG

/**
 * The Futacha page with the shared (compatibility) NG rules and extraction
 * applied. Returns null while a needed projection is still running, so the
 * initial frame waits instead of exposing posts that NG rules will hide. Later
 * projections keep the last accepted page mounted; when
 * nothing needs hiding or extracting the normal page is returned at once.
 * Image NG needs network hashes and is applied as its results arrive.
 */
/** Whether a stored NG rule applies to the thread shown ([tabKey] is the thread's, [boardKey] its board's). */
internal fun futachaThreadRuleApplies(rule: ClassicNgRule, tabKey: String, boardKey: String): Boolean = when (rule.kind) {
    ClassicNgKind.THREAD_IMAGE, ClassicNgKind.THREAD_IMAGE_PHASH -> rule.appliesToThreadImage(boardKey, tabKey)
    // ふたばー風・ふたったー風's "del＋レスNG" is scoped to the thread's address, not a tab key (L38), as としあき(仮) reads it.
    ClassicNgKind.THREAD_POST_NO -> rule.scopeKey == "*" || rule.scopeKey == tabKey ||
        com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(rule.scopeKey)?.let { compatTabKey(it.canonicalUrl) == tabKey } == true
    ClassicNgKind.THREAD_POSTER_ID, ClassicNgKind.THREAD_WORD,
    ClassicNgKind.THREAD_IGNORE, ClassicNgKind.THREAD_REFUSE -> rule.scopeKey == "*" || rule.scopeKey == tabKey
    else -> false
}

/**
 * What hides posts of the thread shown, for what takes text out of it: the reading voice (which goes on with the screen
 * off, so it asks here right before each post) and the AI passes. One for each thread screen.
 */
@Stable
internal class FutachaThreadHiding {
    /** The posts the list leaves out; null while the rules have not looked at the page and the rules of now. */
    var hiddenIds by mutableStateOf<Set<String>?>(null)
    /** The picture rules the list goes by, and what they were asked about. */
    var pictureInput by mutableStateOf(PictureNgInput(emptyList<Any>(), emptyList(), 0))
    var pictures by mutableStateOf<PictureVerdicts?>(null)

    /** Whether the voice may read [postId], waiting a moment for the rules and its picture. */
    suspend fun mayBeRead(postId: String): Boolean = awaitMayLeaveTheScreen {
        val hidden = hiddenIds
        when {
            hidden == null -> null
            postId in hidden -> false
            else -> pictures.mayLeaveTheScreen(postId, pictureInput)
        }
    }
}

/** The page the shared rules leave ([page], null while there is none yet), and whether it was made from what holds now. */
internal class FutachaFilteredPage(val page: ThreadPage?, val current: Boolean)

/** Everything a projection is made from: the key it runs again by, and what a finished one is checked against. */
private data class FutachaProjectionInput(
    val source: SameInstance<ThreadPage>,
    val normallyFiltered: SameInstance<ThreadPage>,
    val context: FutachaThreadProjection,
    val rules: List<ClassicNgRule>?,
    val settings: FutachaThreadProjectionSettings,
    val hiddenByPicture: Set<String>,
    val ngHeaders: List<String>,
    val ngWords: List<String>,
    val needsProjection: Boolean
)

private class FutachaProjected(val input: FutachaProjectionInput, val page: ThreadPage)

/**
 * Judges the pictures of [source] once for everything that asks, into [hiding]: as the hashes arrive, the stored and
 * remembered ones first (one wait for the whole batch left the NG'd images shown until every unknown
 * picture had been fetched), like the viewer and the gallery.
 */
@Composable
internal fun FutachaThreadPicturesEffect(hiding: FutachaThreadHiding, source: ThreadPage) {
    val features = LocalFutachaSharedFeatures.current
    val context = LocalFutachaThreadProjection.current
    val loadedRules = features?.let { it.store.ngRules.collectAsStateWithLifecycle<List<ClassicNgRule>?>(it.ngRulesState?.value).value }
    val rules = remember(loadedRules, context) {
        if (context == null) emptyList() else loadedRules.orEmpty().filter {
            it.kind == ClassicNgKind.THREAD_IMAGE_PHASH && it.appliesToThreadImage(context.boardKey, context.tabKey)
        }
    }
    val threshold = features?.value("thread", "threadImageNgPhashThreshold")?.toIntOrNull() ?: ClassicImagePhash.DEFAULT_THRESHOLD
    val input = PictureNgInput(source.posts, rules, threshold)
    // NG switched off, and the list of what NG hides itself, show these pictures' posts.
    val shownAnyway = features?.value("thread", "threadNg", "NG機能") == "OFF" || context?.extraction == ClassicExtractionKind.NG
    SideEffect { hiding.pictureInput = if (shownAnyway) PictureNgInput(source.posts, emptyList(), threshold) else input }
    LaunchedEffect(input, features, context?.tabKey) {
        val posts = if (rules.isEmpty() || context == null) emptyList() else
            withContext(AppDispatchers.parsing) { source.toCompatThreadSnapshot(context.tabKey, 0).posts }
        judgeCompatPictures(features?.httpClient, features?.store, posts, rules, threshold, madeFrom = source.posts) { hiding.pictures = it }
    }
}

@Composable
internal fun rememberFutachaFilteredThreadPage(
    source: ThreadPage,
    normallyFiltered: ThreadPage,
    ngHeaders: List<String>,
    ngWords: List<String>,
    postTextCache: ThreadPostTextCache? = null,
    /** The posts picture NG hides ([FutachaThreadPicturesEffect]). */
    phashHidden: Set<String>,
    /** False for what NG alone hides while an extraction narrows the list. */
    extracting: Boolean = true
): FutachaFilteredPage {
    val features = LocalFutachaSharedFeatures.current ?: return FutachaFilteredPage(normallyFiltered, current = true)
    val listContext = LocalFutachaThreadProjection.current ?: return FutachaFilteredPage(normallyFiltered, current = true)
    val context = if (extracting) listContext else listContext.copy(extraction = null)
    // null until the store delivered its rules; an empty initial list showed NG'd posts first.
    val loadedRules by features.store.ngRules.collectAsStateWithLifecycle<List<ClassicNgRule>?>(features.ngRulesState?.value)
    val rules = remember(loadedRules, context.tabKey, context.boardKey) {
        loadedRules?.filter { rule -> futachaThreadRuleApplies(rule, context.tabKey, context.boardKey) }
    }
    val settings = FutachaThreadProjectionSettings(
        ngEnabled = features.value("thread", "threadNg", "NG機能") != "OFF",
        saidaneThreshold = features.value("thread", "threadExtractSoudaneNum", "そうだねが多いレス")?.toIntOrNull() ?: 3,
        quoteThreshold = features.value("thread", "threadExtractQuoteNum", "返信が多いレス")?.toIntOrNull() ?: 3
    )
    val needsProjection = rules == null || context.extraction != null ||
        (settings.ngEnabled && rules.isNotEmpty())
    val input = FutachaProjectionInput(SameInstance(source), SameInstance(normallyFiltered), context, rules, settings,
        phashHidden, ngHeaders, ngWords, needsProjection)
    val result = key(context.tabKey) {
    val projected by produceState<FutachaProjected?>(null, input) {
        // The result is not read when nothing needs projecting; do not walk every post for it.
        if (!needsProjection) {
            // Nor kept: with a rule added later, an extraction closed long ago was shown until the new one was ready.
            value = null
            return@produceState
        }
        val currentRules = rules ?: return@produceState
        if (isFutachaProjectionPassThrough(context, currentRules, settings, phashHidden)) {
            value = FutachaProjected(input, normallyFiltered)
            return@produceState
        }
        val made = withContext(AppDispatchers.parsing) {
            // Posts the modern NG hides, found only when projectFutachaThread reads them; rules are
            // canonicalized once and bodies come from the screen's text cache (guarded by its lock).
            // Off the main thread too (re-audit M20: every post was matched there on each open and refresh).
            val modernNgHidden = if (futachaProjectionUsesModernNg(context, settings)) {
                findNgHiddenPostIds(source.posts, ngHeaders, ngWords, postTextCache)
            } else {
                emptySet()
            }
            projectFutachaThread(source, normallyFiltered, context, currentRules, settings,
                phashHidden, modernNgHidden)
        }
        value = FutachaProjected(input, made)
    }
    projected
    }
    if (!needsProjection) return FutachaFilteredPage(normallyFiltered, current = true)
    // Modern NG is already applied to normallyFiltered; only shared rules or an
    // extraction can hide more.
    return FutachaFilteredPage(result?.page, current = result?.input == input)
}
