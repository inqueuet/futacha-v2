package com.valoser.futacha

import android.content.pm.ApplicationInfo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.ai.AiProvider
import com.valoser.futacha.shared.ai.getAiConnectionStore
import kotlinx.coroutines.runBlocking
import java.io.File
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.pressBack
import com.valoser.futacha.shared.mode.ExperienceProfile
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class MainActivitySmokeTest {
    private lateinit var app: FutachaApplication
    private lateinit var originalProfile: ExperienceProfile

    @get:Rule
    // The activity must be launched by the Android Compose rule itself. Using
    // an empty rule plus ActivityScenario.launch in @Before races the rule's
    // owner registration and intermittently leaves the test with no Compose
    // hierarchy, even though MainActivity is visible on the device.
    val rule = createAndroidComposeRule<MainActivity>()

    @Before
    fun launchInFutachaProfile() {
        app = ApplicationProvider.getApplicationContext()
        originalProfile = app.experienceProfileStore.readActiveProfile()
        switchProfileIfNeeded(ExperienceProfile.FUTACHA)
    }

    @After
    fun restoreSelectedProfile() {
        if (::app.isInitialized && ::originalProfile.isInitialized) {
            switchProfileIfNeeded(originalProfile)
        }
    }

    private fun switchProfileIfNeeded(target: ExperienceProfile) {
        val store = app.experienceProfileStore
        val current = store.readActiveProfile()
        if (current == target && store.readJournal() == null) return
        kotlinx.coroutines.runBlocking { store.readJournal()?.let { store.completeSwitch(it) } }
        kotlinx.coroutines.runBlocking { store.completeSwitch(store.persistRequestedProfile(store.beginSwitch(current, target))) }
    }

    private fun openSeededThread() {
        rule.onNodeWithContentDescription("履歴を開く").assertIsDisplayed().performClick()
        rule.waitUntil(10_000L) {
            rule.onAllNodesWithText("チュートリアル")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        // The drawer is layered over the board card, whose description also contains
        // this title. The first matching node is the visible history entry.
        rule.onAllNodesWithText("チュートリアル")[0].assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("返信").assertIsDisplayed()
    }

    @Test
    fun launch_showsBoardManagementAndMenuActions() {
        rule.onNodeWithText("ふたば").assertIsDisplayed()
        rule.onNodeWithContentDescription("メニュー").assertIsDisplayed().performClick()
        rule.onNodeWithText("新規追加").assertIsDisplayed()
        rule.onNodeWithText("保存済み").assertIsDisplayed()
    }

    @Test
    fun splashScreenHandsOverToTheAppTheme() {
        // 10-14: the manifest launches MainActivity with Theme.Futacha.Starting; installSplashScreen() must switch
        // to Theme.Futacha (its colorPrimaryVariant and windowDisablePreview) before the content is drawn.
        rule.waitForIdle()
        val theme = rule.activity.theme
        val value = android.util.TypedValue()
        assertTrue(theme.resolveAttribute(com.google.android.material.R.attr.colorPrimaryVariant, value, true))
        assertEquals(android.graphics.Color.parseColor("#FF3700B3"), value.data)
        assertTrue(theme.resolveAttribute(android.R.attr.windowDisablePreview, value, true))
        assertTrue(value.data != 0)
        assertEquals(
            R.style.Theme_Futacha_Starting,
            rule.activity.packageManager.getActivityInfo(rule.activity.componentName, 0).theme
        )
    }

    @Test
    fun applicationDataIsExcludedFromAutomaticOsBackup() {
        val applicationInfo = app.packageManager.getApplicationInfo(app.packageName, 0)
        assertEquals(
            "reference app data must not be silently restored onto another device",
            0,
            applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP
        )
    }

    @Test
    fun addBoardMenuAction_opensDialog() {
        rule.onNodeWithContentDescription("メニュー").assertIsDisplayed().performClick()
        rule.onNodeWithText("新規追加").assertIsDisplayed().performClick()
        rule.onNodeWithText("板を追加").assertIsDisplayed()
        rule.onNodeWithText("板の名前").assertIsDisplayed()
        rule.onNodeWithText("板のURL").assertIsDisplayed()
        rule.onNodeWithText("板一覧から一括追加").assertIsDisplayed().performClick()
        rule.onNodeWithText("未登録の板をまとめて追加します。").assertIsDisplayed()
        assertTrue(
            rule.onAllNodesWithText("板一覧URL")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        )
        assertTrue(
            rule.onAllNodesWithText("ふたばの板一覧ページから", substring = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        )
    }

    @Test
    fun savedThreadsMenuAction_opensSavedThreadsScreen() {
        rule.onNodeWithContentDescription("メニュー").assertIsDisplayed().performClick()
        rule.onNodeWithText("保存済み").assertIsDisplayed().performClick()
        rule.onNodeWithText("保存済みスレッド").assertIsDisplayed()
        rule.onNodeWithText("保存済みスレッドがありません").assertIsDisplayed()
    }

    @Test
    fun savedThreadsScreen_backNavigation_returnsToBoardManagement() {
        rule.onNodeWithContentDescription("メニュー").assertIsDisplayed().performClick()
        rule.onNodeWithText("保存済み").assertIsDisplayed().performClick()
        rule.onNodeWithText("保存済みスレッド").assertIsDisplayed()
        rule.onNodeWithContentDescription("戻る").assertIsDisplayed().performClick()
        rule.onNodeWithText("ふたば").assertIsDisplayed()
    }

    @Test
    fun historyEntry_opensThreadAndGlobalSettings() {
        openSeededThread()
        rule.onNodeWithContentDescription("その他").assertIsDisplayed().performClick()
        // The action bar also contributes a "設定" semantics node. The dropdown popup is
        // composed after it and is therefore the second node while the menu is open.
        rule.onAllNodesWithText("設定")[1].assertIsDisplayed().performClick()
        rule.onNodeWithText("モードの切り替え").assertIsDisplayed()
    }

    @Test
    fun openAiSettings_keepIndependentProvidersAndEncryptTheKey() {
        val store = getAiConnectionStore(app)
        runBlocking { store.load() }
        org.junit.Assume.assumeFalse("Use a test device without a real API key", store.state.value.hasApiKey)
        val original = store.state.value
        val originalSummary = runBlocking { app.appStateStore.isThreadSummaryModeEnabled.first() }
        val originalFilter = runBlocking { app.appStateStore.isAiPostFilterEnabled.first() }
        runBlocking { app.appStateStore.setThreadSummaryModeEnabled(false); app.appStateStore.setAiPostFilterEnabled(false) }
        try {
            openSeededThread()
            rule.onNodeWithContentDescription("その他").performClick()
            rule.onAllNodesWithText("設定")[1].performClick()
            rule.onNodeWithTag("global-settings-list").performScrollToNode(hasText("AI・補助機能"))
            rule.onNodeWithText("AI・補助機能").performClick()
            rule.onNodeWithTag("openai-api-key").assertDoesNotExist()
            rule.onNodeWithTag("openai-moderation-threshold").assertDoesNotExist()
            rule.onNodeWithTag("ai-moderation-OPENAI").performScrollTo().performClick()
            rule.onNodeWithTag("ai-summary-device-only").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("判定カテゴリを選択（4 / 13）").performScrollTo().performClick()
            rule.onNodeWithTag("openai-category-sexual").performScrollTo().performClick()
            rule.onNodeWithText("閉じる").performClick()
            rule.onNodeWithTag("openai-api-management-open").performScrollTo().performClick()
            rule.onNodeWithTag("api-add").performClick()
            rule.onNodeWithTag("api-name").performTextInput("画面テスト")
            rule.onNodeWithTag("openai-api-key").performTextInput("test-only-ui-key")
            rule.onNodeWithTag("openai-api-key").performImeAction()
            rule.onNodeWithTag("api-editor-save").performClick()
            rule.waitUntil(10_000) { store.state.value.hasApiKey }
            rule.onNodeWithTag("api-management-close").performClick()
            rule.onNodeWithTag("openai-moderation-threshold").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(0.9f) }
            rule.onNodeWithTag("openai-moderation-auto-hide").performScrollTo().performClick()
            rule.onNodeWithText("AI設定を保存").performScrollTo().assertIsNotEnabled()
            rule.onNodeWithTag("ai-cloud-consent").performScrollTo().performClick()
            rule.onNodeWithText("AI設定を保存").performScrollTo().performClick()
            rule.waitUntil(10_000) { store.state.value.moderationProvider == AiProvider.OPENAI }
            assertEquals(AiProvider.DEVICE, store.state.value.summaryProvider)
            assertEquals(AiProvider.OPENAI, store.state.value.moderationProvider)
            assertEquals(0.9f, store.state.value.moderationThreshold)
            org.junit.Assert.assertFalse(store.state.value.moderationAutoHide)
            assertTrue("sexual" in store.state.value.moderationCategories)
            val encrypted = File(app.noBackupFilesDir, "openai-connection.enc").readBytes()
            assertTrue(encrypted.isNotEmpty())
            org.junit.Assert.assertFalse(encrypted.decodeToString().contains("test-only-ui-key"))
            rule.onNodeWithTag("openai-api-management-open").performScrollTo().performClick()
            val registeredId = store.state.value.apiKeys.single().id
            rule.onNodeWithTag("api-delete-$registeredId").performScrollTo().performClick()
            rule.onNodeWithTag("api-delete-confirm").performClick()
            rule.waitUntil(10_000) { !store.state.value.hasApiKey }
            assertEquals(AiProvider.DEVICE, store.state.value.moderationProvider)
            rule.onNodeWithTag("openai-api-key").assertDoesNotExist()
        } finally {
            runBlocking {
                store.save(original.summaryProvider, original.moderationProvider, original.summaryModel, "", original.moderationThreshold, original.moderationAutoHide, original.moderationCategories)
                app.appStateStore.setThreadSummaryModeEnabled(originalSummary)
                app.appStateStore.setAiPostFilterEnabled(originalFilter)
            }
        }
    }

    @Test
    fun historyEntry_opensReadAloudPlayerWithPlaybackControls() {
        openSeededThread()

        // ModalNavigationDrawer also keeps a hidden settings icon in semantics;
        // the first match is the visible thread action-bar button.
        rule.onAllNodesWithContentDescription("設定")[0].assertIsDisplayed().performClick()
        rule.onNodeWithText("設定メニュー").assertIsDisplayed()
        rule.onNodeWithText("読み上げ").assertIsDisplayed().performClick()
        rule.onNodeWithText("読み上げプレーヤー").assertIsDisplayed()
        rule.onNodeWithText("再生").assertIsDisplayed()
        rule.onNodeWithText("一時停止").assertIsDisplayed()
        rule.onNodeWithText("停止").assertIsDisplayed()
        rule.onNodeWithText("表示位置", substring = true).assertIsDisplayed()
    }

    @Test
    fun historyEntry_searchGalleryAndFilter_openAndReturnToThread() {
        openSeededThread()

        rule.onNodeWithContentDescription("スレ内検索").assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("検索を閉じる").assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("返信").assertIsDisplayed()

        rule.onNodeWithContentDescription("添付").assertIsDisplayed().performClick()
        // The list is built off the main thread: its count shows once it is built.
        rule.waitUntil(5_000) { rule.onAllNodesWithText("添付一覧 (", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("添付一覧 (", substring = true).assertIsDisplayed()
        pressBack()
        rule.onNodeWithContentDescription("返信").assertIsDisplayed()

        rule.onNodeWithContentDescription("レスフィルター").assertIsDisplayed().performClick()
        rule.onNodeWithText("絞り込みたい条件", substring = true).assertIsDisplayed()
        rule.onNodeWithText("閉じる").assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("返信").assertIsDisplayed()
    }

    @Test
    fun threadLeftEdgeSwipe_opensHistoryDrawerWithoutNavigatingBack() {
        openSeededThread()

        rule.onNodeWithTag("futacha-thread-content").performTouchInput {
            val y = visibleSize.height / 2f
            // Deliberately cross the former 96dp custom-Back threshold slowly.
            // Use an interpolated swipe so this remains a drag throughout the
            // 500ms duration instead of becoming a long press followed by one
            // move event on devices whose long-press timeout is also 500ms.
            // Before the issue #36 fix this navigated to Catalog while the drawer
            // was only partially visible.
            swipe(
                start = Offset(1f, y),
                end = Offset(visibleSize.width * 0.8f, y),
                durationMillis = 500
            )
        }
        rule.waitForIdle()

        rule.onNodeWithTag("history-drawer").assertIsDisplayed()
        rule.onNodeWithContentDescription("返信").fetchSemanticsNode()
    }

    /**
     * Owner 2026-12-09 (standard components): ふたちゃ hooks Back above Compose only while a thread with its drawer
     * closed is shown, so the system's predictive back works on the other screens and over the open drawer.
     */
    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 34)
    fun backIsHookedOnlyWhileAThreadWithItsDrawerClosedIsShown() {
        rule.waitForIdle()
        rule.onNodeWithText("ふたば").assertIsDisplayed()
        assertEquals(null, rule.activity.compatBackAnimationCallback)
        openSeededThread()
        rule.waitUntil(5_000L) { rule.activity.compatBackAnimationCallback != null }
        rule.onNodeWithContentDescription("履歴を開く").performClick()
        rule.onNodeWithTag("history-drawer").assertIsDisplayed()
        rule.waitUntil(5_000L) { rule.activity.compatBackAnimationCallback == null }
    }

    /**
     * Owner 2026-12-09 (standard components): the swipe back to the catalog is watched by the content area only, so a
     * right swipe over the bottom action bar stays on the thread; the same swipe over the posts goes back.
     */
    @Test
    fun threadRightSwipeGoesBackOnlyFromThePostsNotFromTheActionBar() {
        openSeededThread()
        rule.onNodeWithContentDescription("返信").performTouchInput {
            swipe(start = center, end = Offset(center.x + 400f, center.y), durationMillis = 250)
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("返信").assertIsDisplayed()

        rule.onNodeWithTag("futacha-thread-content").performTouchInput {
            val y = visibleSize.height / 2f
            swipe(start = Offset(visibleSize.width * 0.3f, y), end = Offset(visibleSize.width * 0.9f, y), durationMillis = 250)
        }
        rule.waitUntil(10_000L) {
            rule.onAllNodesWithContentDescription("返信").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
    }
}
