package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.util.cutText
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.isSuccess
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrlFromUrl
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.Url
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** Preferences used by the compatibility network/cache adapter. */
internal const val TOSHIAKI_CACHE_ENABLED_KEY = "compat.network.cache.enabled"
internal const val TOSHIAKI_CACHE_BASE_URL_KEY = "compat.network.cache.base_url"
internal const val TOSHIAKI_CACHE_STATUS_KEY = "compat.network.cache.status"
internal const val TOSHIAKI_CACHE_AVAILABLE_KEY = "compat.network.cache.available"
internal const val TOSHIAKI_CACHE_CHECK_TIME_KEY = "compat.network.cache.check_time"
internal const val TOSHIAKI_CACHE_STATUS_DATE_KEY = "compat.network.cache.status_date"
/** The server (an effective base address) the four health values above speak for: written with them, in one change. */
internal const val TOSHIAKI_CACHE_STATUS_URL_KEY = "compat.network.cache.status_url"
internal const val TOSHIAKI_CACHE_RESPONSE_THRESHOLD_KEY = "compat.network.cache.response_threshold"
internal const val TOSHIAKI_ARCHIVE_SEARCH_HISTORY_KEY = "compat.archive.search.history"
internal const val TOSHIAKI_ARCHIVE_SEARCH_NOTICE_HIDDEN_KEY = "compat.archive.search.notice_hidden"

private const val DEFAULT_COMPAT_CACHE_BASE_URL = "https://may.inqueuet.com"
private const val CACHE_STATUS_TIMEOUT_MILLIS = 8_000L
private const val CACHE_STATUS_RESPONSE_MAX_BYTES = 16 * 1024
internal const val TOSHIAKI_CACHE_UNAVAILABLE_RETRY_MILLIS = 15L * 60_000L
internal const val DEFAULT_COMPAT_CACHE_RESPONSE_THRESHOLD = 500
private val toshiakiCacheThreadPathRegex = Regex("/res/[0-9]+\\.html?")
private val toshiakiCacheSupportedBoardRegex = Regex(
    "^https?://(?:may\\.2chan\\.net/b|img\\.2chan\\.net/b|jun\\.2chan\\.net/jun|dec\\.2chan\\.net/b)/",
    RegexOption.IGNORE_CASE
)

internal data class ToshiakiCacheServerStatus(
    val available: Boolean,
    val message: String,
    val checkedAtEpochMillis: Long
)

internal fun formatCompatCacheStatusDate(
    epochMillis: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val local = Instant.fromEpochMilliseconds(epochMillis.coerceAtLeast(0L)).toLocalDateTime(timeZone)
    return local.format(DateText.SLASH_DATE_HOUR)
}

/**
 * reference app checks once per wall-clock hour and retries an unavailable
 * server after fifteen minutes while the current hour is unchanged.
 */
internal fun shouldProbeCompatCacheServer(
    nowEpochMillis: Long,
    storedStatusDate: String?,
    storedAvailable: Boolean,
    storedCheckTimeEpochMillis: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): Boolean {
    if (storedStatusDate != formatCompatCacheStatusDate(nowEpochMillis, timeZone)) return true
    if (storedAvailable) return false
    return nowEpochMillis - storedCheckTimeEpochMillis > TOSHIAKI_CACHE_UNAVAILABLE_RETRY_MILLIS
}

/**
 * Whether the server the cache would use now is the one last found answering. A record of another server (the address
 * was changed since) or a record from before records named their server says nothing about it. The one reader of
 * [TOSHIAKI_CACHE_AVAILABLE_KEY].
 */
internal fun toshiakiCacheServerAnswering(preferences: Map<String, String>): Boolean =
    preferences[TOSHIAKI_CACHE_AVAILABLE_KEY] == "ON" &&
        preferences[TOSHIAKI_CACHE_STATUS_URL_KEY] == effectiveCompatCacheBaseUrl(preferences[TOSHIAKI_CACHE_BASE_URL_KEY])

/** A health check that is due: the server to ask ([url]), and the address setting it was worked out from. */
internal class ToshiakiCacheHealthCheck(val url: String, val baseUrlSetting: String?)

/**
 * The health check due now, or null. None while the cache switch is off: nothing connects to the cache server then, not
 * even to check it. A record of another server is not this one's, so a changed address is checked at once.
 */
internal fun toshiakiCacheHealthCheckDue(
    preferences: Map<String, String>,
    nowEpochMillis: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): ToshiakiCacheHealthCheck? {
    if (preferences[TOSHIAKI_CACHE_ENABLED_KEY] != "ON") return null
    val url = effectiveCompatCacheBaseUrl(preferences[TOSHIAKI_CACHE_BASE_URL_KEY])
    val recordIsThisServers = preferences[TOSHIAKI_CACHE_STATUS_URL_KEY] == url
    if (recordIsThisServers && !shouldProbeCompatCacheServer(
            nowEpochMillis = nowEpochMillis,
            storedStatusDate = preferences[TOSHIAKI_CACHE_STATUS_DATE_KEY],
            storedAvailable = preferences[TOSHIAKI_CACHE_AVAILABLE_KEY] == "ON",
            storedCheckTimeEpochMillis = preferences[TOSHIAKI_CACHE_CHECK_TIME_KEY]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            timeZone = timeZone,
        )
    ) return null
    return ToshiakiCacheHealthCheck(url, preferences[TOSHIAKI_CACHE_BASE_URL_KEY])
}

/**
 * Asks the server of [check] and stores the answer: the four health values and the server they are for, in one change,
 * and only while the switch is still on and the address setting is still the one [check] was worked out from (checked
 * in the store's transaction). An answer that comes after the address changed, or after the switch went off, is
 * dropped. Gives whether it was stored. The one writer of the health values; a store failure throws.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun runToshiakiCacheHealthCheck(
    store: ClassicStore,
    httpClient: FutachaHttp,
    check: ToshiakiCacheHealthCheck,
    nowEpochMillis: Long,
    probe: suspend (FutachaHttp, String, Long) -> ToshiakiCacheServerStatus = { client, url, now -> probeCompatCacheServer(client, url, now) },
): Boolean {
    val result = probe(httpClient, check.url, nowEpochMillis)
    val statusDate = formatCompatCacheStatusDate(result.checkedAtEpochMillis)
    return store.savePreferencesIfUnchanged(
        expected = mapOf(TOSHIAKI_CACHE_ENABLED_KEY to "ON", TOSHIAKI_CACHE_BASE_URL_KEY to check.baseUrlSetting),
        values = mapOf(
            TOSHIAKI_CACHE_AVAILABLE_KEY to if (result.available) "ON" else "OFF",
            TOSHIAKI_CACHE_CHECK_TIME_KEY to result.checkedAtEpochMillis.toString(),
            TOSHIAKI_CACHE_STATUS_DATE_KEY to statusDate,
            TOSHIAKI_CACHE_STATUS_KEY to formatCompatCacheStatusSummary(statusDate, result.message),
            TOSHIAKI_CACHE_STATUS_URL_KEY to check.url,
        ),
    )
}

internal fun formatCompatCacheStatusSummary(statusDate: String, message: String): String =
    "$statusDate - $message"

internal data class ToshiakiCacheToggle(
    val storedValue: String,
    val message: String
)

/** Catalog/Thread toolbar switches toggle immediately without the Settings warning. */
internal fun nextCompatCacheToggle(currentlyEnabled: Boolean): ToshiakiCacheToggle =
    if (currentlyEnabled) {
        ToshiakiCacheToggle("OFF", "通信の軽量化オフ")
    } else {
        ToshiakiCacheToggle("ON", "通信の軽量化オン")
    }

/**
 * reference app only sends eligible high-volume Futaba threads to its compact
 * response server. An empty local response count is treated as a first load
 * and is also eligible; the historical archive remains a separate fallback.
 */
internal fun canUseCompatCacheServer(
    settingEnabled: Boolean,
    serverAvailable: Boolean,
    sourceUrl: String,
    currentReplyCount: Int,
    responseThreshold: Int = DEFAULT_COMPAT_CACHE_RESPONSE_THRESHOLD
): Boolean = settingEnabled &&
    serverAvailable &&
    toshiakiCacheSupportedBoardRegex.containsMatchIn(sourceUrl.trim()) &&
    (currentReplyCount <= 0 || currentReplyCount >= responseThreshold.coerceAtLeast(1))

internal fun normalizeCompatCacheBaseUrl(raw: String?): String? {
    val value = raw?.trim()?.trimEnd('/') ?: return null
    if (value.isBlank()) return null
    return runCatching {
        val url = Url(value)
        // HTTPS only, as the setting says: the address is asked for thread bodies, and a plain HTTP one would send them
        // (and the thread asked for) in the clear. A stored HTTP address counts as not set (the default server is used).
        if (url.protocol.name != "https" || !value.startsWith("https://", ignoreCase = true)) return null
        if (url.host.isBlank() || value.substringAfter("://").substringBefore('/').contains('@')) return null
        if (value.substringAfter("://").contains('?') || value.substringAfter("://").contains('#')) return null
        // A cache endpoint is a server root. Keeping a path would make the same
        // preference produce ambiguous /api/api/... URLs.
        if (url.encodedPath.isNotBlank() && url.encodedPath != "/") return null
        "${url.protocol.name}://${url.host}${url.port.takeIf { it != url.protocol.defaultPort }?.let { ":$it" }.orEmpty()}"
    }.getOrNull()
}

internal fun effectiveCompatCacheBaseUrl(raw: String?): String {
    return normalizeCompatCacheBaseUrl(raw) ?: DEFAULT_COMPAT_CACHE_BASE_URL
}

/** Maps a source Futaba thread to the self-owned cache/archive GET endpoint. */
internal fun buildCompatCacheThreadUrl(sourceUrl: String, baseUrl: String?): String? {
    val normalizedBase = normalizeCompatCacheBaseUrl(baseUrl)
    if (normalizedBase == null || sourceUrl.isBlank()) {
        return buildInqueuetArchiveThreadUrlFromUrl(sourceUrl)
    }
    return runCatching {
        val source = Url(sourceUrl.trim())
        val path = source.encodedPath.takeIf { it.isNotBlank() } ?: return null
        if (!toshiakiCacheThreadPathRegex.containsMatchIn(path)) return null
        "$normalizedBase$path"
    }.getOrNull()
}

internal suspend fun probeCompatCacheServer(
    httpClient: FutachaHttp,
    baseUrl: String,
    nowEpochMillis: Long,
    timeoutMillis: Long = CACHE_STATUS_TIMEOUT_MILLIS
): ToshiakiCacheServerStatus {
    val normalized = normalizeCompatCacheBaseUrl(baseUrl)
        ?: return ToshiakiCacheServerStatus(false, "接続先URLが不正です", nowEpochMillis)
    return try {
        withTimeout(timeoutMillis) {
            // Streamed: a misbehaving endpoint cannot make the client buffer a
            // huge body before the bounded reader applies its limit.
            httpClient.get("$normalized/health/search", listOf(
                HttpHeaders.Accept to "application/json",
                HttpHeaders.CacheControl to "no-cache",
            )) { health ->
                readBoundedHttpResponseText(
                    health, BodyStatuses.AnyStatus("the health answer is read to its end, then its status decides"),
                    CACHE_STATUS_RESPONSE_MAX_BYTES,
                    timeoutMillis
                )
                if (health.isSuccess) {
                    // The reference status API supplies a user-facing message;
                    // the current health endpoint supplies machine JSON instead.
                    // Keep the reference summary rather than exposing raw JSON.
                    ToshiakiCacheServerStatus(true, "稼働中", nowEpochMillis)
                } else {
                    ToshiakiCacheServerStatus(false, "Http ${health.status} Error", nowEpochMillis)
                }
            }
        }
    } catch (_: TimeoutCancellationException) {
        ToshiakiCacheServerStatus(false, "通信タイムアウト", nowEpochMillis)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        val detail = failure.message?.trim().orEmpty()
        ToshiakiCacheServerStatus(
            false,
            if (detail.isBlank()) "通信エラー" else "通信エラー\n${detail.cutText(120)}",
            nowEpochMillis
        )
    }
}
