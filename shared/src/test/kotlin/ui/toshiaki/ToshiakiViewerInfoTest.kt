package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The viewer's info asks again for an Exif read that failed (offline, a timeout), and not for one read or not
 * applicable. Before, the failure's text was kept like an answer, and reopening the info never asked again.
 */
class ToshiakiViewerInfoTest {
    @Test fun aFailedExifIsAskedAgainAndASettledOneIsNot() {
        // Offline: the media info and the Exif both fail; reopening asks both again.
        var media = false
        var exif: ToshiakiExifInfo? = null
        assertEquals(ToshiakiViewerInfoAsk(media = true, exif = true), toshiakiViewerInfoToAsk(media, exif))
        exif = ToshiakiExifInfo.Unavailable
        assertEquals("取得できません", exif.text)
        assertEquals(ToshiakiViewerInfoAsk(media = true, exif = true), toshiakiViewerInfoToAsk(media, exif))
        // Back online, the media info is read but the Exif fails once more: only the Exif is asked again.
        media = true
        assertEquals(ToshiakiViewerInfoAsk(media = false, exif = true), toshiakiViewerInfoToAsk(media, exif))
        // Read: nothing more to ask.
        exif = ToshiakiExifInfo.Read("Make: X")
        assertEquals(false, toshiakiViewerInfoToAsk(media, exif).any)
        // A video has none; that is settled too.
        assertEquals(false, toshiakiViewerInfoToAsk(true, ToshiakiExifInfo.NotApplicable).any)
        assertEquals("動画のため対象外", ToshiakiExifInfo.NotApplicable.text)
    }
}
