package com.valoser.futacha.shared.classic

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P4-2: board keys stored inside settings follow a corrected board key. */
class CompatBoardKeyPreferenceRemapTest {
    private fun encode(rules: List<ClassicWatchRule>) = encodeValidCompatWatchRules(rules)

    @Test
    fun boardScopedRulesMoveAndGlobalOrOtherBoardRulesStay() {
        val encoded = encode(
            listOf(
                ClassicWatchRule("猫", boardKey = "old"),
                ClassicWatchRule("犬"),
                ClassicWatchRule("鳥", boardKey = "other", enabled = false),
                ClassicWatchRule("魚", boardKey = "new")
            )
        )
        val moved = assertNotNullRemap(encoded)
        assertEquals(
            listOf(
                ClassicWatchRule("猫", boardKey = "new"),
                ClassicWatchRule("犬"),
                ClassicWatchRule("鳥", boardKey = "other", enabled = false),
                ClassicWatchRule("魚", boardKey = "new")
            ),
            classicWatchRules(mapOf(CLASSIC_WATCH_RULES_KEY to moved))
        )
        assertEquals(listOf("猫", "犬", "魚"), classicWatchWordsForBoard(mapOf(CLASSIC_WATCH_RULES_KEY to moved), "new"))
    }

    @Test
    fun aRuleAlreadyPresentForTheCorrectedBoardIsKeptOnce() {
        val encoded = encode(listOf(ClassicWatchRule("猫", boardKey = "old"), ClassicWatchRule("猫", boardKey = "new")))
        assertEquals(
            listOf(ClassicWatchRule("猫", boardKey = "new")),
            classicWatchRules(mapOf(CLASSIC_WATCH_RULES_KEY to assertNotNullRemap(encoded)))
        )
    }

    @Test
    fun nothingToMoveOrUnreadableValuesAreLeftAlone() {
        assertNull(remapCompatWatchRulesBoardKey(encode(listOf(ClassicWatchRule("猫"))), "old", "new"))
        assertNull(remapCompatWatchRulesBoardKey("not json", "old", "new"))
        assertNull(remapCompatWatchRulesBoardKey(Json.encodeToString(emptyList<ClassicWatchRule>()), "old", "new"))
    }

    @Test
    fun boardDefaultKeysCoverSubjectAndName() {
        assertEquals(
            listOf(classicBoardDefaultSubjectPreferenceKey("b"), classicBoardDefaultNamePreferenceKey("b")),
            classicBoardDefaultPreferenceKeys("b")
        )
    }

    /** 監査L38：板キーを直す時に移す設定に、カタログの「そ順」「監視」も入る。 */
    @Test
    fun boardScopedKeysIncludeTheCatalogExtraMode() {
        assertEquals(classicBoardDefaultPreferenceKeys("b") + classicCatalogExtraModePreferenceKey("b"), classicBoardScopedPreferenceKeys("b"))
    }

    private fun assertNotNullRemap(encoded: String): String =
        kotlin.test.assertNotNull(remapCompatWatchRulesBoardKey(encoded, "old", "new"))
}
