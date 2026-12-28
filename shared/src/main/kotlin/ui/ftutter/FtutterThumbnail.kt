package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.site.largeThumbnailUrl
import com.valoser.futacha.shared.site.smallThumbnailUrl
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.valoser.futacha.shared.ui.rememberUnmeteredNetwork
import com.valoser.futacha.shared.ui.board.CatalogPreviewImage
import com.valoser.futacha.shared.ui.toshiaki.isCompatVideoMediaUrl
import com.valoser.futacha.shared.ui.image.HighQualityThumbnailMode
import com.valoser.futacha.shared.ui.image.LocalHighQualityThumbnailMode
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys

// Only URL launchers consume this preference. Track those reads without invalidating every reply on any setting write.
internal val LocalFtutterUseCustomTab = compositionLocalOf { true }

/** Futaba and ふたボード always use HTTPS, including legacy/imported useHttps=false settings. */
internal fun ftutterNetworkUrl(url: String): String {
    val parsed = runCatching { com.valoser.futacha.shared.network.url.Url(url) }.getOrNull() ?: return url
    if (parsed.protocol.name !in setOf("http", "https") ||
        !(parsed.host == "2chan.net" || parsed.host.endsWith(".2chan.net") ||
            parsed.host == com.valoser.futacha.shared.site.FUTABOARD_HOST)) return url
    return "https://" + url.substringAfter("://")
}

internal fun ftutterLoadHighResolution(policy: Int, wifi: Boolean): Boolean = policy == 2 || policy == 1 && wifi

internal data class FtutterThumbnailSources(val primary: String?, val fallback: String?)

internal fun ftutterThumbnailSources(
    thumbnailUrl: String?, fullImageUrl: String?, quality: Int, wifi: Boolean, catalog: Boolean = false,
    rewriteThumbnailPath: Boolean = true
): FtutterThumbnailSources {
    val high = ftutterLoadHighResolution(quality, wifi)
    val thumbnail = thumbnailUrl?.takeUnless(::isCompatVideoMediaUrl)
    val catalogThumb = if (rewriteThumbnailPath) {
        thumbnail?.let { if (high) largeThumbnailUrl(it) else smallThumbnailUrl(it) }
    } else thumbnail
    val full = if (catalog) catalogThumb.takeIf { high }
        else fullImageUrl?.takeIf { it.isNotBlank() && high && !isCompatVideoMediaUrl(it) }
    return FtutterThumbnailSources(
        (full ?: if (catalog) catalogThumb else thumbnail)?.let(::ftutterNetworkUrl),
        thumbnail?.takeIf { full != null && it != full }?.let(::ftutterNetworkUrl)
    )
}

/** Select the requested resolution before creating a request; LOW never silently downloads originals. */
@Composable
internal fun FtutterThumbnail(
    thumbnailUrl: String?, fullImageUrl: String?, targetSizePx: Int, contentDescription: String,
    modifier: Modifier = Modifier, fallbackTint: Color = Color.Gray, quality: Int = 0, catalog: Boolean = false,
    contentScale: androidx.compose.ui.layout.ContentScale? = null,
    rewriteThumbnailPath: Boolean = true
) {
    val wifi = rememberUnmeteredNetwork()
    val sources = ftutterThumbnailSources(thumbnailUrl, fullImageUrl, quality, wifi, catalog, rewriteThumbnailPath)
    CompositionLocalProvider(LocalHighQualityThumbnailMode provides HighQualityThumbnailMode.OFF) {
        CatalogPreviewImage(sources.primary, sources.fallback,
            targetSizePx, contentDescription, modifier, fallbackTint,
            allowThumbnailFallbackOnError = sources.fallback != null, contentScale = contentScale)
    }
}

@Composable
internal fun rememberFtutterUrlLauncher(preferences: Map<String, String>? = null): (String) -> Unit {
    val useCustomTab = preferences?.ftutterBool(FtutterKeys.USE_CUSTOM_TAB, true) ?: LocalFtutterUseCustomTab.current
    val launch = com.valoser.futacha.shared.ui.rememberUrlLauncher(useCustomTab)
    return remember(launch) { { url -> launch(ftutterNetworkUrl(url)) } }
}
