package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals

class CompatPostLayoutSettingsTest {
    @Test fun theHeaderSizeAndTheGapReadAsNumbersAndKeepTheDefaultWord() {
        assertEquals("標準", toshiakiPreferenceSummaryValue("threadPostSpacing", "標準"))
        assertEquals("標準", toshiakiPreferenceSummaryValue("threadHeaderFontSize", "標準"))
        assertEquals("4dp", toshiakiPreferenceSummaryValue("threadPostSpacing", "4"))
        assertEquals("12sp", toshiakiPreferenceSummaryValue("threadHeaderFontSize", "12"))
        assertEquals("0dp", toshiakiPreferenceSummaryValue("threadPostSpacing", "0"))
    }

    @Test fun theGapIsTheBlankUnderAPostSoItCanBeNarrowerThanTheStandard() {
        assertEquals(0 to 0, toshiakiPostGapTrimDp(null) to toshiakiPostGapExtraDp(null))
        assertEquals(8 to 0, toshiakiPostGapTrimDp(0) to toshiakiPostGapExtraDp(0))
        assertEquals(4 to 0, toshiakiPostGapTrimDp(4) to toshiakiPostGapExtraDp(4))
        assertEquals(0 to 0, toshiakiPostGapTrimDp(8) to toshiakiPostGapExtraDp(8))
        assertEquals(0 to 12, toshiakiPostGapTrimDp(20) to toshiakiPostGapExtraDp(20))
    }

    @Test fun theInfoDialogShowsThePostsWords() {
        assertEquals("本文\n二行目", toshiakiViewerInfoComment("本文<br>二行目"))
        assertEquals("", toshiakiViewerInfoComment("  "))
    }

    @Test fun theThreadTitleSizeIsAFontSettingFrom12To20() {
        val entry = ToshiakiSettingEntry("スレッドのタイトルの文字サイズ", "標準", preferenceKey = "threadTitleFontSize")
        assertEquals(listOf("標準") + (12..20).map(Int::toString), toshiakiPreferenceOptions("thread", entry))
        assertEquals("16sp", toshiakiPreferenceSummaryValue("threadTitleFontSize", "16"))
        assertEquals("標準", toshiakiPreferenceSummaryValue("threadTitleFontSize", "標準"))
    }

    @Test fun thePrivacyBlurIsChosenApartFromTheDarkness() {
        assertEquals(0f, toshiakiPrivacyBlurRadiusDp(0.2f, ToshiakiPrivacyBlur.OFF))
        assertEquals(12f, toshiakiPrivacyBlurRadiusDp(1f, ToshiakiPrivacyBlur.ON))
        assertEquals(0f, toshiakiPrivacyBlurRadiusDp(1f, ToshiakiPrivacyBlur.FOLLOW))
        assertEquals(14.4f, toshiakiPrivacyBlurRadiusDp(0.2f, ToshiakiPrivacyBlur.FOLLOW), 0.01f)
        assertEquals(ToshiakiPrivacyBlur.OFF, ToshiakiPrivacyBlur.of("入れない"))
        assertEquals(ToshiakiPrivacyBlur.FOLLOW, ToshiakiPrivacyBlur.of(null))
    }
}
