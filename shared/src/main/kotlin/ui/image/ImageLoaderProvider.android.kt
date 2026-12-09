package com.valoser.futacha.shared.ui.image

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import android.os.Environment
import android.os.Build
import coil3.ImageLoader
import coil3.ComponentRegistry
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.video.VideoFrameDecoder
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import java.io.File

/**
 * [videoClient] is the image OkHttpClient a remote video's first frame is read through (the URL guard, cookies, identity
 * and the image policy on every redirect hop); without one, no remote video frame is read here.
 */
fun ComponentRegistry.Builder.addPlatformImageComponents(videoClient: okhttp3.OkHttpClient? = null) {
    add(CompatFixtureUriFetcher.Factory())
    add(CompatApngDecoder.Factory())
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        add(CompatAwebpDecoder.Factory())
    }
    // A remote video gives its first frame without downloading the whole file (audit 2026-11-17 M4).
    videoClient?.let { add(AndroidRemoteVideoFrameFetcher.Factory(it)) }
    add(VideoFrameDecoder.Factory())
    add(CompatFallbackGifDecoder.Factory())
    // Coil's ImageDecoder-backed factory handles animated WebP on API 28+
    // (and GIF as well). The legacy fallback remains necessary on older APIs.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        add(AnimatedImageDecoder.Factory())
    }
    add(GifDecoder.Factory())
}

/**
 * The shared loader supplies its own component registry. Resolve the
 * checked-in tutorial drawable by resource name before Coil's numeric-only
 * Android resource fetcher handles the request.
 */
private class CompatFixtureUriFetcher(
    private val resourceId: Int,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val context = options.context
        val drawable = ResourcesCompat.getDrawable(context.resources, resourceId, context.theme)
            ?: error("Could not resolve Android resource: $resourceId")
        return ImageFetchResult(
            image = drawable.toBitmap().asImage(),
            isSampled = false,
            dataSource = DataSource.DISK
        )
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(
            data: Uri,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher? {
            // Every image URI passes here; only this app's own resource URIs are taken apart (audit 40).
            if (data.scheme != ANDROID_RESOURCE_SCHEME) return null
            val (type, name) = compatFixtureResourceTypeAndName(data.toString(), options.context.packageName) ?: return null
            val resourceId = options.context.resources.getIdentifier(name, type, options.context.packageName)
            return if (resourceId != 0) CompatFixtureUriFetcher(resourceId, options) else null
        }
    }
}

private const val ANDROID_RESOURCE_SCHEME = "android.resource"

/**
 * The type and name of `android.resource://<packageName>/<type>/<name>`, or null for any other address: an address of
 * another scheme or package is refused before it is split.
 */
internal fun compatFixtureResourceTypeAndName(raw: String, packageName: String): Pair<String, String>? {
    val prefix = "$ANDROID_RESOURCE_SCHEME://$packageName/"
    if (!raw.startsWith(prefix)) return null
    val rest = raw.substring(prefix.length)
    val slash = rest.indexOf('/')
    if (slash <= 0 || slash == rest.length - 1 || rest.indexOf('/', slash + 1) >= 0) return null
    return rest.substring(0, slash) to rest.substring(slash + 1)
}

fun getPlatformDiskCacheDirectory(
    platformContext: Context?,
    location: CompatibilityCacheLocation = CompatibilityCacheLocation.INTERNAL
): String? {
    val context = platformContext ?: return null
    val root = resolvePlatformCacheRoot(context, location)
    return File(root, IMAGE_DISK_CACHE_DIR).absolutePath
}

/**
 * The free space the compat settings show beside each cache location (the reference app's number). It is shown, not used
 * to decide whether to write, so it stays the plain free space: allocatable bytes would add other apps' clearable cache.
 */
@SuppressLint("UsableSpace")
fun getPlatformCacheAvailableBytes(
    platformContext: Context?,
    location: CompatibilityCacheLocation = CompatibilityCacheLocation.INTERNAL
): Long? {
    val context = platformContext ?: return null
    return runCatching { resolvePlatformCacheRoot(context, location).usableSpace }
        .getOrNull()
        ?.takeIf { it >= 0L }
}

private fun resolvePlatformCacheRoot(
    context: Context,
    location: CompatibilityCacheLocation
): File {
    val internalRoot = File(context.applicationInfo.dataDir, "cache")
    return when (location) {
        CompatibilityCacheLocation.INTERNAL -> internalRoot
        CompatibilityCacheLocation.DEVICE -> context.externalCacheDir ?: internalRoot
        CompatibilityCacheLocation.EXTERNAL_SD -> getExternalFilesDirsSafely(context)
            .asSequence()
            .filterNotNull()
            .firstOrNull(::isRemovableStorageDirectory)
            ?: internalRoot
    }
}

fun isPlatformRemovableCacheAvailable(platformContext: Context?): Boolean {
    val context = platformContext ?: return false
    return getExternalFilesDirsSafely(context)
        .asSequence()
        .filterNotNull()
        .any(::isRemovableStorageDirectory)
}

private fun getExternalFilesDirsSafely(context: Context): Array<File?> =
    runCatching { context.getExternalFilesDirs(null) }.getOrDefault(emptyArray())

/**
 * Some devices and test environments expose external-files paths which are not
 * registered as storage volumes. Android throws [IllegalArgumentException]
 * instead of returning false when such a path is passed to
 * [Environment.isExternalStorageRemovable]. Treat those entries as unavailable
 * so opening the compatibility settings screen cannot crash the app.
 */
internal fun isRemovableStorageDirectory(
    directory: File,
    removableCheck: (File) -> Boolean = Environment::isExternalStorageRemovable,
): Boolean = runCatching { removableCheck(directory) }.getOrDefault(false)

internal fun platformImageMemoryPressureInterceptor(gate: AdaptiveImageRequestGate): coil3.intercept.Interceptor =
    ImageMemoryPressureInterceptor(gate)
