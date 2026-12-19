package com.valoser.futacha.shared.download

import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.ResponseTooLargeException
import com.valoser.futacha.shared.network.http.copyToCapped
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.resolveUrlReference
import com.valoser.futacha.shared.network.url.URLProtocol
import com.valoser.futacha.shared.network.url.Url
import okio.BufferedSink
import okio.IOException
import okio.Path

/**
 * Downloads over the asset use of the app's port (cookie-free, never the board or media client). Each redirect hop is
 * checked here before it is followed. Closing it closes nothing: the port is shared and lives with the process.
 */
internal class HttpAssetDownloader(private val http: FutachaHttp = sharedAssetDownloadHttp()) : AssetDownloader, AutoCloseable {
    override val supportsResume: Boolean get() = true
    override suspend fun download(distribution: AssetDistribution, sink: BufferedSink) = resumeDownload(distribution, sink, 0L)
    override suspend fun resumeDownload(distribution: AssetDistribution, sink: BufferedSink, offset: Long) {
        require(offset in 0 until distribution.bytes)
        var next = Url(distribution.url)
        repeat(6) { redirects ->
            val usable = next.protocol == URLProtocol.HTTPS && next.user == null && next.password == null
            // The configured URL is the app's own (a mistake in it is a bug); a hop the server sent is a failed download.
            if (redirects == 0) require(usable) { "モデル配布URLが不正です" }
            else if (!usable) throw IOException("モデル配布先の転送先が不正です")
            var location: String? = null
            var complete = false
            val headers = buildList {
                add(HttpHeaders.AcceptEncoding to "identity")
                if (offset > 0L) add(HttpHeaders.Range to "bytes=$offset-")
            }
            http.execute(HttpRequestSpec(HttpMethodName.GET, next.toString(), headers)) { response ->
                if (response.status in setOf(301, 302, 303, 307, 308)) {
                    location = response.headers[HttpHeaders.Location] ?: throw IOException("モデル配布先を確認できません")
                } else {
                    // A resumed response that cannot continue the persisted bytes makes the partial useless:
                    // report it as resume-unavailable so the store discards it and restarts from zero once,
                    // instead of keeping it and repeating the same rejection on every attempt.
                    fun invalid(message: String): Nothing =
                        throw if (offset > 0L) AssetResumeUnavailableException(message) else IOException(message)
                    if (offset > 0L && response.status in setOf(200, 416)) throw AssetResumeUnavailableException()
                    if (response.status != if (offset == 0L) 200 else 206) throw AssetHttpStatusException(response.status)
                    if (offset > 0L) {
                        val expectedRange = "bytes $offset-${distribution.bytes - 1}/${distribution.bytes}"
                        if (response.headers[HttpHeaders.ContentRange] != expectedRange) invalid("モデルの再開位置が一致しません")
                    }
                    val encoding = response.headers[HttpHeaders.ContentEncoding]
                    if (encoding != null && !encoding.equals("identity", ignoreCase = true)) invalid("モデルの転送形式が不正です")
                    val length = response.headers[HttpHeaders.ContentLength]
                    if (length != null && length.toLongOrNull() != distribution.bytes - offset) invalid("モデルのサイズが一致しません")
                    // Past the remaining bytes is a size mismatch, stopped while reading (not after buffering it).
                    val count = try {
                        offset + response.copyToCapped(sink, distribution.bytes - offset)
                    } catch (e: ResponseTooLargeException) {
                        throw IOException("モデルのサイズが一致しません", e)
                    }
                    if (count != distribution.bytes) throw IOException("モデルの取得が完了しませんでした")
                    complete = true
                }
            }
            if (complete) return
            if (redirects == 5) throw IOException("モデル配布先の転送回数が多すぎます")
            next = runCatching { resolveUrlReference(next.toString(), requireNotNull(location)).build() }
                .getOrElse { throw IOException("モデル配布先の転送先が不正です", it) }
        }
    }
    override fun close() = Unit
}

/** An unexpected HTTP status. The text is the image models' own; other assets word it for their screen (L7). */
internal class AssetHttpStatusException(val status: Int) : IOException("モデルを取得できません（HTTP $status）")

internal class AssetResumeUnavailableException(message: String = "The model server does not support resuming") : IOException(message)


internal data class AssetDistribution(val url: String, val bytes: Long, val sha256: String) {
    init {
        require(url.startsWith("https://"))
        require(bytes in 1..128L * 1024 * 1024)
        require(sha256.matches(Regex("[0-9a-f]{64}")))
    }
}
internal interface AssetDownloader {
    val supportsResume: Boolean get() = false
    suspend fun download(distribution: AssetDistribution, sink: BufferedSink)
    suspend fun resumeDownload(distribution: AssetDistribution, sink: BufferedSink, offset: Long) {
        require(offset == 0L)
        download(distribution, sink)
    }
}
