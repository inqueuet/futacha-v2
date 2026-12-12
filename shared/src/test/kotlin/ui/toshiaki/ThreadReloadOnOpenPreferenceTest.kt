package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey

class ThreadReloadOnOpenPreferenceTest {
    @Test fun catalogSettingDefaultsOnAndIsIndependentOfCatalogReload() {
        val entry = toshiakiSettingsGroups("catalog").flatMap { it.second }
            .single { it.preferenceKey == THREAD_RELOAD_ON_OPEN_KEY }
        assertEquals("ON", entry.summary)
        assertTrue(toshiakiIsBooleanPreference("catalog", entry))
        val preferences = mapOf(classicPreferenceStorageKey("catalog", "catalogOpenWithReload") to "OFF")
        assertTrue(preferences.threadReloadOnOpenEnabled())
        val key = classicPreferenceStorageKey("catalog", THREAD_RELOAD_ON_OPEN_KEY)
        assertFalse((preferences + (key to "OFF")).threadReloadOnOpenEnabled())
        assertTrue((preferences + (key to "ON")).threadReloadOnOpenEnabled())
    }
}
