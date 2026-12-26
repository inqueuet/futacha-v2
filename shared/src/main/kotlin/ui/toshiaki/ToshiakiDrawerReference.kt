package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.R
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Explicit deletion checks all eligible tabs, including recently viewed ones. */
internal suspend fun checkCompatDeadTabCloseKeys(
    tabs: List<ClassicTab>,
    protectFavorites: Boolean,
    currentTabs: suspend () -> List<ClassicTab>,
    probeGone: suspend (String) -> Boolean
): Set<String> = coroutineScope {
    val permits = Semaphore(4)
    val candidates = tabs.distinctBy(ClassicTab::key)
        .filterNot { protectFavorites && it.favorite }
    val confirmed = candidates.map { tab ->
        async {
            val gone = tab.isDead || permits.withPermit {
                try {
                    withSilenceLimitOrNull(10_000L) { probeGone(tab.originalUrl) } == true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            }
            tab.takeIf { gone }
        }
    }.awaitAll().filterNotNull().associateBy(ClassicTab::key)
    // Re-read after network I/O: favorites and tabs can change while checking.
    currentTabs().filter { current ->
        val checked = confirmed[current.key]
        checked != null && checked.originalUrl == current.originalUrl &&
            (!protectFavorites || !current.favorite) &&
            (current.isDead || (!checked.isDead &&
                current.contentUpdatedAtEpochMillis == checked.contentUpdatedAtEpochMillis))
    }.mapTo(linkedSetOf(), ClassicTab::key)
}

internal val toshiakiReferenceDrawerToolbarKeys = listOf(
    "tabs",
    "history",
    "watcher",
    "check_all",
    "settings"
)

internal const val TOSHIAKI_REFERENCE_DRAWER_TOOLBAR_ICON_DP = 30
internal const val TOSHIAKI_REFERENCE_DRAWER_THREAD_ROW_DP = 50
internal const val TOSHIAKI_REFERENCE_DRAWER_THREAD_THUMBNAIL_DP = 40
internal const val TOSHIAKI_REFERENCE_DRAWER_WATCHER_ROW_DP = 60
internal const val TOSHIAKI_REFERENCE_DRAWER_WATCHER_THUMBNAIL_DP = 50
internal const val TOSHIAKI_REFERENCE_DRAWER_PROTECT_FAVORITES_DEFAULT = true

internal enum class ToshiakiDrawerTabCloseAction {
    SELECTED,
    BELOW,
    OTHERS,
    DEAD,
    ALL
}

/**
 * DrawerTabFragment applies the protect checkbox to every deletion command,
 * including the single selected row. The checkbox is dialog-local and starts
 * checked every time the reference dialog is created.
 */
internal fun toshiakiDrawerTabCloseKeys(
    tabs: List<ClassicTab>,
    selectedKey: String,
    action: ToshiakiDrawerTabCloseAction,
    protectFavorites: Boolean = TOSHIAKI_REFERENCE_DRAWER_PROTECT_FAVORITES_DEFAULT
): Set<String> {
    val uniqueTabs = tabs.distinctBy(ClassicTab::key)
    val selectedIndex = uniqueTabs.indexOfFirst { it.key == selectedKey }
    val candidates = when (action) {
        ToshiakiDrawerTabCloseAction.SELECTED -> uniqueTabs.getOrNull(selectedIndex)?.let(::listOf).orEmpty()
        ToshiakiDrawerTabCloseAction.BELOW -> if (selectedIndex < 0) emptyList() else uniqueTabs.drop(selectedIndex + 1)
        ToshiakiDrawerTabCloseAction.OTHERS -> uniqueTabs.filterNot { it.key == selectedKey }
        ToshiakiDrawerTabCloseAction.DEAD -> uniqueTabs.filter(ClassicTab::isDead)
        ToshiakiDrawerTabCloseAction.ALL -> uniqueTabs
    }
    return candidates
        .filterNot { protectFavorites && it.favorite }
        .mapTo(linkedSetOf(), ClassicTab::key)
}

/** Exact reference app/reference app artwork for DrawerMultiFragment.setupToolbar(). */
internal fun toshiakiDrawerToolbarArtwork(key: String): ToshiakiToolbarArtwork =
    ToshiakiToolbarArtwork.Resource(
        when (key) {
            "tabs" -> R.drawable.menu_ico_drawer_toolbar_tab
            "history" -> R.drawable.menu_ico_drawer_toolbar_history
            "watcher" -> R.drawable.menu_ico_drawer_toolbar_watcher
            "check_all" -> R.drawable.menu_ico_drawer_toolbar_check
            "settings" -> R.drawable.menu_ico_drawer_toolbar_setting
            else -> error("Unknown reference drawer toolbar key: $key")
        }
    )

internal fun toshiakiDrawerHeaderTitle(
    page: ClassicDrawerPage,
    watcher: ToshiakiExternalWatcherSnapshot
): String = when (page) {
    ClassicDrawerPage.TABS -> "閲覧中のスレッド"
    ClassicDrawerPage.HISTORY -> "履歴"
    ClassicDrawerPage.WATCHER -> watcher.message
        ?.takeIf { !watcher.available && it.isNotBlank() }
        ?: "巡回結果"
}

internal data class ToshiakiDrawerReplyPresentation(
    val readCount: String,
    val increase: String
)

/**
 * The reference stores the last body count in intRes and a newer catalog
 * probe in intResCheck.  Its rows show the former on top and only a positive
 * `+N` delta below it.
 */
internal fun toshiakiDrawerReplyPresentation(
    readReplyCount: Int,
    latestReplyCount: Int
): ToshiakiDrawerReplyPresentation {
    val read = readReplyCount.coerceAtLeast(0)
    val latest = latestReplyCount.coerceAtLeast(read)
    return ToshiakiDrawerReplyPresentation(
        readCount = read.takeIf { it > 0 }?.toString().orEmpty(),
        increase = (latest - read).takeIf { it > 0 }?.let { "+$it" }.orEmpty()
    )
}

internal fun formatCompatDrawerThreadTimestamp(
    epochMillis: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val local = Instant.fromEpochMilliseconds(epochMillis.coerceAtLeast(0L))
        .toLocalDateTime(timeZone)
    return local.format(DateText.SHORT_MONTH_DAY_MINUTE)
}

internal fun formatCompatDrawerWatcherTimestamp(
    epochMillis: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val local = Instant.fromEpochMilliseconds(epochMillis.coerceAtLeast(0L))
        .toLocalDateTime(timeZone)
    return local.format(DateText.KANJI_MONTH_DAY_MINUTE)
}

internal fun toshiakiDrawerThreadSubtitle(
    epochMillis: Long,
    boardName: String,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String = "${formatCompatDrawerThreadTimestamp(epochMillis, timeZone)} $boardName"
