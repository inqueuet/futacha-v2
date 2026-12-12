package com.valoser.futacha.shared.ui.image

import com.valoser.futacha.shared.util.SharedResourceFiles
import com.valoser.futacha.shared.util.isTutorialImageUrl
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import okio.Buffer


internal class TutorialImageFetcherFactory : Fetcher.Factory<Uri> {
    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (!isTutorialImageUrl(data.toString())) return null
        return object : Fetcher {
            override suspend fun fetch() = SourceFetchResult(
                source = ImageSource(Buffer().write(SharedResourceFiles.readBytes("files/tutorial_sample.png")), options.fileSystem),
                mimeType = "image/png",
                dataSource = DataSource.DISK
            )
        }
    }
}
