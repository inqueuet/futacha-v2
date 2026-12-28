package com.valoser.futacha.shared.repo

import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.network.HttpBoardApi
import com.valoser.futacha.shared.network.createStandaloneHttpBoardApi
import com.valoser.futacha.shared.parser.createHtmlParser
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardRepository
import com.valoser.futacha.shared.repo.futaboard.FutaboardRepository

/**
 * The Futaba repository (with あいもげ and ふたボード routing) over [api] (10-7b: a [HttpBoardApi] on the app's Futaba port). The default makes its own client,
 * closed with the repository.
 */
fun createRemoteBoardRepository(
    api: HttpBoardApi = createStandaloneHttpBoardApi(),
    cookieRepository: CookieRepository? = null,
    catalogFetchSettingsProvider: suspend () -> CatalogFetchSettings = { CatalogFetchSettings() }
): BoardRepository {
    val parser = createHtmlParser()
    return withSiteRouting(
        futaba = DefaultBoardRepository(
            api = api,
            parser = parser,
            cookieRepository = cookieRepository,
            catalogFetchSettingsProvider = catalogFetchSettingsProvider
        ),
        futaboard = FutaboardRepository(api, cookieRepository)
    )
}

/**
 * [futaba] with あいもげ boards sent to an [AimogeBoardRepository] on the cookie-less あいもげ port (taken on the first
 * あいもげ request), and ふたボード boards to [futaboard]. While あいもげ is off nothing reaches its repository.
 */
fun withSiteRouting(
    futaba: BoardRepository,
    futaboard: BoardRepository,
    makeAimogeClient: () -> com.valoser.futacha.shared.network.http.FutachaHttp = AimogeSharedClient::http
): BoardRepository = RoutingBoardRepository(
    futaba,
    AimogeBoardRepository.sharedClient(
        makeAimogeClient,
        pausedNow = com.valoser.futacha.shared.repo.SiteRefreshPause::sitePausedNow,
        onReadError = com.valoser.futacha.shared.repo.SiteRefreshPause::recordError,
        boardPause = com.valoser.futacha.shared.repo.SiteRefreshPause
    ),
    futaboard
)
