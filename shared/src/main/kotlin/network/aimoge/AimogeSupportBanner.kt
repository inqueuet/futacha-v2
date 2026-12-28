package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.util.readResponseBody
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val BANNER_ADDRESS = "https://ads.nijiurachan.net/ads/serve?slot=default&category=safe&n=1"
private const val BANNER_BASE = "https://ads.nijiurachan.net/"
private const val BANNER_CATEGORY = "safe"
private const val MAX_BANNER_SIDE = 4096

/** The size the site's own frame has when a banner tells none. */
internal const val AIMOGE_BANNER_WIDTH = 468
internal const val AIMOGE_BANNER_HEIGHT = 60

@Serializable
private data class SupportBannersDto(val category: String? = null, val ads: List<SupportBannerDto> = emptyList())

@Serializable
private data class SupportBannerDto(
    val category: String? = null,
    val title: String? = null,
    @kotlinx.serialization.SerialName("image_url") val imageUrl: String? = null,
    @kotlinx.serialization.SerialName("image_width") val imageWidth: Int? = null,
    @kotlinx.serialization.SerialName("image_height") val imageHeight: Int? = null,
    @kotlinx.serialization.SerialName("image_alt") val imageAlt: String? = null,
    @kotlinx.serialization.SerialName("click_url") val clickUrl: String? = null,
)

/** A banner あいもげ shows for its supporters (an advertisement). [clickUrl] is null when it leads nowhere. */
internal data class AimogeSupportBanner(val imageUrl: String, val width: Int, val height: Int, val label: String, val clickUrl: String?)

private val bannerJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

/**
 * The banner of an answer, or null when it has none that may be shown. As the site's own page reads it: the picture over
 * https only, and a tap leads only to あいもげ itself, whatever the answer names. Only the banners fit for everyone
 * (`safe`) are asked for and taken, on the boards for adults too.
 */
internal fun parseAimogeSupportBanner(body: String): AimogeSupportBanner? {
    val answer = bannerJson.decodeFromString(SupportBannersDto.serializer(), body)
    val ad = answer.ads.firstOrNull()?.takeIf { answer.category == BANNER_CATEGORY && it.category == BANNER_CATEGORY } ?: return null
    val image = httpsAddress(ad.imageUrl) ?: return null
    val sized = ad.imageWidth in 1..MAX_BANNER_SIDE && ad.imageHeight in 1..MAX_BANNER_SIDE
    return AimogeSupportBanner(
        imageUrl = image.toString(),
        width = if (sized) checkNotNull(ad.imageWidth) else AIMOGE_BANNER_WIDTH,
        height = if (sized) checkNotNull(ad.imageHeight) else AIMOGE_BANNER_HEIGHT,
        label = ad.imageAlt?.trim()?.ifEmpty { null } ?: ad.title?.trim().orEmpty(),
        clickUrl = httpsAddress(ad.clickUrl)?.takeIf { it.port == -1 && (it.host == "nijiurachan.net" || it.host.endsWith(".nijiurachan.net")) }?.toString(),
    )
}

private fun httpsAddress(address: String?): URI? {
    if (address.isNullOrBlank()) return null
    val uri = runCatching { URI(BANNER_BASE).resolve(address.trim()) }.getOrNull() ?: return null
    return uri.takeIf { it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrEmpty() && it.rawUserInfo == null }
}

/**
 * One banner, or null when there is none now or it could not be read (an advertisement that is missing is no failure to
 * tell). The site counts each read as one showing: call it only as the banner's place comes on the screen.
 */
internal suspend fun fetchAimogeSupportBanner(): AimogeSupportBanner? = withContext(Dispatchers.Default) {
    runSuspendCatchingPreservingCancellation {
        readResponseBody {
            AimogeSharedClient.http().execute(aimogeRequest(HttpMethodName.GET, BANNER_ADDRESS, boardKey = null, apiHeaders = false)) { response ->
                if (response.status == 200) parseAimogeSupportBanner(readAimogeControlBody(response)) else null
            }
        }
    }.getOrNull()
}
