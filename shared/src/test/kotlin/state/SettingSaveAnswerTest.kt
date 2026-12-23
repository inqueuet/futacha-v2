package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.CatalogDisplayStyle
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.SaveDirectorySelection
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every setting of the app's store says whether it was stored. The failures were only logged, so a screen's "could not be
 * saved" never showed, and an AI command said the setting had changed.
 */
@RunWith(RobolectricTestRunner::class)
class SettingSaveAnswerTest {
    /** The setters by name, called with a value other than the one stored at first. */
    private val setters: Map<String, suspend (AppStateStore) -> Boolean> = mapOf(
        "setBackgroundRefreshEnabled" to { it.setBackgroundRefreshEnabled(true) },
        "setUpdateCheckEnabled" to { it.setUpdateCheckEnabled(false) },
        "setWatchAlertEnabled" to { it.setWatchAlertEnabled(true) },
        "setHasShownPostingNotice" to { it.setHasShownPostingNotice(true) },
        "setPastThreadSearchNoticeHidden" to { it.setPastThreadSearchNoticeHidden(true) },
        "setLastUsedDeleteKey" to { it.setLastUsedDeleteKey("abc123") },
        "setLightweightModeEnabled" to { it.setLightweightModeEnabled(true) },
        "setThreadSummaryModeEnabled" to { it.setThreadSummaryModeEnabled(true) },
        "setAiPostFilterEnabled" to { it.setAiPostFilterEnabled(true) },
        "setAiCommandEnabled" to { it.setAiCommandEnabled(true) },
        "setAppLockPassword" to { it.setAppLockPassword("1234") },
        "clearAppLockPassword" to { it.clearAppLockPassword() },
        "setManualSaveDirectory" to { it.setManualSaveDirectory("other") },
        "setManualSaveLocation" to { it.setManualSaveLocation(SaveLocation.Path("other")) },
        "setAttachmentPickerPreference" to { it.setAttachmentPickerPreference(AttachmentPickerPreference.DOCUMENT) },
        "setSaveDirectorySelection" to { it.setSaveDirectorySelection(SaveDirectorySelection.PICKER) },
        "setThreadGalleryTapAction" to { it.setThreadGalleryTapAction(ThreadGalleryTapAction.entries.last()) },
        "setThreadGalleryThumbnailMode" to { it.setThreadGalleryThumbnailMode(ThreadGalleryThumbnailMode.entries.last()) },
        "setThemeMode" to { it.setThemeMode(ThemeMode.entries.last()) },
        "setThemePalette" to { it.setThemePalette(ThemePalette.entries.last()) },
        "setAppIconVariant" to { it.setAppIconVariant(AppIconVariant.entries.last()) },
        "setThreadDisplayMode" to { it.setThreadDisplayMode(ThreadDisplayMode.entries.last()) },
        "setThreadBodyTextSize" to { it.setThreadBodyTextSize(ThreadBodyTextSize.entries.last()) },
        "setThreadPostImageSize" to { it.setThreadPostImageSize(ThreadPostImageSize.entries.last()) },
        "setCompactThreadHeaderEnabled" to { it.setCompactThreadHeaderEnabled(true) },
        "setPreferredFileManager" to { it.setPreferredFileManager("pkg", "Files") },
        "setPrivacyFilterEnabled" to { it.setPrivacyFilterEnabled(true) },
        "setCatalogDisplayStyle" to { it.setCatalogDisplayStyle(CatalogDisplayStyle.entries.last()) },
        "setCatalogGridColumns" to { it.setCatalogGridColumns(3) },
        "setCatalogFetchRows" to { it.setCatalogFetchRows(20) },
        "setCatalogMode" to { it.setCatalogMode("b", CatalogMode.entries.last()) },
    )

    /** Answered another way: the lists say [WordListEdit] or a Boolean of their own, the rest is no setting. */
    private val answeredAnotherWay = setOf(
        "setBoards", "setHistory", "setNgHeaders", "setNgWords", "setCatalogNgWords", "setWatchWords", "setBoardWatchWords",
        "setThreadMenuConfig", "setThreadSettingsMenuConfig", "setThreadMenuEntries", "setCatalogNavEntries", "setScrollDebounceScope",
    )

    private var refused = 0

    private fun storage(refuses: Boolean): PlatformStateStorage {
        val real = object : BaseInMemoryPlatformStateStorage() {}
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PlatformStateStorage::class.java)) { _, method, args ->
            if (refuses && method.name.startsWith("update")) {
                refused++
                throw IllegalStateException("the disk is full")
            }
            try { method.invoke(real, *(args ?: emptyArray())) } catch (failure: InvocationTargetException) { throw failure.targetException }
        } as PlatformStateStorage
    }

    @Test fun everySettingThatCouldNotBeStoredSaysSo() = runBlocking {
        setters.forEach { (name, set) ->
            refused = 0
            assertEquals(false, set(AppStateStore(storage(refuses = true))), name)
            assertTrue(refused > 0, "$name: the write was tried")
        }
    }

    @Test fun everySettingThatWasStoredSaysSo() = runBlocking {
        setters.forEach { (name, set) -> assertEquals(true, set(AppStateStore(storage(refuses = false))), name) }
    }

    @Test fun everySetterOfTheStoreIsHere() {
        val found = AppStateStore::class.java.methods.map { it.name.substringBefore('-').substringBefore('$') }
            .filter { Regex("set[A-Z].*").matches(it) }.toSet()
        assertEquals(found - answeredAnotherWay, setters.keys.filter { it.startsWith("set") }.toSet())
        assertEquals(emptySet(), answeredAnotherWay - found)
    }
}
