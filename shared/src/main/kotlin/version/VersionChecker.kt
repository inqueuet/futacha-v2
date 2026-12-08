package com.valoser.futacha.shared.version

import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.ResponseTooLargeException
import com.valoser.futacha.shared.network.http.readBytesCapped
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.cancellation.CancellationException

/**
 * バージョン更新チェック機能
 */
interface VersionChecker {
    /**
     * 現在のアプリバージョンを取得
     */
    fun getCurrentVersion(): String

    /**
     * アプリ更新をチェック
     * @return 更新がある場合は UpdateInfo、ない場合は null
     */
    suspend fun checkForUpdate(): UpdateInfo?

    /** Called after the update prompt enters the visible, unlocked UI. */
    fun onUpdateShown(info: UpdateInfo) = Unit

    /**
     * False when this checker never asks for a required update: with "更新を確認" off it is then not asked at all
     * (re-audit L43: Android outside Google Play asked GitHub on every launch only to drop the answer).
     */
    val mayRequireUpdate: Boolean get() = true
}

/**
 * 更新情報
 */
@Serializable
data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val message: String,
    val updateUrl: String? = null,
    val stalenessDays: Int? = null,
    val promptStyle: UpdatePromptStyle = UpdatePromptStyle.FLEXIBLE
)

@Serializable
enum class UpdatePromptStyle {
    FLEXIBLE,
    IMMEDIATE
}

/**
 * Compares dotted numeric OS versions (e.g. "18.2" vs "17.6.1").
 * Returns null when either value cannot be parsed so callers can keep their
 * default behavior for unknown data.
 */
fun isOsVersionAtLeast(currentOsVersion: String?, minimumOsVersion: String?): Boolean? {
    val current = parseOsVersionComponents(currentOsVersion) ?: return null
    val minimum = parseOsVersionComponents(minimumOsVersion) ?: return null
    val size = maxOf(current.size, minimum.size)
    for (index in 0 until size) {
        val left = current.getOrElse(index) { 0 }
        val right = minimum.getOrElse(index) { 0 }
        if (left != right) return left > right
    }
    return true
}

private fun parseOsVersionComponents(raw: String?): List<Int>? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val parts = trimmed.split('.')
    if (parts.size > 4) return null
    return parts.map { part -> part.toIntOrNull()?.takeIf { it >= 0 } ?: return null }
}

fun calculateUpdateStalenessDays(
    releaseEpochMillis: Long,
    nowEpochMillis: Long
): Int {
    if (nowEpochMillis <= releaseEpochMillis) return 0
    return ((nowEpochMillis - releaseEpochMillis) / 86_400_000L)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
}

/**
 * GitHub Releases APIのレスポンス
 */
@Serializable
data class GitHubRelease(
    val tag_name: String,
    val name: String? = null,
    val body: String? = null
)

private val json = Json {
    ignoreUnknownKeys = true
}
private const val TAG = "VersionChecker"
internal const val MAX_GITHUB_RELEASE_RESPONSE_BYTES = 256 * 1024
private const val GITHUB_RELEASE_RESPONSE_TIMEOUT_MILLIS = 10_000L

/**
 * バージョン文字列を比較
 * @return latestVersion > currentVersion の場合 true
 */
fun isNewerVersion(currentVersion: String, latestVersion: String): Boolean {
    val current = parseSemVer(currentVersion) ?: return false
    val latest = parseSemVer(latestVersion) ?: return false
    return compareSemVer(latest, current) > 0
}

internal fun buildUpdateMessage(
    current: String,
    latest: String,
    releaseName: String?,
    releaseBody: String?
): String {
    return buildString {
        append("新しいバージョンがあります\n\n")
        append("現在: v$current\n")
        append("最新: v$latest")
    }
}

private data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<PreRelease>
)

private data class PreRelease(
    val value: String,
    val isNumeric: Boolean
)

private fun parseSemVer(raw: String): SemVer? {
    val trimmed = raw.trim().removePrefix("v")
    if (trimmed.isEmpty()) return null

    val versionWithoutBuildMetadata = trimmed.substringBefore("+")
    val mainAndPre = versionWithoutBuildMetadata.split("-", limit = 2)
    val mainPart = mainAndPre[0].trim()
    val mainSegments = mainPart.split(".")
    if (mainSegments.size !in 1..3 || mainSegments.any { it.isEmpty() || it.any { ch -> !ch.isDigit() } }) {
        return null
    }
    val major = mainSegments.getOrNull(0)?.toIntOrNull() ?: return null
    val minor = mainSegments.getOrNull(1)?.toIntOrNull() ?: 0
    val patch = mainSegments.getOrNull(2)?.toIntOrNull() ?: 0

    val preRelease = if (mainAndPre.size > 1) {
        val rawPreRelease = mainAndPre[1]
        val tokens = rawPreRelease.split(".")
        if (tokens.isEmpty() || tokens.any { it.isBlank() }) return null
        tokens.map { token ->
            if (token.any { !it.isLetterOrDigit() && it != '-' }) return null
            val numeric = token.all { it.isDigit() }
            PreRelease(token, numeric)
        }
    } else {
        emptyList()
    }

    return SemVer(major, minor, patch, preRelease)
}

private fun compareSemVer(left: SemVer, right: SemVer): Int {
    if (left.major != right.major) return left.major.compareTo(right.major)
    if (left.minor != right.minor) return left.minor.compareTo(right.minor)
    if (left.patch != right.patch) return left.patch.compareTo(right.patch)

    val leftPre = left.preRelease
    val rightPre = right.preRelease
    if (leftPre.isEmpty() && rightPre.isEmpty()) return 0
    if (leftPre.isEmpty()) return 1
    if (rightPre.isEmpty()) return -1

    val max = maxOf(leftPre.size, rightPre.size)
    for (i in 0 until max) {
        val l = leftPre.getOrNull(i) ?: return -1
        val r = rightPre.getOrNull(i) ?: return 1
        if (l.isNumeric && r.isNumeric) {
            val numericComparison = compareNumericSemVerIdentifier(l.value, r.value)
            if (numericComparison != 0) return numericComparison
        } else if (l.isNumeric != r.isNumeric) {
            return if (l.isNumeric) -1 else 1
        } else {
            if (l.value != r.value) return l.value.compareTo(r.value)
        }
    }
    return 0
}

private fun compareNumericSemVerIdentifier(left: String, right: String): Int {
    val normalizedLeft = left.trimStart('0').ifEmpty { "0" }
    val normalizedRight = right.trimStart('0').ifEmpty { "0" }
    if (normalizedLeft.length != normalizedRight.length) {
        return normalizedLeft.length.compareTo(normalizedRight.length)
    }
    return normalizedLeft.compareTo(normalizedRight)
}

/**
 * GitHub Releases APIから最新バージョンを取得
 */
suspend fun fetchLatestVersionFromGitHub(
    http: FutachaHttp,
    owner: String,
    repo: String
): GitHubRelease? {
    return try {
        val url = "https://api.github.com/repos/$owner/$repo/releases/latest"
        // Streamed: the bounded reader stops at the cap instead of buffering the whole response.
        val body = http.execute(HttpRequestSpec(HttpMethodName.GET, url)) { response ->
            readBoundedVersionResponseBody(response)
        }
        withContext(AppDispatchers.parsing) {
            json.decodeFromString<GitHubRelease>(body)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Failed to fetch latest version from GitHub: ${e.message}")
        null
    }
}

/**
 * Reads at most [maxResponseBytes] within 10 s. Any failure (too large, stalled, cut off) is reported to the caller,
 * which gives no release.
 */
internal suspend fun readBoundedVersionResponseBody(
    response: HttpResponseView,
    maxResponseBytes: Int = MAX_GITHUB_RELEASE_RESPONSE_BYTES
): String {
    val bytes = try {
        withTimeout(GITHUB_RELEASE_RESPONSE_TIMEOUT_MILLIS) {
            response.readBytesCapped(maxResponseBytes.toLong())
        }
    } catch (e: ResponseTooLargeException) {
        throw IllegalStateException("Version response is too large", e)
    }
    return bytes.decodeToString()
}
