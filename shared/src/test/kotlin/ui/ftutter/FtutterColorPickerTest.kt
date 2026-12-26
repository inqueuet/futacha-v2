package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FtutterColorPickerTest {
    @Test fun aColourGoesToHsvAndBack() {
        listOf(0xFF4CAF50L, 0xFF800000L, 0xFFFFFFFFL, 0xFF000000L, 0x80336699L, 0xFF2196F3L).forEach { argb ->
            assertEquals(argb, ftutterHsvOf(argb).toArgb(), argb.toString(16))
        }
        val green = ftutterHsvOf(0xFF4CAF50L)
        assertTrue(green.hue in 120f..125f)
    }

    @Test fun theNumbersAreRgbAndAlphaPercent() {
        // The original shows 返信's default green as R 76, G 175, B 80, A 100%.
        assertEquals(listOf("76", "175", "80", "100%"), ftutterRgbaLabels(0xFF4CAF50L))
        assertEquals("50%", ftutterRgbaLabels(0x80000000L)[3])
    }

    @Test fun theColourPageHasTheOriginalsSectionsAndOrder() {
        val rows = ftutterColorRows(ftutterColors(null, FtutterBrightness.LIGHT))
        assertEquals(listOf("全般", "カタログ", "スレ", "その他の機能"), rows.map { it.first })
        assertEquals(listOf("背景", "文字", "ツールバー", "ツールバー上（文字、アイコン）", "ツールバー上（アイコン有効時）", "ポップアップ",
            "ハイライト", "ここまで読んだ、見出し", "ここまで読んだ、見出し（文字）", "ジェスチャー", "スクロールバー"), rows[0].second.map { it.first })
        assertEquals(listOf("カタログ（タブ内時）", "枠線", "既読", "レス数（背景）", "レス数（文字）", "未読数（背景）", "未読数（文字）",
            "ピックアップ", "ピックアップ（文字）"), rows[1].second.map { it.first })
        assertEquals(listOf("ヘッダー", "書き込み", "返信", "引用", "リンク", "削除されたレス"), rows[2].second.map { it.first })
        // Every colour that could be set before is still on the page.
        assertEquals(27, rows.sumOf { it.second.size })
    }

    /** Every row of the page changes the colour it shows, and no other row; a row whose colour was fixed did nothing. */
    @Test fun everyRowSetsItsOwnColourAndOnlyIt() {
        val chosen = 0xFF123456L
        for (brightness in listOf(FtutterBrightness.LIGHT, FtutterBrightness.DARK)) {
            fun rows(stored: Map<String, String>) = ftutterColorRows(ftutterColors(null, brightness, parseFtutterDesign(stored).overrides))
                .flatMap { it.second }.associate { it.second.first to it.second.second }
            val before = rows(emptyMap())
            for (name in before.keys) {
                val after = rows(mapOf(FtutterKeys.colorOverride(name) to chosen.toString()))
                assertEquals(androidx.compose.ui.graphics.Color(chosen.toInt()), after[name], name)
                // The loading mark follows ジェスチャー until it is given a colour of its own.
                val followers = if (name == "gesture") setOf("gesture", "indicator") else setOf(name)
                assertEquals(before - followers, after - followers, "$name changed another row")
            }
        }
    }

    /** The body's colours are the original's until they are set, and an alert stays red whatever 削除 is. */
    @Test fun theBodysColoursAreAsBeforeUntilTheyAreSet() {
        for (brightness in FtutterBrightness.entries) {
            val colors = ftutterColors(null, brightness)
            assertEquals(listOf(0xFF789922, 0xFF03A9F4, 0xFFF44336).map { androidx.compose.ui.graphics.Color(it) },
                listOf(colors.quote, colors.link, colors.deleted))
        }
        assertEquals(androidx.compose.ui.graphics.Color(0xFFF44336), FTUTTER_ALERT_COLOR)
        assertEquals(FTUTTER_ALERT_COLOR, ftutterMediaPalette(ftutterColors(null, FtutterBrightness.LIGHT,
            parseFtutterDesign(mapOf(FtutterKeys.colorOverride("deleted") to 0xFF123456L.toString())).overrides)).saidane)
    }
}
