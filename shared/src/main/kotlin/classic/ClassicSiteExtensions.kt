package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.site.isSiteAddressShown
import com.valoser.futacha.shared.site.upgradeOfficialFutabaHttpUrl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * The board with its 2chan address over https (L100): としあき(仮)'s stores keep a board's original address for
 * fetching and posting, and an http one (imported before the AppState boards moved to https, or added by the AI)
 * could not post and, on iOS, not load. The canonical address (the board's key) is https already, so it is unchanged.
 */
fun ClassicBoard.withOfficialHttps(): ClassicBoard {
    val upgraded = upgradeOfficialFutabaHttpUrl(originalUrl)
    return if (upgraded == originalUrl) this else copy(originalUrl = upgraded)
}

/** The tabs whose thread is shown ([isSiteAddressShown]). */
fun Flow<List<ClassicTab>>.shownSiteTabs(): Flow<List<ClassicTab>> =
    this.map { tabs: List<ClassicTab> -> if (AimogeAvailability.sitesEnabled) tabs else tabs.filter { isSiteAddressShown(it.canonicalUrl) } }
