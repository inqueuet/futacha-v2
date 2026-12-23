package com.valoser.futacha.shared.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.SaveDirectorySelection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Phase 14 stage 5 (7-4): ふたちゃ's display-only settings are collected with the lifecycle. A setting changed while the
 * app is in the background (from the watch, AppFunctions or another mode) is not read then, and is the stored value
 * as soon as the app is back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FutachaObservedRuntimeStateLifecycleTest {
    @get:Rule val compose = createComposeRule()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** The display-only values 7-4 moved, as one comparable list. */
    private fun FutachaObservedRuntimeState.shown(): List<Any?> = listOf(
        threadMenuEntries, catalogNavEntries, attachmentPickerPreference, saveDirectorySelection, threadGalleryTapAction,
        threadGalleryThumbnailMode, themeMode, themePalette, appIconVariant, threadDisplayMode, threadBodyTextSize,
        threadPostImageSize, isCompactThreadHeaderEnabled, catalogFetchRows, preferredFileManager,
    )

    private suspend fun AppStateStore.stored(): List<Any?> = listOf(
        threadMenuEntries.first(), catalogNavEntries.first(), attachmentPickerPreference.first(), saveDirectorySelection.first(),
        threadGalleryTapAction.first(), threadGalleryThumbnailMode.first(), themeMode.first(), themePalette.first(),
        appIconVariant.first(), threadDisplayMode.first(), threadBodyTextSize.first(), threadPostImageSize.first(),
        isCompactThreadHeaderEnabled.first(), catalogFetchRows.first(), getPreferredFileManager().first(),
    )

    @Test fun aSettingChangedInTheBackgroundIsShownOnReturn() {
        val store = AppStateStore(FakePlatformStateStorage())
        val owner = Owner()
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        var state: FutachaObservedRuntimeState? = null
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                state = rememberFutachaObservedRuntimeState(
                    stateStore = store, boardList = emptyList(), history = emptyList(), versionChecker = null,
                    fileSystem = null, platformContext = androidx.test.core.app.ApplicationProvider.getApplicationContext(), isThreadScreenVisible = false,
                    initialThemeMode = ThemeMode.System, initialThemePalette = ThemePalette.FutabaClassic,
                )
            }
        }}
        val before = runBlocking { store.stored() }
        compose.waitUntil(5_000) { state?.shown() == before }

        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        runBlocking {
            val menu = store.threadMenuEntries.first()
            store.setThreadMenuEntries(menu.mapIndexed { index, entry -> entry.copy(order = menu.size - index) })
            val nav = store.catalogNavEntries.first()
            store.setCatalogNavEntries(nav.mapIndexed { index, entry -> entry.copy(order = nav.size - index) })
            store.setAttachmentPickerPreference(AttachmentPickerPreference.DOCUMENT)
            store.setSaveDirectorySelection(SaveDirectorySelection.PICKER)
            store.setThreadGalleryTapAction(ThreadGalleryTapAction.JumpToPost)
            store.setThreadGalleryThumbnailMode(ThreadGalleryThumbnailMode.Fit)
            store.setThemeMode(ThemeMode.Dark)
            store.setThemePalette(ThemePalette.Midnight)
            store.setAppIconVariant(AppIconVariant.Classic)
            store.setThreadDisplayMode(ThreadDisplayMode.Tree)
            store.setThreadBodyTextSize(ThreadBodyTextSize.Large)
            store.setThreadPostImageSize(ThreadPostImageSize.Large)
            store.setCompactThreadHeaderEnabled(true)
            store.setCatalogFetchRows(120)
            store.setPreferredFileManager("com.example.files", "Files")
        }
        val after = runBlocking { store.stored() }
        for (index in before.indices) assertNotEquals(before[index], after[index], "value $index did not change in the store")
        // In the background nothing is read: the screen keeps what it showed.
        compose.waitForIdle()
        assertEquals(before, state?.shown())

        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil(5_000) { state?.shown() == after }
    }
}
