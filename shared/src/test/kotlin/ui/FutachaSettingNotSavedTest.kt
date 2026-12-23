package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.SaveDirectorySelection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** ふたちゃ tells every setting it could not store, once each, and an AI command never says it changed one it did not. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class FutachaSettingNotSavedTest {
    private fun inputs(answer: () -> Boolean) = FutachaPreferenceMutationInputs(
        setUpdateCheckEnabled = { answer() }, setBackgroundRefreshEnabled = { answer() }, setWatchAlertEnabled = { answer() },
        setLightweightModeEnabled = { answer() }, setThreadSummaryModeEnabled = { answer() }, setAiPostFilterEnabled = { answer() },
        setAiCommandEnabled = { answer() }, setManualSaveDirectory = { answer() }, setAttachmentPickerPreference = { answer() },
        setSaveDirectorySelection = { answer() }, setThreadGalleryTapAction = { answer() }, setThreadGalleryThumbnailMode = { answer() },
        setThemeMode = { answer() }, setThemePalette = { answer() }, setAppIconVariant = { answer() }, setThreadDisplayMode = { answer() },
        setThreadBodyTextSize = { answer() }, setThreadPostImageSize = { answer() }, setCompactThreadHeaderEnabled = { answer() },
        setCatalogFetchRows = { answer() }, setManualSaveLocation = { answer() }, setPreferredFileManager = { _, _ -> answer() },
        setThreadMenuEntries = { answer() }, setCatalogNavEntries = { answer() },
    )

    private val changes: List<FutachaPreferenceMutationCallbacks.() -> Unit> = listOf(
        { onUpdateCheckChanged(true) }, { onBackgroundRefreshChanged(true) }, { onWatchAlertChanged(true) },
        { onLightweightModeChanged(true) }, { onThreadSummaryModeChanged(true) }, { onAiPostFilterChanged(true) },
        { onAiCommandChanged(true) }, { onManualSaveDirectoryChanged("a") }, { onAttachmentPickerPreferenceChanged(AttachmentPickerPreference.DOCUMENT) },
        { onSaveDirectorySelectionChanged(SaveDirectorySelection.PICKER) }, { onThreadGalleryTapActionChanged(ThreadGalleryTapAction.entries.last()) },
        { onThreadGalleryThumbnailModeChanged(ThreadGalleryThumbnailMode.entries.last()) }, { onThemeModeChanged(ThemeMode.entries.last()) },
        { onThemePaletteChanged(ThemePalette.entries.last()) }, { onAppIconVariantChanged(AppIconVariant.entries.last()) },
        { onThreadDisplayModeChanged(ThreadDisplayMode.entries.last()) }, { onThreadBodyTextSizeChanged(ThreadBodyTextSize.entries.last()) },
        { onThreadPostImageSizeChanged(ThreadPostImageSize.entries.last()) }, { onCompactThreadHeaderChanged(true) }, { onCatalogFetchRowsChanged(20) },
        { onManualSaveLocationChanged(SaveLocation.Path("a")) }, { onFileManagerSelected("p", "l") }, { onClearPreferredFileManager() },
    )

    private fun told(answer: () -> Boolean): List<Int> {
        val counts = mutableListOf<Int>()
        changes.forEach { change ->
            runTest {
                var told = 0
                buildFutachaPreferenceMutationCallbacks(LastingWork.onTheTestsScope(this), inputs(answer), onNotSaved = { told++ }).change()
                runCurrent()
                counts += told
            }
        }
        return counts
    }

    @Test fun everyChangeThatWasNotStoredIsToldOnce() {
        assertEquals(changes.map { 1 }, told { false })
        assertEquals(changes.map { 1 }, told { error("the disk is full") })
        assertEquals(changes.map { 0 }, told { true })
        // The menu lists answer the screen themselves (MenuEntriesWrite), the lock's password its own page.
        val callbacks = FutachaPreferenceMutationCallbacks::class.java.declaredFields.count { it.name.startsWith("on") }
        // The folder picked for a save waits for its answer (below).
        assertEquals(callbacks - 5, changes.size, "every change of a setting is tried here")
    }

    @Test fun anAiCommandNeverSaysItChangedWhatWasNotStored() = runTest {
        val storage = object : BaseInMemoryPlatformStateStorage() {
            override suspend fun updatePrivacyFilterEnabled(enabled: Boolean) = error("the disk is full")
            override suspend fun updateBackgroundRefreshEnabled(enabled: Boolean) = error("the disk is full")
            override suspend fun updateThreadSummaryModeEnabled(enabled: Boolean) = error("the disk is full")
        }
        for (action in listOf(
            FutachaAiAction.EnablePrivacyFilter, FutachaAiAction.DisablePrivacyFilter, FutachaAiAction.EnableBackgroundRefresh,
            FutachaAiAction.DisableBackgroundRefresh, FutachaAiAction.EnableThreadSummaryMode, FutachaAiAction.DisableThreadSummaryMode,
        )) {
            val outcome = executeFutachaAiCommand(
                FutachaAiCommand(action = action, parameters = emptyMap()),
                FutachaAiRouterInputs(
                    stateStore = AppStateStore(storage), boards = emptyList(), history = emptyList(), navigationState = FutachaNavigationState(),
                    updateNavigationState = { FutachaAiMove.Made }, historyRefresher = null, savedThreadRepository = null, autoSavedThreadRepository = null,
                    isCookieManagementAvailable = false, appVersion = "test", isAiCommandEnabled = true,
                ),
            )
            assertIs<FutachaAiCommandOutcome.Failed>(outcome, action.name)
        }
    }

    /** The folder picked for a save: the save hears whether it was stored, and what was not is told once. */
    @Test fun aSaveFolderThatWasNotStoredIsAnsweredAndTold() {
        for ((stored, answer) in listOf<Pair<Boolean, () -> Boolean>>(true to { true }, false to { false }, false to { error("the disk is full") })) runTest {
            var told = 0
            val callbacks = buildFutachaPreferenceMutationCallbacks(LastingWork.onTheTestsScope(this), inputs(answer), onNotSaved = { told++ })
            assertEquals(stored, callbacks.onSaveFolderPicked(SaveLocation.Path("a")))
            assertEquals(if (stored) 0 else 1, told)
        }
    }
}
