@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.network.http.*
import com.valoser.futacha.shared.util.readResponseBody
import com.valoser.futacha.shared.media.FutabaMediaKind
import com.valoser.futacha.shared.media.classifyFutabaMedia
import com.valoser.futacha.shared.media.mediaFileExtension
import com.valoser.futacha.shared.network.readBoundedHttpResponseBytes
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.MimeType
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.network.url.URLBuilder
import com.valoser.futacha.shared.network.url.resolveUrlReference
import com.valoser.futacha.shared.network.url.encodeURLParameter
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The reference app exposes ascii2d as a user-configurable image-search endpoint.  The
 * compatibility mode keeps that escape hatch, but only permits the provider
 * host itself so a pasted setting cannot silently turn the image action into
 * an arbitrary POST target.
 */
internal const val DEFAULT_COMPAT_ASCII2D_ENDPOINT =
    "https://ascii2d.net/imagesearch/search"

// The reference app does not silently start a network search on first use.
// It presents the ascii2d registration dialog once, then remembers that the
// provider has been enabled. Keep the endpoint separate so installations
// created by an earlier compatibility build remain usable.
internal const val TOSHIAKI_ASCII2D_ENABLED_KEY = "compat.common.commonAscii2dSearch"

internal const val TOSHIAKI_ASCII2D_ENDPOINT_KEY = "compat.image_search.ascii2d_url"

internal fun toshiakiAscii2dEndpoint(preferences: Map<String, String>): String =
    preferences[TOSHIAKI_ASCII2D_ENDPOINT_KEY]
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?: DEFAULT_COMPAT_ASCII2D_ENDPOINT

internal const val TOSHIAKI_ASCII2D_ENDPOINT_HINT =
    "検索先のURLは、設定の「画像検索」→「二次元画像類似検索のURL」で変更・初期値に戻せます。"

/** A mistyped endpoint fails every search: say where it is corrected, not only that it failed. */
internal fun toshiakiAscii2dFailureMessage(message: String, endpoint: String): String =
    if (endpoint.trim() == DEFAULT_COMPAT_ASCII2D_ENDPOINT) message else "$message\n$TOSHIAKI_ASCII2D_ENDPOINT_HINT"

internal fun isCompatAscii2dRegistered(preferences: Map<String, String>): Boolean {
    val configured = preferences[TOSHIAKI_ASCII2D_ENDPOINT_KEY]?.trim().orEmpty()
    // A valid endpoint is also treated as an explicit registration. This is
    // the migration path for builds that exposed the custom endpoint before
    // the reference-compatible first-use gate was added.
    return (configured.isNotEmpty() && isValidCompatAscii2dEndpoint(configured)) ||
        (preferences[TOSHIAKI_ASCII2D_ENABLED_KEY] == "ON" &&
            isValidCompatAscii2dEndpoint(toshiakiAscii2dEndpoint(preferences)))
}

internal enum class ToshiakiImageSearchEngine(
    val preferenceName: String,
    val label: String
) {
    TINEYE("TinEye Search", "TinEye Search"),
    IQDB("IQDB Search", "IQDB Search"),
    SAUCENAO("SauceNAO Search", "SauceNAO Search"),
    YANDEX("Yandex画像検索", "Yandex画像検索")
}

internal enum class ToshiakiImageSearchMethod { FILE, URL }

internal sealed interface ToshiakiImageSearchResult {
    val title: String

    data class RemoteUrl(
        override val title: String,
        val url: String
    ) : ToshiakiImageSearchResult

    data class InlineHtml(
        override val title: String,
        val html: String,
        val baseUrl: String
    ) : ToshiakiImageSearchResult
}

/** Exact selectable providers exposed by reference app (old-ui-18-10b). */
internal enum class ToshiakiImageSearchTarget(
    val id: String,
    val label: String,
    val method: ToshiakiImageSearchMethod,
    val urlTemplate: String? = null
) {
    GOOGLE_FILE("google.file", "Google画像検索 (File)", ToshiakiImageSearchMethod.FILE),
    GOOGLE_URL(
        "google.url", "Google画像検索 (URL)", ToshiakiImageSearchMethod.URL,
        "https://www.google.com/searchbyimage?hl=ja&safe=off&client=chrome&image_url=%s"
    ),
    LENS_FILE("lens.file", "Google Lens (File)", ToshiakiImageSearchMethod.FILE),
    LENS_URL(
        "lens.url", "Google Lens (URL)", ToshiakiImageSearchMethod.URL,
        "https://lens.google.com/uploadbyurl?url=%s"
    ),
    ASCII2D_URL("ascii2d.url", "二次元画像類似検索 (URL)", ToshiakiImageSearchMethod.URL),
    TINEYE_URL(
        "tineye.url", "TinEye Search (URL)", ToshiakiImageSearchMethod.URL,
        "https://tineye.com/search/?url=%s"
    ),
    IQDB_FILE("iqdb.file", "IQDB Search (File)", ToshiakiImageSearchMethod.FILE),
    IQDB_URL("iqdb.url", "IQDB Search (URL)", ToshiakiImageSearchMethod.URL, "https://iqdb.org/?url=%s"),
    SAUCENAO_FILE("saucenao.file", "SauceNAO Search (File)", ToshiakiImageSearchMethod.FILE),
    SAUCENAO_URL(
        "saucenao.url", "SauceNAO Search (URL)", ToshiakiImageSearchMethod.URL,
        "https://saucenao.com/search.php?db=999&url=%s"
    ),
    YANDEX_FILE("yandex.file", "Yandex画像検索 (File)", ToshiakiImageSearchMethod.FILE),
    YANDEX_URL(
        "yandex.url", "Yandex画像検索 (URL)", ToshiakiImageSearchMethod.URL,
        "https://yandex.com/images/search?rpt=imageview&url=%s"
    ),
    BING_URL(
        "bing.url", "Bing Visual Search (URL)", ToshiakiImageSearchMethod.URL,
        "https://www.bing.com/images/search?view=detailv2&iss=sbi&form=SBIVSP&q=imgurl:%s"
    )
}

internal val DEFAULT_COMPAT_IMAGE_SEARCH_TARGETS = setOf(
    ToshiakiImageSearchTarget.LENS_FILE,
    ToshiakiImageSearchTarget.ASCII2D_URL
)

/** Reverse-image search modes exposed from the media action menu. */
internal enum class ToshiakiGoogleImageSearchMode(
    val label: String
) {
    LEGACY("Google画像検索 (URL)"),
    GOOGLE_FILE("Google画像検索 (File)"),
    LENS_URL("Google Lens (URL)"),
    LENS_FILE("Google Lens (File)")
}

internal const val TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY = "compat.image_search.engines"

internal fun parseCompatImageSearchTargets(raw: String?): List<ToshiakiImageSearchTarget> {
    if (raw == null) return ToshiakiImageSearchTarget.entries.filter { it in DEFAULT_COMPAT_IMAGE_SEARCH_TARGETS }
    val values = raw.split('|').map(String::trim).filter(String::isNotBlank).toSet()
    val migrated = buildSet {
        addAll(values)
        if ("TinEye Search" in values) add(ToshiakiImageSearchTarget.TINEYE_URL.id)
        if ("IQDB Search" in values) add(ToshiakiImageSearchTarget.IQDB_URL.id)
        if ("SauceNAO Search" in values) add(ToshiakiImageSearchTarget.SAUCENAO_URL.id)
        if ("Yandex画像検索" in values) add(ToshiakiImageSearchTarget.YANDEX_URL.id)
    }
    return ToshiakiImageSearchTarget.entries.filter { it.id in migrated }
}

internal fun serializeCompatImageSearchTargets(targets: Collection<ToshiakiImageSearchTarget>): String =
    ToshiakiImageSearchTarget.entries.filter { it in targets }.joinToString("|") { it.id }

/** Selection-to-action projection shared by thread, gallery, and viewer. */
internal fun toshiakiImageSearchActionTargets(raw: String?): List<ToshiakiImageSearchTarget> =
    parseCompatImageSearchTargets(raw)

internal fun buildCompatImageSearchTargetUrl(
    target: ToshiakiImageSearchTarget,
    imageUrl: String
): String? {
    if (!isRemoteCompatImageUrl(imageUrl)) return null
    return target.urlTemplate?.replace("%s", imageUrl.encodeURLParameter())
}

internal fun parseCompatImageSearchEngines(raw: String?): List<ToshiakiImageSearchEngine> {
    val values = raw.orEmpty().split('|').map(String::trim).filter(String::isNotBlank).toSet()
    return ToshiakiImageSearchEngine.entries.filter { engine ->
        engine.preferenceName in values || when (engine) {
            ToshiakiImageSearchEngine.TINEYE -> ToshiakiImageSearchTarget.TINEYE_URL.id in values
            ToshiakiImageSearchEngine.IQDB -> ToshiakiImageSearchTarget.IQDB_URL.id in values
            ToshiakiImageSearchEngine.SAUCENAO -> ToshiakiImageSearchTarget.SAUCENAO_URL.id in values
            ToshiakiImageSearchEngine.YANDEX -> ToshiakiImageSearchTarget.YANDEX_URL.id in values
        }
    }
}

internal fun serializeCompatImageSearchEngines(engines: Collection<ToshiakiImageSearchEngine>): String =
    ToshiakiImageSearchEngine.entries.filter { it in engines }.joinToString("|") { it.preferenceName }

/** Builds the public GET URL used by the reference app's optional third-party engines. */
internal fun buildCompatImageSearchEngineUrl(
    engine: ToshiakiImageSearchEngine,
    imageUrl: String
): String? {
    if (!isRemoteCompatImageUrl(imageUrl)) return null
    val encoded = imageUrl.encodeURLParameter()
    return when (engine) {
        ToshiakiImageSearchEngine.TINEYE -> "https://tineye.com/search/?url=$encoded"
        ToshiakiImageSearchEngine.IQDB -> "https://iqdb.org/?url=$encoded"
        ToshiakiImageSearchEngine.SAUCENAO -> "https://saucenao.com/search.php?db=999&url=$encoded"
        ToshiakiImageSearchEngine.YANDEX -> "https://yandex.com/images/search?rpt=imageview&url=$encoded"
    }
}

/**
 * Keep Google's legacy URL construction in one place so thread, gallery and
 * viewer actions cannot drift apart from the Lens URL/file modes below.
 */
internal fun buildCompatGoogleImageSearchUrl(imageUrl: String): String? {
    if (!isRemoteCompatImageUrl(imageUrl)) return null
    return "https://www.google.com/searchbyimage?hl=ja&safe=off&client=chrome&image_url=${imageUrl.encodeURLParameter()}"
}

/** Builds the public URL-upload entry point used by Google Lens. */
internal fun buildCompatGoogleLensUrl(imageUrl: String): String? {
    if (!isRemoteCompatImageUrl(imageUrl)) return null
    return "https://lens.google.com/uploadbyurl?url=${imageUrl.encodeURLParameter()}"
}

internal fun isCompatImageSearchableMediaUrl(imageUrl: String, allowGif: Boolean = true): Boolean {
    if (!isRemoteCompatImageUrl(imageUrl)) return false
    val extension = mediaFileExtension(imageUrl)
    if (classifyFutabaMedia(imageUrl) != FutabaMediaKind.IMAGE) return false
    if (!allowGif && extension == "gif") return false
    return true
}

internal fun toshiakiConfiguredFileSearchTargets(
    targets: Collection<ToshiakiImageSearchTarget>
): List<ToshiakiImageSearchTarget> = ToshiakiImageSearchTarget.entries.filter {
    it in targets && it.method == ToshiakiImageSearchMethod.FILE
}

private const val TOSHIAKI_FILE_SEARCH_MAX_UPLOAD_BYTES = 20 * 1024 * 1024

private const val TOSHIAKI_FILE_SEARCH_MAX_RESPONSE_BYTES = 2 * 1024 * 1024

private const val TOSHIAKI_FILE_SEARCH_TIMEOUT_MILLIS = 30_000L

private const val TOSHIAKI_FILE_SEARCH_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Mobile Safari/537.36"

/**
 * Executes every File-mode provider exposed by reference app. IQDB and
 * SauceNAO return provider HTML, which is kept in memory and rendered with a
 * trusted base URL; Yandex returns JSON containing a result identifier.
 */
internal suspend fun searchCompatImageFileTarget(
    httpClient: FutachaHttp,
    target: ToshiakiImageSearchTarget,
    imageUrl: String,
    nowEpochMillis: Long = Clock.System.now().toEpochMilliseconds()
): Result<ToshiakiImageSearchResult> {
    return try {
        require(target.method == ToshiakiImageSearchMethod.FILE) {
            "この検索先のFile方式は利用できません"
        }
        when (target) {
            ToshiakiImageSearchTarget.GOOGLE_FILE -> ToshiakiImageSearchResult.RemoteUrl(
                target.label,
                searchCompatGoogleClassicFile(httpClient, imageUrl).getOrThrow()
            )
            ToshiakiImageSearchTarget.LENS_FILE -> ToshiakiImageSearchResult.RemoteUrl(
                target.label,
                searchCompatGoogleLensFile(httpClient, imageUrl, nowEpochMillis).getOrThrow()
            )
            ToshiakiImageSearchTarget.IQDB_FILE,
            ToshiakiImageSearchTarget.SAUCENAO_FILE,
            ToshiakiImageSearchTarget.YANDEX_FILE -> withTimeout(TOSHIAKI_FILE_SEARCH_TIMEOUT_MILLIS) {
                val image = downloadCompatSearchImage(httpClient, imageUrl)
                when (target) {
                    ToshiakiImageSearchTarget.IQDB_FILE -> searchCompatMultipartHtmlProvider(
                        httpClient = httpClient,
                        endpoint = "https://iqdb.org/",
                        baseUrl = "https://iqdb.org/",
                        title = "IQDB",
                        image = image
                    )
                    ToshiakiImageSearchTarget.SAUCENAO_FILE -> searchCompatMultipartHtmlProvider(
                        httpClient = httpClient,
                        endpoint = "https://saucenao.com/search.php",
                        baseUrl = "https://saucenao.com/",
                        title = "SauceNAO",
                        image = image,
                        acceptRedirectedResultUrl = true
                    )
                    ToshiakiImageSearchTarget.YANDEX_FILE -> searchCompatYandexFile(
                        httpClient,
                        image
                    )
                }
            }
            else -> error("この検索先のFile方式は利用できません")
        }.let(Result.Companion::success)
    } catch (cancelled: CancellationException) {
        // An internal withTimeout must end as a reported failure; otherwise
        // the caller treats it as a cancellation and stays in "送信中…".
        Result.failure(cancelled.toshiakiTimeoutFailureOrThrow("検索がタイムアウトしました"))
    } catch (failure: Throwable) {
        Result.failure(failure)
    }
}

private data class ToshiakiSearchUploadImage(
    val bytes: ByteArray,
    val mime: MimeType,
    val fileName: String
)

private class ToshiakiStreamedSearchImage(val bytes: ByteArray, val contentType: String?)

/**
 * Downloads an image to upload to a search service, applying [maxBytes] while
 * the body streams in; a plain get() buffered the whole body first.
 */
private suspend fun fetchCompatSearchImageBytes(
    httpClient: FutachaHttp,
    imageUrl: String,
    maxBytes: Int,
    timeoutMillis: Long,
    tooLargeMessage: String
): ToshiakiStreamedSearchImage = httpClient.get(imageUrl) { response ->
    require(response.isSuccess) { "画像取得 HTTP ${response.status}" }
    val declaredSize = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    require(declaredSize == null || declaredSize in 1L..maxBytes.toLong()) { tooLargeMessage }
    ToshiakiStreamedSearchImage(
        bytes = readBoundedHttpResponseBytes(response, BodyStatuses.SuccessOnly, maxBytes, timeoutMillis),
        contentType = response.headers[HttpHeaders.ContentType]
    )
}

private suspend fun downloadCompatSearchImage(
    httpClient: FutachaHttp,
    imageUrl: String
): ToshiakiSearchUploadImage {
    require(isCompatImageSearchableMediaUrl(imageUrl)) { "検索する画像URLが不正です" }
    val image = fetchCompatSearchImageBytes(
        httpClient, imageUrl, TOSHIAKI_FILE_SEARCH_MAX_UPLOAD_BYTES, TOSHIAKI_FILE_SEARCH_TIMEOUT_MILLIS,
        "画像が大きすぎます（上限20MB）"
    )
    val bytes = image.bytes
    require(bytes.isNotEmpty()) { "画像が空です" }
    val extension = mediaFileExtension(imageUrl).ifBlank { "jpg" }
    val responseMime = image.contentType
        ?.substringBefore(';')
        ?.trim()
        ?.takeIf { it.startsWith("image/", ignoreCase = true) }
        ?.let(MimeType::parseOrNull)
    return ToshiakiSearchUploadImage(
        bytes = bytes,
        mime = responseMime ?: toshiakiGoogleLensContentType(extension),
        fileName = "futacha.$extension"
    )
}

private suspend fun searchCompatMultipartHtmlProvider(
    httpClient: FutachaHttp,
    endpoint: String,
    baseUrl: String,
    title: String,
    image: ToshiakiSearchUploadImage,
    acceptRedirectedResultUrl: Boolean = false
): ToshiakiImageSearchResult {
    var statement = HttpRequestSpec(
        HttpMethodName.POST,
        endpoint,
        headers = listOf(
            HttpHeaders.UserAgent to TOSHIAKI_FILE_SEARCH_USER_AGENT,
            HttpHeaders.AcceptLanguage to "ja,en-US;q=0.9,en;q=0.8",
            HttpHeaders.Accept to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,image/apng,*/*;q=0.8",
        ),
        body = HttpBodySpec.Multipart(listOf(MultipartPart.Binary(
            "file",
            image.bytes,
            listOf(
                HttpHeaders.ContentDisposition to "filename=\"${image.fileName}\"",
                HttpHeaders.ContentType to image.mime.toString(),
            ),
        ))),
    )
    val providerHost = Url(baseUrl).host
    repeat(TOSHIAKI_SEARCH_MAX_REDIRECTS + 1) { redirects ->
        var location: String? = null
        val result = readResponseBody {
            httpClient.execute(statement) { response ->
                val finalUrl = response.finalUrl
                location = toshiakiSearchRedirectTarget(response.status, response.headers[HttpHeaders.Location], finalUrl)
                if (location != null) return@execute null
                require(response.isSuccess) { "${title}検索に失敗しました (${response.status})" }
                require(isTrustedCompatSearchResultUrl(finalUrl, providerHost)) { "${title}検索の応答先が不正です" }
                if (acceptRedirectedResultUrl && finalUrl.contains('?') && isTrustedCompatSearchResultUrl(finalUrl, "saucenao.com")) {
                    return@execute ToshiakiImageSearchResult.RemoteUrl(title, finalUrl)
                }
                val html = readBoundedHttpResponseText(
                    response, BodyStatuses.SuccessOnly, TOSHIAKI_FILE_SEARCH_MAX_RESPONSE_BYTES, TOSHIAKI_FILE_SEARCH_TIMEOUT_MILLIS
                )
                require(html.isNotBlank()) { "${title}検索の結果が空です" }
                ToshiakiImageSearchResult.InlineHtml(title, html, baseUrl)
            }
        }
        if (result != null) return result
        val target = checkNotNull(location)
        require(redirects < TOSHIAKI_SEARCH_MAX_REDIRECTS && isTrustedCompatSearchResultUrl(target, providerHost)) {
            "${title}検索の応答先が不正です"
        }
        statement = HttpRequestSpec(HttpMethodName.GET, target, headers = listOf(
            HttpHeaders.UserAgent to TOSHIAKI_FILE_SEARCH_USER_AGENT,
            HttpHeaders.AcceptLanguage to "ja,en-US;q=0.9,en;q=0.8",
            HttpHeaders.Accept to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        ))
    }
    error("${title}検索に失敗しました")
}

private const val TOSHIAKI_SEARCH_MAX_REDIRECTS = 4

/** Absolute target of a 301/302/303 answer (re-requested by GET), or null for any other status. */
internal fun toshiakiSearchRedirectTarget(status: Int, location: String?, requestUrl: String): String? {
    if (status !in setOf(301, 302, 303)) return null
    val raw = location?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return runCatching { resolveUrlReference(requestUrl, raw).buildString() }.getOrNull()
}

private suspend fun searchCompatYandexFile(
    httpClient: FutachaHttp,
    image: ToshiakiSearchUploadImage
): ToshiakiImageSearchResult {
    val body = readResponseBody { httpClient.execute(HttpRequestSpec(
        HttpMethodName.POST,
        "https://yandex.com/images-apphost/image-download" +
            "?cbird=111&images_avatars_size=preview&images_avatars_namespace=images-cbir",
        headers = listOf(
            HttpHeaders.UserAgent to TOSHIAKI_FILE_SEARCH_USER_AGENT,
            HttpHeaders.AcceptLanguage to "ja,en-US;q=0.9,en;q=0.8",
            HttpHeaders.Accept to "application/json, text/plain, */*",
            HttpHeaders.Origin to "https://yandex.com",
            HttpHeaders.Referrer to "https://yandex.com/images/",
        ),
        body = HttpBodySpec.Bytes(image.bytes, image.mime.toString()),
    )) { response ->
        require(response.isSuccess) { "Yandex画像検索に失敗しました (${response.status})" }
        readBoundedHttpResponseText(
            response, BodyStatuses.SuccessOnly, TOSHIAKI_FILE_SEARCH_MAX_RESPONSE_BYTES, TOSHIAKI_FILE_SEARCH_TIMEOUT_MILLIS
        )
    } }
    val json = Json.parseToJsonElement(body).jsonObject
    val cbirId = json["cbir_id"]?.jsonPrimitive?.content?.trim().orEmpty()
    val resultImageUrl = json["url"]?.jsonPrimitive?.content?.trim().orEmpty()
    require(cbirId.isNotEmpty() && isRemoteCompatImageUrl(resultImageUrl)) {
        "Yandex画像検索の結果を取得できませんでした"
    }
    val resultUrl = URLBuilder("https://yandex.com/images/search").apply {
        parameters.append("rpt", "imageview")
        parameters.append("cbir_id", cbirId)
        parameters.append("url", resultImageUrl)
        parameters.append("cbir_page", "similar")
    }.buildString()
    return ToshiakiImageSearchResult.RemoteUrl("Yandex画像検索", resultUrl)
}

private fun isTrustedCompatSearchResultUrl(raw: String, host: String): Boolean = runCatching {
    val url = Url(raw)
    url.protocol.name in setOf("http", "https") &&
        (url.host.equals(host, ignoreCase = true) || url.host.endsWith(".$host", ignoreCase = true))
}.getOrDefault(false)

private const val ASCII2D_HOST = "ascii2d.net"

private const val ASCII2D_RESPONSE_TIMEOUT_MILLIS = 20_000L

private const val ASCII2D_RESPONSE_MAX_BYTES = 2 * 1024 * 1024

private val ASCII2D_RESULT_REGEX = Regex(
    """https?://(?:[A-Za-z0-9-]+\.)*ascii2d\.net/(?:search|details)/[^"'<>${REGEX_SPACE}]+""",
    RegexOption.IGNORE_CASE
)

private val ASCII2D_RELATIVE_RESULT_REGEX = Regex(
    """/(?:search|details)/[^"'<>${REGEX_SPACE}]+""",
    RegexOption.IGNORE_CASE
)

internal fun isValidCompatAscii2dEndpoint(raw: String?): Boolean =
    raw?.trim()?.let { value ->
        runCatching {
            val url = Url(value)
            url.protocol.name in setOf("http", "https") && isAscii2dHost(url.host)
        }.getOrDefault(false)
    } == true

internal suspend fun searchCompatAscii2d(
    httpClient: FutachaHttp,
    endpoint: String,
    imageUrl: String
): Result<String> {
    return try {
        Result.success(withTimeout(ASCII2D_RESPONSE_TIMEOUT_MILLIS) {
            val endpointUrl = endpoint.trim()
            require(isValidCompatAscii2dEndpoint(endpointUrl)) { "ascii2dの検索先が不正です" }
            require(isRemoteCompatImageUrl(imageUrl)) { "検索する画像URLが不正です" }

            readResponseBody { httpClient.execute(HttpRequestSpec(
                HttpMethodName.POST,
                endpointUrl,
                // ascii2d's URI form accepts the already-public Futaba media URL;
                // no second download or multipart copy is needed on the client.
                body = HttpBodySpec.Form(listOf("uri" to imageUrl)),
            )) { response ->
                val location = response.headers[HttpHeaders.Location]
                if (!response.isSuccess && location == null) {
                    error("HTTP ${response.status}")
                }
                location?.let(::normalizeCompatAscii2dResultUrl)?.let { return@execute it }

                val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                require(contentLength == null || contentLength <= ASCII2D_RESPONSE_MAX_BYTES) {
                    "検索結果が大きすぎます"
                }
                val body = readBoundedHttpResponseText(
                    response, BodyStatuses.AnyStatus("a redirect whose Location is not a result page may name the result in its body"),
                    ASCII2D_RESPONSE_MAX_BYTES,
                    ASCII2D_RESPONSE_TIMEOUT_MILLIS
                )
                ASCII2D_RESULT_REGEX.find(body)?.value?.let(::normalizeCompatAscii2dResultUrl)
                    ?: ASCII2D_RELATIVE_RESULT_REGEX.find(body)?.value?.let(::normalizeCompatAscii2dResultUrl)
                    ?: error("検索結果URLを取得できませんでした")
            } }
        })
    } catch (cancelled: CancellationException) {
        // An internal withTimeout must end as a reported failure; otherwise
        // the caller treats it as a cancellation and stays in "送信中…".
        Result.failure(cancelled.toshiakiTimeoutFailureOrThrow("検索がタイムアウトしました"))
    } catch (failure: Throwable) {
        Result.failure(failure)
    }
}

private fun normalizeCompatAscii2dResultUrl(raw: String): String? {
    val decoded = raw
        .replace("&amp;", "&")
        .trim()
        .trimEnd('.', ',', ';', ')', ']', '}', '"', '\'')
    val absolute = if (decoded.startsWith('/')) "https://$ASCII2D_HOST$decoded" else decoded
    return runCatching {
        val url = Url(absolute)
        absolute.takeIf {
            url.protocol.name in setOf("http", "https") && isAscii2dHost(url.host)
        }?.let {
            // ascii2d answers live searches with http:// result links, which the
            // in-app browser refuses as cleartext (Android network security
            // config, iOS ATS). The site serves the same page over HTTPS.
            if (url.protocol.name == "http") "https://" + it.substringAfter("://") else it
        }
    }.getOrNull()
}

private fun isAscii2dHost(host: String): Boolean =
    host.equals(ASCII2D_HOST, ignoreCase = true) ||
        host.endsWith(".$ASCII2D_HOST", ignoreCase = true)

private const val GOOGLE_LENS_MAX_UPLOAD_BYTES = 20 * 1024 * 1024

private const val GOOGLE_LENS_RESPONSE_MAX_BYTES = 2 * 1024 * 1024

private val toshiakiGoogleLensHtmlResultRegex = Regex(
    """(?iu)(?:canonical|og:url)[^>]+(?:href|content)=['\"]([^'\"]+)['\"]"""
)

private const val GOOGLE_LENS_UPLOAD_ENDPOINT = "https://lens.google.com/v3/upload"

/**
 * Downloads the currently displayed public image and submits it through the
 * same multipart field used by Chromium's Lens form (`encoded_image`).
 *
 * The returned URL is the final Lens result URL after the shared client has
 * followed Google's redirect.  We never return an arbitrary redirect or an
 * upload endpoint as a browser URL.
 */
internal suspend fun searchCompatGoogleLensFile(
    httpClient: FutachaHttp,
    imageUrl: String,
    nowEpochMillis: Long = Clock.System.now().toEpochMilliseconds()
): Result<String> {
    return try {
        Result.success(withTimeout(30_000L) {
            require(isCompatImageSearchableMediaUrl(imageUrl)) { "検索する画像URLが不正です" }
            val imageBytes = fetchCompatSearchImageBytes(
                httpClient, imageUrl, GOOGLE_LENS_MAX_UPLOAD_BYTES, 30_000L, "画像サイズが大きすぎます（20MBまで）"
            ).bytes
            require(imageBytes.isNotEmpty()) { "画像が空です" }
            require(imageBytes.size <= GOOGLE_LENS_MAX_UPLOAD_BYTES) {
                "画像サイズが大きすぎます（20MBまで）"
            }

            val extension = mediaFileExtension(imageUrl).ifBlank { "jpg" }
            val uploadUrl = "$GOOGLE_LENS_UPLOAD_ENDPOINT?ep=cntpubb&hl=ja&re=df&s=4&st=$nowEpochMillis"
            readResponseBody { httpClient.execute(HttpRequestSpec(
                HttpMethodName.POST,
                uploadUrl,
                body = HttpBodySpec.Multipart(listOf(toshiakiGoogleImagePart(imageBytes, extension))),
            )) { response ->
                val location = response.headers[HttpHeaders.Location]
                if (!response.isSuccess && location == null) {
                    error("Lens HTTP ${response.status}")
                }
                normalizeCompatGoogleResultUrl(location)?.let { return@execute it }
                normalizeCompatGoogleResultUrl(response.finalUrl)?.let { return@execute it }

                val responseLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                require(responseLength == null || responseLength <= GOOGLE_LENS_RESPONSE_MAX_BYTES) {
                    "Lensの応答が大きすぎます"
                }
                val body = readBoundedHttpResponseText(response, BodyStatuses.AnyStatus("a redirect whose Location is not a result page may name the result in its body"), GOOGLE_LENS_RESPONSE_MAX_BYTES, 30_000L)
                val htmlUrl = toshiakiGoogleLensHtmlResultRegex.find(body)?.groupValues?.getOrNull(1)
                    ?.replace("&amp;", "&")
                normalizeCompatGoogleResultUrl(htmlUrl)
                    ?: error("Lensの検索結果URLを取得できませんでした")
            } }
        })
    } catch (cancelled: CancellationException) {
        // An internal withTimeout must end as a reported failure; otherwise
        // the caller treats it as a cancellation and stays in "送信中…".
        Result.failure(cancelled.toshiakiTimeoutFailureOrThrow("検索がタイムアウトしました"))
    } catch (failure: Throwable) {
        Result.failure(failure)
    }
}

internal suspend fun searchCompatGoogleClassicFile(
    httpClient: FutachaHttp,
    imageUrl: String
): Result<String> = searchCompatGoogleFileUpload(
    httpClient = httpClient,
    imageUrl = imageUrl,
    endpoint = "https://www.google.com/searchbyimage/upload?hl=ja&safe=off",
    extraFieldName = "image_content"
)

private suspend fun searchCompatGoogleFileUpload(
    httpClient: FutachaHttp,
    imageUrl: String,
    endpoint: String,
    extraFieldName: String
): Result<String> {
    return try {
        Result.success(withTimeout(30_000L) {
            require(isCompatImageSearchableMediaUrl(imageUrl)) { "検索する画像URLが不正です" }
            val imageBytes = fetchCompatSearchImageBytes(
                httpClient, imageUrl, GOOGLE_LENS_MAX_UPLOAD_BYTES, 30_000L, "画像サイズが大きすぎます（20MBまで）"
            ).bytes
            require(imageBytes.isNotEmpty()) { "画像が空です" }
            val extension = mediaFileExtension(imageUrl).ifBlank { "jpg" }
            readResponseBody { httpClient.execute(HttpRequestSpec(
                HttpMethodName.POST,
                endpoint,
                body = HttpBodySpec.Multipart(listOf(
                    toshiakiGoogleImagePart(imageBytes, extension),
                    MultipartPart.Text(extraFieldName, ""),
                )),
            )) { response ->
                normalizeCompatGoogleResultUrl(response.headers[HttpHeaders.Location])
                    ?: normalizeCompatGoogleResultUrl(response.finalUrl)
                    ?: error("Google画像検索の結果URLを取得できませんでした")
            } }
        })
    } catch (cancelled: CancellationException) {
        // An internal withTimeout must end as a reported failure; otherwise
        // the caller treats it as a cancellation and stays in "送信中…".
        Result.failure(cancelled.toshiakiTimeoutFailureOrThrow("検索がタイムアウトしました"))
    } catch (failure: Throwable) {
        Result.failure(failure)
    }
}

/** The image part of the Google uploads; the port writes `form-data; name="encoded_image"`. */
private fun toshiakiGoogleImagePart(bytes: ByteArray, extension: String) = MultipartPart.Binary(
    "encoded_image",
    bytes,
    listOf(
        HttpHeaders.ContentDisposition to "filename=\"futacha.$extension\"",
        HttpHeaders.ContentType to toshiakiGoogleLensContentType(extension).toString(),
    ),
)

private fun toshiakiGoogleLensContentType(extension: String): MimeType = when (extension.lowercase()) {
    "jpg", "jpeg", "jpe" -> MimeType.Jpeg
    "png" -> MimeType.Png
    "gif" -> MimeType.Gif
    "webp" -> MimeType.parse("image/webp")
    "avif" -> MimeType.parse("image/avif")
    else -> MimeType.OctetStream
}

private fun normalizeCompatGoogleResultUrl(raw: String?): String? {
    val value = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return runCatching {
        val url = Url(value)
        val host = url.host.lowercase()
        val trustedHost = host == "lens.google.com" ||
            host == "google.com" ||
            host.endsWith(".google.com")
        val uploadPath = url.encodedPath.contains("/upload", ignoreCase = true)
        value.takeIf {
            url.protocol.name in setOf("http", "https") && trustedHost && !uploadPath
        }
    }.getOrNull()
}

private fun isRemoteCompatImageUrl(raw: String): Boolean =
    runCatching {
        val url = Url(raw.trim())
        url.protocol.name in setOf("http", "https") &&
            url.host.isNotBlank() &&
            url.user.orEmpty().isBlank() &&
            url.password.orEmpty().isBlank()
    }.getOrDefault(false)
