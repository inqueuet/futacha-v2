package com.valoser.futacha.shared.classic

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every setting of the old app's setting.cfg, with every kind of value it must not take: each is refused and told,
 * never made into another value (digits picked out of 12.5 made 125, 10.0% made 100%, an unknown sort 99 made the
 * last sort, an unknown choice became a default). What it may take is stored under the key the app reads: the thread
 * cache limit went to a key only the settings screen read, and the size kept being enforced with another value.
 */
class LegacySettingsSweepTest {
    private fun decode(vararg values: Pair<String, Any?>): ClassicLegacyBackupData {
        val json = buildJsonObject {
            put("strFileType", "setting")
            values.forEach { (key, value) ->
                when (value) {
                    null -> put(key, kotlinx.serialization.json.JsonNull)
                    is Boolean -> put(key, value)
                    is Number -> put(key, JsonPrimitive(value))
                    else -> put(key, value.toString())
                }
            }
        }
        return decodeCompatLegacyBackup(json.toString())
    }

    private val notAValue = listOf("12.5", "-1", "10.0%", "abc", "", " ", "99999999999", "1e3", "０", "1,000", "null")

    private fun valid(setting: LegacySetting): Pair<String, String> = when (val kind = setting.kind) {
        LegacySettingKind.OnOff -> "true" to "ON"
        is LegacySettingKind.WholeNumber -> "${kind.range.first}" to "${kind.range.first}${kind.suffix}"
        is LegacySettingKind.OneOf -> kind.choices.entries.first().let { it.key to it.value }
        LegacySettingKind.FreeText -> "delkey" to "delkey"
    }

    @Test fun everySettingRefusesEveryValueItDoesNotAllowAndTellsIt() {
        var refusedCount = 0
        for (setting in LEGACY_SETTINGS) for (bad in notAValue) {
            // Free text takes anything but blank; on/off takes "0"-like forms only as listed, so "０" (full width) is bad.
            if (setting.kind == LegacySettingKind.FreeText && bad.isNotBlank()) continue
            if (setting.kind is LegacySettingKind.OneOf && bad in (setting.kind as LegacySettingKind.OneOf).choices) continue
            val decoded = decode(setting.old to bad)
            val what = "${setting.old} = '$bad'"
            assertFalse(setting.storageKey in decoded.preferences, "stored: $what -> ${decoded.preferences[setting.storageKey]}")
            assertEquals(listOf(setting.old), decoded.refusedSettings, what)
            refusedCount++
        }
        assertTrue(refusedCount > LEGACY_SETTINGS.size * 5, "the sweep refused $refusedCount values")
    }

    @Test fun everySettingTakesWhatItAllowsUnderTheKeyTheAppReads() {
        for (setting in LEGACY_SETTINGS) {
            val (raw, stored) = valid(setting)
            val decoded = decode(setting.old to raw)
            assertEquals(stored, decoded.preferences[setting.storageKey], setting.old)
            assertEquals(emptyList(), decoded.refusedSettings, setting.old)
        }
        assertEquals(LEGACY_SETTINGS.size, LEGACY_SETTINGS.map { it.storageKey }.toSet().size, "one key per setting")
        assertEquals(LEGACY_SETTINGS.size, LEGACY_SETTINGS.map { it.old }.toSet().size, "one row per old name")
    }

    @Test fun anOldNumberWithAFractionOrAPercentIsNotReadAsAnotherNumber() {
        assertNull(decode("autoScrollSpeed" to "12.5").preferences["compat.thread.autoScrollSpeed"])
        assertNull(decode("commonPrivacyAlpha" to "10.0%").preferences[COMMON_PRIVACY_ALPHA_STORAGE_KEY])
        assertEquals("10%", decode("commonPrivacyAlpha" to "10%").preferences[COMMON_PRIVACY_ALPHA_STORAGE_KEY])
        assertEquals("100%", decode("commonPrivacyAlpha" to "100").preferences[COMMON_PRIVACY_ALPHA_STORAGE_KEY])
        assertNull(decode("commonPrivacyAlpha" to "101").preferences[COMMON_PRIVACY_ALPHA_STORAGE_KEY])
        assertEquals("50 ms", decode("autoScrollSpeed" to "50").preferences["compat.thread.autoScrollSpeed"])
        assertEquals("50 ms", decode("autoScrollSpeed" to "50 ms").preferences["compat.thread.autoScrollSpeed"])
        assertEquals("12文字", decode("catalogGridViewTitleLength" to "12").preferences["compat.catalog.catalogGridViewTitleLength"])
    }

    @Test fun theSortTakesOnlyTheOldAppsFiveSorts() {
        assertEquals(ClassicCatalogSort.MANY, decode("catalogSort" to "3").catalogSort)
        assertEquals(ClassicCatalogSort.CATALOG, decode("catalogSort" to 0).catalogSort)
        for (bad in listOf("99", "-1", "4.0", "x", "")) {
            val decoded = decode("catalogSort" to bad)
            assertNull(decoded.catalogSort, bad)
            assertEquals(listOf("catalogSort"), decoded.refusedSettings, bad)
        }
        val absent = decode("catalogSort" to null)
        assertNull(absent.catalogSort)
        assertEquals(emptyList(), absent.refusedSettings, "a null is not set, not refused")
    }

    /** The thread cache limit is stored where the size is enforced, and read there as what was restored. */
    @Test fun theThreadCacheLimitIsEnforcedAsRestored() {
        for (choice in listOf("32", "64", "128", "256", "512", "1024", "2048")) {
            val preferences = decode("commonThreadCache" to choice).preferences
            assertEquals(choice, preferences[CLASSIC_THREAD_CACHE_PREFERENCE_KEY], choice)
            assertFalse(COMMON_THREAD_CACHE_STABLE_STORAGE_KEY in preferences, "not under the key only the screen read")
            assertEquals(choice.toLong() * 1024 * 1024, parseCompatThreadCacheQuotaBytes(preferences[CLASSIC_THREAD_CACHE_PREFERENCE_KEY]))
            assertEquals(choice, preferences.classicPreferenceValue("storage", COMMON_THREAD_CACHE_KEY), "the screen shows the same")
        }
        assertNull(parseCompatThreadCacheQuotaBytes(decode("commonThreadCache" to "131072").preferences[CLASSIC_THREAD_CACHE_PREFERENCE_KEY]))
        for (bad in listOf("500", "512.0", "1GB?", "-32")) {
            assertEquals(listOf("commonThreadCache"), decode("commonThreadCache" to bad).refusedSettings, bad)
        }
        assertEquals("512", decode("commonImageCache" to "512").preferences[CLASSIC_IMAGE_CACHE_PREFERENCE_KEY])
    }

    /** The size control and the settings screen read one value, whichever key holds it (also from a restore before). */
    @Test fun theSizeControlEnforcesTheLimitTheScreenShows() {
        val values = listOf(null, "64", "512", "131072", "bad")
        for (enforced in values) for (stable in values) {
            val stored = buildMap {
                enforced?.let { put(CLASSIC_THREAD_CACHE_PREFERENCE_KEY, it) }
                stable?.let { put(COMMON_THREAD_CACHE_STABLE_STORAGE_KEY, it) }
            }
            val shown = stored.classicPreferenceValue("storage", COMMON_THREAD_CACHE_KEY)
            assertEquals(parseCompatThreadCacheQuotaBytes(shown), threadCacheLimitBytes(stored::get), "$stored")
        }
        assertEquals(512L * 1024 * 1024, threadCacheLimitBytes(mapOf(COMMON_THREAD_CACHE_STABLE_STORAGE_KEY to "512")::get))
    }

    @Test fun anUnknownChoiceIsNotADefault() {
        for ((old, unknown) in listOf("controlCatalogLongTap" to "zoom", "controlThreadVolumeKey" to "page",
            "backgroundThreadExistCheck" to "sometimes", "viewerPreloadMode" to "maybe", "threadUpsThumbMethod" to "x",
            "designTheme" to "neon", "catalogViewMode" to "2")) {
            val decoded = decode(old to unknown)
            assertEquals(emptyMap(), decoded.preferences.filterKeys { !it.startsWith("compat.image_search") }, "$old = $unknown")
            assertEquals(listOf(old), decoded.refusedSettings)
        }
    }
}
