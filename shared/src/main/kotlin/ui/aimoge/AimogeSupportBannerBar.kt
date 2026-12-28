package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil3.compose.rememberAsyncImagePainter
import com.valoser.futacha.shared.network.aimoge.AIMOGE_BANNER_HEIGHT
import com.valoser.futacha.shared.network.aimoge.AIMOGE_BANNER_WIDTH
import com.valoser.futacha.shared.network.aimoge.AimogeSupportBanner
import com.valoser.futacha.shared.network.aimoge.fetchAimogeSupportBanner
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.boardSiteOf
import com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.rememberImageRequestWithin
import com.valoser.futacha.shared.ui.rememberUrlLauncher

/** The setting of the four modes: "ON" shows the banners; without a value they are off (owner 2026-12-27: the store's review). */
internal const val AIMOGE_SUPPORT_BANNER_STORAGE_KEY = "compat.common.aimogeSupportBanner"

internal fun aimogeSupportBannerOn(preferences: Map<String, String>): Boolean = preferences[AIMOGE_SUPPORT_BANNER_STORAGE_KEY] == "ON"

/** Whether the person turned the banners on, for every screen under the mode's root; off where nobody says. */
internal val LocalAimogeSupportBannerOn = staticCompositionLocalOf<State<Boolean>?> { null }

@Composable
internal fun rememberAimogeSupportBannerOn(preferences: State<Map<String, String>>): State<Boolean> =
    remember(preferences) { derivedStateOf { aimogeSupportBannerOn(preferences.value) } }

private sealed interface BannerRead {
    data object Reading : BannerRead
    data class Done(val banner: AimogeSupportBanner?) : BannerRead
}

/**
 * あいもげの支援バナー（広告）：設定で有効にした時だけ、あいもげの板とスレ（[address]）の上に 1 つ出す。無効の時は何も出さず、
 * 広告のサーバーにも読みに行かない。読んでいる間も同じ高さを空けておく（後から下の行がずれて、バナーを押してしまわないように）。
 */
@Composable
internal fun AimogeSupportBannerBar(address: String?) {
    if (LocalAimogeSupportBannerOn.current?.value != true || address == null || !LocalFutachaAppUnlocked.current) return
    if (!AimogeAvailability.sitesEnabled || remember(address) { boardSiteOf(address) } != BoardSite.AIMOGE) return
    val read by produceState<BannerRead>(BannerRead.Reading, address) {
        value = BannerRead.Reading
        value = BannerRead.Done(fetchAimogeSupportBanner())
    }
    val now = read
    if (now is BannerRead.Done && now.banner == null) return
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp, vertical = 2.dp).testTag("aimoge-support-banner"),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        Text("広告", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 4.dp))
        Box(Modifier.height(BANNER_HEIGHT).weight(1f, fill = false)) {
            if (now is BannerRead.Done && now.banner != null) BannerPicture(now.banner)
        }
    }
}

private val BANNER_HEIGHT = 44.dp

@Composable
private fun BannerPicture(banner: AimogeSupportBanner) {
    val openUrl = rememberUrlLauncher()
    val width = BANNER_HEIGHT * AIMOGE_BANNER_WIDTH / AIMOGE_BANNER_HEIGHT
    Image(
        painter = rememberAsyncImagePainter(
            model = rememberImageRequestWithin(banner.imageUrl, width, BANNER_HEIGHT, crop = false), imageLoader = LocalFutachaImageLoader.current
        ),
        contentDescription = "広告：${banner.label}", contentScale = ContentScale.Fit,
        modifier = Modifier.aspectRatio(banner.width.toFloat() / banner.height).testTag("aimoge-support-banner-picture")
            .then(if (banner.clickUrl != null) Modifier.clickable(onClickLabel = "広告のページを開く") { openUrl(banner.clickUrl) } else Modifier)
    )
}
