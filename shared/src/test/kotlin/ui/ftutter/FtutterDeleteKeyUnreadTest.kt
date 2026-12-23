package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The mode opened while the app's delete key is not read yet: nothing is written. It took "not read" for "no key set"
 * and put this mode's own key, or a new one, over the key the other modes post with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class FtutterDeleteKeyUnreadTest {
    @get:Rule val compose = createComposeRule()

    private class SlowKeyStorage : BaseInMemoryPlatformStateStorage() {
        val stored = MutableSharedFlow<String>(replay = 1)
        val writes = mutableListOf<String>()
        override val lastUsedDeleteKey: Flow<String?> = stored
        override suspend fun updateLastUsedDeleteKey(value: String) { writes += value; stored.emit(value) }
    }

    @Test fun nothingIsWrittenBeforeTheSharedKeyIsReadThenItWins() {
        val storage = SlowKeyStorage()
        var preferences by mutableStateOf(mapOf(FtutterKeys.DELETE_KEY to "mine0001"))
        val state = AppStateStore(storage)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            FtutterApp(
                data = FtutterAppData(
                    boards = listOf(ScreenFixtures.board), history = emptyList(), preferences = preferences, ngRules = emptyList(),
                    appVersion = "test", initialThreadDeepLink = null, initialBoardDeepLink = null, externalNotice = null,
                ),
                actions = FtutterAppActions(
                    onThreadDeepLinkConsumed = {}, onBoardDeepLinkConsumed = {}, onWatchAlertSettingChangeRequested = null,
                    onExternalNoticeShown = {}, onArchiveReportEnqueued = null, onArchiveReportEnabledChanged = {}, onRefreshHistory = {},
                    savePreference = { key, value, onAnswer -> preferences = preferences + (key to value); onAnswer(FtutterStoredWrite.Written) },
                    editPreference = { key, edit, onAnswer ->
                        onAnswer(edit(preferences[key])?.let { preferences = preferences + (key to it.value); FtutterStoredWrite.Written } ?: FtutterStoredWrite.Unchanged)
                    },
                    editPreferenceNow = { key, edit ->
                        edit(preferences[key])?.let { preferences = preferences + (key to it.value); FtutterStoredWrite.Written } ?: FtutterStoredWrite.Unchanged
                    },
                ),
                parts = FtutterAppParts(
                    repository = ScreenFixtures.repository, stateStore = state, mediaServices = null, autoSavedThreadRepository = null,
                    aiInbox = null, mediaHost = { content -> content() },
                ),
            )
        } }
        compose.waitForIdle()
        assertEquals(emptyList(), storage.writes)
        assertEquals("mine0001", preferences[FtutterKeys.DELETE_KEY])

        compose.runOnIdle { check(storage.stored.tryEmit("common01")) }
        compose.waitUntil(5_000) { preferences[FtutterKeys.DELETE_KEY] == "common01" }
        assertEquals(emptyList(), storage.writes, "the key the other modes use is not written over")
    }
}
