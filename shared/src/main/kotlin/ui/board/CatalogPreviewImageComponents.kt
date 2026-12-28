package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.site.smallThumbnailUrl
import com.valoser.futacha.shared.ui.image.LocalThumbnailGifAnimation
import com.valoser.futacha.shared.ui.image.thumbnailStaysStill
import com.valoser.futacha.shared.ui.rememberUnmeteredNetwork
import com.valoser.futacha.shared.ui.image.failureOf
import com.valoser.futacha.shared.ui.privacy.privacyMediaFilter
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptAiBadge

import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.ui.image.FutabaExtensionFallbackPolicy
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.VideoThumbnailRequestPriority
import com.valoser.futacha.shared.ui.image.drawnCropped
import com.valoser.futacha.shared.ui.image.futabaExtensionFallbackPolicy
import com.valoser.futacha.shared.ui.image.stillPicture
import com.valoser.futacha.shared.ui.image.videoThumbnailRequestPriority

@Composable
internal fun CatalogPreviewImage(
    thumbnailUrl: String?,
    fullImageUrl: String?,
    /** The side of the box in pixels: at least the box as it is laid out, or the picture is stretched and blurred. */
    targetSizePx: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    fallbackTint: Color = Color.Gray,
    /** The secondary URL is a cheaper thumbnail, so it is safe after any primary-image failure. */
    allowThumbnailFallbackOnError: Boolean = false,
    /** How the picture fills its box; null follows the shared "トリミング" setting (crop unless it is off), as before. */
    contentScale: ContentScale? = null,
    rewriteThumbnailPath: Boolean = true
) {
    val platformContext = LocalPlatformContext.current
    val features = LocalFutachaSharedFeatures.current
    val imageLoader = if (features == null) LocalFutachaImageLoader.current
        else com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader.current
    val lowQuality = features?.value("catalog", "catalogEco") == "ON" ||
        (features?.value("catalog", "catalogMobileEco") == "ON" && !rememberUnmeteredNetwork())
    val crop = contentScale?.let { it == ContentScale.Crop }
        ?: features?.value("catalog", "catalogThumbCrop")?.let { it == "ON" } ?: true
    // Eco OFF means normal thumbnails, not original-resolution downloads.
    val candidates = remember(thumbnailUrl, fullImageUrl, lowQuality, rewriteThumbnailPath) {
        listOfNotNull(thumbnailUrl?.takeIf { lowQuality && rewriteThumbnailPath }?.let(::smallThumbnailUrl),
            thumbnailUrl, fullImageUrl).filter(String::isNotBlank).distinct()
    }
    var candidateIndex by remember(candidates) { mutableIntStateOf(0) }
    val activeUrl = candidates.getOrNull(candidateIndex)
    // An original that moves (ふたったー風's pictures and あぷ小 previews ask for the original itself) follows the shared
    // 「サムネイルのGIFを動かす」 as an upgraded thumbnail does: it moved whatever the switch said.
    val still = thumbnailStaysStill(activeUrl, LocalThumbnailGifAnimation.current)
    val imageRequest = remember(activeUrl, targetSizePx, crop, still) {
        ImageRequest.Builder(platformContext)
            .data(activeUrl)
            .crossfade(false)
            .size(targetSizePx, targetSizePx).drawnCropped(crop)
            // Futaba thumbnails are at most 250px: never enlarge them while decoding.
            .precision(coil3.size.Precision.INEXACT)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .videoThumbnailRequestPriority(VideoThumbnailRequestPriority.PREFETCH)
            .futabaExtensionFallbackPolicy(
                FutabaExtensionFallbackPolicy(
                    maxAttempts = 5,
                    allowVideoFallback = true,
                    preferStaticCandidates = true,
                    maxVideoAttempts = 2,
                    videoFallbackTimeoutMillis = CATALOG_VIDEO_FALLBACK_TIMEOUT_MILLIS,
                    negativeCacheTtlMillis = CATALOG_FALLBACK_NEGATIVE_CACHE_TTL_MILLIS
                )
            )
            .stillPicture(still)
            .build()
    }
    val imagePainter = rememberAsyncImagePainter(
        model = imageRequest,
        imageLoader = imageLoader
    )
    val imageState by imagePainter.state.collectAsStateWithLifecycle()

    // Only the error of the candidate shown: the one before stays in the state for a moment after a step, and read
    // again it skipped /thumb/ for the full-size original (see failureOf).
    val failure = imageState.failureOf(imageRequest)
    val canAdvance = failure != null &&
        shouldAdvanceCatalogPreviewCandidate(candidateIndex, candidates, fullImageUrl, failure, allowThumbnailFallbackOnError)
    LaunchedEffect(imageState, activeUrl, candidateIndex, candidates.size) {
        if (activeUrl.isNullOrBlank()) return@LaunchedEffect
        if (canAdvance) {
            candidateIndex += 1
        }
    }

    val shouldShowFallback = activeUrl.isNullOrBlank() ||
        (failure != null && !canAdvance)

    val highQualityMode = com.valoser.futacha.shared.ui.image.LocalHighQualityThumbnailMode.current
    // The catalog tag's width/height describe the 50px /cat/ image, so use the
    // decoded /thumb/ size. Catalog pages state no file size: cached originals only.
    val decodedWidth = imagePainter.intrinsicSize.width.takeIf { it.isFinite() }?.toInt()
    val decodedHeight = imagePainter.intrinsicSize.height.takeIf { it.isFinite() }?.toInt()
    val highQualityPlan = remember(highQualityMode, fullImageUrl, activeUrl, thumbnailUrl, decodedWidth, decodedHeight, targetSizePx, lowQuality, crop) {
        if (lowQuality || activeUrl != thumbnailUrl) null
        else com.valoser.futacha.shared.ui.image.planHighQualityThumbnail(
            mode = highQualityMode,
            originalUrl = fullImageUrl,
            thumbnailUrl = activeUrl,
            thumbnailWidthPx = decodedWidth,
            thumbnailHeightPx = decodedHeight,
            boxWidthPx = targetSizePx,
            boxHeightPx = targetSizePx,
            originalSize = com.valoser.futacha.shared.ui.image.OriginalSize.Unknown,
            // Motion is acceptable in the catalog.
            allowAnimation = true,
            crop = crop
        )
    }
    val highQualityPainter = com.valoser.futacha.shared.ui.image.rememberHighQualityThumbnailOverride(
        plan = highQualityPlan,
        thumbnailReady = imageState is AsyncImagePainter.State.Success,
        imageLoader = imageLoader
    )
    val promptMetadata = rememberGenerationMetadata(fullImageUrl, imageState)
    Box(modifier.privacyMediaFilter()) {
        if (shouldShowFallback) {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = fallbackTint,
                modifier = Modifier.align(Alignment.Center)
            )
        } else {
            Image(
                painter = highQualityPainter ?: imagePainter,
                contentDescription = contentDescription,
                contentScale = contentScale ?: if (crop) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
        PromptAiBadge(promptMetadata, Modifier.align(Alignment.BottomEnd))
    }
}

private const val CATALOG_VIDEO_FALLBACK_TIMEOUT_MILLIS = 2_500L
private const val CATALOG_FALLBACK_NEGATIVE_CACHE_TTL_MILLIS = 60_000L

/**
 * The next catalog preview candidate after a failed one. Stepping between thumbnail
 * variants (eco /cat/ -> /thumb/) is always allowed, but the original is a full-size
 * download: like the thread thumbnails it is tried only when the thumbnail is really
 * gone (404/410), not after a timeout or another transient failure.
 */
internal fun shouldAdvanceCatalogPreviewCandidate(
    candidateIndex: Int,
    candidates: List<String>,
    fullImageUrl: String?,
    failure: Throwable?,
    allowThumbnailFallbackOnError: Boolean = false
): Boolean {
    val next = candidates.getOrNull(candidateIndex + 1) ?: return false
    return allowThumbnailFallbackOnError || next != fullImageUrl || com.valoser.futacha.shared.ui.image.isMissingImage(failure)
}
