package com.valoser.futacha.shared.media.analysis

import com.valoser.futacha.shared.download.*
import com.valoser.futacha.shared.network.http.FutachaHttp
import okio.BufferedSink
import okio.Path

internal class HttpModelDownloader(http: FutachaHttp = sharedAssetDownloadHttp()) : ModelDownloader, AutoCloseable {
    private val delegate = HttpAssetDownloader(http)
    override val supportsResume: Boolean get() = delegate.supportsResume
    override suspend fun download(distribution: ModelDistribution, sink: BufferedSink) =
        delegate.download(distribution.asset(), sink)
    override suspend fun resumeDownload(distribution: ModelDistribution, sink: BufferedSink, offset: Long) =
        delegate.resumeDownload(distribution.asset(), sink, offset)
    override fun close() = delegate.close()
    private fun ModelDistribution.asset() = AssetDistribution(url, bytes, sha256)
}
internal typealias ModelResumeUnavailableException = AssetResumeUnavailableException
