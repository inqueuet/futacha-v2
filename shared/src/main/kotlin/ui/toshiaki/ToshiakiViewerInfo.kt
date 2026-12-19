package com.valoser.futacha.shared.ui.toshiaki

/**
 * The viewer's Exif line for one picture. A failed read (offline, a timeout) is [Unavailable], shown as before but asked
 * again the next time the info is opened; only [Read] and [NotApplicable] are settled. Before, the failure's text was
 * kept like an answer, and the info never asked again for that picture.
 */
internal sealed interface ToshiakiExifInfo {
    val text: String

    data class Read(override val text: String) : ToshiakiExifInfo

    data object NotApplicable : ToshiakiExifInfo { override val text = "動画のため対象外" }

    data object Unavailable : ToshiakiExifInfo { override val text = "取得できません" }
}

internal fun ToshiakiExifInfo?.isSettled(): Boolean = when (this) {
    is ToshiakiExifInfo.Read, ToshiakiExifInfo.NotApplicable -> true
    ToshiakiExifInfo.Unavailable, null -> false
}

/** What the info still has to ask for a picture: the media info when not read, the Exif when not settled. */
internal data class ToshiakiViewerInfoAsk(val media: Boolean, val exif: Boolean) {
    val any: Boolean get() = media || exif
}

internal fun toshiakiViewerInfoToAsk(mediaRead: Boolean, exif: ToshiakiExifInfo?): ToshiakiViewerInfoAsk =
    ToshiakiViewerInfoAsk(media = !mediaRead, exif = !exif.isSettled())
