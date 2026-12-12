package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.lazy.grid.LazyGridState
import com.valoser.futacha.shared.classic.ClassicHost

/** Settings/help/editor keep the same media visit; leaving it starts a new launch position. */
internal tailrec fun toshiakiMediaReturnOrigin(host: ClassicHost): ClassicHost? = when (host) {
    is ClassicHost.Gallery, is ClassicHost.Viewer -> host
    is ClassicHost.Settings -> toshiakiMediaReturnOrigin(host.origin)
    is ClassicHost.Help -> toshiakiMediaReturnOrigin(host.origin)
    is ClassicHost.ToolbarEditor -> toshiakiMediaReturnOrigin(host.origin)
    is ClassicHost.ChangeLog -> toshiakiMediaReturnOrigin(host.origin)
    is ClassicHost.License -> toshiakiMediaReturnOrigin(host.origin)
    else -> null
}

internal class ToshiakiViewerReturnPosition {
    var index: Int? = null
        private set
    var mediaIdentity: String? = null
        private set

    fun update(index: Int, mediaIdentity: String) {
        this.index = index
        this.mediaIdentity = mediaIdentity
    }
}

internal class ToshiakiMediaReturnState {
    val galleryGridState = LazyGridState()
    var galleryInitialPositionApplied = false
    val viewerPosition = ToshiakiViewerReturnPosition()
}

/**
 * Back from a viewer opened from the gallery returns to the gallery at the
 * image the viewer last showed, centred when it is not the one that opened
 * the viewer (reference app 18-20). Null keeps the ordinary Back.
 */
internal fun toshiakiViewerGalleryReturn(
    host: ClassicHost.Viewer,
    currentIndex: Int?,
    currentIdentity: String?
): ClassicHost.Gallery? {
    if (host.caller != com.valoser.futacha.shared.classic.ClassicViewerCaller.GALLERY) return null
    if (host.directMediaUrl != null) return null
    val index = currentIndex ?: return null
    val identity = currentIdentity ?: return null
    return ClassicHost.Gallery(
        tabKey = host.tabKey,
        index = index,
        postNo = identity,
        threadOrigin = host.threadOrigin,
        centerOnOpen = identity != host.postNo
    )
}
